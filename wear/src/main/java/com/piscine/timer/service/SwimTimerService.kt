package com.piscine.timer.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import com.piscine.timer.PiscineTimerApp
import com.piscine.timer.R
import com.piscine.timer.domain.LapDetector
import com.piscine.timer.domain.model.PoolLength
import com.piscine.timer.domain.model.SessionState
import com.piscine.timer.presentation.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Service en premier plan — garde la session active si l'app passe en arrière-plan.
 * Affiche un indicateur Ongoing Activity sur le cadran de la montre.
 * Contient aussi le LapDetector pour que la détection auto fonctionne en arrière-plan.
 */
class SwimTimerService : Service() {

    /** WakeLock CPU — maintient le CPU actif même écran assombri pour la détection de lap */
    private var partialWakeLock: PowerManager.WakeLock? = null

    /** Détecteur automatique de virages — tourne dans le service */
    private var lapDetector: LapDetector? = null

    /** Évite de répéter l'avertissement de repli à chaque mise à jour du chrono */
    private var replinotifie = false

    /** Suit l'état de la séance pour vider le tampon de caps à chaque reprise */
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var suiviEtatJob: Job? = null

    companion object {
        const val ACTION_START       = "com.piscine.timer.START_SWIM"
        const val ACTION_STOP        = "com.piscine.timer.STOP_SWIM"
        const val ACTION_UPDATE      = "com.piscine.timer.UPDATE_SWIM"
        /** Notifie le LapDetector qu'un lap manuel vient d'être enregistré */
        const val ACTION_MANUAL_LAP  = "com.piscine.timer.MANUAL_LAP"
        /** Termine la séance depuis le bouton de la notification */
        const val ACTION_FINISH      = "com.piscine.timer.FINISH_SWIM"
        const val EXTRA_ELAPSED      = "elapsed_ms"
        const val EXTRA_LAPS         = "laps"
        const val EXTRA_POOL_LENGTH  = "pool_length"
        /** Longueur réelle du bassin en mètres (gère les bassins non standard) */
        const val EXTRA_POOL_METERS  = "pool_meters"
        const val NOTIFICATION_ID    = 42
        const val CHANNEL_ID         = "swim_timer_channel"
    }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PiscineTimer — Nage en cours",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            setShowBadge(true)
            setSound(null, null)      // pas de son
            enableVibration(false)    // pas de vibration sur la notif
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val elapsed    = intent.getLongExtra(EXTRA_ELAPSED, 0L)
                val laps       = intent.getIntExtra(EXTRA_LAPS, 0)
                val poolName   = intent.getStringExtra(EXTRA_POOL_LENGTH)
                val poolMeters = intent.getIntExtra(EXTRA_POOL_METERS, 0)
                acquireWakeLocks()
                showOngoingActivity(elapsed, laps)
                startLapDetector(poolName, poolMeters)
            }
            ACTION_UPDATE -> {
                val elapsed = intent.getLongExtra(EXTRA_ELAPSED, 0L)
                val laps    = intent.getIntExtra(EXTRA_LAPS, 0)
                showOngoingActivity(elapsed, laps)
            }
            ACTION_FINISH -> {
                // Sortie de secours accessible depuis le cadran : ni l'écran
                // tactile (inutilisable mouillé) ni le bouton du bas (capté par
                // le système) ne sont nécessaires.
                Log.d("SwimTimerService", "Terminer depuis la notification")
                com.piscine.timer.domain.SessionFinisher.finish(this)
                stopLapDetector()
                releaseWakeLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_MANUAL_LAP -> {
                // Resynchronise le compteur de coups du LapDetector après un tap manuel
                lapDetector?.notifyManualLap()
            }
            ACTION_STOP -> {
                stopLapDetector()
                releaseWakeLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    // ── LapDetector ───────────────────────────────────────────────────────────

    private fun startLapDetector(poolLengthName: String?, poolMetersExtra: Int = 0) {
        // Si déjà actif, ne pas recréer
        if (lapDetector != null) return

        val app = application as PiscineTimerApp
        val prefs = app.prefs
        if (!prefs.autoDetectEnabled.value) return

        val poolLength = poolLengthName?.let {
            try { PoolLength.valueOf(it) } catch (e: IllegalArgumentException) { null }
        } ?: return

        val metres = if (poolMetersExtra > 0) poolMetersExtra
                     else if (poolLength == PoolLength.POOL_CUSTOM) 33 else poolLength.meters
        val medianeApprise = prefs.medianeLongueurMs(metres)

        lapDetector = LapDetector(
            context       = this,
            poolLength    = poolLength,
            poolMeters    = metres,
            medianeApprise = medianeApprise,
            logger        = if (prefs.debugLogging.value) app.sensorLogger else null,
            onLapDetected = {
                // Filet de sécurité : un virage détecté alors que la session est en
                // PAUSE signifie que le nageur n'a jamais arrêté (pause accidentelle
                // déclenchée par l'eau sur l'écran — constaté le 26/07/2026, 3 longueurs
                // perdues). On relance la session au lieu d'ignorer le virage.
                // Le nageur ne fait JAMAIS de pause au mur : un virage détecté
                // pendant une pause signifie qu'elle était accidentelle. Délai
                // ramené de 30 s à 10 s — seul l'arrêt volontaire de fin de séance
                // doit être protégé, et il est suivi du second appui en 1,3 s.
                if (app.sessionManager.session.value.state == SessionState.PAUSED &&
                    app.sessionManager.pausedForMs() > 10_000L) {
                    Log.d("SwimTimerService", "Virage pendant PAUSE → reprise automatique")
                    if (prefs.debugLogging.value) app.sensorLogger.event("AUTO_RESUME")
                    app.sessionManager.togglePause()
                }

                val countBefore = app.sessionManager.session.value.lapCount
                app.sessionManager.recordLap(0)
                val countAfter = app.sessionManager.session.value.lapCount
                // Vibrer UNIQUEMENT si le lap a vraiment été enregistré
                // (recordLap ignore les appels si session non RUNNING)
                if (countAfter > countBefore) {
                    Log.d("SwimTimerService", "Virage auto ! longueur=$countAfter")
                    lapDetector?.vibrate(countAfter)
                }
            },
            onLapTooLong = {
                // Demi-tour écarté comme hors allure humaine : le détecteur est
                // reparti de cet instant, le chrono de longueur doit suivre.
                Log.d("SwimTimerService", "Virage hors allure → chrono de longueur réarmé")
                app.sessionManager.rearmerChronoLongueur()
            },
            onCap = { cap ->
                // Historique du cap : relu en fin de séance pour scinder une
                // longueur qui en contient deux (virage manqué).
                app.sessionManager.enregistrerCap(cap)
            }
        )
        lapDetector?.start()
        Log.d("SwimTimerService", "LapDetector démarré dans le service (pool=$poolLength)")

        // À chaque reprise, vider le tampon de caps du détecteur : il contient
        // la direction d'avant la pause, pendant laquelle le nageur s'est
        // retourné ou est sorti du bassin. Sans ça, la comparaison des deux
        // fenêtres voit un demi-tour fictif (une longueur en trop le 12/09/2026,
        // 18 s après la reprise). Le détecteur reste actif PENDANT la pause,
        // pour que la reprise automatique sur virage continue de fonctionner.
        suiviEtatJob?.cancel()
        suiviEtatJob = scope.launch {
            var precedent = app.sessionManager.session.value.state
            app.sessionManager.session.collect { session ->
                if (precedent == SessionState.PAUSED && session.state == SessionState.RUNNING) {
                    Log.d("SwimTimerService", "Reprise → tampon de caps vidé")
                    lapDetector?.resume()
                }
                precedent = session.state
            }
        }
    }

    private fun stopLapDetector() {
        suiviEtatJob?.cancel()
        suiviEtatJob = null
        lapDetector?.stop()
        lapDetector = null
        Log.d("SwimTimerService", "LapDetector arrêté")
    }

    // ── Wake locks ────────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    private fun acquireWakeLocks() {
        val pm = getSystemService(PowerManager::class.java)

        // ⚠️ Pas de SCREEN_BRIGHT_WAKE_LOCK : il force le plein éclat et empêche
        // le passage en mode ambient (always-on). L'affichage permanent est géré
        // par AmbientLifecycleObserver dans MainActivity.
        // Seul le PARTIAL_WAKE_LOCK est conservé : CPU actif pour les capteurs
        // même écran assombri.
        if (partialWakeLock?.isHeld != true) {
            partialWakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "PiscineTimer::SwimCpuLock"
            ).also { it.acquire(3 * 60 * 60 * 1000L) } // max 3 h
        }
    }

    private fun releaseWakeLocks() {
        partialWakeLock?.let { if (it.isHeld) it.release() }
        partialWakeLock = null
    }

    // ── Notification Ongoing Activity ─────────────────────────────────────────

    private fun showOngoingActivity(elapsedMs: Long, laps: Int) {
        val tapIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val elapsedSec = elapsedMs / 1000
        val mm = elapsedSec / 60
        val ss = elapsedSec % 60
        val timeStr = "%02d:%02d".format(mm, ss)
        val statusText = "$timeStr  •  Long. $laps"

        val finishIntent = PendingIntent.getService(
            this, 1,
            Intent(this, SwimTimerService::class.java).apply { action = ACTION_FINISH },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notifBuilder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("🏊 Nage en cours — $statusText")
            .setContentText("Appuie pour revenir")
            .setContentIntent(tapIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_launcher_foreground, "Terminer", finishIntent)

        val ongoingActivity = OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, notifBuilder)
            .setTouchIntent(tapIntent)
            .build()

        ongoingActivity.apply(applicationContext)

        // Android 14+ exige le type dans startForeground, et le type « health »
        // exige qu'ACTIVITY_RECOGNITION soit accordée — sinon le système lève
        // une SecurityException qui tuerait la séance en plein bassin.
        //
        // Repli si elle est refusée : on ne passe pas en premier plan. Le service
        // reste un service ordinaire, ce qui suffit ici parce que l'écran de nage
        // est visible pendant toute la séance (FLAG_KEEP_SCREEN_ON). Seul
        // l'indicateur sur le cadran est perdu ; le chrono et la détection
        // automatique continuent de fonctionner.
        if (!healthPermissionGranted()) {
            if (!replinotifie) {
                Log.w("SwimTimerService", "ACTIVITY_RECOGNITION refusée — service sans premier plan")
                replinotifie = true
            }
            return
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notifBuilder.build(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                else
                    0
            )
        } catch (e: Exception) {
            // Ne jamais laisser une séance s'interrompre pour un problème de
            // notification : on continue en service ordinaire.
            Log.e("SwimTimerService", "startForeground refusé — service sans premier plan", e)
        }
    }

    /**
     * Le type de service « health » n'est utilisable que si l'une des permissions
     * prérequises est accordée. L'app ne déclare qu'ACTIVITY_RECOGNITION.
     * En dessous d'Android 10 la notion de type n'existe pas : rien à vérifier.
     */
    private fun healthPermissionGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        scope.cancel()
        stopLapDetector()
        releaseWakeLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
