package com.piscine.timer.domain

import android.util.Log
import com.piscine.timer.domain.model.LapData
import com.piscine.timer.domain.model.PoolLength
import kotlin.math.abs
import com.piscine.timer.domain.model.SessionState
import com.piscine.timer.domain.model.SwimSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Gère toute la logique métier d'une session de nage.
 * Exposé via StateFlow pour l'UI Compose.
 */
class SessionManager(private val sensorLogger: SensorLogger? = null) {

    companion object {
        /**
         * Fin de séance : plus aucun virage pendant FACTEUR_FIN × le temps médian
         * d'une longueur. Le nageur enchaîne sans jamais s'arrêter au mur, donc
         * toute interruption longue signifie qu'il a fini.
         *
         * 2,5 et pas moins : un virage RATÉ produit un intervalle de 2× la médiane
         * (~110 s ici). En dessous de 2,5 on couperait la séance sur un simple raté.
         */
        const val FACTEUR_FIN_SEANCE = 2.5

        /** Tant que le rythme n'est pas connu (moins de 3 longueurs) */
        const val FIN_SEANCE_INITIALE_MS = 3 * 60_000L

        /**
         * PLAFOND du seuil de fin, proportionnel au bassin (4,8 s/m, soit
         * l'allure humaine la plus lente : 25 m → 2 min, 50 m → 4 min).
         * Sans plafond, le seuil adaptatif se retourne contre nous : si l'app
         * tourne pendant une marche, ses « longueurs » de 3 minutes deviennent
         * la médiane, le seuil grimpe à 8 minutes et la séance ne s'arrête plus
         * (séances des 07/10 et 17/10/2026).
         */
        const val SECONDES_PAR_METRE_MAX = 4.8

        /** Sous cette fraction de la médiane, une longueur est suspecte */
        const val FRACTION_RYTHME_CONSO = 0.80

        /** …et sa somme avec la voisine doit tomber à ±35 % de la médiane */
        const val TOLERANCE_CONSO = 0.35

        /** Au-delà de ce multiple de la médiane, la dernière longueur est estimée */
        const val FACTEUR_LONGUEUR_FINALE = 1.3
    }

    /** Temps médian d'une longueur sur la séance en cours, 0 si inconnu */
    private fun medianeLongueurMs(): Long {
        val laps = _session.value.laps
        if (laps.isEmpty()) return 0L
        return laps.map { it.lapTimeMs }.medianeBasse()
    }

