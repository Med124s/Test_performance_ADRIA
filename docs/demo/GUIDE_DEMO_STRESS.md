# Guide de démonstration — mode « Point de rupture » (stress automatique)

Démonstration guidée, à dérouler dans LoadPilot : un scénario en mode « Point de rupture » contre banking-test-api, à qui l'on donne une capacité limitée pour que la rupture soit visible en quelques minutes.

- **Partie A** : préparer la cible avec une capacité simulée.
- **Partie B** : créer l'application et le scénario, sans aucun réglage de charge.
- **Partie C** : lancer et suivre la montée en direct.
- **Partie D** : lire le résultat (rapport, graphique, PDF).
- **Partie E** : variantes et règles du mode (aucune rupture, test seul, pas de pause, pas de planification).
- **Partie F** : confirmer le point de rupture par une série de 3 essais (facultatif, environ 8 minutes de plus).

Durée : environ 20 minutes, dont 2 à 3 minutes de test (30 minutes avec la partie F). Toutes les données sont fictives.

## Prérequis

| Composant | Commande | Vérification |
|---|---|---|
| PostgreSQL, Keycloak | `docker compose up -d postgres keycloak` | conteneurs `loadpilot-db` et `keycloak` démarrés |
| Backend LoadPilot (version avec le mode stress) | `cd backend; .\start.ps1` | journal : « Started BackendApplication » |
| Frontend | `cd perftest-frontend; npm run dev` | http://localhost:3000 |

- Compte LoadPilot : **Testeur** ou **Super administrateur** (Super administrateur pour la variante E1).
- **Aucune autre exécution en cours** : un test de stress tourne seul sur le serveur.
- Pour une longue session de démo, désactiver la mise en veille automatique du poste : une veille fige le test et fausse le résultat.

---

## Partie A — La cible avec une capacité simulée

Sans réglage, banking-test-api tient bien plus que les plafonds de LoadPilot (500 req/s par défaut) : le test finirait par « Aucune rupture ». La variable `CAPACITY_RPS` lui donne une capacité, comme un vrai serveur saturé :

- jusqu'à `CAPACITY_RPS` requêtes par seconde : réponses normales (100 à 300 ms) ;
- au-delà : chaque requête attend 200 ms de plus par tranche de 10 % de dépassement (+1 s à 150 %) ;
- au-delà du double : réponse `503` immédiate.

```powershell
cd banking-test-api
$env:CAPACITY_RPS = '50'; $env:ERROR_RATE = '0'; npm start
```

Le démarrage affiche : « Capacité simulée : 50 req/s, puis ralentissement et 503 au-delà du double (CAPACITY_RPS) ». `ERROR_RATE=0` retire les erreurs aléatoires, qui ne concernent de toute façon que les écritures.

## Partie B — Application et scénario

### B1. Application « Démo stress »

**Applications > Ajouter une application** :

| Champ | Valeur |
|---|---|
| Nom | `Démo stress` |
| URL | `http://localhost:8888` |
| Authentification | **Jeton Bearer** : `TEST-TOKEN-123` ; chemin de vérification `/api/account/balance` |
| Réseau | « Aucun proxy » (valeur par défaut) |
| Monitoring | Prometheus, `http://localhost:8888/metrics`, 5 s (facultatif : CPU et RAM de la cible sur le graphique) |

Enregistrer, puis **Tester** : ✔ authentification acceptée.

### B2. Scénario « Démo — point de rupture »

**Scénarios > Nouveau scénario**, application `Démo stress`.

| Étape | Méthode et route | Validation |
|---|---|---|
| Solde du compte | `GET /api/account/balance` | code `200` |

Une seule étape **en lecture** : pas d'écriture en base, rien à remettre à zéro entre deux répétitions.

Étape **Tester** : ✔ l'étape est verte.

### B3. Étape « Charge & résumé »

Choisir le mode **« Point de rupture »**. Points à montrer :

