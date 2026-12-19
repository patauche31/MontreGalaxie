package com.piscine.timer.data.sync

import android.net.Uri
import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.piscine.timer.data.db.SwimDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Reçoit du téléphone les ordres de suppression de séance et les applique à la
 * base de la montre, pour que les deux historiques restent identiques.
 *
 * Suppression par id ET par startTimestamp : l'id est en principe le même des
 * deux côtés (la montre l'envoie et le téléphone l'enregistre tel quel), mais le
 * timestamp sert de filet si les bases ont divergé.
 *
 * Le DataItem de la séance d'origine est supprimé dans la foulée : créé par la
 * montre, il ne peut être effacé que par elle. Sans ça, une réinstallation de
 * l'app téléphone ferait resurgir la séance supprimée.
 */
class DeleteListenerService : WearableListenerService() {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        dataEvents.forEach { event ->
            val path = event.dataItem.uri.path ?: return@forEach
            if (event.type != DataEvent.TYPE_CHANGED || !path.startsWith(PATH_DELETE)) return@forEach

            val map = DataMapItem.fromDataItem(event.dataItem).dataMap
            val id  = map.getLong("id")
            val ts  = map.getLong("startTimestamp")

            scope.launch {
                val dao = SwimDatabase.getInstance(applicationContext).sessionDao()
                val avant = dao.getSessionCount()
                dao.deleteSession(id)
                if (ts > 0L) dao.deleteSessionByTimestamp(ts)
                val apres = dao.getSessionCount()

                Log.d(TAG, "Suppression demandée par le téléphone — id=$id ts=$ts " +
                           "(${avant - apres} séance(s) supprimée(s))")

                // Retirer le DataItem de la séance pour qu'elle ne puisse pas revenir
                runCatching {
                    Wearable.getDataClient(applicationContext)
                        .deleteDataItems(Uri.parse("wear://*/piscine/session/$ts"))
                        .await()
                }.onFailure { Log.w(TAG, "DataItem de séance non supprimé : ${it.message}") }
            }
        }
    }

    companion object {
        private const val TAG = "DeleteListener"
        private const val PATH_DELETE = "/piscine/delete/"
    }
}
