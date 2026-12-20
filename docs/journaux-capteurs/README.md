# Journaux de capteurs — corpus de réétalonnage

Journaux bruts produits par [`SensorLogger`](../../wear/src/main/java/com/piscine/timer/domain/SensorLogger.kt)
sur la montre (SM-R920), extraits par ADB le 20/12/2026.

## Pourquoi cette archive existe

La détection de virages n'est pas réglable « à vue » : ses seuils ont été
étalonnés hors ligne en rejouant de vraies séances. Ce corpus a bien failli
disparaître — la purge automatique introduite le 19/12/2026 ne conserve que les
**5 derniers** journaux sur la montre, et les 167 fichiers (332 Mo) accumulés
jusque-là ont été supprimés au démarrage de la séance suivante. Il ne restait
que ce qui suit.

**Toute séance utile doit donc être extraite de la montre avant que cinq
nouvelles séances ne la chassent.** Extraction :

```
adb -s <montre> exec-out "run-as com.piscine.timer cat files/<nom>.csv" > <nom>.csv
```

## Format

Une ligne par événement, en-tête `elapsed_ms,ax,ay,az,magnitude,smoothed,event`.

⚠️ Les colonnes `ax,ay,az,magnitude,smoothed` valent **toujours 0** : ce sont des
vestiges de la première approche par accéléromètre, abandonnée (1 299 pics en
581 s — un métronome calé sur le cooldown, pas des virages). Toute l'information
est dans `elapsed_ms` et `event`.

`elapsed_ms` part du démarrage de la séance, pauses comprises.

### Vocabulaire des événements

