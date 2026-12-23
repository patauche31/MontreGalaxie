package com.piscine.timer.presentation

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import com.piscine.timer.PiscineTimerApp
import com.piscine.timer.service.SwimTimerService
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavHostController
import androidx.wear.ambient.AmbientModeSupport
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.piscine.timer.data.db.SwimDatabase
import com.piscine.timer.data.repository.SessionRepository
import com.piscine.timer.data.sync.WearSyncManager
import com.piscine.timer.domain.StrokeCounter
import com.piscine.timer.domain.model.PoolLength
import com.piscine.timer.domain.model.SessionState
import com.piscine.timer.presentation.screens.BoutonSetupScreen
import com.piscine.timer.presentation.screens.HistoryScreen
import com.piscine.timer.presentation.screens.ReadyScreen
import com.piscine.timer.presentation.screens.SettingsScreen
import com.piscine.timer.presentation.screens.SummaryScreen
import com.piscine.timer.presentation.screens.SwimmingScreen
import com.piscine.timer.presentation.theme.PiscineTimerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// ── Routes de navigation ──────────────────────────────────────────────────────
/** Délai maxi entre deux appuis pour valider un double appui (ms) */
private const val DOUBLE_APPUI_MS = 1_300L

/** En deçà, c'est le même appui remonté deux fois → ignoré (ms) */
private const val ANTI_REBOND_MS = 250L

/** Code de requête de permission — doit tenir sur 16 bits (FragmentActivity) */
private const val CODE_RECONNAISSANCE_ACTIVITE = 1001

/** Séances redéposées pour le téléphone à chaque lancement (régime courant) */
private const val RESYNC_FENETRE = 10

/**
 * Séances redéposées une seule fois, au premier lancement après la mise à jour.
 * Large à dessein : il s'agit de rapatrier un historique entier. 82 séances
 * début décembre 2026, quelques centaines d'octets chacune.
 */
private const val RESYNC_HISTORIQUE_COMPLET = 1000

object Routes {
    const val READY         = "ready"
    const val SWIMMING      = "swimming"
    const val SUMMARY       = "summary"
    const val SETTINGS      = "settings"
    const val HISTORY       = "history"
    const val BOUTON_SETUP  = "bouton_setup"
}

/**
 * FragmentActivity (et non ComponentActivity) : AmbientModeSupport.attach()
 * l'exige. C'est la seule API qui expose setAutoResumeEnabled(), indispensable
 * pour que l'app reste affichée en ambient au-delà des 60 s du réglage système
 * wear_activity_auto_resume_timeout_ms (sinon retour automatique au cadran).
 */
class MainActivity : FragmentActivity(), AmbientModeSupport.AmbientCallbackProvider {

    private lateinit var navController : NavHostController
    private lateinit var sessionRepository: SessionRepository

    private var strokeCounter : StrokeCounter? = null
    private var spmCollectJob : Job?           = null

    /** Instant du dernier appui bouton — sert à détecter le double appui */
    private var dernierAppuiMs = 0L

