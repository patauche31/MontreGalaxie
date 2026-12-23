# Journaux de capteurs — méthode et conclusions

Ce dossier documente le réétalonnage de la détection de virages à partir des
journaux bruts produits par [`SensorLogger`](../../wear/src/main/java/com/piscine/timer/domain/SensorLogger.kt)
sur la montre (SM-R920).

> ⚠️ **Les journaux eux-mêmes ne sont pas dans ce dépôt.** Ce sont des données
> d'activité personnelles — dates, heures et allure de séances réelles — et ce
> dépôt est public. Ils sont conservés hors suivi git dans `journaux-locaux/`
> à la racine du projet (couvert par `.gitignore`). Seules restent ici la
> méthode, les mesures qui justifient les constantes du code, et le banc de
> rejeu.

## Pourquoi cette archive existe

La détection de virages n'est pas réglable « à vue » : ses seuils ont été
étalonnés hors ligne en rejouant de vraies séances. Ce corpus a bien failli
disparaître — la purge automatique introduite le 19/12/2026 ne conserve que les
**5 derniers** journaux sur la montre, et les 167 fichiers (332 Mo) accumulés
jusque-là ont été supprimés au démarrage de la séance suivante. Il ne restait
que ce qui suit.

**Toute séance utile doit donc être extraite de la montre avant que cinq
nouvelles séances ne la chassent**, vers `journaux-locaux/` et non vers ce
dossier-ci :

```
adb -s <montre> exec-out "run-as com.piscine.timer cat files/<nom>.csv" \
    > journaux-locaux/<nom>.csv
```

## Format

⚠️ **Deux formats coexistent.** Repérer les colonnes par leur **nom** dans la
première ligne, jamais par leur position — c'est ce que fait `rejeu.py` via
`csv.DictReader`, qui avale donc les deux sans modification.

### Depuis le 20/12/2026

En-tête `elapsed_ms,cap_brut,tangage,roulis,event`.

Les trois angles sont en degrés et viennent de `getOrientation()`, qui les
calculait déjà : `LapDetector` ne lisait que le premier et jetait les deux
autres à la ligne suivante. Une ligne par échantillon du capteur (~18 Hz, livrés
par rafales de 6), plus les lignes d'événement.

| Colonne | Sens |
|---|---|
| `cap_brut` | l'azimut **avant** le lissage EMA |
| `tangage` | inclinaison avant-arrière du poignet |
| `roulis` | rotation du poignet autour de l'avant-bras |
| `event` | vide sur un simple échantillon, sinon le label |

Sur une ligne d'événement (`LAP_TURN`, `PAUSE`, `SCISSION`…) les trois colonnes
d'angles sont **vides**, pas à zéro : zéro est un cap valide.

Pourquoi ces colonnes :

- **`cap_brut`** est la seule donnée qui permette de rejouer hors ligne une
  autre valeur de `TAU_S`. L'ancien format ne gardait que `capCourant`,
  c'est-à-dire la **sortie** du lissage — et d'un signal lissé on peut lisser
  davantage, jamais moins. Voir `rejeu.lisse()`.
- **`tangage`** tranche l'origine des paliers où le cap stagne ~20 s à 70-105°
  du grand axe (virage perdu le 19/12, trois détections tardives le 20/12).
  Corps réellement en travers, ou balayage du bras dont la moyenne s'est
  décalée ? Les deux donnent la même trace d'azimut ; la cadence de bras les
  sépare. **Tranché le 23/12/2026** : pendant un palier de 12 s, cadence
  normale (21-30 coups/min contre 22-25 de médiane) — le nageur nageait, le
  palier est dans l'azimut et non dans son corps. Voir `rejeu.cadence_bras()`.
- **`roulis`** se mesure sur `values[2]`, borné à ±180° et **soumis à
  l'enroulement** : une étendue max−min y sature vers 360° et ne distingue plus
  rien. C'est le tangage (`values[1]`, borné à ±90°) qu'il faut lire.

Coût : nul. Même capteur, même rappel, angles déjà calculés. ~800 Ko pour 30 min,
contre les 70 Mo d'un seul journal d'accéléromètre de 2026.

### Jusqu'au 20/12/2026

En-tête `elapsed_ms,ax,ay,az,magnitude,smoothed,event`.

⚠️ Les colonnes `ax,ay,az,magnitude,smoothed` valent **toujours 0** : ce sont des
vestiges de la première approche par accéléromètre, abandonnée (1 299 pics en
581 s — un métronome calé sur le cooldown, pas des virages). Toute l'information
est dans `elapsed_ms` et `event`. `charge_brut()` renvoie une liste vide sur ces
journaux.

