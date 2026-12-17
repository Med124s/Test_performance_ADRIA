# Guide de démonstration — mode Session (connexion par cookie)

Démonstration guidée, à dérouler dans LoadPilot : une application authentifiée par **cookie de session**, où chaque utilisateur virtuel se connecte avec ses propres identifiants, garde sa session, se reconnecte quand elle expire et, en variante, envoie un jeton CSRF à la connexion, comme l'exige un formulaire Spring Security.

- **Partie A** : préparer la cible (banking-test-api) et le fichier d'identifiants.
- **Partie B** : créer l'application en mode Session et la tester.
- **Partie C** : créer le scénario, le tester, le lancer, lire les connexions dans le rapport.
- **Partie D** : sessions courtes : la reconnexion après expiration.
- **Partie E** : connexion protégée par CSRF.
- **Partie F** : règles à connaître et messages d'erreur.

Durée : environ 30 minutes. Toutes les données sont fictives.

## Prérequis

| Composant | Commande | Vérification |
|---|---|---|
| PostgreSQL, Keycloak | `docker compose up -d postgres keycloak` | conteneurs `loadpilot-db` et `keycloak` démarrés |
| Backend LoadPilot (version avec le mode Session) | `cd backend; .\start.ps1` | journal : « Started BackendApplication » (applique les changelogs 049 et 050) |
| Frontend | `cd perftest-frontend; npm run dev` | http://localhost:3000 |

- Compte LoadPilot : **Testeur** ou **Super administrateur**.
- Fichier d'identifiants : `docs/samples/users-login.csv` (les 20 agents, `username,password`).
- Le scénario fait des versements : remettre les données à zéro après la démo (`POST /api/reset`, voir le README de banking-test-api), **jamais** dans un scénario.

---

## Partie A — La cible

```powershell
cd banking-test-api
Remove-Item Env:SESSION_TTL_SECONDS, Env:SESSION_EXPIRED, Env:CSRF_LOGIN, Env:CSRF_MODE, Env:CSRF_MAX_USES -ErrorAction SilentlyContinue
$env:ERROR_RATE = '0'; npm start
```

Le démarrage affiche : « Sessions (POST /session/login) : 1800 s depuis la connexion (SESSION_TTL_SECONDS), session expirée → 401 (SESSION_EXPIRED) ».

Ce que fait la cible, comme une application Spring Security à formulaire :

- `GET /session/login` : la page de connexion (formulaire HTML) ;
- `POST /session/login` en formulaire : `302` vers `/session/home` et cookie `BANK_SESSION` si la connexion réussit, `302` vers `/session/login?error` sinon ;
- le cookie `BANK_SESSION` est accepté par toutes les routes protégées (`/api/*`).

À montrer dans un navigateur : http://localhost:8888/session/login, puis connexion `agent001` / `test123` → page « Bienvenue, agent AG001 ».

## Partie B — L'application en mode Session

**Applications > Ajouter une application** :

