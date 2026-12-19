# Fiche Google Play — Piscine Timer

Rédigée le 19/12/2026. Chaque texte est repris des fonctions réellement
présentes dans l'application : rien n'est annoncé qui n'ait été vérifié dans
le code ou constaté sur la montre.

---

## Nom de l'application  *(30 caractères maximum)*

```
Piscine Timer
```

---

## Description courte  *(80 caractères maximum)*

```
Vos longueurs comptées toutes seules, sans jamais toucher l'écran.
```

---

## Description complète  *(4 000 caractères maximum)*

```
Vous nagez, la montre compte.

Piscine Timer reconnaît vos virages au changement de direction et incrémente
le compteur tout seul. Aucun geste au mur, aucun appui sur l'écran. Une
vibration vous confirme chaque longueur : brève à chaque passage, plus
marquée toutes les cinq, longue toutes les dix — de quoi vous repérer sans
jamais regarder votre poignet.

PENSÉ POUR L'EAU
• L'écran tactile est verrouillé pendant la nage : les gouttes et les
  remous ne déclenchent plus rien
• Le bouton physique suffit : un appui pour la pause, deux appuis pour
  terminer la séance
• L'écran reste allumé du premier au dernier mur

VOTRE BASSIN, VOTRE RYTHME
• 25 m, 50 m, ou n'importe quelle autre longueur
• L'application retient votre allure d'une séance à l'autre et s'en sert
  pour affiner sa détection
• La séance s'arrête d'elle-même si vous sortez de l'eau sans y penser

APRÈS LA SÉANCE
• Durée totale, nombre de longueurs, distance parcourue, temps moyen
• Votre meilleure et votre moins bonne longueur
• L'historique complet reste sur la montre

SUR VOTRE TÉLÉPHONE
• Les séances y arrivent toutes seules par Bluetooth
• Le détail longueur par longueur, avec un graphique des temps
• Supprimer une séance d'un côté la supprime de l'autre

AUTONOME
L'application fonctionne sans le téléphone. Celui-ci ne sert qu'à revoir vos
séances au calme, sur un plus grand écran.

VOS DONNÉES VOUS APPARTIENNENT
Aucun compte à créer. Aucune publicité. Aucun traceur. Vos séances restent
sur votre montre et sur votre téléphone, et ne sont envoyées nulle part.

Conçu pour la nage continue en bassin, quelle que soit la nage.
```

---

## Déclaration du service en premier plan  *(Règles → Contenu de l'application)*

Type déclaré : **health**

```
L'application chronomètre une séance de natation en cours et compte les
longueurs à partir des capteurs de mouvement de la montre. Le service doit
rester actif pendant toute la durée de la séance, écran éteint ou poignet
baissé, sans quoi le comptage s'interrompt. Il affiche un indicateur
permanent sur le cadran et se termine avec la séance.
```

---

## Points de vigilance avant dépôt

- **La montre tourne en build debug.** Passer en release impose une
  désinstallation, donc la perte de l'historique local. À faire seulement
  après avoir vérifié que le téléphone a bien reçu toutes les séances.
- **Le module téléphone déclare la permission INTERNET sans l'utiliser.**
  Aucun appel réseau dans le code, aucune bibliothèque ne l'exige : elle
  vient uniquement de son manifeste. La retirer simplifierait le formulaire
  de confidentialité.
- **Le comptage de coups de bras est inactif** (valeurs à zéro en base).
  L'interface le masque correctement, et la fiche n'en parle pas.
- **Le bouton du bas n'est pas transmis à l'application par défaut** sur les
  Galaxy Watch : le système l'affecte à « Voir applis récentes ». Il faut le
  basculer sur « Accéder à l'écran précédent » dans Paramètres → Fonctions
  avancées → Personnaliser les touches. La description promet pourtant que
  « le bouton physique suffit ». Tant qu'un écran d'accueil n'explique pas ce
  réglage, un nouvel utilisateur croira que la pause et l'arrêt ne marchent
  pas — c'est le genre de malentendu qui vaut une mauvaise note. À traiter
  avant publication, soit dans l'application, soit en nuançant ce passage.