### Commun aux deux

`elapsed_ms` part du démarrage de la séance, pauses comprises.

### Vocabulaire des événements

| Événement | Sens |
|---|---|
| `HDG cur=<deg> diff=<deg>` | cap lissé courant, et écart entre la fenêtre des 6 dernières secondes et celle d'il y a 25-37 s. Émis 1×/s. `diff=NA` quand une fenêtre est trop dispersée pour conclure. |
| `LAP_TURN diff=<deg> dt=<s> seuil=<s>` | virage retenu. `diff` est l'écart angulaire (seuil **100°**), `dt` le temps depuis le virage précédent, `seuil` le délai minimum exigé. |
| `LAP_MANUAL #n t=<ms>` | longueur effectivement enregistrée par `SessionManager`. Suit chaque `LAP_TURN` à quelques ms. Le nom est trompeur : il couvre aussi les virages automatiques. |
| `LAP_REJET` | écart angulaire franchi, mais trop tôt par rapport au rythme établi. Jusqu'au 22/12/2026, la queue de chaque virage en produisait 10 à 25 ; depuis, le détecteur attend que l'écart repasse sous 100° avant de réévaluer, et ces rejets-là ont disparu (735 lignes en moins sur la séance du 23/12, aucun virage déplacé). Ceux qui restent sont de VRAIS virages un peu rapides, comptés 1 à 7 s trop tard ; le seuil est passé de 0,80 à 0,70 du rythme le 23/12 pour en supprimer la plupart. `rejeu.rejoue()` applique le verrou par défaut — `avec_arme=False` rejoue l'ancienne règle, utile avant le 22/12 et trompeur après. Il ne reproduit pas une première séance. |
| `LAP_TROP_LONG dt=<s> max=<s>` | écart franchi après plus de 4,8 s/m (25 m → 120 s). Rien n'est compté, les deux chronos repartent de cet instant. |
| `PAUSE` / `RESUME` | appuis sur le bouton du bas. |
| `AUTO_RESUME` | virage détecté pendant une pause → reprise automatique (pause accidentelle due à l'eau). |
| `AUTO_FINISH inactif=<s> seuil=<s>` | plus aucun virage pendant 2,5× la médiane → fin de séance d'office. |
| `LAP_FINAL #n t=<ms>` | dernière longueur, comptée à l'arrêt : le dernier mur ne produit aucun virage. |
| `FINAL_IGNORE t=<ms> seuil=<ms>` | dernière longueur écartée comme trop courte pour en être une. |
| `FINAL_ESTIME brut=<ms> retenu=<ms>` | dernière longueur plus longue que 1,3× la médiane (arrêt automatique : le temps inclut l'attente immobile au bord) → ramenée à la médiane. |
| `CHRONO_REARME ecarte=<s>` | ajouté le 20/12/2026 : le chrono de longueur repart après un `LAP_TROP_LONG`. |
| `CONSOLIDATION a -> b` | passe finale ayant refusionné des longueurs coupées en deux par un faux top. |

## Les quatre journaux de référence

Conservés hors dépôt (voir l'avertissement en tête). Les noms sont ceux que
`SensorLogger` produit sur la montre, pour que la correspondance reste directe.

| Fichier | Ce qu'il sert à démontrer |
|---|---|
| `sensor_debug_20261208_144332.csv` | Seul exemple d'`AUTO_FINISH` et de `FINAL_ESTIME`. **Contient une longue plage d'immobilité** : c'est le contre-exemple indispensable, celui qui invalide tout assouplissement du seuil angulaire. |
| `sensor_debug_20261218_155907.csv` | **Séance de référence** : comptage parfait, confirmé par le nageur. Toute modification du détecteur doit la laisser intacte. |
| `sensor_debug_20261219_080120.csv` | Essai à sec du bouton du bas, aucune longueur. |
| `sensor_debug_20261219_080331.csv` | Idem. |
| `sensor_debug_20261219_163502.csv` | Les deux défauts corrigés le 20/12 : chrono non réarmé sur `LAP_TROP_LONG`, et fausse médiane sur nombre pair. |
| `sensor_debug_20261219_164116.csv` | **Le seul virage manqué documenté**, compte confirmé par le nageur. Écart culminant à 96,6° pour un seuil de 100°. |

Les comptes réels des deux séances longues sont **confirmés par le nageur** ;
celui de la séance courte du 19/12 est établi par segmentation du cap (méthode
plus bas).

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

[`rejeu.py`](rejeu.py) rejoue la machine à états du détecteur sur ces journaux
(à lancer depuis `journaux-locaux/`, où ils sont conservés).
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

## Le virage manqué du 19/12 : ce qui ne marche pas, et ce qui marche

**Le nageur a confirmé 30 longueurs** pour la séance du 19/12 à 16 h 41, dont
29 comptées. Un vrai virage a donc bien produit un écart culminant à seulement
**96,6°** pour un seuil de 100° — le demi-tour s'étant étalé sur ~40 s, le
nageur ayant soufflé au mur, les deux fenêtres de comparaison (distantes de
28 s) n'ont jamais été simultanément sur des directions opposées.

### Ce qui ne marche pas : relâcher le seuil angulaire

66 variantes rejouées — angle 70-95°, maintien 5-25 s, avec et sans
conditionnement à un intervalle déjà anormalement long. **Toutes échouent**,
pour une raison de fond : **un écart modéré mais soutenu est aussi ce que
produit un nageur ARRÊTÉ.** Le journal du 08/12 contient 120 s d'inactivité
(celles qui ont déclenché l'`AUTO_FINISH`) et, pendant ces 120 s, le bras
produit des épisodes de **16,7 s et 15,7 s au-dessus de 75°**. Toute variante
assez permissive pour rattraper le 19/12 ajoute donc un virage à 159,0 s sur le
08/12, en pleine immobilité.

La moins mauvaise (75°, soutenu 8 s) se déclenche **8 fois** sur les quatre
journaux pour un seul virage voulu ; 6 des 7 faux ne sont masqués que parce que
`minLapMs` les absorbe. Et le virage rattrapé ne survit que parce que la
détection est avancée de 8 s, ce qui porte l'intervalle suivant à 47,7 s pour un
seuil de rythme de 47 s — **0,7 s de marge**. Coïncidence, pas critère.

À titre indicatif, le pic d'écart par épisode sur les 57 virages confirmés ne
descend jamais sous 123,1° (18/12) ni 115,8° (19/12). Le virage manqué, à
96,6°, est donc hors de cette famille : **l'amplitude seule ne peut pas le
rattraper sans tout casser.**

### Ce qui marche : une passe rétrospective

Ce qui sépare un vrai demi-tour lent d'un repos au mur n'est pas l'épisode
lui-même mais **sa suite** : après un virage, le nageur repart et tient la
direction opposée toute une longueur ; au repos, jamais. Mesuré sur les quatre
journaux, en prenant comme référence le cap moyen du début de l'intervalle :

| | sens opposé tenu |
|---|---|
| longueur double du 19/12 | **30,0 s** |
| toutes les autres longueurs | ≤ 5,1 s |
| 120 s d'immobilité du 08/12 | **0,0 s** |

Facteur 6 de séparation, et zéro sur le cas qui avait tué le critère
angulaire. D'où `SessionManager.scinderLongueursDoublees()` : une longueur
dépassant 1,6× la médiane est scindée si le cap y tient le sens opposé
**≥ 15 s** (facteur 2 de marge en dessous, 3 au-dessus). La coupe tombe au
milieu de la transition, entre le dernier instant dans le sens de départ et le
début de la plage opposée.

Rejeu de l'algorithme tel qu'implémenté, avec ses constantes réelles :

| séance | longueurs du détecteur | après scission | total enregistré | compte réel |
|---|---|---|---|---|
| 18/12 | 29 | 29 | **30** | 30 ✓ |
| 19/12 16:41 | 28 | 29 (111,8 s → 64,1 + 47,7) | **30** | 30 ✓ |
| 19/12 16:35 | 2 | 2 | **3** | 3 ✓ |
| 08/12 | 1 | 1 | **2** | 2 ✓ |

Les deux morceaux (64,1 s et 47,7 s) tombent dans la plage observée de la
séance (43,5-65,2 s) et la consolidation ne les refusionne pas — 47,7 s dépasse
le seuil de 0,8 × médiane.

⚠️ La passe corrige l'**enregistrement**, pas le retour en séance : la
vibration du virage manqué n'a pas eu lieu et n'aura pas lieu.

⚠️ Elle n'a pu être rejouée que sur ces 4 journaux. Sur les 48 séances
enregistrées d'au moins 4 longueurs, 7 (15 %) contiennent une longueur
> 1,6 × médiane et seraient donc examinées — surtout de vieilles séances
dégénérées de l'ère accéléromètre. Deux portent la même signature que le
19/12 : 26/07 (105,7 s pour une médiane de 59,6 s) et 01/08 (104,5 s pour
54,1 s). Leurs journaux ont été détruits par la purge, impossible de vérifier.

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
