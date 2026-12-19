package com.piscine.timer.phone.data.sync

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await

/**
 * Canal téléphone → montre.
 *
 * Jusqu'ici la synchronisation était à sens unique : la montre poussait ses
 * séances, mais une suppression faite sur le téléphone restait locale et la
 * séance survivait sur la montre.
 *
 * Protocole :
 *   Path : /piscine/delete/<startTimestamp>
 *   Clés : id, startTimestamp, sentAt
 *
 * `sentAt` garantit que le DataItem change à chaque envoi : sans lui, re-poster
 * un contenu identique ne déclencherait aucun événement côté montre.
 *
 * Le Data Layer conserve l'ordre jusqu'à ce que la montre soit à portée, donc
 * la suppression s'applique même si elle est éteinte au moment de l'action.
 */
object PhoneSyncManager {

    private const val TAG = "PhoneSync"
    private const val PATH_DELETE = "/piscine/delete/"

    suspend fun sendDelete(context: Context, id: Long, startTimestamp: Long) {
        try {
            val request = PutDataMapRequest.create(PATH_DELETE + startTimestamp).apply {
                dataMap.putLong("id", id)
                dataMap.putLong("startTimestamp", startTimestamp)
                dataMap.putLong("sentAt", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()

            Wearable.getDataClient(context).putDataItem(request).await()
            Log.d(TAG, "Ordre de suppression envoyé à la montre — id=$id ts=$startTimestamp")
        } catch (e: Exception) {
            Log.w(TAG, "Montre injoignable — suppression locale seulement : ${e.message}")
        }
    }
}