| Champ | Valeur |
|---|---|
| Nom | `Démo session` |
| URL | `http://localhost:8888` |
| Authentification | **Session** |
| Endpoint de connexion | `/session/login` (« Appel réel : POST http://localhost:8888/session/login ») |
| Envoyer les identifiants en | **Formulaire** |
| Champs du formulaire (JSON) | `{"username": "agent001", "password": "test123"}` pour l'instant |
| Cookie de session | `BANK_SESSION` |
| Page de connexion | vide (= l'endpoint de connexion) |
| Endpoint de vérification | `/api/auth/verify` |
| Se reconnecter à chaque itération | décoché |

À montrer :

- ✔ l'aide sous le champ : « Envoyés comme un formulaire : username=…&password=… » ;
- ✔ l'aperçu : « Ajouté à chaque requête : Cookie: <cookies de session de chaque utilisateur virtuel, dont BANK_SESSION> » ;
- ✔ un objet imbriqué (`{"user": {"name": "a"}}`) est refusé : « Pour un formulaire, indiquez un objet JSON aux valeurs simples… ».

**Enregistrer et tester** : ✔ « Session ouverte et acceptée par /api/auth/verify (HTTP 200). »

Variantes du test de connexion :

- mot de passe faux → « Connexion refusée : redirection vers la page de connexion /session/login (identifiants refusés ?). » ;
- cookie de session `JSESSIONID` → « Cookie de session « JSESSIONID » non posé par la connexion (HTTP 302). ».

Remettre ensuite les bonnes valeurs. Puis remplacer les identifiants par des variables, pour que **chaque utilisateur virtuel se connecte avec son propre agent** :

```json
{"username": "${username}", "password": "${password}"}
```

**Enregistrer et tester** : le test de connexion n'a pas de CSV, il échoue en le disant (« Connexion impossible à tester : variable ${username} introuvable… Des identifiants qui dépendent du scénario se testent avec « Tester » sur un scénario. ») et l'application passe en « Échec ». C'est attendu : le lancement n'en dépend pas, et « Tester » sur le scénario (partie C) vérifie la connexion avec le CSV.

## Partie C — Scénario, test, exécution

**Scénarios > Nouveau scénario**, application `Démo session`.

| # | Étape | Méthode et route | Corps | Validation |
|---|---|---|---|---|
| 1 | Solde | `GET /api/account/balance` | — | code `200` |
| 2 | Historique | `GET /api/agent/history` | — | code `200` |
| 3 | Versement | `POST /api/deposits` | `Content-Type: application/json` · `{"account": "ACC001", "amount": 10}` | code `201` |

Aucune étape de connexion : c'est l'application qui s'en charge.

- **Données CSV** : `docs/samples/users-login.csv`, distribution **Une ligne par utilisateur virtuel**.
- **Tester** : ✔ « Session ouverte : connexion via POST /session/login (cookies de session renvoyés automatiquement à chaque requête). », puis les 3 étapes vertes (avec la 1ʳᵉ ligne du CSV, `agent001`).
- **Charge** : 3 utilisateurs virtuels, 2 itérations, montée 0 s.

**Lancer le test.** Résultat attendu : **« Réussie »**, 18 requêtes, toutes réussies.

Dans le **rapport** de l'exécution, sous les indicateurs (pas sur la page Détail) :

> Mode Session : 4 requêtes de connexion. Ces requêtes ne comptent pas dans les résultats.

- 4 = une **connexion d'essai** avant le lancement (identifiants refusés → l'exécution échoue sans rien envoyer), puis **une par utilisateur virtuel** : la session est gardée pour la 2ᵉ itération.
- Le même texte figure dans l'export **PDF** du rapport.
- Avec « Se reconnecter à chaque itération » coché : 7 connexions (1 + 3 × 2).

Chiffres mesurés avec le moteur de LoadPilot contre banking-test-api (3 agents de `users-login.csv`, un solde et un versement par itération) ; à confirmer lors de la répétition dans l'interface.

## Partie D — Sessions courtes : reconnexion après expiration

Redémarrer la cible avec des sessions de 20 s, et la redirection vers la page de connexion des sessions expirées (comme Spring Security) :

```powershell
$env:SESSION_TTL_SECONDS = '20'; $env:SESSION_EXPIRED = 'redirect'; $env:ERROR_RATE = '0'; npm start
```

Dans le scénario, mettre une pause de **5 s** après chaque étape (ou une durée de test de 2 minutes avec un think time), puis relancer.

Ce qui se passe : une requête envoyée avec une session expirée reçoit un `302` vers `/session/login`. LoadPilot reconnaît la **page de connexion**, reconnecte l'utilisateur virtuel et **rejoue l'étape une fois** : elle réussit, et rien n'apparaît en erreur.

Dans le rapport : « Mode Session : N requêtes de connexion ; M reconnexions après une session expirée. ».

Mesure avec le moteur (sessions de 2 s, pause de 0,7 s par étape, 3 utilisateurs virtuels, 3 itérations) : 10 connexions, **6 reconnexions**, aucune étape en échec.

Sans redirection (`SESSION_EXPIRED` non défini), l'expiration se manifeste par un `401` : même reconnexion, même résultat.

## Partie E — Connexion protégée par CSRF

Un formulaire Spring Security exige par défaut un jeton CSRF **dès la connexion**, puis en change à la connexion.

```powershell
Remove-Item Env:SESSION_TTL_SECONDS, Env:SESSION_EXPIRED, Env:CSRF_MAX_USES -ErrorAction SilentlyContinue
$env:CSRF_MODE = 'session'; $env:CSRF_LOGIN = '1'; $env:ERROR_RATE = '0'; npm start
```

Le démarrage affiche « …, connexion protégée par CSRF (CSRF_LOGIN) ».

1. **Sans changer l'application**, relancer le scénario : **« Échouée »**, « Authentification : connexion refusée (403) sur /session/login ». La connexion d'essai a évité de lancer les utilisateurs virtuels pour rien.
2. Application, onglet Authentification, **Protection CSRF** :

| Champ | Valeur |
|---|---|
| Endpoint du jeton | `/api/csrf` |
| Lire le jeton dans | En-tête de réponse `X-CSRF-Token` |
| Envoyer dans l'en-tête | `X-CSRF-Token` |
| Requêtes concernées | Écritures |
| Portée du jeton | Par utilisateur virtuel (seule portée proposée en mode Session) |
| **Envoyer aussi le jeton à la connexion** | coché (case proposée en mode Session seulement) |

3. ✔ L'aperçu se termine par « , connexion comprise (jeton récupéré juste avant) ». La portée « Partagée » n'est pas proposée : « La portée partagée n'est proposée qu'avec la Connexion auto ou OAuth2. ».
4. Enregistrer, puis **Tester** le scénario : ✔ « Session ouverte… », les 3 étapes vertes, versement compris.
5. Relancer : **« Réussie »**. Le rapport affiche les deux mentions :
   - « Protection CSRF : 10 requêtes de récupération du jeton… » : une avant chaque connexion (4), puis une par itération et par utilisateur virtuel pour le versement (6). Le jeton de la connexion n'est **jamais réutilisé** : la cible le change à la connexion, et le réutiliser donnerait un 403 ;
   - « Mode Session : 4 requêtes de connexion. ».

Mesure avec le moteur : 4 connexions, 10 récupérations du jeton, aucune erreur.

Si l'endpoint du jeton exigeait d'être déjà connecté, la connexion échouerait sans être envoyée : « jeton CSRF de la connexion non obtenu (jeton CSRF : GET /api/csrf a répondu HTTP 401 (attendu 2xx)) ».

## Partie F — Règles à connaître

| Situation | Comportement |
|---|---|
| Identifiants refusés au lancement | Connexion d'essai (1ʳᵉ ligne du CSV) refusée : « Échouée », aucun résultat |
| Connexion refusée pendant le test | L'étape échoue (« Connexion de l'utilisateur virtuel impossible : … »), l'utilisateur virtuel réessaie à l'itération suivante, au plus une fois toutes les 5 s |
| Session expirée (401 ou redirection vers la page de connexion) | Reconnexion, puis l'étape est rejouée une fois ; toujours redirigée ensuite : « Session expirée : redirection vers la page de connexion » |
| Étape de déconnexion | À éviter dans un scénario en mode Session : l'assistant suit toujours les redirections, et une déconnexion renvoyée vers la page de connexion est prise pour une expiration (reconnexion, puis échec). Seule une étape qui attend un `302` **sans suivre les redirections** (réglable par l'API uniquement) est épargnée |
| Cookies | Ceux posés par la connexion sont gardés d'une itération à l'autre (avec leur dernière valeur) ; les autres sont oubliés à chaque itération |
| Mode stress | Autorisé : les connexions des nouveaux utilisateurs virtuels s'ajoutent au débit offert, ce que le rapport signale |
| Connexion auto | Inchangée : une seule connexion, un jeton partagé par tous les utilisateurs virtuels |

Après la démo : `Invoke-RestMethod -Method Post http://localhost:8888/api/reset` (efface les versements) et retour aux réglages par défaut de la cible :

```powershell
Remove-Item Env:SESSION_TTL_SECONDS, Env:SESSION_EXPIRED, Env:CSRF_LOGIN, Env:CSRF_MODE, Env:ERROR_RATE -ErrorAction SilentlyContinue; npm start
```
