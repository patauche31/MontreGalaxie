package com.piscine.timer.domain

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.*

/**
 * Enregistre l'orientation brute de la montre dans un fichier CSV.
 *
 * Format CSV :
 *   elapsed_ms, cap_brut, tangage, roulis, event
 *
 * ## Pourquoi ces colonnes (20/12/2026)
 *
 * L'ancien format portait `ax, ay, az, magnitude, smoothed`, vestiges de la
 * détection par accéléromètre abandonnée : ces cinq colonnes ne contenaient
 * plus que des zéros depuis des mois.
 *
 * Elles sont remplacées par les trois angles que `getOrientation()` calcule
 * déjà à chaque échantillon, et dont `LapDetector` ne lisait que le premier :
 *
 * - **cap_brut** : l'azimut AVANT le lissage EMA. Le journal ne gardait que
 *   `capCourant`, c'est-à-dire la sortie du lissage — et d'un signal lissé on
 *   peut lisser davantage, jamais moins. Rejouer hors ligne une autre valeur de
 *   `TAU_S` était donc impossible, alors que c'est le seul moyen de chiffrer le
 *   compromis entre le retard de détection (+5,7 s médian) et les faux virages.
 * - **tangage** et **roulis** : l'orientation complète du poignet. Ils doivent
 *   trancher l'origine des paliers où le cap stagne ~20 s à 70-105° du grand
 *   axe du bassin, responsables du virage perdu le 19/12 et de trois détections
 *   tardives le 20/12. Deux causes produisent la même trace d'azimut : le corps
 *   réellement en travers, ou un balayage du bras dont la moyenne s'est
 *   décalée. Le roulis les distingue — il décrit un cycle ample à chaque coup
 *   de bras, et se fige si le nageur ne nage plus.
 *
 * Coût : aucun. Même capteur, même rappel, angles déjà calculés. ~1,3 Mo pour
 * 30 min à 16 Hz, contre les 70 Mo d'un seul journal d'accéléromètre de 2026.
 *
 * ⚠️ Les journaux archivés avant cette date portent l'ancien en-tête. Tout
 * analyseur doit repérer ses colonnes par leur NOM dans la première ligne, pas
 * par leur position — c'est ce que fait `docs/journaux-capteurs/rejeu.py`.
 *
 * Récupération via ADB après la séance :
 *   adb -s 192.168.137.148:PORT shell run-as com.piscine.timer \
 *       cat files/sensor_debug_YYYYMMDD_HHmmss.csv > debug.csv
 *
 * Ou lister les fichiers disponibles :
 *   adb -s 192.168.137.148:PORT shell run-as com.piscine.timer ls files/
 */
class SensorLogger(private val context: Context) {

    companion object {
        private const val TAG = "SensorLogger"

        /**
         * Nombre de journaux conservés. Sans purge, les fichiers s'accumulent
         * indéfiniment : 330 Mo relevés sur la montre le 19/12/2026, dont un
         * seul fichier de 70 Mo. Les 5 derniers suffisent largement pour
         * analyser une séance qui s'est mal passée.
         */
        private const val JOURNAUX_CONSERVES = 5

        /** Préfixe des journaux de capteurs dans les fichiers internes */
        private const val PREFIXE = "sensor_debug_"
    }

    private var writer    : BufferedWriter? = null
    private var startMs   : Long = 0L
    private var file      : File? = null
    private var isActive  = false

    // ── API publique ──────────────────────────────────────────────────────────

    fun start() {
        if (isActive) return
        try {
            purgerAnciensJournaux()
            val ts   = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir  = context.filesDir
            file     = File(dir, "$PREFIXE$ts.csv")
            writer   = BufferedWriter(FileWriter(file!!))
            startMs  = System.currentTimeMillis()
            isActive = true

            // En-tête CSV
            writer!!.write("elapsed_ms,cap_brut,tangage,roulis,event\n")
            writer!!.flush()

            Log.d(TAG, "Logger démarré → ${file!!.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Erreur démarrage logger", e)
        }
    }

