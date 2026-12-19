# -*- coding: utf-8 -*-
"""Redessine l'icone PiscineTimer en vectoriel.
Geometrie mesuree sur ic_launcher.png (192 px), exprimee ici en unites de 512.
Une seule description -> un SVG (source vectorielle) et un PNG 512 (rendu).
"""
import math

K = 512 / 192.0          # facteur d'echelle depuis la mesure d'origine
def u(v): return round(v * K, 2)

C          = u(96)       # centre
R_FOND     = u(95.5)     # disque de fond
R_CADRAN   = u(57)       # bord exterieur du cadran
EP_ANNEAU  = u(3.2)      # epaisseur de l'anneau blanc
R_FACE     = R_CADRAN - EP_ANNEAU
R_POINT    = u(4.5)      # pastille centrale
L_AIG      = u(44)       # aiguille des minutes
EP_AIG     = u(2.4)
L_TROTTE   = u(50)       # trotteuse
EP_TROTTE  = u(1.1)
ANG_TROTTE = 37.0        # degres au-dessus de l'horizontale, vers la droite

BLEU_FOND  = "#0D47A1"
BLEU_FACE  = "#1565C0"
BLEU_VAGUE = "#1976D2"
BLANC      = "#FFFFFF"
CYAN       = "#4FC3F7"

def graduations():
    """60 graduations ; une sur cinq est longue."""
    out = []
    for i in range(60):
        a = math.radians(i * 6 - 90)
        longue = (i % 5 == 0)
        r1 = R_FACE - (u(9) if longue else u(5))
        ep = u(1.8) if longue else u(0.9)
        out.append((
            round(C + r1 * math.cos(a), 2), round(C + r1 * math.sin(a), 2),
            round(C + (R_FACE - u(1)) * math.cos(a), 2),
            round(C + (R_FACE - u(1)) * math.sin(a), 2), ep))
    return out

def vague():
    """Ruban ondule du bas : deux periodes, mesure y=139..150 sur 192."""
    haut, bas = u(139), u(160)
    amp, per = u(5.5), u(96)
    pts_h = [(x, haut + amp * math.sin(2 * math.pi * (x - u(20)) / per))
             for x in [i * u(4) for i in range(0, 49)]]
    pts_b = [(x, bas + amp * 0.7 * math.sin(2 * math.pi * (x - u(8)) / per))
             for x in [i * u(4) for i in range(48, -1, -1)]]
    return pts_h + pts_b

COURONNE = [   # (x_gauche, x_droite, y_haut, y_bas, rayon) mesures sur 192
    (u(80), u(112), u(21), u(30), u(3)),
    (u(77), u(115), u(29), u(39), u(2)),
]
