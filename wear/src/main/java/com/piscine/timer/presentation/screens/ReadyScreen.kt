package com.piscine.timer.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.*
import com.piscine.timer.presentation.theme.Blue400
import com.piscine.timer.presentation.theme.Cyan300

/**
 * Écran d'accueil — choix du bassin, qui démarre la séance.
 *
 * ## Pourquoi deux boutons et rien d'autre
 *
 * L'écran fait 225 × 225 dp (450 px à 320 dpi). L'ancienne version demandait
 * 248 dp : marge haute 22 + titre et sous-titre 44 + trois boutons de 38 dp
 * avec leurs écarts 124 + marge basse 58. Elle débordait donc de 23 dp, et le
 * bouton « Autre… » était coupé en deux par le bas.
 *
 * Surtout, 38 dp font 5,6 mm — moins que le minimum de 48 dp de Wear OS, et
 * bien moins que la pulpe d'un doigt mouillé. Le nageur signalait que la
 * validation du bassin « passait difficilement » (20/12/2026).
 *
 * La ligne « Autre… » a été retirée à sa demande : l'app vise les bassins de
 * 25 et 50 m. Les 43 dp récupérés, plus le titre et le sous-titre devenus
 * redondants (les boutons portent déjà « 25 m » et « 50 m »), donnent deux
 * cibles de 56 dp, soit 8,9 mm.
 *
 * ## Les boutons ronds du bas
 *
 * L'écran est rond : un élément tient s'il est à moins de 112,5 dp du centre.
 * Les CompactButton de 48 dp avaient leur centre à 102,6 dp du centre, plus
 * 24 dp de rayon = 126,6 : ils dépassaient de 14 dp et étaient rognés. Une
 * marge de 32 dp ramène cette distance à 79,9 dp.
 */
@Composable
fun ReadyScreen(
    onStart25m: () -> Unit,
    onStart50m: () -> Unit,
    onSettings: () -> Unit = {},
    onHistory: () -> Unit = {}
) {
    Scaffold(timeText = { TimeText() }) {
        Box(modifier = Modifier.fillMaxSize()) {

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // 20 dp de côté : au bord haut du bouton 25 m, le cercle de
                    // l'écran ne laisse que 181 dp de large.
                    .padding(horizontal = 20.dp)
                    // Haut : la bande du TimeText du Scaffold, que le titre
                    // recouvrait (constaté le 19/12/2026 sur les captures).
                    // Bas : la place des deux boutons ronds, marge comprise.
                    .padding(top = 22.dp, bottom = 80.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Bouton 25 m
                Button(
                    onClick  = onStart25m,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors   = ButtonDefaults.buttonColors(backgroundColor = Blue400)
                ) {
                    Text("25 m", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }

                Spacer(Modifier.height(10.dp))

                // Bouton 50 m
                Button(
                    onClick  = onStart50m,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors   = ButtonDefaults.buttonColors(backgroundColor = Cyan300)
                ) {
                    Text("50 m", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Bouton 📋 Historique — bas-gauche
            CompactButton(
                onClick  = onHistory,
                colors   = ButtonDefaults.buttonColors(backgroundColor = Cyan300),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 32.dp, bottom = 32.dp)
                    .size(48.dp)
            ) {
                Text("📋", fontSize = 16.sp)
            }

            // Bouton ⚙ Paramètres — bas-droite
            CompactButton(
                onClick  = onSettings,
                colors   = ButtonDefaults.buttonColors(backgroundColor = Blue400),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 32.dp, bottom = 32.dp)
                    .size(48.dp)
            ) {
                Text("⚙", fontSize = 18.sp)
            }
        }
    }
}