    /**
     * ACTIVITY_RECOGNITION — prérequis du type de service en premier plan
     * « health » (voir AndroidManifest). Demandée une seule fois au lancement,
     * à sec, jamais au bord du bassin. Un refus ne bloque pas la séance : le
     * service tourne alors sans premier plan, seul l'indicateur sur le cadran
     * est perdu.
     *
     * ⚠️ On utilise ActivityCompat.requestPermissions et NON l'API Activity
     * Result (registerForActivityResult) : celle-ci tire un code de requête
     * aléatoire sur 32 bits, que la FragmentActivity de cette version rejette
     * (« Can only use lower 16 bits for requestCode »), ce qui faisait planter
     * l'app au lancement — constaté le 19/12/2026.
     */
    private fun demanderReconnaissanceActivite() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val deja = ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
        if (deja) return
        ActivityCompat.requestPermissions(
            this,
            arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION),
            CODE_RECONNAISSANCE_ACTIVITE
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CODE_RECONNAISSANCE_ACTIVITE) {
            val accordee = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            Log.d("MainActivity", "ACTIVITY_RECOGNITION accordée = $accordee")
        }
    }

    // ── Mode ambient (always-on, comme Samsung Health) ────────────────────────
    /** True quand l'écran passe en mode ambient (poignet baissé, eau…) */
    private val _isAmbient = MutableStateFlow(false)

    /** Incrémenté à chaque rafraîchissement ambient (1×/minute) pour forcer la recomposition */
    private val _ambientTick = MutableStateFlow(0L)

    private lateinit var ambientController: AmbientModeSupport.AmbientController

    private val ambientCallback = object : AmbientModeSupport.AmbientCallback() {
        override fun onEnterAmbient(ambientDetails: Bundle?) {
            Log.d("MainActivity", "→ mode AMBIENT (écran reste allumé, assombri)")
            _isAmbient.value = true
        }

        override fun onUpdateAmbient() {
            // Appelé ~1×/minute par le système en ambient
            _ambientTick.value = System.currentTimeMillis()
        }

        override fun onExitAmbient() {
            Log.d("MainActivity", "→ mode ACTIF (plein éclat)")
            _isAmbient.value = false
        }
    }

    override fun getAmbientCallback(): AmbientModeSupport.AmbientCallback = ambientCallback

    /** SPM courant partagé vers Compose */
    private val _currentSpm   = MutableStateFlow(0f)
    /** Style de nage détecté */
    private val _swimStyle    = MutableStateFlow(com.piscine.timer.domain.model.SwimStyle.INCONNU)

    /**
     * Termine la session : longueur finale, sauvegarde Room, sync téléphone, récap.
     *
     * ⚠️ L'instantané est pris APRÈS finish() : c'est finish() qui ajoute la
     * dernière longueur (le dernier mur ne produit pas de virage). Le capturer
     * avant ferait perdre cette longueur dans l'historique.
     */
    private fun finishSession() {
        if (com.piscine.timer.domain.SessionFinisher.finish(this) &&
            ::navController.isInitialized) {
            navController.navigate(Routes.SUMMARY)
        }
    }

    /**
     * Bouton physique du bas — SEULE commande pendant une séance.
     *
     * L'écran est totalement verrouillé en nage ET en pause : mouillé, il
     * déclenche n'importe quoi (séance du 08/08/2026 : pauses intempestives,
     * séance réinitialisée en plein milieu, 3 séances terminées à 0 longueur).
     *
     *   Appui simple : NAGE → pause  |  PAUSE → reprise
     *   DOUBLE appui : termine la séance
     *
     * ⚠️ Pas d'appui long : le système le capte avant l'app pour lancer
     * Samsung Pay (constaté le 09/08/2026 — impossible de quitter la séance).
     * Le double appui n'est mappé sur aucune action système.
     */
    private fun onPhysicalButton(): Boolean {
        val app   = application as PiscineTimerApp
        val state = app.sessionManager.session.value.state
        if (state != SessionState.RUNNING && state != SessionState.PAUSED) return false

        val nowMs = System.currentTimeMillis()
        val ecart = nowMs - dernierAppuiMs

        // Anti-rebond : deux remontées du même appui physique (chemins multiples,
        // répétition clavier) arrivent à quelques ms d'intervalle → on ignore.
        if (ecart < ANTI_REBOND_MS) return true

        if (ecart <= DOUBLE_APPUI_MS) {
            // Deuxième appui rapproché → arrêt (le premier a déjà mis en pause)
            dernierAppuiMs = 0L
            Log.d("MainActivity", "Double appui = ARRÊT séance")
            vibrer(longArrayOf(0, 700))
            finishSession()
            return true
        }
        dernierAppuiMs = nowMs

        return when (state) {
            SessionState.RUNNING -> {
                Log.d("MainActivity", "Bouton bas = PAUSE")
                vibrer(longArrayOf(0, 400, 150, 400))
                app.sessionManager.togglePause()
                true
            }
            SessionState.PAUSED -> {
                Log.d("MainActivity", "Bouton bas = REPRISE")
                vibrer(longArrayOf(0, 200))
                app.sessionManager.togglePause()
                true
            }
            else -> false
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrer(motif: LongArray) {
        val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        vib.vibrate(VibrationEffect.createWaveform(motif, IntArray(motif.size) { i ->
            if (i % 2 == 0) 0 else 255
        }, -1))
    }

    /** Enregistre un lap en incluant le nombre de coups depuis le dernier lap */
    private fun recordLapWithStrokes() {
        val app = application as PiscineTimerApp
        val strokes = strokeCounter?.getAndResetCount() ?: 0
        app.sessionManager.recordLap(strokes)
        // Resynchronise le LapDetector (service) pour éviter un double-comptage
        startService(Intent(this, com.piscine.timer.service.SwimTimerService::class.java).apply {
            action = com.piscine.timer.service.SwimTimerService.ACTION_MANUAL_LAP
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // ⚠️ PAS de FLAG_KEEP_SCREEN_ON ici : il empêche la bascule en mode ambient.
        // C'est AmbientLifecycleObserver (plus bas) qui garde l'écran allumé en
        // permanence — plein éclat poignet levé, assombri poignet baissé.

        // Mode ambient : l'app reste affichée en permanence (comme Samsung Health)
        // au lieu que l'écran s'éteigne quand le poignet est baissé / sous l'eau.
        ambientController = AmbientModeSupport.attach(this)
        // Sans ça, Wear OS revient au cadran après wear_activity_auto_resume_timeout_ms
        // (60 s sur cette montre) et les données de nage disparaissent de l'écran.
        ambientController.setAutoResumeEnabled(true)

        // Demandée au lancement, à sec : jamais de boîte de dialogue à gérer
        // avec les doigts mouillés au bord du bassin.
        demanderReconnaissanceActivite()

        val app = application as PiscineTimerApp
        val sessionManager = app.sessionManager
        val prefs = app.prefs

        val db = SwimDatabase.getInstance(applicationContext)
        sessionRepository = SessionRepository(db.sessionDao())

        // Rattrapage au lancement : si un envoi vers le téléphone a échoué lors
        // d'une séance précédente (téléphone hors de portée, processus tué juste
        // après l'enregistrement), il n'était jamais retenté.
        //
        // Deux régimes. Une seule fois, au premier lancement qui suit la mise à
        // jour : TOUT l'historique, pour rapatrier les séances antérieures à la
        // mise en place de la synchronisation (60 et quelques séances d'avril à
        // août 2026, jamais transmises). Ensuite : les dernières seulement, à
        // chaque lancement, ce qui suffit puisqu'une séance ne peut être perdue
        // que dans les instants qui suivent sa création.
        lifecycleScope.launch(Dispatchers.IO) {
            val complet = !prefs.resyncCompletFait
            val aRenvoyer = sessionRepository.getRecentSessions(
                if (complet) RESYNC_HISTORIQUE_COMPLET else RESYNC_FENETRE
            )
            val toutDepose = WearSyncManager.resyncRecent(applicationContext, aRenvoyer)
            // Le drapeau n'est posé que si TOUTES les séances ont été déposées.
            // Si le Data Layer était indisponible (téléphone éteint, Bluetooth
            // coupé), il reste faux et le rattrapage complet sera retenté au
            // lancement suivant.
            if (complet && toutDepose) prefs.setResyncCompletFait(true)
        }

        // Le retour (bouton du bas) est intercepté par le BackHandler de
        // l'écran de nage — un seul point d'entrée, sinon l'appui compte double.

        setContent {
            PiscineTimerTheme {
                navController = rememberSwipeDismissableNavController()

                val session      by sessionManager.session.collectAsState()
                val elapsedMs    by sessionManager.elapsedMs.collectAsState()
                val currentLap   by sessionManager.currentLapMs.collectAsState()
                val autoDetectOn by prefs.autoDetectEnabled.collectAsState()
                val vibrationOn  by prefs.vibrationEnabled.collectAsState()
                val currentSpm   by _currentSpm.asStateFlow().collectAsState()
                val swimStyle    by _swimStyle.asStateFlow().collectAsState()
                val isAmbient    by _isAmbient.asStateFlow().collectAsState()
                val ambientTick  by _ambientTick.asStateFlow().collectAsState()


                // Verrouillage géré par SwimmingScreen (gestes tactiles bloqués en RUNNING)
                // startLockTask() supprimé — bloquait le bouton HOME et empêchait de quitter

                // ── Arrêt automatique après 5 min sans virage ─────────────────
                // Garantit qu'on ne reste jamais bloqué dans une séance, même si
                // le bouton n'est pas transmis à l'app.
                val autoFinish by sessionManager.autoFinishRequested.collectAsState()
                LaunchedEffect(autoFinish) {
                    if (autoFinish) {
                        Log.d("MainActivity", "Arrêt automatique — 5 min sans virage")
                        sessionManager.clearAutoFinishRequest()
                        vibrer(longArrayOf(0, 500, 200, 500, 200, 500))
                        finishSession()
                    }
                }

                // ── Écran allumé pendant toute la séance ──────────────────────
                // Posé le 08/08/2026 : sans lui, le PREMIER appui bouton n'est
                // qu'un réveil d'écran, consommé par le système, et n'atteint
                // jamais l'app.
                //
                // ⚠️ Ce drapeau est un PIS-ALLER, pas un choix. Mesures du
                // 23/12/2026 sur SM-R920 en Android 16 (R920XXS2DZG3) :
                // le mode ambient ne fonctionne PLUS du tout sur cette montre.
                // Le fragment AmbientModeSupport est bien greffé et son callback
                // câblé, mais ses compteurs restent à zéro — enterAmbient: 0,
                // updateAmbient: 0, exitAmbient: 0. À la mise en veille, le
                // système démarre son propre rêve (DREAMING_DEFAULT, le cadran
                // assombri), arrête l'activité et détruit sa surface.
                // AmbientLifecycleObserver, le successeur, est tout aussi muet,
                // y compris sur diffusion de test ENTER_AMBIENT. L'ancienne API
                // s'attache sans erreur et n'est simplement jamais appelée.
                //
                // NE PAS réécrire ce commentaire en « le mode ambient reste
                // attaché en secours » : c'est ce que disait la version
                // précédente, et c'est faux. Il n'y a AUCUN repli. Quand le
                // système force la veille — de l'eau sur un écran capacitif
                // vaut une paume posée dessus — l'écran devient noir d'un coup.
                // C'est ce qui est arrivé aux séances des 20 et 23/12.
                // Retirer le drapeau n'y change rien et aggrave le reste :
                // essayé le 23/12, l'écran noircit alors au bout de 60 s même
                // au sec. Piste à instruire : Water lock de Samsung (désactive
                // le tactile en nage), ou porter les données sur l'Ongoing
                // Activity, qui est la voie officielle depuis que celle-ci est
                // fermée.
                LaunchedEffect(session.state) {
                    if (session.state == SessionState.RUNNING ||
                        session.state == SessionState.PAUSED) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                // ── Service Ongoing Activity (indicateur sur cadran) ──────────
                LaunchedEffect(session.state) {
                    when (session.state) {
                        SessionState.RUNNING ->
                            startService(Intent(this@MainActivity, SwimTimerService::class.java).apply {
                                action = SwimTimerService.ACTION_START
                                putExtra(SwimTimerService.EXTRA_ELAPSED, elapsedMs)
                                putExtra(SwimTimerService.EXTRA_LAPS, session.lapCount)
                                putExtra(SwimTimerService.EXTRA_POOL_LENGTH, session.poolLength.name)
                                putExtra(SwimTimerService.EXTRA_POOL_METERS, session.effectivePoolMeters)
                            })
                        SessionState.IDLE, SessionState.FINISHED ->
                            // stopService() au lieu de startService(ACTION_STOP) :
                            // startService depuis l'arrière-plan lance BackgroundServiceStartNotAllowedException
                            stopService(Intent(this@MainActivity, SwimTimerService::class.java))
                        else -> { }
                    }
                }

                // ── Mise à jour du service toutes les secondes ────────────────
                LaunchedEffect(elapsedMs) {
                    if (session.state == SessionState.RUNNING && elapsedMs % 1000L < 100L) {
                        startService(Intent(this@MainActivity, SwimTimerService::class.java).apply {
                            action = SwimTimerService.ACTION_UPDATE
                            putExtra(SwimTimerService.EXTRA_ELAPSED, elapsedMs)
                            putExtra(SwimTimerService.EXTRA_LAPS, session.lapCount)
                        })
                    }
                }

                // ── Cycle de vie StrokeCounter ────────────────────────────────
                LaunchedEffect(session.state) {
                    when (session.state) {
                        SessionState.RUNNING -> {
                            if (strokeCounter == null) {
                                strokeCounter = StrokeCounter(this@MainActivity)
                                spmCollectJob?.cancel()
                                spmCollectJob = lifecycleScope.launch {
                                    launch {
                                        strokeCounter!!.currentSpm.collect { spm ->
                                            _currentSpm.value = spm
                                        }
                                    }
                                    launch {
                                        strokeCounter!!.swimStyle.collect { style ->
                                            _swimStyle.value = style
                                        }
                                    }
                                }
                                strokeCounter?.start()
                            } else {
                                strokeCounter?.resume()
                            }
                        }
                        SessionState.PAUSED -> {
                            strokeCounter?.pause()
                            _currentSpm.value = 0f
                        }
                        SessionState.FINISHED, SessionState.IDLE -> {
                            strokeCounter?.stop()
                            strokeCounter = null
                            spmCollectJob?.cancel()
                            _currentSpm.value = 0f
                        }
                    }
                }

                // Si une séance est en cours, démarrer directement sur l'écran de
                // nage : sans ça, toute recréation de l'activité (réveil après
                // ambient, retour depuis le cadran…) repart sur l'accueil et donne
                // l'impression que la séance a été perdue.
                val startDest = remember {
                    val etat = sessionManager.session.value.state
                    when {
                        etat == SessionState.RUNNING || etat == SessionState.PAUSED ->
                            Routes.SWIMMING
                        // Au tout premier lancement : expliquer le réglage du
                        // bouton avant tout. Sans lui, la pause et l'arrêt
                        // semblent cassés et l'app paraît inutilisable.
                        !prefs.boutonExplique -> Routes.BOUTON_SETUP
                        else -> Routes.READY
                    }
                }

                SwipeDismissableNavHost(
                    navController    = navController,
                    startDestination = startDest,
                    userSwipeEnabled = session.state != SessionState.RUNNING &&
                                       session.state != SessionState.PAUSED
                ) {

                    // ── Réglage du bouton ─────────────────────────────────────
                    composable(Routes.BOUTON_SETUP) {
                        val premier = !prefs.boutonExplique
                        BoutonSetupScreen(
                            premierLancement = premier,
                            onCompris = {
                                prefs.setBoutonExplique(true)
                                if (premier) {
                                    // Premier lancement : on remplace l'écran,
                                    // il ne doit pas rester dans la pile.
                                    navController.navigate(Routes.READY) {
                                        popUpTo(Routes.BOUTON_SETUP) { inclusive = true }
                                    }
                                } else {
                                    navController.popBackStack()
                                }
                            }
                        )
                    }

                    // ── Accueil ───────────────────────────────────────────────
                    composable(Routes.READY) {
                        ReadyScreen(
                            onStart25m    = {
                                sessionManager.start(PoolLength.POOL_25)
                                navController.navigate(Routes.SWIMMING)
                            },
                            onStart50m    = {
                                sessionManager.start(PoolLength.POOL_50)
                                navController.navigate(Routes.SWIMMING)
                            },
                            onSettings    = {
                                navController.navigate(Routes.SETTINGS)
                            },
                            onHistory     = {
                                navController.navigate(Routes.HISTORY)
                            }
                        )
                    }

                    // ── Nage ──────────────────────────────────────────────────
                    composable(Routes.SWIMMING) {
                        // Interception du retour AU NIVEAU DE LA COMPOSITION :
                        // enregistré après le callback interne de la navigation,
                        // donc prioritaire (le dernier enregistré gagne). C'est le
                        // seul point où l'on capte aussi le "predictive back" —
                        // sinon l'écran glisse à droite au lieu de mettre en pause.
                        BackHandler(
                            enabled = session.state == SessionState.RUNNING ||
                                      session.state == SessionState.PAUSED
                        ) { onPhysicalButton() }

                        SwimmingScreen(
                            session          = session,
                            elapsedMs        = elapsedMs,
                            currentLapMs     = currentLap,
                            autoDetectActive = autoDetectOn &&
                                               session.state == SessionState.RUNNING,
                            vibrationEnabled = vibrationOn,
                            currentSpm       = currentSpm,
                            lapDetector      = null,
                            swimStyle        = swimStyle,
                            isAmbient        = isAmbient,
                            ambientTick      = ambientTick,
                            onLap            = { recordLapWithStrokes() },
                            onTogglePause    = { sessionManager.togglePause() },
                            onFinish         = { finishSession() }
                        )
                    }

                    // ── Récapitulatif ─────────────────────────────────────────
                    composable(Routes.SUMMARY) {
                        SummaryScreen(
                            session        = session,
                            totalElapsedMs = elapsedMs,
                            onNewSession   = {
                                sessionManager.reset()
                                navController.navigate(Routes.READY) {
                                    popUpTo(Routes.READY) { inclusive = true }
                                }
                            }
                        )
                    }

                    // ── Paramètres ────────────────────────────────────────────
                    composable(Routes.SETTINGS) {
                        SettingsScreen(
                            prefs    = prefs,
                            onBack   = { navController.popBackStack() },
                            onBouton = { navController.navigate(Routes.BOUTON_SETUP) }
                        )
                    }

                    // ── Historique ────────────────────────────────────────────
                    composable(Routes.HISTORY) {
                        var sessions by remember { mutableStateOf(listOf<com.piscine.timer.data.db.SessionEntity>()) }
                        LaunchedEffect(Unit) {
                            sessions = sessionRepository.getRecentSessions(20)
                        }
                        HistoryScreen(
                            sessions = sessions,
                            onBack   = { navController.popBackStack() },
                            onDelete = { seance ->
                                lifecycleScope.launch(Dispatchers.IO) {
                                    sessionRepository.deleteSession(seance.id)
                                    // Propagation au téléphone : sans ça la séance
                                    // supprimée ici resterait dans son historique
                                    WearSyncManager.sendDelete(
                                        applicationContext, seance.id, seance.startTimestamp
                                    )
                                    sessions = sessionRepository.getRecentSessions(20)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val app = application as PiscineTimerApp
        // Si session active et app envoyée en arrière-plan → ramener immédiatement
        val state = app.sessionManager.session.value.state
        if (state == SessionState.RUNNING) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val intent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(intent)
            }, 800L)
        }
    }

    override fun onResume() {
        super.onResume()
        val app = application as PiscineTimerApp
        val state = app.sessionManager.session.value.state
        if ((state == SessionState.RUNNING || state == SessionState.PAUSED) &&
            ::navController.isInitialized &&
            navController.currentDestination?.route != Routes.SWIMMING) {
            navController.navigate(Routes.SWIMMING) {
                popUpTo(Routes.READY) { inclusive = false }
            }
        }
    }

    /**
     * Interception des boutons physiques AVANT toute distribution.
     *
     * ⚠️ Indispensable pour BACK : SwipeDismissableNavHost enregistre son propre
     * OnBackPressedCallback pendant setContent, donc APRÈS le nôtre — et c'est le
     * dernier enregistré qui l'emporte. Résultat constaté le 07/08/2026 : le
     * premier appui ramenait à l'écran précédent au lieu de mettre en pause.
     * dispatchKeyEvent passe avant la hiérarchie de vues et le dispatcher.
     *
     * Selon la montre, le bouton du bas arrive en BACK ou en STEM_1/STEM_2 :
     * les deux sont traités ici, avec la même logique (pause en nage, arrêt en pause).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // ⚠️ PAS de KEYCODE_BACK ici : il est traité par le BackHandler de
        // l'écran de nage. Le traiter aux deux endroits faisait remonter UN SEUL
        // appui physique deux fois à 14 ms d'intervalle → interprété en double
        // appui → la séance se terminait dès le premier appui (09/08/2026).
        // Ici, uniquement les codes STEM, que le BackHandler ne voit pas.
        val estBoutonBas = event.keyCode == KeyEvent.KEYCODE_STEM_PRIMARY  ||   // 264
                           event.keyCode == KeyEvent.KEYCODE_STEM_1        ||   // 265
                           event.keyCode == KeyEvent.KEYCODE_STEM_2        ||   // 266
                           event.keyCode == KeyEvent.KEYCODE_STEM_3             // 267

        if (estBoutonBas) {
            val app   = application as PiscineTimerApp
            val state = app.sessionManager.session.value.state
            if (state == SessionState.RUNNING || state == SessionState.PAUSED) {
                // Agir au relâchement ; les répétitions (maintien) sont ignorées
                if (event.action == KeyEvent.ACTION_UP) onPhysicalButton()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        strokeCounter?.stop()
        spmCollectJob?.cancel()
        // ⚠️ NE PAS appeler sessionManager.clear() ici : le SessionManager vit
        // dans l'Application, pas dans l'activité. clear() annule son scope de
        // coroutines DÉFINITIVEMENT — le ticker du chrono ne redémarre alors
        // plus jamais de tout le processus, alors que l'activité, elle, est
        // détruite et recréée sans cesse (ambient, récents, mémoire).
        // Symptôme observé les 17 et 23/10/2026 : longueurs correctement
        // comptées (elles ne dépendent pas du ticker) mais durée totale
        // enregistrée à 0 s et dernière longueur jamais ajoutée.
    }
}
