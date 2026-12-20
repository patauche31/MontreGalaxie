package com.piscine.timer.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.*
import com.piscine.timer.domain.LapDetector
import com.piscine.timer.domain.SessionManager.Companion.compteSiArretMaintenant
import com.piscine.timer.domain.model.LapData
import com.piscine.timer.domain.model.LapData.Companion.formatTime
import com.piscine.timer.domain.model.SessionState
import com.piscine.timer.domain.model.SwimSession
import com.piscine.timer.domain.model.SwimStyle
import com.piscine.timer.presentation.theme.*

/**
 * Écran principal pendant la nage.
 *
 * ⚠️ ÉCRAN TACTILE ENTIÈREMENT VERROUILLÉ en NAGE **et** en PAUSE.
 * Mouillé, il déclenche n'importe quoi : séance du 08/08/2026 → pauses
 * intempestives, séance réinitialisée en plein milieu, 3 séances terminées à
 * 0 longueur. C'est notre "water lock" applicatif : plus besoin de celui de
 * Samsung, qui masquait l'app.
 *
 * Tout passe par le bouton physique du bas (voir MainActivity) :
 *   appui simple → pause / reprise
 *   double appui → terminer la séance (l'appui long est capté par le système
 *                  pour Samsung Pay, inutilisable)
 */
@Composable
fun SwimmingScreen(
    session          : SwimSession,
    elapsedMs        : Long,
    currentLapMs     : Long,
    autoDetectActive : Boolean      = false,
    vibrationEnabled : Boolean      = true,
    currentSpm       : Float        = 0f,
    swimStyle        : SwimStyle    = SwimStyle.INCONNU,
    lapDetector      : LapDetector? = null,
    isAmbient        : Boolean      = false,
    ambientTick      : Long         = 0L,
    onLap            : () -> Unit,
    onTogglePause    : () -> Unit,
    onFinish         : () -> Unit
) {
    // ── Mode ambient (always-on) : affichage épuré et assombri ────────────────
    // L'écran reste allumé en permanence, comme Samsung Health.
    if (isAmbient) {
        AmbientSwimDisplay(
            session      = session,
            elapsedMs    = elapsedMs,
            currentLapMs = currentLapMs,
            ambientTick  = ambientTick
        )
        return
    }

    val isPaused  = session.state == SessionState.PAUSED
    val isRunning = session.state == SessionState.RUNNING
    val lastLap: LapData? = session.laps.lastOrNull()
    val compteAffiche = compteSiArretMaintenant(session, currentLapMs)
    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {

            // ── Zone principale ──────────────────────────────────────────────
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 80.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {

                    // ── Bandeau PAUSE, bien visible ──────────────────────────
                    // Sans lui, l'écran de pause (gros bouton ▶) était confondu
                    // avec l'écran de démarrage (retour utilisateur 08/08/2026)
                    if (isPaused) {
                        Text(
                            text          = "⏸ EN PAUSE",
                            fontSize      = 16.sp,
                            fontWeight    = FontWeight.Bold,
                            color         = Amber400,
                            textAlign     = TextAlign.Center,
                            letterSpacing = 1.sp
                        )
                    }

                    // ── Ligne 1 : COMPTEUR DE LONGUEURS ─────────────────────
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment     = Alignment.Bottom
                    ) {
                        Text(
                            text       = "$compteAffiche",
                            fontSize   = 44.sp,
                            fontWeight = FontWeight.Bold,
                            color      = Cyan300,
                            textAlign  = TextAlign.Center
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text     = "long.",
                                fontSize = 12.sp,
                                color    = Cyan300.copy(alpha = 0.7f),
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                            if (isPaused) {
                                Text(
                                    text       = "PAUSE",
                                    fontSize   = 10.sp,
                                    color      = Amber400,
                                    fontWeight = FontWeight.Bold,
                                    modifier   = Modifier.padding(bottom = 6.dp)
                                )
                            } else if (autoDetectActive) {
                                Text(
                                    text       = "AUTO",
                                    fontSize   = 10.sp,
                                    color      = Teal200,
                                    fontWeight = FontWeight.Bold,
                                    modifier   = Modifier.padding(bottom = 6.dp)
                                )
                            } else {
                                Text(
                                    text     = "${session.totalDistanceMeters}m",
                                    fontSize = 10.sp,
                                    color    = MaterialTheme.colors.onBackground.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                            }
                        }
                    }

                    // ── Ligne 2 : chrono total ───────────────────────────────
                    Text(
                        text          = formatTime(elapsedMs),
                        fontSize      = 28.sp,
                        fontWeight    = FontWeight.Bold,
                        color         = if (isPaused) Amber400 else Blue400,
                        textAlign     = TextAlign.Center,
                        letterSpacing = 1.sp
                    )

                    // ── Ligne 3 : temps longueur en cours ───────────────────
                    Text(
                        text       = formatTime(currentLapMs),
                        fontSize   = 22.sp,
                        fontWeight = FontWeight.Medium,
                        color      = White,
                        textAlign  = TextAlign.Center
                    )

                    // ── Ligne 4 : info contextuelle ──────────────────────────
                    if (currentSpm >= 20f && !isPaused) {
                        Text(
                            text       = "${currentSpm.toInt()} c/min",
                            fontSize   = 11.sp,
                            color      = Teal200,
                            textAlign  = TextAlign.Center,
                            fontWeight = FontWeight.Medium
                        )
                    } else if (lastLap != null) {
                        val strokeInfo = if (lastLap.strokeCount > 0)
                            "  ${lastLap.strokeCount}✋" else ""
                        Text(
                            text      = "Préc #${lastLap.lapNumber}  ${lastLap.lapTimeFormatted}$strokeInfo",
                            fontSize  = 11.sp,
                            color     = MaterialTheme.colors.onBackground.copy(alpha = 0.5f),
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Text(
                            text      = if (isRunning) "Bouton = pause"
                                        else           "Bouton = reprendre",
                            fontSize  = 11.sp,
                            color     = MaterialTheme.colors.onBackground.copy(alpha = 0.35f),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // ── Rappel des commandes (écran tactile verrouillé) ──────────────
            Text(
                text     = if (isPaused) "Appui = reprendre  •  2 appuis = fin"
                           else if (autoDetectActive) "🔒 AUTO  •  2 appuis = fin"
                           else "🔒 Appui = pause  •  2 appuis = fin",
                fontSize = 10.sp,
                color    = Teal200.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
            )

            // ── Verrouillage tactile total pendant la séance ─────────────────
            // Couche par-dessus tout le reste : consomme chaque événement au
            // stade Initial, donc rien en dessous ne peut réagir à l'eau.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial)
                                    .changes.forEach { it.consume() }
                            }
                        }
                    }
            )
        }
    }
}

