package com.piscine.timer.domain

/**
 * Médiane BASSE d'une liste de durées (ms).
 *
 * ══ Pourquoi pas `sorted()[size / 2]` ════════════════════════════════════════
 * C'est l'écriture qui traînait dans les cinq endroits du code ayant besoin
 * d'un « temps typique de longueur ». Sur un nombre IMPAIR d'éléments elle est
 * juste ; sur un nombre PAIR elle renvoie la valeur du HAUT, et non une
 * médiane. Avec deux longueurs seulement, elle renvoie donc la plus longue.
 *
 * Constaté le 19/12/2026, essai de 16 h 35 : longueurs [57,9 s ; 227,2 s] — la
 * seconde étant une aberration de chronométrage. La « médiane » a valu 227,2 s,
 * le seuil de la dernière longueur 113,6 s, et une longueur parfaitement
 * normale de 48,5 s a été jetée (FINAL_IGNORE). Une longueur nagée perdue.
 *
 * ══ Pourquoi la médiane BASSE et non la moyenne des deux valeurs centrales ═══
 * Les cinq appelants cherchent tous à se prémunir contre des longueurs
 * ANORMALEMENT LONGUES (virage manqué, nageur arrêté au mur, app oubliée
 * pendant une marche) — jamais contre des longueurs trop courtes, que leurs
 * propres seuils traitent déjà. Sur [57,9 ; 227,2] la médiane classique
 * vaudrait 142,5 s : encore contaminée. La médiane basse vaut 57,9 s.
 *
 * Sur un nombre impair le résultat est IDENTIQUE à l'ancien calcul : seules les
 * séances à nombre pair de longueurs changent, et d'un rang.
 */
internal fun List<Long>.medianeBasse(): Long {
    require(isNotEmpty()) { "medianeBasse() sur une liste vide" }
    val tries = sorted()
    return tries[(tries.size - 1) / 2]
}
