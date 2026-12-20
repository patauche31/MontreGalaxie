package com.piscine.timer.domain.model

import com.piscine.timer.domain.model.LapData.Companion.formatTime

enum class SessionState {
    IDLE,       // Pas encore démarré
    RUNNING,    // Chrono en cours
    PAUSED,     // En pause (repos entre séries)
    FINISHED    // Session terminée
}

/**
 * L'app vise les bassins normalisés de 25 et 50 m.
 *
 * Une troisième valeur POOL_CUSTOM, avec son écran de saisie, a été retirée le
 * 20/12/2026 à la demande du nageur : aucune des 86 séances enregistrées ne
 * l'avait jamais utilisée (84 en 25 m, 2 en 50 m), et sa ligne sur l'écran
 * d'accueil rétrécissait les deux boutons utiles sous le minimum tactile.
 */
enum class PoolLength(val meters: Int, val label: String) {
    POOL_25(25, "25m"),
    POOL_50(50, "50m")
}

/**
 * Représente une session de nage complète.
 */
data class SwimSession(
    val poolLength: PoolLength = PoolLength.POOL_25,
    val laps: List<LapData>    = emptyList(),
    val state: SessionState    = SessionState.IDLE,
    val startTimeMs: Long      = 0L,
    val totalPausedMs: Long    = 0L
) {
    /** Longueur effective du bassin en mètres */
    val effectivePoolMeters: Int get() = poolLength.meters

    val lapCount: Int get() = laps.size
    val totalDistanceMeters: Int get() = lapCount * effectivePoolMeters

    /** Meilleure longueur */
    val bestLap: LapData? get() = laps.minByOrNull { it.lapTimeMs }

    /** Pire longueur */
    val worstLap: LapData? get() = laps.maxByOrNull { it.lapTimeMs }

    /** Temps moyen par longueur */
    val averageLapTimeMs: Long
        get() = if (laps.isEmpty()) 0L else laps.sumOf { it.lapTimeMs } / laps.size

    val averageLapTimeFormatted: String get() = formatTime(averageLapTimeMs)
}
