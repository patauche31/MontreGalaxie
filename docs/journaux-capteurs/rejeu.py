"""
Banc de rejeu hors ligne du detecteur de virages.

Le journal contient `HDG cur=... diff=...` une fois par seconde, emis AVANT
tout test de seuil : la serie des ecarts angulaires est donc complete, et
toute la machine a etats qui suit (lastDetectionMs, intervalles, minLapMs)
est reproductible exactement.

La serie diff(t) ne depend QUE du cap, jamais des detections : on peut donc
rejouer une regle differente sur les memes donnees sans la fausser.
"""
import csv, re

PLANCHER_S_PAR_M   = 0.4
MAX_S_PAR_M        = 4.8
DEFAUT_S_PAR_M     = 0.6
FRACTION_RYTHME    = 0.80
RYTHME_MIN         = 3
RYTHME_FENETRE     = 5
ANGLE              = 100.0


def medianeBasse(L):
    s = sorted(L)
    return s[(len(s) - 1) // 2]


def charge(chemin):
    """-> (serie [(t, diff|None)], evenements [(t, texte)])"""
    serie, ev = [], []
    for r in csv.DictReader(open(chemin)):
        t, e = int(r['elapsed_ms']), r['event']
        m = re.match(r'HDG cur=(-?[\d.]+) diff=(NA|-?[\d.]+)', e)
        if m:
            serie.append((t, None if m.group(2) == 'NA' else float(m.group(2))))
        else:
            ev.append((t, e))
    return serie, ev


def rejoue(serie, pool_m, mediane_apprise, regle=None, debut_ms=0):
    """
    regle(t, diff, hist, etat, ecoule, seuil) -> True pour declencher un virage sur un critere
    SUPPLEMENTAIRE (le seuil dur d'ANGLE est toujours applique avant).
    hist = serie des (t, diff) deja vus, etat = dict mutable libre.

    -> (virages [t], trop_longs [t], rejets [t])
    """
    plancher = int(pool_m * PLANCHER_S_PAR_M * 1000)
    maxi     = int(pool_m * MAX_S_PAR_M * 1000)
    mini_ini = max(plancher, int(FRACTION_RYTHME * mediane_apprise)) if mediane_apprise > 0 \
               else max(plancher, int(pool_m * DEFAUT_S_PAR_M * 1000))

    derniere, intervalles = debut_ms, []
    virages, trop_longs, rejets = [], [], []
    hist, etat = [], {}

    def seuil():
        if len(intervalles) < RYTHME_MIN:
            return mini_ini
        return max(plancher, int(FRACTION_RYTHME * medianeBasse(intervalles)))

    for t, diff in serie:
        if diff is None:
            hist.append((t, diff))
            continue

        declenche = diff > ANGLE
        par_regle = False
        if not declenche and regle is not None:
            par_regle = regle(t, diff, hist, etat, t - derniere, seuil())
            declenche = par_regle
        hist.append((t, diff))
        if not declenche:
            continue

        ecoule = t - derniere
        if ecoule > maxi:
            trop_longs.append(t)
            derniere = t
            etat.clear()
            continue
        if ecoule < seuil():
            rejets.append(t)
            continue

        virages.append((t, par_regle))
        intervalles.append(ecoule)
        if len(intervalles) > RYTHME_FENETRE:
            intervalles.pop(0)
        derniere = t
        etat.clear()

    return virages, trop_longs, rejets
