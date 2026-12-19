package com.piscine.timer.domain

import android.content.Context
import android.util.Log
import com.piscine.timer.PiscineTimerApp
import com.piscine.timer.data.db.SwimDatabase
import com.piscine.timer.data.repository.SessionRepository
import com.piscine.timer.data.sync.WearSyncManager
import com.piscine.timer.domain.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Terminer une séance depuis n'importe où : écran de nage, notification,
 * arrêt automatique. Mutualisé car l'utilisateur doit avoir PLUSIEURS sorties —
 * le 09/08/2026 il s'est retrouvé incapable d'arrêter l'app, l'écran tactile
 * étant inutilisable mouillé et le bouton du bas confisqué par le système
 * (il ouvre les applications récentes, l'app ne le voit jamais).
 */
object SessionFinisher {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * Termine et enregistre la séance en cours.
     * @return true si une séance était bien en cours.
     */
    fun finish(context: Context): Boolean {
        val app = context.applicationContext as PiscineTimerApp
        val sm  = app.sessionManager
        val etat = sm.session.value.state
        if (etat != SessionState.RUNNING && etat != SessionState.PAUSED) return false

        // finish() ajoute la dernière longueur (le dernier mur ne produit pas de
        // virage) → l'instantané doit être pris APRÈS.
        sm.finish()
        val snap = sm.session.value

        // Durée = somme des longueurs, et non le chrono brut : à l'arrêt
        // automatique, celui-ci inclut les ~2 min d'immobilité au bord qui ont
        // justement déclenché l'arrêt. La somme garde l'enregistrement cohérent
        // (moyenne = durée / nombre de longueurs).
        val sommeLaps = snap.laps.sumOf { it.lapTimeMs }
        val elapsed   = if (sommeLaps > 0L) sommeLaps else sm.elapsedMs.value

        // Mémoriser le rythme pour calibrer la prochaine séance dans ce bassin.
        // 4 longueurs minimum : en dessous, la médiane n'est pas représentative.
        if (snap.lapCount >= 4) {
            val mediane = snap.laps.map { it.lapTimeMs }.sorted()[snap.laps.size / 2]
            app.prefs.setMedianeLongueurMs(snap.effectivePoolMeters, mediane)
            Log.d("SessionFinisher", "Rythme appris : ${mediane / 1000}s par longueur " +
                                     "(bassin ${snap.effectivePoolMeters}m)")
        }

        if (snap.lapCount == 0) {
            Log.w("SessionFinisher", "Séance sans longueur — rien à enregistrer")
            return true
        }

        val repo = SessionRepository(SwimDatabase.getInstance(context.applicationContext).sessionDao())
        scope.launch {
            val id = repo.saveSession(snap, elapsed)
            Log.d("SessionFinisher", "Séance enregistrée — id=$id laps=${snap.lapCount}")
            repo.getSessionById(id)?.let { WearSyncManager.sendSession(context.applicationContext, it) }
            // Rattrapage des envois précédents restés en échec
            WearSyncManager.resyncRecent(context.applicationContext, repo.getRecentSessions(10))
        }
        return true
    }
}
