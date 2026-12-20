package com.piscine.timer.domain

import android.util.Log
import com.piscine.timer.domain.model.LapData
import com.piscine.timer.domain.model.PoolLength
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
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

        /**
         * PLANCHER du seuil, proportionnel au bassin : l'allure humaine la plus
         * rapide, 0,4 s/m (25 m → 10 s, 50 m → 20 s). Même valeur que
         * `plancherMs` de LapDetector.
         *
         * Un plancher fixe de 20 s aurait été faux en 25 m : un nageur rapide
         * boucle une longueur en 20 s, et sa dernière longueur aurait été
         * refusée. L'app vise les bassins de 25 et 50 m, pas une piscine privée
         * de 12 m, donc ce plancher ne peut jamais descendre sous 10 s.
         */
        const val SECONDES_PAR_METRE_MIN = 0.4

        /** Seuil au-delà duquel la longueur en cours serait comptée à l'arrêt */
        fun seuilLongueurFinaleMs(session: SwimSession): Long {
            val plancher = (session.effectivePoolMeters * SECONDES_PAR_METRE_MIN * 1000).toLong()
            if (session.laps.isEmpty()) return plancher
            return maxOf(plancher, session.laps.map { it.lapTimeMs }.medianeBasse() / 2)
        }

        /**
         * Le compte de longueurs qu'on obtiendrait en arrêtant maintenant.
         *
         * Le dernier mur ne produit aucun virage — le nageur s'arrête au lieu
         * de repartir — donc `lapCount` vaut une unité de moins que le nombre
         * de longueurs nagées pendant toute la dernière longueur. L'écran
         * annonçait 31 alors que la 32ᵉ était en cours, et il fallait arrêter
         * la séance pour voir le vrai compte (constat du nageur, 20/12/2026).
         *
         * [recordFinalLap] et l'affichage passent tous deux par cette règle :
         * l'écran ne peut donc pas annoncer un compte différent de celui qui
         * sera enregistré.
         */
        fun compteSiArretMaintenant(session: SwimSession, currentLapMs: Long): Int {
            if (session.laps.isEmpty() || currentLapMs <= 0L) return session.lapCount
            val enCours = currentLapMs >= seuilLongueurFinaleMs(session)
            return session.lapCount + if (enCours) 1 else 0
        }

        // ── Scission d'une longueur double (virage manqué) ────────────────────
        /** Au-delà de ce multiple de la médiane, une longueur est examinée */
        const val FACTEUR_SCISSION = 1.6
        /** Écart au cap de départ au-delà duquel on est « en sens opposé » */
        const val ANGLE_OPPOSE_DEG = 120f
        /** …et en deçà duquel on est encore « dans le sens de départ » */
        const val ANGLE_SENS_DEPART_DEG = 60f
        /** Durée minimale en sens opposé pour conclure à un virage manqué */
        const val DUREE_OPPOSE_MS = 15_000L
        /** Le cap de référence est pris sur [début + 6 s, début + 16 s] */
        const val REF_RETARD_MS = 6_000L
        const val REF_DUREE_MS  = 10_000L
        /** En deçà, la direction de départ est trop dispersée pour servir */
        const val REF_RESULTANTE_MIN = 0.5f
        /** Fin d'intervalle ignorée : le cap y bascule déjà vers le virage suivant */
        const val QUEUE_MS = 2_000L
        /** Chaque morceau doit valoir au moins cette fraction de la médiane */
        const val FRACTION_MORCEAU_MIN = 0.5
        /** Plafond de l'historique de cap (1 point/s) */
        const val HISTORIQUE_CAP_MAX = 7_200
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

    /** Historique grossier du cap (1 point/s), base de la passe de scission */
    private val histCapT   = ArrayList<Long>()
    private val histCapDeg = ArrayList<Float>()

    /**
     * Alimenté 1×/s par `LapDetector`. Horodaté avec le chrono de la SÉANCE,
     * pour que l'historique et les bornes de longueurs partagent la même base
     * de temps — aucune conversion n'est alors nécessaire.
     *
     * Rien n'est enregistré hors RUNNING : pendant une pause `computeElapsed()`
     * continue de croître alors que le détecteur, lui, reste actif (il doit
     * pouvoir déclencher la reprise automatique sur virage).
     */
    @Synchronized
    fun enregistrerCap(capDeg: Float) {
        if (_session.value.state != SessionState.RUNNING) return
        if (histCapT.size >= HISTORIQUE_CAP_MAX) return
        histCapT.add(computeElapsed())
        histCapDeg.add(capDeg)
    }

    // ── Actions publiques ────────────────────────────────────────────────────

    /** Démarre une nouvelle session */
    fun start(poolLength: PoolLength = PoolLength.POOL_25) {
        _session.update {
            SwimSession(
                poolLength = poolLength,
                state      = SessionState.RUNNING
            )
        }
        elapsedBeforePause = 0L
        lapStartElapsed = 0L
        histCapT.clear(); histCapDeg.clear()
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
        // AVANT recordFinalLap : la passe de scission ne doit voir que les
        // longueurs issues du détecteur. La dernière, ajoutée à l'arrêt, peut
        // englober une longue immobilité au bord (journal du 08/12/2026 :
        // 120 s d'inactivité) et n'a rien à faire dans cette analyse.
        scinderLongueursDoublees()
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
        val seuilMs   = seuilLongueurFinaleMs(current)

        // Même seuil que l'affichage : ce que l'écran montrait juste avant
        // l'arrêt est ce qui est enregistré.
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
     * Scinde une longueur qui en contient deux, faute d'avoir vu le virage.
     *
     * ══ Pourquoi une passe RÉTROSPECTIVE et non un seuil plus permissif ══════
     * Le 19/12/2026 (16 h 41) un vrai virage n'a produit qu'un écart de 96,6°
     * pour un seuil de 100° : le demi-tour s'était étalé sur ~40 s, le nageur
     * ayant soufflé au mur, donc les deux fenêtres de comparaison n'ont jamais
     * été simultanément sur des directions opposées. 30 longueurs nagées, 29
     * comptées.
     *
     * Abaisser le seuil ne marche pas : 66 variantes rejouées sur les journaux
     * archivés (angle 70-95°, maintien 5-25 s) échouent toutes, parce qu'un
     * écart modéré mais soutenu est AUSSI ce que produit un nageur arrêté — les
     * 120 s d'immobilité du 08/12 contiennent des épisodes de 16,7 s au-dessus
     * de 75°. Impossible de séparer les deux sur l'épisode lui-même.
     *
     * Ce qui les sépare, c'est la SUITE : après un vrai virage le nageur
     * repart et tient la direction opposée toute une longueur ; au repos,
     * jamais. Mesuré sur les quatre journaux :
     *
     *   longueur double du 19/12 ......... 30,0 s en sens opposé
     *   toutes les autres longueurs ...... ≤ 5,1 s
     *   120 s d'immobilité du 08/12 ......  0,0 s
     *
     * Le seuil de 15 s laisse donc un facteur 2 en dessous et 3 au-dessus.
     *
     * ⚠️ Cette passe corrige l'ENREGISTREMENT, pas le retour en séance : la
     * vibration du virage manqué, elle, n'a pas eu lieu et n'aura pas lieu.
     */
    private fun scinderLongueursDoublees() {
        val laps = _session.value.laps
        if (laps.size < 4 || histCapT.size < 30) return
        val mediane = laps.map { it.lapTimeMs }.medianeBasse()
        if (mediane <= 0L) return
        val morceauMin = (FRACTION_MORCEAU_MIN * mediane).toLong()

        val resultat = mutableListOf<LapData>()
        var scissions = 0
        for (lap in laps) {
            val fin   = lap.totalTimeMs
            val debut = fin - lap.lapTimeMs
            val coupe =
                if (lap.lapTimeMs > FACTEUR_SCISSION * mediane)
                    pointDeScission(debut, fin, morceauMin)
                else null

            if (coupe == null) {
                resultat += lap.copy(lapNumber = resultat.size + 1)
            } else {
                sensorLogger?.event(
                    "SCISSION brut=${lap.lapTimeMs}ms -> ${coupe - debut}ms + ${fin - coupe}ms"
                )
                resultat += LapData(
                    lapNumber = resultat.size + 1,
                    lapTimeMs = coupe - debut, totalTimeMs = coupe, strokeCount = 0
                )
                resultat += LapData(
                    lapNumber = resultat.size + 1,
                    lapTimeMs = fin - coupe, totalTimeMs = fin, strokeCount = 0
                )
                scissions++
            }
        }

        if (scissions > 0) {
            Log.d("SessionManager", "Scission : ${laps.size} → ${resultat.size} longueurs")
            _session.update { it.copy(laps = resultat) }
        }
    }

    /**
     * Instant où placer la coupe dans [debut, fin], ou null si rien ne prouve
     * qu'un virage a été manqué.
     *
     * La référence est LOCALE — le cap moyen du début de l'intervalle — et non
     * un axe de bassin global : un axe estimé sur une séance courte n'a aucun
     * sens (journal du 08/12 : axe calculé à −88°, soit perpendiculaire au
     * bassin). Les 6 premières secondes sont ignorées, le cap y sortant encore
     * du virage précédent.
     */
    private fun pointDeScission(debut: Long, fin: Long, morceauMin: Long): Long? {
        val refCaps = capsEntre(debut + REF_RETARD_MS, debut + REF_RETARD_MS + REF_DUREE_MS)
        if (refCaps.size < 5) return null
        val (ref, resultante) = moyenneCirculaire(refCaps)
        if (resultante < REF_RESULTANTE_MIN) return null

        // Première plage SOUTENUE en sens opposé
        var plageDebut: Long? = null
        var enCours: Long? = null
        var prec = 0L
        for (i in histCapT.indices) {
            val t = histCapT[i]
            if (t < debut + REF_RETARD_MS || t > fin - QUEUE_MS) continue
            val oppose = ecartDeg(histCapDeg[i], ref) > ANGLE_OPPOSE_DEG
            if (oppose && enCours == null) enCours = t
            if (!oppose && enCours != null) {
                if (prec - enCours!! >= DUREE_OPPOSE_MS) { plageDebut = enCours; break }
                enCours = null
            }
            prec = t
        }
        if (plageDebut == null && enCours != null && prec - enCours!! >= DUREE_OPPOSE_MS) {
            plageDebut = enCours
        }
        val opposeDebut = plageDebut ?: return null

        // Dernier instant encore dans le sens de départ, AVANT cette plage —
        // et non sur tout l'intervalle, dont la fin est à nouveau dans le sens
        // de départ une fois le second virage passé.
        var dernierInitial: Long? = null
        for (i in histCapT.indices) {
            val t = histCapT[i]
            if (t < debut || t >= opposeDebut) continue
            if (ecartDeg(histCapDeg[i], ref) < ANGLE_SENS_DEPART_DEG) dernierInitial = t
        }
        val initialFin = dernierInitial ?: return null

        val coupe = (initialFin + opposeDebut) / 2
        // Deux morceaux implausibles = analyse douteuse, on ne touche à rien.
        if (coupe - debut < morceauMin || fin - coupe < morceauMin) return null
        return coupe
    }

    private fun capsEntre(t0: Long, t1: Long): List<Float> {
        val out = mutableListOf<Float>()
        for (i in histCapT.indices) if (histCapT[i] in t0..t1) out += histCapDeg[i]
        return out
    }

    /** Moyenne circulaire (degrés) et longueur de résultante (0 à 1) */
    private fun moyenneCirculaire(caps: List<Float>): Pair<Float, Float> {
        var sx = 0.0; var sy = 0.0
        caps.forEach { sx += cos(Math.toRadians(it.toDouble())); sy += sin(Math.toRadians(it.toDouble())) }
        sx /= caps.size; sy /= caps.size
        return Math.toDegrees(atan2(sy, sx)).toFloat() to hypot(sx, sy).toFloat()
    }

    /** Écart angulaire (degrés, 0..180) entre deux caps */
    private fun ecartDeg(a: Float, b: Float): Float {
        val d = Math.toRadians((a - b).toDouble())
        return abs(Math.toDegrees(atan2(sin(d), cos(d)))).toFloat()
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
        histCapT.clear(); histCapDeg.clear()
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
