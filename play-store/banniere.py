# -*- coding: utf-8 -*-
"""Image de presentation Google Play — 1024 x 500, PNG 24 bits sans alpha."""
import math
from PIL import Image, ImageDraw, ImageFont
from icone import BLEU_FOND, BLEU_FACE, BLEU_VAGUE, CYAN
import rendu

L, H, S = 1024, 500, 3
MARGE   = 64                      # aucun element important au-dela
def s(v): return int(round(v * S))
def hex2rgb(c): return tuple(int(c[i:i+2], 16) for i in (1, 3, 5))

im = Image.new("RGB", (L*S, H*S), hex2rgb(BLEU_FOND))
d  = ImageDraw.Draw(im)

g1, g2 = hex2rgb("#0A3C8A"), hex2rgb("#164F96")
for x in range(L*S):
    t = x / (L*S)
    d.line([(x, 0), (x, H*S)], fill=tuple(int(g1[i] + (g2[i]-g1[i])*t) for i in range(3)))

def bande(y0, amp, per, dec, couleur):
    pts = [(x, int(s(y0) + s(amp)*math.sin(2*math.pi*(x/S - dec)/per)))
           for x in range(0, L*S+1, S)]
    d.polygon(pts + [(L*S, H*S), (0, H*S)], fill=hex2rgb(couleur))
bande(392, 22, 520, 0,   BLEU_FACE)
bande(438, 16, 410, 140, BLEU_VAGUE)

# Icone en pave arrondi, comme une vraie icone d'application
ICO = 272
carre = rendu.dessiner(True).resize((ICO*S, ICO*S), Image.LANCZOS)
masque = Image.new("L", carre.size, 0)
ImageDraw.Draw(masque).rounded_rectangle([0, 0, ICO*S-1, ICO*S-1], radius=s(60), fill=255)
carre.putalpha(masque)
IX, IY = MARGE + 16, (H - ICO)//2
im.paste(carre, (s(IX), s(IY)), carre)

# Bloc de texte, ajuste pour ne jamais depasser la marge droite
X    = IX + ICO + 56
DISPO = L - X - MARGE

def ajuste(texte, fichier, taille_max, gras=False):
    """Reduit la taille jusqu'a tenir dans DISPO."""
    t = taille_max
    while t > 10:
        f = ImageFont.truetype(f"C:/Windows/Fonts/{fichier}", s(t))
        bb = d.textbbox((0, 0), texte, font=f)
        if (bb[2]-bb[0]) <= s(DISPO):
            return f, (bb[2]-bb[0])/S, (bb[3]-bb[1])/S
        t -= 1
    raise RuntimeError("texte impossible a ajuster : " + texte)

lignes = [
    ("Piscine Timer",                        "segoeuib.ttf", 78, "#FFFFFF", 0),
    ("Vos longueurs comptées toutes seules", "segoeui.ttf",  34, "#BBDEFB", 22),
    ("Détection automatique des virages",    "segoeui.ttf",  27, "#90CAF9", 10),
]
rendus = []
total  = 0
for txt, fic, tm, col, esp in lignes:
    f, w, h = ajuste(txt, fic, tm)
    rendus.append((txt, f, col, esp, h))
    total += esp + h

BADGE_H, BADGE_ESP = 44, 26
total += BADGE_ESP + BADGE_H
y = (H - total) / 2

for txt, f, col, esp, h in rendus:
    y += esp
    bb = d.textbbox((0, 0), txt, font=f)
    d.text((s(X) - bb[0], s(y) - bb[1]), txt, font=f, fill=hex2rgb(col))
    y += h

y += BADGE_ESP
pw = ImageFont.truetype("C:/Windows/Fonts/segoeuib.ttf", s(23))
tx = "WEAR OS"
bb = d.textbbox((0, 0), tx, font=pw)
pad = s(16)
larg = (bb[2]-bb[0]) + 2*pad
d.rounded_rectangle([s(X), s(y), s(X)+larg, s(y)+s(BADGE_H)], radius=s(BADGE_H/2),
                    fill=hex2rgb(CYAN))
d.text((s(X)+pad-bb[0], s(y) + (s(BADGE_H)-(bb[3]-bb[1]))//2 - bb[1]), tx,
       font=pw, fill=hex2rgb("#06305F"))

im.resize((L, H), Image.LANCZOS).save("banniere_1024x500.png", "PNG", optimize=True)
print(f"banniere produite — texte a partir de x={X}, largeur dispo {DISPO} px")
