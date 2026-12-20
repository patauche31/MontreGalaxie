"""
Banc de rejeu hors ligne du detecteur de virages.

Le journal contient `HDG cur=... diff=...` une fois par seconde, emis AVANT
tout test de seuil : la serie des ecarts angulaires est donc complete, et
toute la machine a etats qui suit (lastDetectionMs, intervalles, minLapMs)
est reproductible exactement.

La serie diff(t) ne depend QUE du cap, jamais des detections : on peut donc
rejouer une regle differente sur les memes donnees sans la fausser.

DEUX FORMATS DE JOURNAL coexistent. Les deux se lisent par csv.DictReader,
donc par NOM de colonne, jamais par position :

  jusqu'au 20/12/2026 : elapsed_ms,ax,ay,az,magnitude,smoothed,event
                        (les cinq colonnes du milieu ne valent que 0 :
                         vestiges de la detection par accelerometre)
  depuis le 20/12/2026 : elapsed_ms,cap_brut,tangage,roulis,event

Seul le format recent permet de rejouer une autre valeur de TAU_S : avant,
le journal ne gardait que le cap DEJA lisse, et d'un signal lisse on peut
lisser davantage mais jamais moins. Voir charge_brut() et lisse().
"""
import csv, re, math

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


def charge_brut(chemin):
    """
    Les echantillons d'orientation BRUTE, a la cadence du capteur (~16 Hz).

    -> [(t, cap_brut, tangage, roulis)] en degres, liste VIDE sur un journal
       d'avant le 20/12/2026 (ces colonnes n'y existent pas).
    """
    out = []
    for r in csv.DictReader(open(chemin)):
        if 'cap_brut' not in r or not (r['cap_brut'] or '').strip():
            continue
        out.append((int(r['elapsed_ms']),
                    float(r['cap_brut']), float(r['tangage']), float(r['roulis'])))
    return out


def lisse(brut, tau_s):
    """
    Rejoue le lissage de LapDetector avec UNE AUTRE constante de temps.

    Reproduit exactement onSensorChanged : cap -> vecteur unitaire, EMA sur
    les deux composantes avec alpha = 1 - exp(-dt/tau), dt borne a [1 ms, 1 s].

    -> [(t, cap_lisse_deg)]
    """
    out, ex, ey, prev = [], None, None, None
    for t, cap, _, _ in brut:
        x, y = math.cos(math.radians(cap)), math.sin(math.radians(cap))
        if ex is None:
            ex, ey = x, y
        else:
            dt = min(max(t - prev, 1), 1000) / 1000.0
            a  = 1.0 - math.exp(-dt / tau_s)
            ex += a * (x - ex)
            ey += a * (y - ey)
        prev = t
        out.append((t, math.degrees(math.atan2(ey, ex))))
    return out


def amplitude_roulis(brut, t0, t1):
    """
    Etendue du roulis sur [t0, t1] en degres — le discriminant des paliers.

    Un nageur en mouvement fait decrire au poignet un cycle ample a chaque
    coup de bras ; un poignet immobile ou en glisse ne bouge pas. C'est ce
    qui doit distinguer un corps reellement en travers d'un azimut moyen
    decale par un changement de balayage du bras.
    """
    vals = [r for t, _, _, r in brut if t0 <= t <= t1]
    if len(vals) < 2:
        return None
    return max(vals) - min(vals)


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
