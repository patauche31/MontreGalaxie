package com.piscine.timer.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gestionnaire de préférences utilisateur (SharedPreferences).
 * Expose des StateFlows réactifs pour l'UI Compose.
 */
class PreferencesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("piscine_prefs", Context.MODE_PRIVATE)

    // ── Vibration lors d'un passage ──────────────────────────────────────────
    private val _vibrationEnabled = MutableStateFlow(prefs.getBoolean(KEY_VIBRATION, true))
    val vibrationEnabled: StateFlow<Boolean> = _vibrationEnabled.asStateFlow()

    fun setVibrationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VIBRATION, enabled).apply()
        _vibrationEnabled.value = enabled
    }

    // ── Détection automatique des virages ────────────────────────────────────
    private val _autoDetectEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_DETECT, true))
    val autoDetectEnabled: StateFlow<Boolean> = _autoDetectEnabled.asStateFlow()

    fun setAutoDetectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_DETECT, enabled).apply()
        _autoDetectEnabled.value = enabled
    }

    // ── Mode debug capteurs (CSV) ────────────────────────────────────────────
    private val _debugLogging = MutableStateFlow(prefs.getBoolean(KEY_DEBUG_LOG, false))
    val debugLogging: StateFlow<Boolean> = _debugLogging.asStateFlow()

    fun setDebugLogging(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEBUG_LOG, enabled).apply()
        _debugLogging.value = enabled
    }

    // ── Dernière longueur personnalisée ──────────────────────────────────────
    val lastCustomMeters: Int
        get() = prefs.getInt(KEY_CUSTOM_METERS, 33)

    fun setLastCustomMeters(meters: Int) {
        prefs.edit().putInt(KEY_CUSTOM_METERS, meters).apply()
    }

    // ── Rythme appris par taille de bassin ───────────────────────────────────
    /**
     * Temps médian par longueur mesuré aux séances précédentes, par bassin.
     * Sert de délai minimum initial au LapDetector : sans lui, un seuil unique
     * ne peut convenir à la fois à un nageur de 20 s et à un nageur de 55 s par
     * longueur. 0 = jamais mesuré (première séance dans ce bassin).
     */
    fun medianeLongueurMs(metres: Int): Long =
        prefs.getLong("$KEY_MEDIANE$metres", 0L)

    fun setMedianeLongueurMs(metres: Int, ms: Long) {
        prefs.edit().putLong("$KEY_MEDIANE$metres", ms).apply()
    }

    // ── Rattrapage complet de l'historique vers le téléphone ─────────────────
    /**
     * Faux tant que l'intégralité de l'historique n'a pas été redéposée pour le
     * téléphone. Au premier lancement qui suit la mise à jour, toutes les
     * séances sont renvoyées d'un coup ; ensuite seules les plus récentes le
     * sont, à chaque lancement. Sans ce drapeau, les 82 séances repartiraient
     * en Bluetooth à chaque ouverture de l'app, pour rien.
     */
    val resyncCompletFait: Boolean
        get() = prefs.getBoolean(KEY_RESYNC_COMPLET, false)

    fun setResyncCompletFait(fait: Boolean) {
        prefs.edit().putBoolean(KEY_RESYNC_COMPLET, fait).apply()
    }

    companion object {
        private const val KEY_MEDIANE        = "mediane_longueur_"
        private const val KEY_VIBRATION      = "vibration_enabled"
        private const val KEY_AUTO_DETECT    = "auto_detect_enabled"
        private const val KEY_CUSTOM_METERS  = "last_custom_meters"
        private const val KEY_DEBUG_LOG      = "debug_logging"
        private const val KEY_RESYNC_COMPLET = "resync_complet_fait"
    }
}
