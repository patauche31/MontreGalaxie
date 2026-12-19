package com.piscine.timer.data.sync

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.piscine.timer.data.db.SessionEntity
import kotlinx.coroutines.tasks.await

/**
 * Envoie les sessions terminées vers l'app téléphone
 * via Wearable Data Layer (Bluetooth, sans internet).
 *
 * Protocol :
 *   Path  : /piscine/session/<timestamp>
 *   Clés  : toutes les colonnes de SessionEntity
 */
object WearSyncManager {

    private const val TAG = "WearSync"
    private const val PATH_PREFIX = "/piscine/session/"

    /**
     * Chemin DISTINCT de celui du téléphone (/piscine/delete/) : un chemin par
     * sens évite qu'un ordre revienne à son émetteur et ne déclenche une boucle.
     */
    private const val PATH_DELETE = "/piscine/delete-wear/"

    /**
     * @param forcerRenvoi ajoute un horodatage qui change le contenu du DataItem.
     *        Indispensable au rattrapage : voir [resyncRecent].
     * @return vrai si le dépôt a réussi, faux si le Data Layer était indisponible.
     */
    suspend fun sendSession(
        context: Context,
        session: SessionEntity,
        forcerRenvoi: Boolean = false
    ): Boolean {
        try {
            val dataClient: DataClient = Wearable.getDataClient(context)

            val request = PutDataMapRequest.create(PATH_PREFIX + session.startTimestamp).apply {
                dataMap.apply {
                    if (forcerRenvoi) putLong("resyncAt", System.currentTimeMillis())
                    putLong("id",                  session.id)
                    putLong("startTimestamp",      session.startTimestamp)
                    putInt ("poolLengthMeters",    session.poolLengthMeters)
                    putInt ("lapCount",            session.lapCount)
                    putInt ("totalDistanceMeters", session.totalDistanceMeters)
                    putLong("totalTimeMs",         session.totalTimeMs)
                    putLong("averageLapTimeMs",    session.averageLapTimeMs)
                    putLong("bestLapTimeMs",       session.bestLapTimeMs)
                    putInt ("bestLapNumber",       session.bestLapNumber)
                    putLong("worstLapTimeMs",      session.worstLapTimeMs)
                    putInt ("worstLapNumber",      session.worstLapNumber)
                    putString("lapTimesJson",      session.lapTimesJson)
                    putString("strokeCountsJson",  session.strokeCountsJson)
                }
            }.asPutDataRequest().setUrgent()

            dataClient.putDataItem(request).await()
            Log.d(TAG, "✅ Session envoyée au téléphone — id=${session.id} laps=${session.lapCount}")
            return true

        } catch (e: Exception) {
            // Pas de téléphone connecté → session reste dans Room, sera synchro plus tard
            Log.w(TAG, "⚠️ Téléphone non disponible — session conservée en local: ${e.message}")
            return false
        }
    }

    /**
     * Renvoie les dernières séances au téléphone — rattrapage des envois ratés.
     *
     * Un envoi qui échoue (téléphone hors de portée, processus tué juste après
     * l'enregistrement) n'était jamais retenté : la séance restait absente du
     * téléphone pour toujours (séances des 13/09 et 07/10/2026).
     *
     * ⚠️ `forcerRenvoi` est INDISPENSABLE. Le dépôt peut réussir côté montre
     * sans que le téléphone consomme jamais l'objet (app fermée, écoute en
     * échec). L'objet reste alors dans le Data Layer avec un contenu identique,
     * et comme le téléphone ne le supprime jamais après lecture, un rattrapage
     * à l'identique ne génère aucun événement : la séance est bloquée pour
     * toujours. C'est ce qui s'est produit pour la séance du 19/11/2026
     * (32 longueurs), absente du téléphone malgré des dizaines de rattrapages.
     * L'horodatage force le DataItem à changer, donc l'événement à partir.
     *
     * Renvoyer une séance déjà reçue est sans effet de bord : le téléphone
     * insère en `OnConflictStrategy.REPLACE`, aucun doublon n'est créé.
     */
    suspend fun resyncRecent(context: Context, sessions: List<SessionEntity>): Boolean {
        if (sessions.isEmpty()) return true
        var reussis = 0
        sessions.forEach { if (sendSession(context, it, forcerRenvoi = true)) reussis++ }
        Log.d(TAG, "Rattrapage : $reussis/${sessions.size} séances redéposées pour le téléphone")
        return reussis == sessions.size
    }

    /**
     * Propage au téléphone la suppression d'une séance faite sur la montre.
     * `sentAt` force le DataItem à changer : sans lui, re-supprimer la même
     * séance ne déclencherait aucun événement côté téléphone.
     */
    suspend fun sendDelete(context: Context, id: Long, startTimestamp: Long) {
        try {
            val request = PutDataMapRequest.create(PATH_DELETE + startTimestamp).apply {
                dataMap.putLong("id", id)
                dataMap.putLong("startTimestamp", startTimestamp)
                dataMap.putLong("sentAt", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()

            Wearable.getDataClient(context).putDataItem(request).await()
            Log.d(TAG, "Ordre de suppression envoyé au téléphone — id=$id ts=$startTimestamp")
        } catch (e: Exception) {
            Log.w(TAG, "Téléphone injoignable — suppression locale seulement : ${e.message}")
        }
    }
}