    /**
     * Une mesure d'orientation, appelée à chaque échantillon du capteur (~16 Hz
     * avec SENSOR_DELAY_UI). Les trois angles sont en DEGRÉS.
     *
     * [event] est vide pour un simple échantillon, ou porte le label quand la
     * mesure coïncide avec un événement (la ligne HDG émise 1×/s).
     */
    fun mesure(capBrutDeg: Float, tangageDeg: Float, roulisDeg: Float, event: String = "") {
        if (!isActive) return
        try {
            val elapsed = System.currentTimeMillis() - startMs
            // Locale.US impératif : en locale FR, %.2f écrit "0,36" et casse le CSV
            writer!!.write(
                "$elapsed," +
                "${"%.2f".format(Locale.US, capBrutDeg)}," +
                "${"%.2f".format(Locale.US, tangageDeg)}," +
                "${"%.2f".format(Locale.US, roulisDeg)}," +
                "$event\n"
            )
            // Flush seulement sur les événements, pour ne pas écrire 16×/s sur
            // le stockage interne pendant toute la séance
            if (event.isNotEmpty()) writer!!.flush()
        } catch (e: Exception) {
            Log.e(TAG, "Erreur écriture log", e)
        }
    }

    /**
     * Marque un événement important dans le flux (LAP_TURN, PAUSE, SCISSION…).
     *
     * Les colonnes d'angles restent VIDES et non à zéro : zéro est un cap
     * valide (plein nord), et l'ancien format écrivait des zéros que les
     * analyseurs ont pris pour des mesures.
     */
    fun event(label: String) {
        if (!isActive) return
        try {
            val elapsed = System.currentTimeMillis() - startMs
            writer!!.write("$elapsed,,,,$label\n")
            writer!!.flush()
            Log.d(TAG, "EVENT $label @ ${elapsed}ms")
        } catch (e: Exception) {
            Log.e(TAG, "Erreur event log", e)
        }
    }

    fun stop() {
        if (!isActive) return
        try {
            writer!!.flush()
            writer!!.close()
            isActive = false
            Log.d(TAG, "Logger arrêté — fichier : ${file?.name} (${file?.length()} octets)")
            Log.d(TAG, "Récupérer avec :")
            Log.d(TAG, "  adb shell run-as com.piscine.timer cat files/${file?.name} > debug.csv")
        } catch (e: Exception) {
            Log.e(TAG, "Erreur fermeture logger", e)
        }
    }

    fun isRunning() = isActive

    /** Liste les fichiers debug disponibles dans les fichiers internes */
    fun listFiles(): List<String> =
        context.filesDir.listFiles()
            ?.filter { it.name.startsWith(PREFIXE) }
            ?.map { it.name }
            ?: emptyList()

    /** Supprime tous les fichiers debug (après analyse) */
    fun clearFiles() {
        context.filesDir.listFiles()
            ?.filter { it.name.startsWith(PREFIXE) }
            ?.forEach { it.delete() }
        Log.d(TAG, "Fichiers debug supprimés")
    }

    /**
     * Ne garde que les [JOURNAUX_CONSERVES] journaux les plus récents.
     * Appelée au démarrage de chaque séance : le nouveau fichier n'existe pas
     * encore, donc on conserve en fait ce nombre-là plus celui qui s'ouvre.
     */
    private fun purgerAnciensJournaux() {
        try {
            val journaux = context.filesDir.listFiles()
                ?.filter { it.name.startsWith(PREFIXE) }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            if (journaux.size <= JOURNAUX_CONSERVES) return
            var octetsLiberes = 0L
            journaux.drop(JOURNAUX_CONSERVES).forEach {
                val taille = it.length()
                if (it.delete()) octetsLiberes += taille
            }
            Log.d(TAG, "Purge : ${journaux.size - JOURNAUX_CONSERVES} journaux supprimés " +
                       "(${octetsLiberes / 1024} Ko libérés)")
        } catch (e: Exception) {
            // Une purge qui échoue ne doit jamais empêcher une séance de démarrer
            Log.e(TAG, "Erreur purge des journaux", e)
        }
    }
}