/**
 * Affichage mode AMBIENT (always-on) — l'écran ne s'éteint jamais pendant la nage.
 *
 * Contraintes Wear OS en ambient :
 *   • Rafraîchissement système ~1×/minute → on affiche mm:ss sans dixièmes
 *   • Fond noir pur + texte clair fin → économie batterie OLED, anti burn-in
 *   • Pas d'animation, pas d'aplat lumineux
 *
 * [ambientTick] force la recomposition à chaque rafraîchissement système.
 */
@Composable
private fun AmbientSwimDisplay(
    session      : SwimSession,
    elapsedMs    : Long,
    currentLapMs : Long,
    ambientTick  : Long
) {
    // Lecture de ambientTick → recomposition à chaque onUpdateAmbient()
    @Suppress("UNUSED_EXPRESSION") ambientTick

    val isPaused = session.state == SessionState.PAUSED

    Box(
        modifier         = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Compteur de longueurs — l'info la plus importante
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment     = Alignment.Bottom
            ) {
                Text(
                    text       = "${compteSiArretMaintenant(session, currentLapMs)}",
                    fontSize   = 48.sp,
                    fontWeight = FontWeight.Light,   // fin = moins de pixels allumés
                    color      = Color.White,
                    textAlign  = TextAlign.Center
                )
                Text(
                    text     = "long.",
                    fontSize = 12.sp,
                    color    = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            // Distance parcourue
            Text(
                text     = "${session.totalDistanceMeters} m",
                fontSize = 14.sp,
                color    = Color.White.copy(alpha = 0.7f)
            )

            // Chrono total — mm:ss (pas de dixièmes : inutile à 1 refresh/min)
            Text(
                text          = formatTimeAmbient(elapsedMs),
                fontSize      = 26.sp,
                fontWeight    = FontWeight.Light,
                color         = Color.White.copy(alpha = 0.85f),
                letterSpacing = 1.sp
            )

            if (isPaused) {
                Text(
                    text     = "PAUSE",
                    fontSize = 11.sp,
                    color    = Color.White.copy(alpha = 0.5f)
                )
            }
        }
    }
}

/** Format mm:ss pour le mode ambient (sans dixièmes de seconde) */
private fun formatTimeAmbient(ms: Long): String {
    val totalSec = ms / 1000
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}