    /** Délai sans virage au-delà duquel la séance est considérée terminée */
    private fun seuilFinSeanceMs(): Long {
        val plafond = (_session.value.effectivePoolMeters * SECONDES_PAR_METRE_MAX * 1000).toLong()
        val mediane = medianeLongueurMs()
        if (_session.value.lapCount < 3 || mediane <= 0L) {
            return minOf(FIN_SEANCE_INITIALE_MS, plafond)
        }
        return minOf((FACTEUR_FIN_SEANCE * mediane).toLong(), plafond)
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var timerJob: Job? = null
    private var lastPauseToggleMs = 0L

    /** Instant de la mise en pause (0 si jamais mis en pause) */
    private var pausedAtMs = 0L

    /**
     * Arrêt automatique : sans virage pendant ce délai, la séance se termine
     * seule. Filet de sécurité — le 09/08/2026 l'utilisateur s'est retrouvé
     * incapable d'arrêter l'app (bouton non transmis, écran verrouillé).
     */
    private val _autoFinishRequested = MutableStateFlow(false)
    val autoFinishRequested: StateFlow<Boolean> = _autoFinishRequested.asStateFlow()

    fun clearAutoFinishRequest() { _autoFinishRequested.value = false }

    /** Depuis combien de temps la session est en pause (ms), 0 si non pausée */
    fun pausedForMs(): Long =
        if (_session.value.state == SessionState.PAUSED && pausedAtMs > 0L)
            System.currentTimeMillis() - pausedAtMs
        else 0L

    // ── État observable ──────────────────────────────────────────────────────
    private val _session = MutableStateFlow(SwimSession())
    val session: StateFlow<SwimSession> = _session.asStateFlow()

    // Chrono affiché en temps réel (ms depuis le début, hors pauses)
    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    // Temps de la longueur en cours
    private val _currentLapMs = MutableStateFlow(0L)
    val currentLapMs: StateFlow<Long> = _currentLapMs.asStateFlow()

    // Timestamp de début du chrono courant (après démarrage ou reprise)
    private var runStartTimestamp = 0L

    // Temps cumulé avant la dernière pause
    private var elapsedBeforePause = 0L

    // Timestamp du début de la longueur en cours
    private var lapStartElapsed = 0L

    // ── Actions publiques ────────────────────────────────────────────────────

    /** Démarre une nouvelle session */
    fun start(poolLength: PoolLength = PoolLength.POOL_25, customMeters: Int = 33) {
        _session.update {
            SwimSession(
                poolLength       = poolLength,
                customPoolMeters = customMeters,
                state            = SessionState.RUNNING
            )
        }
        elapsedBeforePause = 0L
        lapStartElapsed = 0L
        runStartTimestamp = System.currentTimeMillis()
        sensorLogger?.start()
        startTicker()
    }

    /**
     * Enregistre un temps de passage.
     * Thread-safe : peut être appelé depuis le thread capteur (LapDetector).
     */
    @Synchronized
    fun recordLap(strokeCount: Int = 0) {
        if (_session.value.state != SessionState.RUNNING) return
        val currentElapsed = computeElapsed()
        // maxOf(0) : protection absolue contre les valeurs négatives (race condition)
        val lapTimeMs = maxOf(0L, currentElapsed - lapStartElapsed)

        // Garde : ignorer les laps impossibles (< 15 secondes pour 25m minimum)
        if (lapTimeMs < 15_000L) return

        val lapNumber = (_session.value.lapCount + 1)

        val newLap = LapData(
            lapNumber   = lapNumber,
            lapTimeMs   = lapTimeMs,
            totalTimeMs = currentElapsed,
            strokeCount = strokeCount
        )

        lapStartElapsed = currentElapsed
        sensorLogger?.event("LAP_MANUAL #$lapNumber t=${lapTimeMs}ms")

        _session.update { it.copy(laps = it.laps + newLap) }
    }

    /**
     * Fait repartir le chrono de la longueur en cours de MAINTENANT, sans rien
     * enregistrer.
     *
     * Appelé quand LapDetector écarte un demi-tour dont la durée dépasse
     * l'allure humaine la plus lente (LAP_TROP_LONG) : le détecteur repart de
     * cet instant, et sans cet appel le chrono de longueur, lui, continuerait
     * de courir depuis le début de la séance. Tout le temps écarté serait alors
     * reversé sur la longueur suivante.
     *
     * Constaté le 19/12/2026 (essai de 16 h 35) : séance lancée 2 min 50 avant
     * la mise à l'eau, 1ʳᵉ longueur enregistrée à 227,2 s pour 55,0 s nagées.
     *
     * Thread-safe : appelé depuis le thread capteur, comme recordLap().
     */
    @Synchronized
    fun rearmerChronoLongueur() {
        if (_session.value.state != SessionState.RUNNING) return
        val elapsed = computeElapsed()
        if (elapsed <= lapStartElapsed) return
        sensorLogger?.event(
            "CHRONO_REARME ecarte=${(elapsed - lapStartElapsed) / 1000}s"
        )
        lapStartElapsed = elapsed
        _currentLapMs.value = 0L
    }

    /** Pause / Reprise — debounce 2s pour éviter les faux appuis (eau sur écran) */
    fun togglePause() {
        val now = System.currentTimeMillis()
        if (now - lastPauseToggleMs < 2_000L) return
        lastPauseToggleMs = now
        val current = _session.value
        when (current.state) {
            SessionState.RUNNING -> {
                timerJob?.cancel()
                elapsedBeforePause = computeElapsed()
                pausedAtMs = now
                sensorLogger?.event("PAUSE")
                _session.update { it.copy(state = SessionState.PAUSED) }
            }
            SessionState.PAUSED -> {
                runStartTimestamp = System.currentTimeMillis()
                sensorLogger?.event("RESUME")
                _session.update { it.copy(state = SessionState.RUNNING) }
                startTicker()
            }
            else -> Unit
        }
    }

    /** Termine la session (bouton bas) */
    fun finish() {
        timerJob?.cancel()
        recordFinalLap()
        consoliderLongueurs()
        sensorLogger?.event("FINISH laps=${_session.value.lapCount}")
        sensorLogger?.stop()
        _session.update { it.copy(state = SessionState.FINISHED) }
    }

    /**
     * Compte la longueur en cours au moment de l'arrêt.
     *
     * Le dernier mur ne produit AUCUN virage : le nageur s'arrête au lieu de
     * repartir, donc LapDetector ne peut pas le voir. Sans cette règle, il
     * manque systématiquement une longueur (séance 01/08 16:27 : 9 virages
     * détectés pour 10 longueurs réellement nagées).
     *
     * On ne compte que si la longueur en cours a duré au moins la moitié du
     * temps médian des longueurs terminées — sinon c'est juste le temps entre
     * la fin de la nage et l'appui sur ■ (séance 16:50 : 4 s → rien à compter).
     */
    private fun recordFinalLap() {
        val current = _session.value
        if (current.laps.isEmpty()) return

        // _elapsedMs (figé par le ticker) et non computeElapsed() : ce dernier
        // continue de croître pendant une pause.
        val elapsed   = _elapsedMs.value
        val lastLapMs = elapsed - lapStartElapsed
        if (lastLapMs <= 0L) return

        val medianeMs = current.laps.map { it.lapTimeMs }.medianeBasse()
        val seuilMs   = maxOf(20_000L, medianeMs / 2)

        if (lastLapMs < seuilMs) {
            sensorLogger?.event("FINAL_IGNORE t=${lastLapMs}ms seuil=${seuilMs}ms")
            return
        }

        // Arrêt automatique : le temps écoulé englobe la nage ET l'attente
        // immobile au bord qui a déclenché l'arrêt. On ne garde que le temps
        // d'une longueur, estimé par la médiane — sinon la dernière longueur
        // apparaîtrait à 2 min 20 au lieu de ~55 s et fausserait la moyenne.
        val dureeFinale = if (lastLapMs > (FACTEUR_LONGUEUR_FINALE * medianeMs).toLong()) {
            sensorLogger?.event("FINAL_ESTIME brut=${lastLapMs}ms retenu=${medianeMs}ms")
            medianeMs
        } else lastLapMs

        val lapNumber = current.lapCount + 1
        val finalLap = LapData(
            lapNumber   = lapNumber,
            lapTimeMs   = dureeFinale,
            totalTimeMs = elapsed,
            strokeCount = 0
        )
        lapStartElapsed = elapsed
        sensorLogger?.event("LAP_FINAL #$lapNumber t=${dureeFinale}ms")
        _session.update { it.copy(laps = it.laps + finalLap) }
    }

    /**
     * Passe finale sur les longueurs, une fois toute la distribution connue.
     *
     * Une longueur nettement plus courte que la médiane, dont la somme avec sa
     * voisine fait une longueur plausible, est la signature d'un faux top ayant
     * coupé une longueur en deux : on les refusionne. Le double critère est
     * important — la seule brièveté ne suffit pas, sinon une longueur
     * réellement rapide (43 s pour une médiane de 56) serait absorbée à tort.
     *
     * Utile surtout à la PREMIÈRE séance d'un nageur, quand le filtre temps réel
     * n'a encore aucun rythme de référence : vérifié sur trois séances réelles
     * rejouées, il ramène 35 longueurs détectées à 33 sans jamais modifier les
     * séances où le rythme était déjà appris.
     */
    private fun consoliderLongueurs() {
        val laps = _session.value.laps
        if (laps.size < 4) return

        val mediane = laps.map { it.lapTimeMs }.medianeBasse()
        val resultat = mutableListOf<LapData>()
        var i = 0
        while (i < laps.size) {
            val courante = laps[i]
            if (courante.lapTimeMs < FRACTION_RYTHME_CONSO * mediane && i + 1 < laps.size) {
                val somme = courante.lapTimeMs + laps[i + 1].lapTimeMs
                if (abs(somme - mediane) <= TOLERANCE_CONSO * mediane) {
                    resultat += courante.copy(
                        lapNumber   = resultat.size + 1,
                        lapTimeMs   = somme,
                        totalTimeMs = laps[i + 1].totalTimeMs
                    )
                    i += 2
                    continue
                }
            }
            resultat += courante.copy(lapNumber = resultat.size + 1)
            i++
        }

        if (resultat.size != laps.size) {
            sensorLogger?.event("CONSOLIDATION ${laps.size} -> ${resultat.size} longueurs")
            Log.d("SessionManager", "Consolidation : ${laps.size} → ${resultat.size} longueurs")
            _session.update { it.copy(laps = resultat) }
        }
    }

    /** Remet à zéro pour une nouvelle session */
    fun reset() {
        timerJob?.cancel()
        _session.value = SwimSession()
        _elapsedMs.value = 0L
        _currentLapMs.value = 0L
        elapsedBeforePause = 0L
        lapStartElapsed = 0L
    }

    fun clear() {
        scope.cancel()
    }

    // ── Ticker interne ───────────────────────────────────────────────────────

    private fun startTicker() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (true) {
                val elapsed = computeElapsed()
                _elapsedMs.value = elapsed
                _currentLapMs.value = elapsed - lapStartElapsed

                // Fin de séance : le nageur enchaîne les longueurs sans jamais
                // s'arrêter au mur, donc une interruption longue = séance finie.
                if (_session.value.state == SessionState.RUNNING &&
                    _session.value.lapCount > 0 &&
                    elapsed - lapStartElapsed > seuilFinSeanceMs()) {
                    sensorLogger?.event(
                        "AUTO_FINISH inactif=${(elapsed - lapStartElapsed) / 1000}s " +
                        "seuil=${seuilFinSeanceMs() / 1000}s"
                    )
                    _autoFinishRequested.value = true
                }

                delay(100L)   // Mise à jour 10x par seconde (dixièmes de seconde)
            }
        }
    }

    private fun computeElapsed(): Long {
        return elapsedBeforePause + (System.currentTimeMillis() - runStartTimestamp)
    }
}