| Événement | Sens |
|---|---|
| `HDG cur=<deg> diff=<deg>` | cap lissé courant, et écart entre la fenêtre des 6 dernières secondes et celle d'il y a 25-37 s. Émis 1×/s. `diff=NA` quand une fenêtre est trop dispersée pour conclure. |
| `LAP_TURN diff=<deg> dt=<s> seuil=<s>` | virage retenu. `diff` est l'écart angulaire (seuil **100°**), `dt` le temps depuis le virage précédent, `seuil` le délai minimum exigé. |
| `LAP_MANUAL #n t=<ms>` | longueur effectivement enregistrée par `SessionManager`. Suit chaque `LAP_TURN` à quelques ms. Le nom est trompeur : il couvre aussi les virages automatiques. |
| `LAP_REJET` | écart angulaire franchi, mais trop tôt par rapport au rythme établi. Normal et abondant : la queue de chaque virage en produit 10 à 25. |
| `LAP_TROP_LONG dt=<s> max=<s>` | écart franchi après plus de 4,8 s/m (25 m → 120 s). Rien n'est compté, les deux chronos repartent de cet instant. |
| `PAUSE` / `RESUME` | appuis sur le bouton du bas. |
| `AUTO_RESUME` | virage détecté pendant une pause → reprise automatique (pause accidentelle due à l'eau). |
| `AUTO_FINISH inactif=<s> seuil=<s>` | plus aucun virage pendant 2,5× la médiane → fin de séance d'office. |
| `LAP_FINAL #n t=<ms>` | dernière longueur, comptée à l'arrêt : le dernier mur ne produit aucun virage. |
| `FINAL_IGNORE t=<ms> seuil=<ms>` | dernière longueur écartée comme trop courte pour en être une. |
| `FINAL_ESTIME brut=<ms> retenu=<ms>` | dernière longueur plus longue que 1,3× la médiane (arrêt automatique : le temps inclut l'attente immobile au bord) → ramenée à la médiane. |
| `CHRONO_REARME ecarte=<s>` | ajouté le 20/12/2026 : le chrono de longueur repart après un `LAP_TROP_LONG`. |
| `CONSOLIDATION a -> b` | passe finale ayant refusionné des longueurs coupées en deux par un faux top. |

## Contenu

| Fichier | Date | Durée | Compté | Réel | Intérêt |
|---|---|---|---|---|---|
| `sensor_debug_20261208_144332.csv` | 08/12 14:43 | 3 min 07 | 2 | — | Seul exemple d'`AUTO_FINISH` et de `FINAL_ESTIME` (120,0 s ramenés à 67,0 s). |
| `sensor_debug_20261218_155907.csv` | 18/12 15:59 | 28 min 56 | **30** | **30** | **Séance de référence** : comptage parfait, confirmé par le nageur. |
| `sensor_debug_20261219_080120.csv` | 19/12 08:01 | 26 s | 0 | 0 | Essai à sec du bouton du bas après l'ajout de l'écran d'explication. |
| `sensor_debug_20261219_080331.csv` | 19/12 08:03 | 31 s | 0 | 0 | Idem. |
| `sensor_debug_20261219_163502.csv` | 19/12 16:35 | 5 min 41 | 2 | **3** | Les deux défauts corrigés le 20/12 (voir plus bas). |
| `sensor_debug_20261219_164116.csv` | 19/12 16:41 | 28 min 08 | 29 | **30** | **Le seul virage manqué documenté.** Écart culminant à 97° pour un seuil de 100°. |

« Réel » = nombre de longueurs réellement nagées, établi par segmentation du cap
(méthode ci-dessous) et, pour le 18/12, confirmé par le nageur.

## Ce que ce corpus a servi à établir

### Le seuil angulaire de 100° n'a presque aucune marge

Écart angulaire au moment du déclenchement, sur les deux séances longues :

| | virages | sous 120° | sous 110° | minimum |
|---|---|---|---|---|
| 18/12 (30/30) | 29 | 14 | 10 | 102° |
| 19/12 16:41 (29/30) | 28 | 6 | 3 | 101° |

Le comptage parfait du 18/12 n'était pas du confort : cette séance frôlait le
seuil **plus souvent** qu'hier. Un seul demi-tour étalé dans le temps suffit à
passer dessous — c'est exactement ce qui s'est produit le 19/12 à 1 528,8 s,
où le demi-tour s'est fait sur ~40 s (cap 0° → −100° → 180° progressivement)
au lieu de quelques secondes. Les deux fenêtres de comparaison, distantes de
28 s, n'ont alors jamais été simultanément sur deux directions opposées.

**Tout abaissement du seuil doit être rejoué sur ces fichiers** : la fenêtre du
virage manqué contient aussi des oscillations à 91-94° qui ne sont pas des
virages.

### Les deux défauts corrigés le 20/12/2026

Diagnostiqués sur `sensor_debug_20261219_163502.csv` :

1. **Le chrono de longueur ne repartait pas sur `LAP_TROP_LONG`.** La séance
   avait été lancée 2 min 50 avant la mise à l'eau ; le premier demi-tour, vu à
   169 s, a été écarté (> 120 s). `LapDetector` repartait de cet instant, mais
   pas `SessionManager` : les 169 s d'attente ont été reversées sur la longueur
   suivante, enregistrée **227,2 s pour 55,0 s nagées**.
2. **`sorted()[size / 2]` n'est pas une médiane sur un nombre pair** — elle
   renvoie la valeur du haut. Avec les deux longueurs [57,9 s ; 227,2 s], la
   « médiane » valait 227,2 s, le seuil de la dernière longueur 113,6 s, et une
   longueur normale de 48,5 s a été jetée (`FINAL_IGNORE`). L'écriture traînait
   à **cinq** endroits ; voir
   [`Mediane.kt`](../../wear/src/main/java/com/piscine/timer/domain/Mediane.kt).

Les deux se recouvrent : chacune seule aurait suffi à sauver la longueur
perdue. Corriger les deux évite à la fois le symptôme et le chronométrage faux.

## Banc de rejeu

[`rejeu.py`](rejeu.py) rejoue la machine à états du détecteur sur ces journaux.
C'est possible parce que `HDG cur=... diff=...` est émis **une fois par seconde
et AVANT tout test de seuil** : la série des écarts angulaires est donc
complète, et `lastDetectionMs`, `intervalles` et `minLapMs()` s'en déduisent
exactement. La série `diff(t)` ne dépend que du cap, jamais des détections —
une règle différente peut donc être rejouée sur les mêmes données sans les
fausser.

**Validé le 20/12/2026** : avec la règle d'origine, il reproduit les trois
séances à l'identique — 29, 28 et 2 virages, aux mêmes millisecondes, avec le
même nombre de rejets. Toute recherche de réglage doit commencer par cette
vérification, sinon aucune conclusion ne vaut.

La médiane apprise au début de chaque séance n'est pas journalisée ; elle se
retrouve en balayant jusqu'à reproduire les `seuil=` tracés (54,4 s pour le
18/12, 57,5 s pour les deux du 19/12).

## Pourquoi il n'y a pas de « second critère » (20/12/2026)

Tentative de rattraper le virage de l'essai du 19/12 à 16 h 41 sans toucher au
seuil dur de 100°, en acceptant un écart moindre s'il est **soutenu**.
66 variantes rejouées : angle 70-95°, maintien 5-25 s, avec et sans
conditionnement à un intervalle déjà anormalement long. **Toutes échouent.**

Deux mesures l'expliquent.

**1. Un vrai virage produit toujours un pic élevé.** Pic d'écart angulaire par
épisode, sur les 57 virages confirmés des deux séances longues :

| | virages | pic minimum |
|---|---|---|
| 18/12 | 29 | **123,1°** |
| 19/12 16:41 | 28 | **115,8°** |

Aucun ne descend sous 115°. L'épisode suspect du 19/12 (début 1 531,9 s) culmine
à **96,6°** sur 29 s. Sur ce critère, il n'a pas la signature d'un demi-tour.

**2. Un écart modéré mais soutenu est exactement ce que produit un nageur
ARRÊTÉ.** Le journal du 08/12 contient 120 s d'inactivité (celles qui ont
déclenché l'`AUTO_FINISH`), et pendant ces 120 s le bras produit des épisodes de
**16,7 s et 15,7 s au-dessus de 75°**. Toute variante assez permissive pour
rattraper l'épisode du 19/12 ajoute donc un virage à 159,0 s sur le 08/12 —
en pleine fenêtre d'immobilité, donc faux de façon certaine.

La variante la moins mauvaise (75°, soutenu 8 s) se déclenche **8 fois** sur les
quatre journaux pour un seul virage voulu : 7 faux, dont 6 ne sont masqués que
parce que `minLapMs` les absorbe. Et le virage rattrapé ne survit que parce que
la détection est avancée de 8 s, ce qui fait passer l'intervalle suivant à
47,7 s pour un seuil de rythme de 47 s — **0,7 s de marge**. Ce n'est pas un
critère, c'est une coïncidence.

⚠️ **Le compte réel de la séance du 19/12 à 16 h 41 n'est donc PAS établi.**
Deux faits s'opposent : l'intervalle de 111,8 s vaut presque exactement 2× la
médiane, signature classique du virage manqué ; mais l'épisode ne culmine qu'à
96,6° là où les 57 virages confirmés dépassent tous 115°. Seul le compte du
nageur peut trancher. Tant qu'il ne l'a pas donné, ne pas traiter cette séance
comme un cas de virage manqué, et ne rien calibrer dessus.

## Méthode d'analyse réutilisable

Deux contrôles suffisent à juger une séance sans rien savoir d'autre :

1. **Chercher un intervalle proche du double des autres.** Un virage manqué
   produit mécaniquement une longueur de 2× la médiane. Le 18/12, les 30
   intervalles allaient de 46,2 à 68,9 s — aucun proche du double, donc aucun
   virage manqué. Le 19/12, la 27ᵉ longueur fait 111,8 s quand les 28 autres
   vont de 43,5 à 65,2 s : verdict immédiat.

2. **Segmenter le flux de cap par sens de nage.** Estimer l'axe du bassin par la
   moyenne circulaire des caps repliés sur 180°, projeter chaque mesure sur cet
   axe, lisser sur ~7 s, puis ne valider un changement de sens que s'il se
   maintient ≥ 15 s (sans cette condition de maintien, le flottement du cap
   fabrique des inversions fantômes — l'essai du 19/12 en donnait 38 au lieu de
   31). Chaque frontière de segment doit correspondre à un `LAP_TURN` avec 1 à
   5 s de retard. Celle qui n'en a pas est un virage manqué.

Contrôler aussi la continuité du flux : `HDG` est émis 1×/s, et un trou > 4 s
signalerait une coupure de capteur plutôt qu'un défaut d'algorithme. Les deux
séances du 19/12 n'en comptaient aucun.
