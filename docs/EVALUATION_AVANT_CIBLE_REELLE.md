# LoadPilot — Évaluation avant un premier test sur une application réelle

*État au 01/01/2027. Document rédigé pour la société, en préparation d'un premier test de LoadPilot sur une application cible fournie par l'entreprise.*

---

## En bref

- **LoadPilot est utilisable pour un premier test réel**, à condition de commencer par le mode **Charge configurée**, avec des limites basses, sur un environnement hors production et avec l'accord écrit du propriétaire de l'application.
- **Le mode Point de rupture n'est pas encore fiable dans tous les cas.** Sur des cibles simulées, il a donné un faux « Réussie » alors que 79,5 % des requêtes échouaient, et il situe la rupture 19 à 26 % trop haut quand la cible ralentit ou sature. Les corrections (chantier V2) existent, mais **en observation seulement** : elles ne changent pas le verdict et ne sont pas encore affichées dans l'interface.
- **Tout a été validé sur une application de démonstration** (banking-test-api), dont le comportement est simulé et déterministe. Le comportement sur une application réelle, avec sa variabilité, **n'a jamais été mesuré**. Le premier test réel est donc aussi un test de LoadPilot lui-même.
- **Le principal blocage probable est l'authentification.** Si l'application exige un SSO interactif ou une double authentification, LoadPilot ne pourra tester que les routes publiques, sauf si l'entreprise fournit un compte technique adapté.

---

## 1. Limites actuelles

### 1.1 Fiabilité des mesures et de la détection

