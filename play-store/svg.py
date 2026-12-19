# -*- coding: utf-8 -*-
import math
from icone import *

def chemin_vague():
    p = vague()
    d = f"M {p[0][0]:.1f},{p[0][1]:.1f} " + " ".join(f"L {x:.1f},{y:.1f}" for x, y in p[1:])
    return d + " Z"

grads = "\n".join(
    f'    <line x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" stroke="{BLANC}" '
    f'stroke-width="{ep}" stroke-linecap="round"/>'
    for x1, y1, x2, y2, ep in graduations())

couronne = "\n".join(
    f'    <rect x="{xg}" y="{yh}" width="{round(xd-xg,2)}" height="{round(yb-yh,2)}" '
    f'rx="{r}" fill="{BLANC}"/>'
    for xg, xd, yh, yb, r in COURONNE)

a = math.radians(ANG_TROTTE)
tx, ty = round(C + L_TROTTE*math.cos(a), 2), round(C - L_TROTTE*math.sin(a), 2)

svg = f'''<?xml version="1.0" encoding="UTF-8"?>
<!-- Piscine Timer — icone redessinee en vectoriel le 19/12/2026.
     Geometrie relevee sur ic_launcher.png (192 px) puis portee a 512.
     Fond pleine page : Google Play applique lui-meme l'arrondi des angles. -->
<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <defs>
    <clipPath id="cadre"><rect x="0" y="0" width="512" height="512"/></clipPath>
  </defs>
  <g clip-path="url(#cadre)">
    <rect x="0" y="0" width="512" height="512" fill="{BLEU_FOND}"/>
    <path d="{chemin_vague()}" fill="{BLEU_VAGUE}"/>
{couronne}
    <circle cx="{C}" cy="{C}" r="{R_CADRAN}" fill="{BLANC}"/>
    <circle cx="{C}" cy="{C}" r="{R_FACE}" fill="{BLEU_FACE}"/>
{grads}
    <line x1="{C}" y1="{C}" x2="{tx}" y2="{ty}" stroke="{CYAN}"
          stroke-width="{EP_TROTTE}" stroke-linecap="round"/>
    <line x1="{C}" y1="{C}" x2="{C}" y2="{round(C-L_AIG,2)}" stroke="{BLANC}"
          stroke-width="{EP_AIG}" stroke-linecap="round"/>
    <circle cx="{C}" cy="{C}" r="{R_POINT}" fill="{BLANC}"/>
  </g>
</svg>
'''
open("icone.svg", "w", encoding="utf-8").write(svg)
print("SVG ecrit,", len(svg), "octets")
