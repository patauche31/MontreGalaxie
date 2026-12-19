package com.piscine.timer.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.piscine.timer.presentation.theme.Blue400
import com.piscine.timer.presentation.theme.Cyan300

/**
 * Explique le réglage du bouton du bas, à montrer au premier lancement.
 *
 * Pourquoi cet écran existe : sur les Galaxy Watch, le système affecte par
 * défaut le bouton du bas à « Voir applis récentes » et ne le transmet jamais
 * à l'application. La pause et l'arrêt de séance semblent alors cassés, alors
 * que le code fonctionne — il suffit de rebasculer le bouton. Sans cette
 * explication, un nouvel utilisateur conclut que l'application est en panne.
 *
 * Accessible ensuite à tout moment depuis les Paramètres.
 */
@Composable
fun BoutonSetupScreen(
    onCompris: () -> Unit,
    premierLancement: Boolean = true
) {
    Scaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier            = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding      = PaddingValues(horizontal = 14.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text(
                    text       = "Le bouton du bas",
                    fontSize   = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color      = Blue400,
                    textAlign  = TextAlign.Center
                )
            }

            item {
                Text(
                    text      = "Il sert à mettre en pause et à terminer la séance, " +
                                "les doigts mouillés.",
                    fontSize  = 13.sp,
                    color     = MaterialTheme.colors.onBackground,
                    textAlign = TextAlign.Center,
                    modifier  = Modifier.padding(bottom = 2.dp)
                )
            }

            item {
                Text(
                    text       = "Un réglage de la montre est nécessaire, une seule fois :",
                    fontSize   = 12.sp,
                    color      = Cyan300,
                    textAlign  = TextAlign.Center,
                    modifier   = Modifier.padding(top = 4.dp, bottom = 2.dp)
                )
            }

            // Le chemin exact, une étape par ligne : illisible d'un bloc sur un
            // écran rond, et c'est le passage que l'utilisateur doit recopier.
            listOf(
                "Paramètres de la montre",
                "Fonctions avancées",
                "Personnaliser les touches",
                "Bouton du bas",
                "« Accéder à l'écran précédent »"
            ).forEachIndexed { i, etape ->
                item {
                    Text(
                        text      = "${i + 1}.  $etape",
                        fontSize  = 12.sp,
                        color     = MaterialTheme.colors.onBackground,
                        textAlign = TextAlign.Start,
                        modifier  = Modifier.fillMaxWidth()
                    )
                }
            }

            item {
                Text(
                    text      = "Sans ce réglage, le bouton ouvre les applis récentes " +
                                "et l'application ne le reçoit pas.",
                    fontSize  = 11.sp,
                    color     = MaterialTheme.colors.onBackground.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier  = Modifier.padding(top = 6.dp)
                )
            }

            item {
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick  = onCompris,
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                    colors   = ButtonDefaults.buttonColors(backgroundColor = Blue400)
                ) {
                    Text(
                        text       = if (premierLancement) "Compris" else "Retour",
                        fontSize   = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
