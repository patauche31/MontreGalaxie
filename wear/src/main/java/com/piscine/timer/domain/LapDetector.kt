package com.piscine.timer.domain

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.piscine.timer.domain.model.PoolLength
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Détection automatique des virages — comparaison de DEUX FENÊTRES DE CAP.
 *
 * ══ Historique des approches ══════════════════════════════════════════════
 * 1. Pic d'accélération > 8 m/s² + cooldown → illusion : 1299 pics distincts
 *    en 581 s (~2/s). Simple métronome calé sur le cooldown.
 * 2. Cap absolu vs référence figée 8 s après le virage → la référence était
 *    parfois capturée pendant la transition, donc de travers : la longueur
 *    suivante se mesurait contre une base fausse (séance 01/08 16:27, 8/10).
 * 3. ✅ Cette version : aucune référence figée. On compare la direction
 *    MOYENNE de la longueur en cours à celle d'il y a GAP_MS.
 *
 * ══ Principe ══════════════════════════════════════════════════════════════
 *   fenêtre B (courante)  = cap moyen sur [maintenant − 6 s, maintenant]
 *   fenêtre A (référence) = cap moyen sur [maintenant − 37 s, maintenant − 25 s]
 *   écart(A, B) > TURN_ANGLE_DEG  ET  délai mini écoulé   → virage ✅
 *
 * Fenêtres ASYMÉTRIQUES : la courante est courte (réactivité, c'est elle qui
 * fixe le retard), la référence est longue (direction stable).
 *
 * Moyennes circulaires sur vecteurs unitaires (pas de piège 359°→0°). Une
 * fenêtre trop dispersée (résultante < MIN_RESULTANT), typiquement à cheval
 * sur un virage, est rejetée — ce qui évite les doublons.
 *
 * Étalonné hors ligne sur 3 séances réelles (01/08 : 2 × 10 longueurs,
 * 07/08 : 14 longueurs, bassin 25 m, ~56 s/longueur) → 14/14 et 10/10 sur les
 * deux autres, retard médian 4 s (~2 m) contre 9-10 s avec des fenêtres de 15 s.
 *
 * ══ Première séance dans un bassin (corrigé le 22/12/2026) ════════════════
 * Sans rythme appris, le délai mini vaut 15 s en 25 m, alors que l'écart reste
 * au-dessus du seuil ~25 s après un virage : le MÊME demi-tour était recompté.
 * En simulation, 12 longueurs à 40 s donnaient 23, et ce rythme faux était
 * ensuite mémorisé. Deux protections :
 *   1. après un virage compté, l'écart doit repasser sous le seuil avant qu'un
 *      autre puisse l'être ([arme]) ;
 *   2. sans rythme appris, les fenêtres démarrent courtes puis se calent sur le
 *      rythme mesuré dès la 3ᵉ longueur.
 * Avec un rythme déjà appris, les virages comptés sont les mêmes qu'avant ; seuls
 * les LAP_REJET qui suivaient un virage compté disparaissent du journal.
 *
 * ⚠️ Le dernier mur ne produit AUCUN virage : le nageur s'arrête au lieu de
 * repartir. La dernière longueur est comptée par SessionManager.finish().
 */