| Limite | Conséquence concrète | Gravité pour un test réel |
|---|---|---|
| **Le Point de rupture (V1) ignore les erreurs HTTP 500** | Une cible qui répond 500 rapidement obtient « Réussie ». Mesuré : 79,5 % d'erreurs, statut « Réussie — au moins 500 req/s » | **Élevée** : un résultat « Réussie » ne doit jamais être lu sans regarder le taux d'erreurs |
| **Détection tardive** (seuil : temps de réponse × 3) | Rupture rapportée 26 % au-dessus de la capacité réelle quand la cible ralentit, 19 % quand elle sature | Élevée : la capacité annoncée est optimiste |
| **Pas de détection de plateau dans le verdict** | Une cible qui plafonne (file d'attente) n'est pas reconnue comme saturée | Moyenne : le critère existe en V2, en observation seulement |
| **Le « débit obtenu » compte les erreurs et les refus (429)** | Affichage de 99,8 % de débit obtenu alors que 7 % des requêtes étaient refusées | Moyenne : lecture trompeuse du rapport |
| **Requêtes de connexion et de jetons non comptées** (mode Session, CSRF) | La charge réelle sur la cible est plus haute que celle affichée ; dans un essai, LoadPilot n'a lancé que 74 % de la charge prévue, parce que ses utilisateurs virtuels étaient bloqués par des connexions | **Élevée en mode Session** : le niveau rapporté peut être faux dans les deux sens |
| **Précision** | ± 5 × la vitesse de montée ; confirmation au plus tôt 15 s après le début du problème ; percentile P95 approché à environ 15 % | Faible, si elle est connue |
| **Validation sur cibles simulées seulement** | Seuils et critères jamais confrontés à une application réelle, avec sa variabilité (caches froids, ramasse-miettes, autres utilisateurs) | **Élevée** : risque de fausses alertes ou de détections manquées inconnu |
| **Preuves des essais de référence** | Les exécutions de référence R1 à R8 ont été effacées de la base le 28/12/2026 ; seules les valeurs consignées dans la documentation subsistent | Faible pour le test, mais gênant pour la traçabilité |
| **Corrections V2 non décisionnelles et invisibles** | Critère d'erreurs, fidélité d'injection, saturation et capacité soutenable ne sont lisibles que par l'API, avec des seuils provisoires | Moyenne : l'information existe, mais il faut aller la chercher |

### 1.2 Limites de l'injecteur (la machine qui fait tourner LoadPilot)

- **Un seul injecteur.** Toute la charge part d'une seule machine. Si cette machine (processeur, réseau, VPN, proxy) sature avant la cible, le test mesure LoadPilot et non l'application. L'indicateur de fidélité d'injection le détecte, mais seulement par l'API.
- **Mise en veille.** Sur un portable, la mise en veille fige LoadPilot en plein test : les mesures sont fausses. Le backend a déjà été retrouvé arrêté après plusieurs mises en veille, le 01/01/2027. Un test réel doit tourner sur une machine qui ne se met pas en veille.
- **Plafonds par défaut** : 200 utilisateurs virtuels par test, 500 au total, 500 req/s, 1 h. Un seul test Point de rupture à la fois sur le serveur.
- **Niveau API seulement.** LoadPilot envoie des requêtes HTTP/1.1. Il n'exécute ni JavaScript ni rendu de page, ne charge pas les ressources statiques et ne gère pas HTTP/2. Il mesure les API et les pages serveur, pas l'expérience d'un navigateur.
- **Délai d'attente par défaut : 10 s.** Au-delà, une requête compte comme un refus.
- **Latence mesurée côté LoadPilot.** Elle inclut le réseau entre l'injecteur et la cible : à travers un VPN ou un proxy d'entreprise, une partie des temps mesurés vient du chemin réseau.

### 1.3 Sécurité

| Limite | Risque |
|---|---|
| **Aucune liste blanche des cibles** | Tout utilisateur qui a le droit de lancer un test peut envoyer de la charge vers n'importe quelle adresse accessible depuis le serveur, réseau interne compris. La seule protection est organisationnelle |
| **Pas de séparation par organisation** | Tout utilisateur connecté voit toutes les applications, scénarios et résultats |
| **Détail des requêtes conservé 30 jours** | En-têtes et corps des requêtes et réponses (limités à 10 Ko) sont stockés. Les secrets connus sont masqués, mais un corps de réponse peut contenir des **données personnelles** de l'application testée (RGPD) |
| **Keycloak en mode développement** | Base interne non adaptée à une exploitation durable ; la migration vers PostgreSQL est validée mais pas faite |
| **Profil de production non validé** | HTTPS, sauvegardes et procédure de mise à jour ne sont pas fournis par LoadPilot ; ils relèvent de l'hébergement |
| **Clé de chiffrement des secrets** | Les secrets des applications testées sont chiffrés (AES-GCM). Si la clé est perdue, tous ces secrets sont irrécupérables et doivent être ressaisis |

### 1.4 Authentification des cibles

| Supporté | Non supporté |
|---|---|
| Aucune authentification ; jeton Bearer fixe ; clé d'API ; Basic | **SSO interactif** (OAuth2 Authorization Code, SAML) |
| Connexion automatique (jeton obtenu par un appel de connexion) | **Double authentification (MFA)**, captcha |
| Session par cookies, avec ou sans jeton CSRF | Flux OAuth2 Password et `refresh_token` |
| OAuth2 Client Credentials | Authentification du client OAuth2 par JWT ou certificat |
| | Jeton CSRF dans un champ de formulaire |
| | NTLM ou Kerberos (vers la cible comme vers le proxy) |

- Un **jeton Bearer fixe** n'est jamais renouvelé : s'il expire pendant le test, toutes les requêtes suivantes échouent en 401.
- En **mode Session**, chaque utilisateur virtuel se connecte. Cent utilisateurs virtuels font donc cent connexions, qui peuvent déclencher un **verrouillage du compte** ou une limitation des connexions côté application.

### 1.5 Réseau

- **Proxy** : réglable par application (hériter du serveur, aucun, ou proxy dédié), avec authentification **Basic seulement**. Un proxy d'entreprise en NTLM ou Kerberos bloquera LoadPilot.
- **TLS** : une autorité de certification interne et un certificat client (mTLS) se configurent au démarrage du serveur. Il n'existe pas d'option pour ignorer les certificats. C'est voulu, mais une application au certificat interne ne répondra pas tant que l'autorité n'est pas déclarée.

### 1.6 Exploitation et qualité

- Un seul serveur backend, sans haute disponibilité : un redémarrage interrompt le test en cours.
- 1 437 tests backend et 594 tests frontend passent au vert. Un test de planification reste fragile (un échec isolé, lié à l'ordre d'exécution), sans effet sur les tests de charge.
- Les intégrations externes sont une page d'information, pas une fonctionnalité.

---

## 2. Indispensable avant de tester une application réelle

### 2.1 Précautions obligatoires (non négociables)

1. **Accord écrit du propriétaire de l'application**, et des équipes exploitation et sécurité si elles sont distinctes. L'accord précise :
   - les URL et routes autorisées ;
   - la plage horaire ;
   - le débit maximal et la durée maximale ;
   - les contacts joignables pendant le test ;
   - la procédure d'arrêt.
2. **Jamais en production.** Utiliser un environnement de recette ou de préproduction **isolé**. Vérifier qu'il ne partage pas une base de données, une file de messages ou un service tiers avec la production ou avec d'autres équipes.
3. **Prévenir les équipes réseau et sécurité.** Un test de charge ressemble à une attaque : pare-feu applicatif, anti-DDoS ou détection d'intrusion peuvent bloquer l'adresse de l'injecteur, ou déclencher une alerte de sécurité. Faire autoriser cette adresse à l'avance.
4. **Commencer par une route en lecture seule** : consultation, recherche, liste. Pas de création, de paiement ni d'envoi.
5. **Recenser les effets de bord** avant toute route en écriture :
   - e-mails ou SMS réellement envoyés ;
   - appels à des services payants ou tiers ;
   - données créées en masse ;
   - journaux qui remplissent le disque.
   Prévoir aussi le nettoyage après le test.
6. **Test léger avant tout Point de rupture** (voir section 5).

### 2.2 Réglages à faire dans LoadPilot avant le premier test

- **Limites applicatives basses** (Paramètres > Système) : utilisateurs virtuels, débit cible et durée au niveau convenu avec le propriétaire. **C'est la seule barrière qui arrête un Point de rupture** : sans rupture détectée, il monte jusqu'à ces limites.
- **Détail des requêtes** : aucun, ou échecs seulement. Pas d'échantillon de réponses si l'application manipule des données personnelles.
- **Données de test** : comptes et jeux de données de test fournis par l'entreprise, jamais de données réelles dans les fichiers CSV.
- **Accès à LoadPilot** restreint aux personnes du projet, puisqu'il n'y a ni séparation par organisation ni liste blanche des cibles.

### 2.3 Réseau et TLS à vérifier

- Le serveur LoadPilot doit joindre la cible : proxy nécessaire ou non, proxy en Basic et non NTLM ou Kerberos, résolution DNS.
- Certificat de la cible : si l'autorité est interne, la déclarer au démarrage du serveur. Si la cible exige un certificat client, le fournir.
- Utiliser **Tester la connexion**, puis **une seule requête**, avant tout test de charge.
- Mesurer la latence depuis l'injecteur au calme, pour connaître ce qui vient du réseau.

### 2.4 Authentification à obtenir de l'entreprise

- Un **compte technique dédié** au test, sans double authentification, ou un client OAuth2 Client Credentials, ou un jeton de durée suffisante.
- La **politique de verrouillage** du compte et les limites de connexion, surtout en mode Session.
- La **durée de vie des jetons**. Un jeton fixe qui expire pendant le test fausse tout le résultat.

### 2.5 Limites techniques qui peuvent fausser ou endommager un test réel

| Situation | Effet | Parade |
|---|---|---|
| Point de rupture sans limite basse | Montée jusqu'à 500 req/s si la cible tient, charge non convenue | Limites applicatives fixées au maximum convenu |
| Cible qui répond 500 rapidement | Faux « Réussie » | Lire le taux d'erreurs du rapport, et l'observation d'erreurs V2 (API) |
| Injecteur sur un portable, en Wi-Fi ou en VPN | Mesure de LoadPilot ou du réseau, pas de la cible | Machine fixe, filaire, sans mise en veille ; vérifier la fidélité d'injection (API) |
| Injecteur sur la même machine que la cible | Les deux se disputent le processeur | Machines séparées |
| Mode Session avec beaucoup d'utilisateurs virtuels | Vagues de connexions, verrouillage de compte, niveau rapporté faux | Préférer un jeton ; sinon peu d'utilisateurs virtuels et un compte sans verrouillage |
| Routes en écriture | Données, e-mails ou paiements créés en masse | Lecture seule d'abord ; effets de bord recensés |
| Environnement partagé | Impact sur d'autres équipes ; mesures perturbées par leur activité | Créneau réservé, équipes prévenues |

---

## 3. Ce qui n'est pas important pour ce premier test

On peut laisser de côté, sans risque pour le test :

- **Intégrations externes**, notifications, planification des exécutions.
- **Finitions de l'interface**, exports, comparaisons avancées, percentile P99.
- **Montée en échelle** (injecteurs répartis, plusieurs serveurs) : un premier test réel restera à faible charge.
- **Phases avancées du chantier V2** : affinage par paliers, nouveaux rapports, passage de la V2 en décisionnel, étude des dérives lentes.
- **Flux d'authentification supplémentaires**, sauf si l'application cible en a besoin (à vérifier d'abord, voir 2.4).
- **Séparation par organisation**, si l'accès à LoadPilot reste limité à l'équipe du projet.
- **Migration de Keycloak vers PostgreSQL** : pas bloquante pour un test ponctuel sur une machine maîtrisée, mais nécessaire avant toute exploitation durable.
- Nettoyage technique (ancienne table inutilisée) et test de planification fragile.

---

## 4. Axes d'évolution réalistes, par priorité

Compte tenu du temps restant de stage, classés par rapport entre utilité pour l'entreprise et effort.

### Priorité 1 — court terme, forte valeur

1. **Avertissement visible sur le taux d'erreurs** dans le résultat du Point de rupture. Il corrige le faux « Réussie » dans ce que l'utilisateur lit, sans changer le verdict V1. Effort faible.
2. **Afficher les observations V2 déjà calculées** dans le rapport (erreurs, fidélité d'injection, saturation, capacité soutenable), en lecture seule et marquées « expérimentales ». Effort moyen, valeur élevée : elles disent si LoadPilot a vraiment appliqué la charge.
3. **Liste blanche des hôtes cibles**, réglée par le Super administrateur. Effort faible, et elle supprime le risque de sécurité le plus net.
4. **Recueillir les historiques des premiers tests réels** pour recalibrer les seuils provisoires de la V2. C'est la seule façon de savoir si ces critères tiennent sur une vraie application.

### Priorité 2 — si le temps le permet

5. Compter les requêtes de connexion et de jetons dans le niveau de charge rapporté, et limiter les vagues de connexions en mode Session.
6. Migration de Keycloak vers PostgreSQL et validation du profil de production, si LoadPilot doit rester en service après le stage.
7. Flux d'authentification demandés par l'application cible réelle, et seulement ceux-là.

### Priorité 3 — après le stage

8. Passage de la V2 en mode décisionnel (phases P5 et suivantes), affinage par paliers.
9. Injecteurs répartis, séparation par organisation, intégrations externes.

---

## 5. Recommandations pour ce premier test réel

### Par quoi commencer

**Mode recommandé en premier : Charge configurée.** La charge y est bornée et prévisible, facile à faire accepter par le propriétaire, et elle répond à la question la plus utile : *l'application tient-elle la charge attendue ?* Le Point de rupture, lui, pousse par construction jusqu'à ce que quelque chose cède. Il ne vient qu'après.

Progression proposée :

1. **Vérification (1 utilisateur virtuel, 1 itération)** sur une route en lecture :
   - authentification, proxy, TLS ;
   - codes de réponse et vérifications ;
   - latence au calme.
2. **Charge légère** : 5 utilisateurs virtuels pendant 5 min, avec un temps de réflexion réaliste. On regarde la cible avec son propriétaire : processeur, mémoire, erreurs dans les journaux.
3. **Charge attendue** : le niveau de la production, d'après les chiffres de trafic fournis par l'entreprise, pendant 15 à 30 min. C'est le résultat le plus directement exploitable.
4. **Seulement ensuite, un Point de rupture**, et seulement si le propriétaire l'accepte explicitement :
   - en préproduction, sur une route en lecture ;
   - limites applicatives fixées au maximum convenu ;
   - vitesse de montée par défaut (1 req/s par seconde) ;
   - un seul essai d'abord, puis éventuellement une série de 3 pour confirmer.
   Éviter le mode Session pour ce premier Point de rupture si un jeton est possible.

### Risques à surveiller pendant le test

- **Côté cible** : erreurs 5xx, temps de réponse, processeur et mémoire, files d'attente, disque des journaux, effets de bord.
- **Côté sécurité** : réponses 403 ou 429 en masse (pare-feu applicatif ou limitation), comptes verrouillés.
- **Côté LoadPilot** : processeur de l'injecteur, mise en veille, et écart entre charge prévue et charge lancée (fidélité d'injection, lisible par l'API).
- **Arrêt** : une personne prête à annuler l'exécution, avec des critères d'arrêt convenus à l'avance (par exemple un taux d'erreurs ou un temps de réponse à ne pas dépasser).

### Comment lire les résultats

- Ne jamais s'arrêter au statut : lire le **taux et la répartition des erreurs** dans le rapport.
- Pour un Point de rupture, considérer la valeur annoncée comme **une borne haute optimiste**, pas comme la capacité soutenable.
- Consulter les observations V2 par l'API, en particulier la fidélité d'injection : elle dit si la charge annoncée a réellement été envoyée.
- Garder le rapport PDF et l'historique de chaque test. Ce sont aussi les données qui manquent pour valider LoadPilot sur une application réelle.