- ✔ plus aucun champ de charge : ni profil, ni utilisateurs, ni durée, ni débit, ni seuil de réussite ;
- ✔ l'encadré explique la montée (jusqu'aux limites réelles du serveur, ex. « jusqu'à 500 req/s, 200 utilisateurs virtuels ou 1 h de test »), les critères de rupture et les résultats possibles ;
- ✔ le résumé à droite affiche « Auto / Rupture / +1 req/s par seconde » ;
- ✔ « Réglage avancé : vitesse de montée » reste replié et vide : +1 req/s par seconde, la vitesse la plus précise (rupture située à ± 5 req/s près). Une vitesse plus haute (jusqu'à 50) sert aux applications robustes, pour atteindre plus vite un débit élevé.

Enregistrer le scénario. Dans la liste des scénarios, le détail affiche « Point de rupture : montée automatique ».

## Partie C — Lancer et suivre la montée

**Lancer un test** → `Démo — point de rupture`. La fenêtre de lancement indique « Point de rupture : montée automatique, test seul sur le serveur ». Le suivi en direct s'ouvre.

| Moment | Ce qu'on voit dans le suivi en direct |
|---|---|
| 0 à 10 s | phase **Échauffement**, 2 req/s offertes, 1 utilisateur virtuel |
| 10 à 40 s | phase **Mesure de référence** ; à 40 s, le **P95 de référence** s'affiche (≈ 300 ms) |
| à partir de 40 s | phase **Montée** : +1 req/s chaque seconde, les utilisateurs virtuels s'ajoutent au besoin |
| vers 1 min 40 s | la cible dépasse sa capacité : les temps de réponse montent, le débit obtenu décroche |
| ≈ 1 min 55 s | rupture confirmée (3 fenêtres de 5 s) : le test **s'arrête seul** |

À montrer pendant la montée :

- pas de pourcentage de progression : la fin dépend de l'application, la frise montre la phase en cours (Échauffement, Mesure de référence, Montée, Rupture ou limite) et les jauges le débit offert et les utilisateurs virtuels jusqu'aux limites ;
- pas de bouton **Pause** (voir E3) ;
- aucun bandeau « Injecteur saturé » : si LoadPilot saturait avant la cible, ce bandeau apparaîtrait et le test finirait en « Annulée — non concluant » au lieu d'une fausse rupture.

Mesure de référence de ce guide (une répétition, capacité 50 req/s) : rupture détectée **vers 63 req/s offertes et 33 utilisateurs virtuels**, à 1 min 40 s, confirmée à 1 min 55 s, critère « temps de réponse (P95) » (942 ms, 3,1 × la référence de 308 ms). Les chiffres varient d'une répétition à l'autre : à confirmer avant la démo.

## Partie D — Lire le résultat

Fin du test : statut **« Seuils dépassés »**, raison sous le badge « Point de rupture : 63 req/s ».

**Voir le rapport** :

- encadré **POINT DE RUPTURE** : titre « Point de rupture vers 63 req/s (± 5 req/s) », puis une **phrase de synthèse** à lire telle quelle (« L'application tient jusqu'à environ 63 req/s (± 5 req/s) avec 33 utilisateurs virtuels. Au-delà, les temps de réponse sont multipliés par 3,1… ») ;
- détail : critère(s), début de l'anomalie et confirmation, utilisateurs virtuels, débit obtenu en % du débit offert moyen de la fenêtre, vitesse de montée et précision, P95 avec ×N et les deux valeurs en ms, taux de refus ;
- si la précision dépasse 20 % de la valeur (montée rapide, ou rupture à faible charge), une alerte propose une vitesse de montée plus lente ;
- le niveau de charge rapporté est celui du **début** de l'anomalie, pas celui du moment où le test s'est arrêté ;
- graphique « Utilisateurs, débit et temps de réponse » : **zone verte** = mesure de référence, **ligne orange** = début de la rupture, **ligne rouge** = confirmation ;
- export **PDF** : même synthèse sous le badge de statut et en tête de la conclusion, mêmes informations, repères sur les graphiques ; le PDF de série ajoute par essai la confirmation, le ×N, le débit en % et les refus.

## Partie E — Variantes et règles du mode

### E1. Aucune rupture jusqu'aux limites du serveur

1. Super administrateur : **Paramètres > Système > Limites**, débit cible maximal à **100** req/s.
2. Redémarrer banking-test-api **sans** capacité : `Remove-Item Env:CAPACITY_RPS; npm start`.
3. Relancer le scénario : la montée atteint 100 req/s (≈ 2 min 20 s), maintient ce débit 30 s, puis s'arrête.

Résultat : **« Réussie »**, note « Aucune rupture détectée jusqu'à X VU / 100 req/s offertes (limite de LoadPilot atteinte : débit cible maximal) ».

Remettre ensuite le débit cible maximal à sa valeur d'origine.

### E2. Un test de stress tourne seul

Pendant un test de stress, lancer n'importe quel autre scénario : refus « Un test de stress est en cours : il tourne seul sur le serveur. Réessayez quand il sera terminé. » À l'inverse, un test de stress est refusé tant qu'une autre exécution tourne.

### E3. Pas de pause

Le bouton Pause n'apparaît pas. Une pause fausserait la comparaison à la mesure de référence : un test de stress se termine ou s'annule.

### E4. Pas de planification

**Planification > Nouvelle planification** : les scénarios en mode « Point de rupture » ne sont pas proposés. Un scénario déjà planifié ne peut pas passer en mode stress tant qu'il a des planifications.

## Partie F — Confirmer le point de rupture : série de 3 essais

Un seul essai peut varier avec la charge du poste ou le réseau. La série relance le même test et donne un chiffre consolidé.

**Lancer un test** → `Démo — point de rupture` → **Nombre d'essais : 3 essais** → **Lancer**.

La même fenêtre s'ouvre depuis **Scénarios** (bouton « Exécuter » du scénario) et depuis « Enregistrer et lancer » de l'assistant. « Relancer » (liste et détail des exécutions) lance toujours un essai seul.

| Moment | Ce qu'on voit |
|---|---|
| essai 1 (≈ 2 min) | suivi en direct habituel ; encadré « Série de 3 essais · essai 1/3 en cours » |
| pause de 30 s | « pause : essai 2/3 dans 25 s (le serveur reste réservé à la série) », résultat provisoire ; le suivi passe seul sur l'essai suivant |
| essais 2 et 3 | même montée ; le tableau de la série se remplit |
| fin | « Série de 3 essais · Terminée », point de rupture consolidé, bouton **Rapport de la série (PDF)** |

À montrer :

- pendant la pause, lancer un autre scénario : refus « Une série d'essais de stress est en pause entre deux essais : le serveur lui reste réservé » ;
- le scénario ne se modifie pas pendant la série ;
- **Annuler la série** arrête l'essai en cours ou la pause (variante, à faire sur une autre série) ; « Annuler » sur un essai demande confirmation et interrompt aussi la série ;
- en quittant le suivi en direct, le panneau en bas de l'écran suit la série : essai en cours, pause avec compte à rebours, puis une seule fenêtre de résultat à la fin, avec le point de rupture consolidé ;
- dans **Exécutions**, chaque essai porte le badge « Essai n » ; **Comparer** deux essais donne le même résultat consolidé ;
- le **PDF de la série** : verdict, moyenne, minimum, maximum, écart, précision, tableau des essais et méthode.

Mesure de référence de ce guide (une série de 3 essais, capacité 50 req/s, +1 req/s par seconde) : les 3 essais rompent **vers 63 req/s offertes** (33 à 35 utilisateurs virtuels), à 1 min 40 s, critère « temps de réponse (P95) », P95 942 ms pour une référence de 308 ms. Résultat : « **Point de rupture confirmé à 63 req/s sur les 3 essais** (même valeur à chaque essai, précision ± 5 req/s) ».

À dire à l'encadrant :

- le début de la rupture tombe au début d'une fenêtre de 5 s : à +1 req/s par seconde, les valeurs vont par paliers de 5 req/s ;
- trois essais identiques montrent que le point de rupture est **reproductible**, mais pas plus précis que ± 5 req/s ;
- ce n'est pas un intervalle de confiance statistique : la règle est « au moins 2 essais, tous en rupture, écart (max − min) / moyenne ≤ 20 % ».

## Fin de la démo

```powershell
# banking-test-api : revenir au comportement par défaut
Remove-Item Env:CAPACITY_RPS; Remove-Item Env:ERROR_RATE; npm start
```

| Symptôme | Cause probable |
|---|---|
| « Échouée » avec « Baseline impossible » | la cible ne répond pas à 2 req/s pendant la mesure de référence (arrêtée, URL ou jeton faux) |
| « Réussie », aucune rupture, alors qu'une rupture était attendue | banking-test-api lancé sans `CAPACITY_RPS` |
| Lancement refusé (429) | une autre exécution tourne encore : attendre sa fin |
| « Annulée — non concluant » | LoadPilot a saturé avant la cible : fermer les applications gourmandes du poste, ou baisser `CAPACITY_RPS` |
| Série « Interrompue » | un essai n'a pas abouti (raison sous « Série de 3 essais ») : les essais terminés restent dans le consolidé |