class LapDetector(
    context: Context,
    poolLength: PoolLength,
    /** Longueur réelle du bassin en mètres */
    private val poolMeters: Int = poolLength.meters,
    /** Temps médian par longueur appris lors des séances précédentes (0 si inconnu) */
    private val medianeApprise: Long = 0L,
    private val onLapDetected: () -> Unit,
    /**
     * Appelé quand un demi-tour est écarté pour cause de durée hors allure
     * humaine (LAP_TROP_LONG). Le détecteur repart de cet instant ; l'appelant
     * doit en faire autant avec SON chrono de longueur, sinon tout le temps
     * écarté est reversé sur la longueur suivante.
     */
    private val onLapTooLong: () -> Unit = {},
    /**
     * Cap lissé courant, émis 1×/s. Alimente l'historique que `SessionManager`
     * relit en fin de séance pour scinder une longueur double (virage manqué).
     * Émis même quand l'écart n'est pas calculable : le cap, lui, est valide.
     */
    private val onCap: (Float) -> Unit = {},
    private val logger: SensorLogger? = null
) : SensorEventListener {

    companion object {
        private const val TAG = "LapDetector"

        /** Constante de temps du lissage du cap (s) — absorbe le roulis des bras */
        private const val TAU_S = 5.0f

        /**
         * Les trois fenêtres sont des FRACTIONS du temps d'une longueur, et non
         * des durées fixes. Les valeurs calées sur un nageur à 55 s (6 s / 12 s /
         * écart 25 s) valent 0,11, 0,22 et 0,45 de sa longueur — à 20 s la
         * longueur, des fenêtres fixes placeraient la référence à cheval sur deux
         * longueurs et l'écart de cap deviendrait ininterprétable.
         *
         * La courante reste courte : c'est elle qui fixe le retard de détection
         * (à 15 s le virage arrivait ~10 m après le mur, à 6 s il tombe à ~2 m).
         */
        private const val FRACTION_WINDOW_B = 0.11
        private const val FRACTION_WINDOW_A = 0.22
        private const val FRACTION_GAP      = 0.45

        /** Planchers absolus : en deçà, le bruit du roulis des bras domine */
        private const val MIN_WINDOW_B_MS = 2_500L
        private const val MIN_WINDOW_A_MS = 5_000L
        private const val MIN_GAP_MS      = 8_000L

        /**
         * Allure supposée tant qu'aucun rythme n'est connu : 1 s/m (25 m → 25 s).
         * Rapide à dessein : des fenêtres courtes conviennent aussi à un nageur
         * lent, alors que des fenêtres longues tombent en phase avec les
         * longueurs d'un nageur rapide.
         */
        private const val SECONDES_PAR_METRE_DEFAUT = 1.0

        /** Écart de cap (degrés) au-delà duquel c'est un demi-tour */
        private const val TURN_ANGLE_DEG = 100f

        /** Longueur de résultante mini : en dessous, direction trop dispersée */
        private const val MIN_RESULTANT = 0.15f

        /** Période d'échantillonnage dans le tampon (ms) */
        private const val SAMPLE_MS = 250L

        /** Période d'évaluation + log (ms) */
        private const val EVAL_MS = 1_000L

        /** Après détection, bloquer les taps manuels X ms */
        const val POST_DETECT_LOCKOUT_MS = 4_000L

        /** Nombre de longueurs avant de se fier au rythme mesuré */
        private const val RYTHME_MIN_LONGUEURS = 3

        /** Nombre de longueurs retenues pour la médiane du rythme */
        private const val RYTHME_FENETRE = 5

        /**
         * Une longueur sous cette fraction de la médiane = faux top.
         *
         * Abaissée de 0,80 à 0,70 le 23/12/2026. Depuis que [arme] existe, les
         * faux tops que ce seuil écartait — la queue d'un virage déjà compté —
         * n'arrivent plus jusqu'ici : il ne retenait donc plus que de VRAIS
         * virages un peu rapides, comptés 1 à 7 s trop tard (séance du 23/12,
         * 3 virages sur 31 ; la longueur se trouve gonflée et la suivante
         * raccourcie d'autant).
         *
         * Rejoué sur les cinq journaux disponibles (18/12, 19/12, 20/12 ×2,
         * 23/12 — comptes réels 29, 28, 31, 3, 31) :
         *   0,80 → 29, 28, 31, 3, 31   (juste, mais 11 rejets le 23/12)
         *   0,70 → 29, 28, 31, 3, 31   (juste, 4 rejets)
         *   0,60 → 29, 30, 31, 4, 31   ✗ deux séances surcomptées
         * 0,70 est donc le dernier palier sûr. Ne pas descendre plus bas sans
         * rejouer de nouveau : c'est ici que le surcomptage réapparaît.
         */
        private const val FRACTION_RYTHME = 0.70
    }

    /**
     * Les seuils dérivent de la LONGUEUR DU BASSIN et non de valeurs codées en
     * dur : un nageur rapide fait 25 m en 20 s, un nageur de loisir en 55 s, et
     * un seuil fixe à 40 s rejetterait tous les virages du premier — son rythme
     * ne pourrait jamais s'établir et le compteur resterait à zéro.
     *
     *   allure la plus rapide plausible : 2,0 m/s  → 0,5 s/m  (25 m en 12,5 s)
     *   allure la plus lente  plausible : 0,21 m/s → 4,8 s/m  (25 m en 120 s)
     */
    /**
     * Temps d'une longueur servant de référence pour dimensionner les fenêtres.
     * Sans rythme appris, remplacé par le rythme mesuré dès la 3ᵉ longueur.
     */
    private var longueurEstimeeMs: Long =
        if (medianeApprise > 0L) medianeApprise
        else (poolMeters * SECONDES_PAR_METRE_DEFAUT * 1000).toLong()

    private val windowBMs: Long get() = maxOf(MIN_WINDOW_B_MS, (FRACTION_WINDOW_B * longueurEstimeeMs).toLong())
    private val windowAMs: Long get() = maxOf(MIN_WINDOW_A_MS, (FRACTION_WINDOW_A * longueurEstimeeMs).toLong())
    private val gapMs: Long get() = maxOf(MIN_GAP_MS,      (FRACTION_GAP      * longueurEstimeeMs).toLong())

    private val plancherMs: Long     = (poolMeters * 0.4 * 1000).toLong()   // 25 m → 10 s
    private val maxLongueurMs: Long  = (poolMeters * 4.8 * 1000).toLong()   // 25 m → 120 s

    /**
     * Délai minimum tant que le rythme de la séance n'est pas connu.
     * S'appuie sur le rythme APPRIS aux séances précédentes : pour un nageur
     * de loisir il vaudra ~39 s et écartera ses faux tops dès la 1ʳᵉ longueur ;
     * pour un nageur rapide ~16 s et laissera passer ses vrais virages.
     * À la toute première séance, valeur permissive (0,6 s/m, soit 15 s pour
     * 25 m) : mieux vaut un faux top que des longueurs jamais comptées.
     */
    private val minLapInitialMs: Long =
        if (medianeApprise > 0L) maxOf(plancherMs, (FRACTION_RYTHME * medianeApprise).toLong())
        else                     maxOf(plancherMs, (poolMeters * 0.6 * 1000).toLong())

    /** Durées des dernières longueurs confirmées — base du rythme */
    private val intervalles = ArrayDeque<Long>()

    /**
     * Délai minimum ADAPTÉ au rythme réel : une longueur nettement plus courte
     * que les précédentes est un faux top, le rythme d'un nageur étant régulier.
     * Validé hors ligne sur la séance du 13/09 : 34 longueurs comptées → 32, le
     * compte réel. Ce rôle est aujourd'hui tenu pour l'essentiel par [arme] ;
     * voir [FRACTION_RYTHME] pour ce qui reste à la charge du seuil.
     */
    private fun minLapMs(): Long {
        if (intervalles.size < RYTHME_MIN_LONGUEURS) return minLapInitialMs
        val mediane = intervalles.toList().medianeBasse()
        return maxOf(plancherMs, (FRACTION_RYTHME * mediane).toLong())
    }

    // ── État interne ──────────────────────────────────────────────────────────
    private var isActive        = false

    /** Faux entre un virage compté et le retour de l'écart sous le seuil */
    private var arme            = true

    private var lastDetectionMs = 0L

    /** Cap lissé (vecteur unitaire) */
    private var emaX = 0f
    private var emaY = 0f
    private var hasEma = false

    /** Tampon circulaire des caps lissés : (timestamp, cos, sin) */
    private val bufT = ArrayDeque<Long>()
    private val bufX = ArrayDeque<Float>()
    private val bufY = ArrayDeque<Float>()

    private var lastSensorMs = 0L
    private var lastSampleMs = 0L
    private var lastEvalMs   = 0L

    /** True pendant POST_DETECT_LOCKOUT_MS après une détection */
    val isInLockout: Boolean
        get() = System.currentTimeMillis() - lastDetectionMs < POST_DETECT_LOCKOUT_MS

    // ── Capteurs ──────────────────────────────────────────────────────────────
    private val sensorManager: SensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)

    @Suppress("DEPRECATION")
    private val vibrator: Vibrator =
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator

    val isAvailable: Boolean get() = rotationSensor != null

    private val rotMatrix   = FloatArray(9)
    private val orientation = FloatArray(3)

    // ── SensorEventListener ───────────────────────────────────────────────────
    override fun onSensorChanged(event: SensorEvent) {
        if (!isActive) return
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) return

        val nowMs = System.currentTimeMillis()

        // ── Cap instantané → vecteur unitaire ─────────────────────────────────
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        SensorManager.getOrientation(rotMatrix, orientation)
        val azimuth = orientation[0]
        val x = cos(azimuth)
        val y = sin(azimuth)

        // getOrientation() remplit les TROIS angles ; seul le premier servait à
        // la détection et les deux autres étaient perdus ici même. Ils partent
        // désormais au journal — voir l'en-tête de SensorLogger.
        val capBrutDeg = Math.toDegrees(azimuth.toDouble()).toFloat()
        val tangageDeg = Math.toDegrees(orientation[1].toDouble()).toFloat()
        val roulisDeg  = Math.toDegrees(orientation[2].toDouble()).toFloat()

        // ── Lissage exponentiel ───────────────────────────────────────────────
        if (!hasEma) {
            emaX = x; emaY = y; hasEma = true
        } else {
            val dtS   = ((nowMs - lastSensorMs).coerceIn(1L, 1_000L)) / 1000f
            val alpha = 1f - exp(-dtS / TAU_S)
            emaX += alpha * (x - emaX)
            emaY += alpha * (y - emaY)
        }
        lastSensorMs = nowMs

        // ── Échantillonnage dans le tampon ────────────────────────────────────
        if (nowMs - lastSampleMs >= SAMPLE_MS) {
            lastSampleMs = nowMs
            bufT.addLast(nowMs); bufX.addLast(emaX); bufY.addLast(emaY)
            // Purge au-delà de la portée utile
            // (celle de l'allure la plus lente : les fenêtres peuvent s'agrandir)
            val limite = nowMs - maxLongueurMs
            while (bufT.isNotEmpty() && bufT.first() < limite) {
                bufT.removeFirst(); bufX.removeFirst(); bufY.removeFirst()
            }
        }

        // ── Journal : l'échantillon BRUT, à la cadence du capteur ─────────────
        // C'est la seule donnée qui permette de rejouer hors ligne une autre
        // valeur de TAU_S : d'un signal lissé on peut lisser davantage, jamais
        // moins. Les ticks d'évaluation sont exclus, la ligne HDG ci-dessous
        // portant déjà les mêmes angles.
        val evalue = nowMs - lastEvalMs >= EVAL_MS
        if (!evalue) {
            logger?.mesure(capBrutDeg, tangageDeg, roulisDeg)
            return
        }

        // ── Évaluation 1×/s ───────────────────────────────────────────────────
        lastEvalMs = nowMs

        val b = moyenne(nowMs - windowBMs, nowMs)
        val a = moyenne(nowMs - gapMs - windowAMs, nowMs - gapMs)

        val capCourant = Math.toDegrees(atan2(emaY, emaX).toDouble()).toFloat()
        onCap(capCourant)

        if (a == null || b == null) {
            logger?.mesure(capBrutDeg, tangageDeg, roulisDeg,
                           "HDG cur=${fmt(capCourant)} diff=NA")
            return
        }

        val diffDeg = ecart(a, b)
        logger?.mesure(capBrutDeg, tangageDeg, roulisDeg,
                       "HDG cur=${fmt(capCourant)} diff=${fmt(diffDeg)}")

        if (diffDeg <= TURN_ANGLE_DEG) {
            arme = true
            return
        }
        if (!arme) return   // toujours le demi-tour déjà compté

        val ecoule = nowMs - lastDetectionMs
        val seuil  = minLapMs()

        if (ecoule > maxLongueurMs) {
            // Plus long que l'allure humaine la plus lente : ce n'est pas une
            // longueur (nageur sorti du bassin, app oubliée pendant une marche).
            // On ne compte rien, mais on REPART de cet instant : sans ça, tous
            // les intervalles suivants dépasseraient aussi le maximum et le
            // détecteur resterait figé pour le restant de la séance.
            logger?.event("LAP_TROP_LONG dt=${ecoule / 1000}s max=${maxLongueurMs / 1000}s")
            lastDetectionMs = nowMs
            arme = false
            // Le chrono de longueur de SessionManager doit repartir d'ici LUI AUSSI.
            // Sans ça le temps écarté n'est pas perdu : il est reversé sur la
            // longueur suivante (essai du 19/12/2026 16 h 35 — séance lancée
            // 2 min 50 avant le premier virage, 1ʳᵉ longueur enregistrée à
            // 227,2 s au lieu de 55,0 s, ce qui a ensuite faussé la médiane).
            onLapTooLong()
            return
        }

        if (ecoule < seuil) {
            // Trop court par rapport au rythme établi → faux top, ignoré.
            // lastDetectionMs n'est PAS remis à jour : le vrai virage qui suivra
            // reste mesuré depuis la dernière longueur confirmée.
            logger?.event("LAP_REJET diff=${fmt(diffDeg)} dt=${ecoule / 1000}s seuil=${seuil / 1000}s")
            return
        }

        logger?.event("LAP_TURN diff=${fmt(diffDeg)} dt=${ecoule / 1000}s seuil=${seuil / 1000}s")
        Log.d(TAG, "🏊 VIRAGE ! écart=${fmt(diffDeg)}° après ${ecoule / 1000}s (seuil ${seuil / 1000}s)")

        intervalles.addLast(ecoule)
        while (intervalles.size > RYTHME_FENETRE) intervalles.removeFirst()
        if (medianeApprise <= 0L && intervalles.size >= RYTHME_MIN_LONGUEURS) {
            longueurEstimeeMs = intervalles.toList().medianeBasse()
        }

        lastDetectionMs = nowMs
        arme = false
        onLapDetected()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ── Moyenne circulaire sur une fenêtre ────────────────────────────────────
    /** Retourne le cap moyen (radians) sur [t0, t1], ou null si trop dispersé */
    private fun moyenne(t0: Long, t1: Long): Float? {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in bufT.indices) {
            val t = bufT.elementAt(i)
            if (t in t0..t1) { sx += bufX.elementAt(i); sy += bufY.elementAt(i); n++ }
        }
        if (n < 3) return null
        sx /= n; sy /= n
        if (hypot(sx, sy) < MIN_RESULTANT) return null   // fenêtre à cheval sur un virage
        return atan2(sy, sx)
    }

    /** Écart angulaire (degrés, 0..180) entre deux caps */
    private fun ecart(a: Float, b: Float): Float =
        abs(Math.toDegrees(atan2(sin(a - b), cos(a - b)).toDouble())).toFloat()

    private fun fmt(v: Float): String = "%.1f".format(Locale.US, v)

    /**
     * À appeler lors d'un lap MANUEL pour éviter un double-comptage :
     * réarme simplement le délai minimum.
     */
    fun notifyManualLap() {
        lastDetectionMs = System.currentTimeMillis()
        Log.d(TAG, "notifyManualLap — délai mini réarmé")
    }

    /**
     * Vibration perceptible sous l'eau — pattern de jalonnement.
     *   multiple de 10 → 1 long (800 ms) • multiple de 5 → 3 moyens
     *   sinon          → 2 courts
     */
    fun vibrate(lapCount: Int) {
        val effect = when {
            lapCount % 10 == 0 -> VibrationEffect.createWaveform(
                longArrayOf(0, 800), intArrayOf(0, 255), -1
            )
            lapCount % 5 == 0 -> VibrationEffect.createWaveform(
                longArrayOf(0, 250, 120, 250, 120, 250),
                intArrayOf(0, 255, 0, 255, 0, 255), -1
            )
            else -> VibrationEffect.createWaveform(
                longArrayOf(0, 200, 100, 200), intArrayOf(0, 255, 0, 255), -1
            )
        }
        vibrator.vibrate(effect)
    }

    // ── Cycle de vie ──────────────────────────────────────────────────────────
    private fun reinit(nowMs: Long) {
        hasEma       = false
        arme         = true
        bufT.clear(); bufX.clear(); bufY.clear()
        lastSensorMs = nowMs
        lastSampleMs = 0L
        lastEvalMs   = 0L
    }

    fun start() {
        if (!isAvailable) { Log.w(TAG, "Rotation vector non disponible"); return }
        val nowMs = System.currentTimeMillis()
        isActive        = true
        lastDetectionMs = nowMs
        intervalles.clear()
        reinit(nowMs)
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        Log.d(TAG, "Démarré — bassin ${poolMeters}m | fenêtres ${windowBMs / 1000}s/${windowAMs / 1000}s " +
                   "écart ${gapMs / 1000}s | délai mini ${minLapInitialMs / 1000}s " +
                   "(rythme appris ${medianeApprise / 1000}s) | plancher ${plancherMs / 1000}s | " +
                   "longueur max ${maxLongueurMs / 1000}s")
    }

    fun pause() {
        isActive = false
        Log.d(TAG, "Pause")
    }

    /**
     * Reprise après pause : le tampon de caps est vidé (il contient la direction
     * d'AVANT la pause — pendant laquelle le nageur s'est retourné, sorti du
     * bassin…). Sans ça, la comparaison des deux fenêtres voit un demi-tour
     * fictif juste après la reprise : c'est ce qui a ajouté une longueur en fin
     * de séance le 12/09/2026, 18 s après la reprise.
     * Le rythme appris, lui, est conservé.
     */
    fun resume() {
        if (!isAvailable) return
        val nowMs = System.currentTimeMillis()
        isActive        = true
        lastDetectionMs = nowMs
        reinit(nowMs)
        Log.d(TAG, "Reprise — tampon de caps vidé, rythme conservé")
    }

    fun stop() {
        isActive = false
        sensorManager.unregisterListener(this)
        Log.d(TAG, "Arrêté")
    }
}
