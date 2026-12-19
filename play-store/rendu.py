# -*- coding: utf-8 -*-
import math, sys
from icone import *
from PIL import Image, ImageDraw

S = 4                                  # suréchantillonnage
def s(v): return v * S

def dessiner(fond_plein: bool):
    im = Image.new("RGBA", (512*S, 512*S), (0, 0, 0, 0))
    d  = ImageDraw.Draw(im)
    if fond_plein:
        d.rectangle([0, 0, 512*S, 512*S], fill=BLEU_FOND)
    else:
        d.ellipse([s(C-R_FOND), s(C-R_FOND), s(C+R_FOND), s(C+R_FOND)], fill=BLEU_FOND)

    # Vague, rognée au disque quand le fond est circulaire
    v = Image.new("RGBA", im.size, (0,0,0,0))
    ImageDraw.Draw(v).polygon([(s(x), s(y)) for x, y in vague()], fill=BLEU_VAGUE)
    if not fond_plein:
        m = Image.new("L", im.size, 0)
        ImageDraw.Draw(m).ellipse([s(C-R_FOND), s(C-R_FOND), s(C+R_FOND), s(C+R_FOND)], fill=255)
        v.putalpha(Image.composite(v.split()[3], Image.new("L", im.size, 0), m))
    im.alpha_composite(v)

    # Couronne
    for xg, xd, yh, yb, r in COURONNE:
        d.rounded_rectangle([s(xg), s(yh), s(xd), s(yb)], radius=s(r), fill=BLANC)

    # Cadran
    d.ellipse([s(C-R_CADRAN)]*1 + [s(C-R_CADRAN), s(C+R_CADRAN), s(C+R_CADRAN)], fill=BLANC)
    d.ellipse([s(C-R_FACE), s(C-R_FACE), s(C+R_FACE), s(C+R_FACE)], fill=BLEU_FACE)

    for x1, y1, x2, y2, ep in graduations():
        d.line([s(x1), s(y1), s(x2), s(y2)], fill=BLANC, width=max(1, int(s(ep))))

    # Trotteuse puis aiguille
    a = math.radians(ANG_TROTTE)
    d.line([s(C), s(C), s(C + L_TROTTE*math.cos(a)), s(C - L_TROTTE*math.sin(a))],
           fill=CYAN, width=max(1, int(s(EP_TROTTE))))
    d.line([s(C), s(C), s(C), s(C - L_AIG)], fill=BLANC, width=max(1, int(s(EP_AIG))))
    d.ellipse([s(C-R_POINT), s(C-R_POINT), s(C+R_POINT), s(C+R_POINT)], fill=BLANC)

    return im.resize((512, 512), Image.LANCZOS)

dessiner(True ).save("icone_carre_512.png")
dessiner(False).save("icone_ronde_512.png")
print("rendus produits")
