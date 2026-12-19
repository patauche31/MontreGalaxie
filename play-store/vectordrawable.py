# -*- coding: utf-8 -*-
"""Genere les deux couches de l'adaptive icon Android depuis la meme geometrie."""
import math
from icone import *

# Canevas adaptive icon : 108 dp, zone sure = cercle de rayon 36 au centre (54,54).
# Le chronometre (couronne comprise) s'etend de y=56 a y=408 en unites 512 :
# son centre propre est (256, 232) et son rayon maximal 176.
CX512, CY512, RMAX = 256.0, 232.0, 176.0
K = 36.0 / RMAX * 0.978          # marge de securite sous le rayon 36
TX, TY = 54.0 - CX512, 54.0 - CY512

def cercle(cx, cy, r):
    return (f"M{cx - r:.2f},{cy:.2f} a{r:.2f},{r:.2f} 0 1,0 {2 * r:.2f},0 "
            f"a{r:.2f},{r:.2f} 0 1,0 {-2 * r:.2f},0 Z")

def rect_arrondi(xg, yh, xd, yb, r):
    return (f"M{xg + r:.2f},{yh:.2f} L{xd - r:.2f},{yh:.2f} "
            f"a{r:.2f},{r:.2f} 0 0,1 {r:.2f},{r:.2f} L{xd:.2f},{yb - r:.2f} "
            f"a{r:.2f},{r:.2f} 0 0,1 {-r:.2f},{r:.2f} L{xg + r:.2f},{yb:.2f} "
            f"a{r:.2f},{r:.2f} 0 0,1 {-r:.2f},{-r:.2f} L{xg:.2f},{yh + r:.2f} "
            f"a{r:.2f},{r:.2f} 0 0,1 {r:.2f},{-r:.2f} Z")

def ticks(longues: bool):
    bouts = []
    for i, (x1, y1, x2, y2, ep) in enumerate(graduations()):
        if (i % 5 == 0) == longues:
            bouts.append(f"M{x1:.2f},{y1:.2f} L{x2:.2f},{y2:.2f}")
    return " ".join(bouts)

EP_LONGUE, EP_COURTE = u(1.8), u(0.9)
a = math.radians(ANG_TROTTE)
TRX, TRY = C + L_TROTTE * math.cos(a), C - L_TROTTE * math.sin(a)

AVANT = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Piscine Timer — couche avant de l'icone adaptative.
     Genere le 19/12/2026 depuis la geometrie relevee sur l'icone d'origine
     (voir play-store/icone.py). Ne pas editer a la main : regenerer. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
  <group android:pivotX="{CX512}" android:pivotY="{CY512}"
         android:scaleX="{K:.5f}" android:scaleY="{K:.5f}"
         android:translateX="{TX:.2f}" android:translateY="{TY:.2f}">
''' + "\n".join(
    f'    <path android:fillColor="{BLANC}" android:pathData="{rect_arrondi(xg, yh, xd, yb, r)}"/>'
    for xg, xd, yh, yb, r in COURONNE) + f'''
    <path android:fillColor="{BLANC}"     android:pathData="{cercle(C, C, R_CADRAN)}"/>
    <path android:fillColor="{BLEU_FACE}" android:pathData="{cercle(C, C, R_FACE)}"/>
    <path android:strokeColor="{BLANC}" android:strokeWidth="{EP_LONGUE}"
          android:strokeLineCap="round" android:pathData="{ticks(True)}"/>
    <path android:strokeColor="{BLANC}" android:strokeWidth="{EP_COURTE}"
          android:strokeLineCap="round" android:pathData="{ticks(False)}"/>
    <path android:strokeColor="{CYAN}" android:strokeWidth="{EP_TROTTE}"
          android:strokeLineCap="round"
          android:pathData="M{C},{C} L{TRX:.2f},{TRY:.2f}"/>
    <path android:strokeColor="{BLANC}" android:strokeWidth="{EP_AIG}"
          android:strokeLineCap="round"
          android:pathData="M{C},{C} L{C},{C - L_AIG:.2f}"/>
    <path android:fillColor="{BLANC}" android:pathData="{cercle(C, C, R_POINT)}"/>
  </group>
</vector>
'''

KB = 108.0 / 512.0
vg = vague()
chemin = (f"M{vg[0][0] * KB:.2f},{vg[0][1] * KB:.2f} " +
          " ".join(f"L{x * KB:.2f},{y * KB:.2f}" for x, y in vg[1:]) + " Z")

ARRIERE = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Piscine Timer — couche arriere de l'icone adaptative (fond + vague).
     Generee le 19/12/2026, voir play-store/icone.py. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
  <path android:fillColor="{BLEU_FOND}" android:pathData="M0,0 L108,0 L108,108 L0,108 Z"/>
  <path android:fillColor="{BLEU_VAGUE}" android:pathData="{chemin}"/>
</vector>
'''

if __name__ == "__main__":
    open("ic_launcher_foreground.xml", "w", encoding="utf-8").write(AVANT)
    open("ic_launcher_background.xml", "w", encoding="utf-8").write(ARRIERE)
    print("couches ecrites")
