# banking-test-api

Serveur HTTP de démonstration (Node.js / Express) servant de **cible de test** pour LoadPilot. Il n'est pas nécessaire en production.

```powershell
cd banking-test-api
npm install   # une seule fois
npm start     # http://localhost:8888
```

Le port peut être changé avec la variable d'environnement `PORT`.

### Monitoring CPU / RAM

`GET /metrics` expose les métriques Prometheus du processus Node (bibliothèque `prom-client`). Dans LoadPilot, l'application
« Banking » est configurée avec **Monitoring : Prometheus**, URL `http://localhost:8888/metrics` : pendant une exécution,
LoadPilot y lit le CPU et la RAM **de ce serveur** (pas de la machine entière) toutes les 5 secondes.
Après une mise à jour, relancez `npm install` puis `npm start`.

La latence est simulée : 100 à 300 ms, et 400 à 900 ms pour le virement international (contrôles de conformité et réseau interbancaire simulés, voir `latencyConfig.routes`). Le paramètre `?latency=<ms>` la remplace sur n'importe quelle route. En plus, 7 % d'erreurs 409/500 aléatoires sont injectées sur les requêtes d'écriture valides (voir `src/config.js`) : quelques échecs pendant un test de charge sont donc normaux.

### Régler les erreurs aléatoires

| Variable | Rôle | Défaut |
|---|---|---|
| `ERROR_RATE` | Taux total d'erreurs aléatoires, réparti 5/7 en 409 et 2/7 en 500 | `0.07` |
| `CONFLICT_RATE` | Taux de 409 seul (prioritaire) | 5 % |
| `SERVER_ERROR_RATE` | Taux de 500 seul (prioritaire) | 2 % |
| `ERROR_RATE_READS` | `1` : mêmes taux aussi sur les lectures `GET /api/account/balance` et `GET /api/agent/history`, après l'authentification (un 401 reste déterministe) | désactivé |

Une valeur s'écrit `0.07`, `7` ou `7%`. Le taux appliqué est affiché au démarrage.

`ERROR_RATE_READS` sert à l'essai de référence R6 du mode stress : un bruit d'erreurs sur une route lue, sans créer de données de démo. Désactivé, les lectures répondent exactement comme avant. Activé, les erreurs envoyées sont comptées dans `/metrics` (`banking_simulated_read_errors_total`, par route et par statut) et le message d'erreur cite `ERROR_RATE_READS`.

```powershell
# Démo sans aucune erreur aléatoire
$env:ERROR_RATE = '0'; npm start

# Démo avec plus d'erreurs (20 %)
$env:ERROR_RATE = '20'; npm start

# Essai R6 : capacité 50 req/s, 7 % d'erreurs aussi sur les lectures
$env:CAPACITY_RPS = '50'; $env:ERROR_RATE = '7'; $env:ERROR_RATE_READS = '1'; npm start

# Revenir au comportement par défaut
Remove-Item Env:ERROR_RATE, Env:ERROR_RATE_READS, Env:CAPACITY_RPS -ErrorAction SilentlyContinue; npm start
```

Les erreurs 400 (validation) et 401 (authentification) ne sont pas concernées : elles restent déterministes.

### Capacité simulée (démo du mode stress)

Sans réglage, cette API tient bien plus que les plafonds de LoadPilot : un test en mode « Point de rupture » se termine alors par « Aucune rupture ». Pour montrer une limite, choisissez un modèle de capacité. Ce sont des cibles témoins : LoadPilot ne lit jamais ces variables, il doit retrouver la limite par ses seules mesures HTTP.

| Variable | Rôle | Défaut |
|---|---|---|
| `CAPACITY_MODEL` | Comportement au-delà de la capacité (voir le tableau suivant) | `delay` si `CAPACITY_RPS` est défini, sinon désactivée |
| `CAPACITY_RPS` | Modèles `delay`, `errors`, `ratelimit` : requêtes par seconde tenues sans effet | non défini = désactivée |
| `MAX_CONCURRENCY` | Modèle `queue` : requêtes traitées en même temps (entier ≥ 1) | obligatoire pour `queue` |
| `MAX_QUEUE` | Modèle `queue` : places d'attente (entier ≥ 0 ; 0 = `503` dès que tout est occupé) | 100 |

| Modèle | Au-delà de la capacité | Ce qu'il permet de vérifier |
|---|---|---|
| `delay` | Chaque requête attend 200 ms de plus par tranche de 10 % de dépassement (+1 s à 150 %) ; au-delà du double, `503` immédiate | Une application qui ralentit sans erreur (comportement historique) |
| `errors` | `500` immédiate pour les requêtes en trop, sans ralentir les autres | Une application qui échoue vite : la latence ne bouge pas, le débit réussi plafonne |
| `ratelimit` | `429` immédiate avec `Retry-After: 1` pour les requêtes en trop | Une limitation de débit, à distinguer d'une saturation |
| `queue` | `MAX_CONCURRENCY` traitements simultanés, les autres attendent dans l'ordre d'arrivée, `503` quand la file est pleine | Une vraie saturation : la capacité n'est pas réglée, elle découle de `MAX_CONCURRENCY` / latence moyenne (20 / 0,2 s ≈ 100 req/s sur `/api/account/balance`) |

Pour `errors` et `ratelimit`, la capacité porte sur les requêtes **acceptées** dans la dernière seconde : le débit des réponses réussies plafonne exactement à `CAPACITY_RPS`. Un modèle inconnu est ignoré, et un modèle sans sa variable obligatoire désactive la simulation, avec un avertissement au démarrage. `/health`, `/metrics` et les routes de remise à zéro ne sont jamais concernés. Le modèle appliqué est affiché au démarrage.

```powershell
# Démo du point de rupture : capacité de 50 req/s, sans erreur aléatoire
$env:CAPACITY_RPS = '50'; $env:ERROR_RATE = '0'; npm start

# Vraie saturation : 20 traitements simultanés, file de 100 places
$env:CAPACITY_MODEL = 'queue'; $env:MAX_CONCURRENCY = '20'; $env:ERROR_RATE = '0'; npm start

# Échecs rapides (500) au-delà de 60 req/s
$env:CAPACITY_MODEL = 'errors'; $env:CAPACITY_RPS = '60'; $env:ERROR_RATE = '0'; npm start

# Revenir au comportement par défaut
Remove-Item Env:CAPACITY_MODEL, Env:CAPACITY_RPS, Env:MAX_CONCURRENCY, Env:MAX_QUEUE, Env:ERROR_RATE -ErrorAction SilentlyContinue; npm start
```

Avec `delay` à 50 req/s et un scénario d'une étape en lecture, LoadPilot a détecté la rupture vers 63 req/s offertes, environ 2 minutes après le lancement (guide : `docs/demo/GUIDE_DEMO_STRESS.md`).

#### Sonde de capacité (vérité terrain)

`npm run probe` mesure une cible témoin **hors de LoadPilot**, par paliers tenus et en boucle ouverte (les requêtes partent à rythme fixe, sans limite d'utilisateurs). Elle sert à savoir ce que LoadPilot devrait retrouver ; LoadPilot ne lit jamais ses résultats.

```powershell
npm run probe -- --url http://localhost:8888/api/account/balance --header "Authorization: Bearer TEST-TOKEN-123" --rates 2,60,90,100,110 --seconds 10 [--settle 3] [--pause 4] [--timeout 10000] [--json resultats.json]
```

Par palier : débit envoyé, débit réussi, P50/P95/P99, requêtes en vol au plus, statuts. Un avertissement signale un palier où la sonde elle-même n'a pas tenu le rythme. Les mesures de référence sont dans `docs/conception/REFERENCES_POINT_DE_RUPTURE_V2.md`.

#### Tests

```powershell
npm test   # modèles de capacité et erreurs sur les lectures : configuration, décisions, serveur HTTP local
```

### Protection CSRF simulée (démo de la protection CSRF de LoadPilot)

Désactivée par défaut : les scénarios existants ne changent pas. Activée, `GET /api/csrf` donne le jeton (en-tête `X-CSRF-Token` et JSON `{"token": …}`), et les écritures `/api/*` (POST, PUT, PATCH, DELETE) l'exigent, sinon `403` avec la raison. La connexion (`/api/auth/login`) et les remises à zéro ne sont pas concernées ; un appelant non authentifié reçoit d'abord le `401` de la route.

| Variable | Rôle | Défaut |
|---|---|---|
| `CSRF_MODE` | `session` : jeton lié au cookie `CSRF_SESSION` (portée « par utilisateur virtuel ») ; `login` : jeton lié à la connexion, `GET /api/csrf` authentifié (portée « partagée » possible) ; `double-submit` : cookie `XSRF-TOKEN` à recopier dans l'en-tête `X-XSRF-TOKEN` | `off` |
| `CSRF_MAX_USES` | Modes `session` et `login` : écritures acceptées par jeton, puis `403` jusqu'au prochain `GET /api/csrf` (montre le renouvellement après un 403) | non défini = illimité |

Le mode appliqué est affiché au démarrage. Réglages côté LoadPilot (application, onglet Authentification, « Protection CSRF ») :

| `CSRF_MODE` | Endpoint | Jeton lu dans | En-tête d'envoi | Portée |
|---|---|---|---|---|
| `session` | `/api/csrf` | En-tête `X-CSRF-Token` (ou JSON `$.token`) | `X-CSRF-Token` | Par utilisateur virtuel |
| `login` | `/api/csrf` | En-tête `X-CSRF-Token` (ou JSON `$.token`) | `X-CSRF-Token` | Partagée (avec la Connexion auto) ou par utilisateur virtuel |
| `double-submit` | `/api/csrf` | Cookie `XSRF-TOKEN` | `X-XSRF-TOKEN` | Par utilisateur virtuel |

```powershell
# Jeton par session, renouvelé toutes les 3 écritures, sans erreur aléatoire
$env:CSRF_MODE = 'session'; $env:CSRF_MAX_USES = '3'; $env:ERROR_RATE = '0'; npm start

# Jeton lié à la connexion (portée « partagée » possible), sans limite d'utilisations, sans erreur aléatoire
Remove-Item Env:CSRF_MAX_USES -ErrorAction SilentlyContinue; $env:CSRF_MODE = 'login'; $env:ERROR_RATE = '0'; npm start

# Revenir au comportement par défaut
Remove-Item Env:CSRF_MODE; Remove-Item Env:CSRF_MAX_USES; Remove-Item Env:ERROR_RATE; npm start
```

Une variable `$env:` reste définie dans le terminal PowerShell jusqu'à sa fermeture : un `CSRF_MAX_USES` d'une démo précédente s'applique encore au lancement suivant, d'où le `Remove-Item` explicite. Vérifier la ligne affichée au démarrage : sans limite, elle se termine par « jeton par GET /api/csrf », sans « refusé après N écriture(s) ».

Vérifié avec le moteur de LoadPilot (3 utilisateurs virtuels, 2 itérations) : en `session` avec `CSRF_MAX_USES=3` et 4 écritures par itération, 12 récupérations du jeton et 6 renouvellements après un 403, aucune erreur ; en `login` avec la portée partagée, une seule récupération pour tout le test ; sans protection côté LoadPilot, chaque écriture est refusée en 403.

### Connexion par cookie de session (démo du mode Session de LoadPilot)

Toujours disponible, sans réglage : `POST /session/login` ouvre une session et pose le cookie `BANK_SESSION` (`HttpOnly`), accepté ensuite par toutes les routes protégées (`/api/*`, `/demo/*`), comme les autres modes d'authentification.

- Identifiants en **formulaire** (`username`, `password`, `application/x-www-form-urlencoded`) : `302` vers `/session/home` si la connexion réussit, `302` vers `/session/login?error` sinon, comme un formulaire de connexion Spring Security.
- Identifiants en **JSON** (`{"username": …, "password": …}`) : `200` ou `401`.
- `GET /session/login` est la page de connexion (formulaire HTML) ; `POST /session/logout` ferme la session (`302` vers `/session/login?logout`, ou `200` en JSON).

| Variable | Rôle | Défaut |
|---|---|---|
| `SESSION_TTL_SECONDS` | Durée de vie d'une session **depuis la connexion**, même si elle sert sans arrêt (une petite valeur montre les reconnexions de LoadPilot pendant un test) | `1800` |
| `SESSION_EXPIRED` | Réponse à une requête dont le cookie de session est expiré ou inconnu : `401`, ou `redirect` = `302` vers `/session/login` (comme Spring Security). Sans aucun identifiant, la réponse reste `401` | `401` |
| `CSRF_LOGIN` | `1` : la connexion exige le jeton CSRF (en-tête `X-CSRF-Token`, obtenu sans être connecté par `GET /api/csrf`), puis le jeton change à la connexion. Suppose `CSRF_MODE=session` (avertissement au démarrage sinon) | non défini = non |

Les réglages appliqués sont affichés au démarrage (ligne « Sessions (POST /session/login) »). Démonstration guidée : `docs/demo/GUIDE_DEMO_SESSION.md`. Réglages côté LoadPilot (application, onglet Authentification, type **Session**) :

| Champ | Valeur |
|---|---|
| Endpoint de connexion | `/session/login` |
| Envoyer les identifiants en | Formulaire |
| Champs du formulaire | `{"username": "${username}", "password": "${password}"}` avec un CSV d'identifiants en « une ligne par utilisateur virtuel » (ex : `docs/samples/users-login.csv`), ou des identifiants fixes (`agent001` / `test123`) |
| Cookie de session | `BANK_SESSION` |
| Page de connexion | vide (= `/session/login`) |
| Endpoint de vérification | `/api/auth/verify` (le test de connexion exige des identifiants fixes, sans variable) |

Avec `CSRF_LOGIN=1`, ajouter la protection CSRF de l'application : endpoint `/api/csrf`, jeton lu dans l'en-tête `X-CSRF-Token`, envoyé dans `X-CSRF-Token`, portée par utilisateur virtuel, case **« Envoyer aussi le jeton à la connexion »** cochée.

```powershell
# Sessions de 20 s, expiration signalée par une redirection vers la page de connexion, sans erreur aléatoire
$env:SESSION_TTL_SECONDS = '20'; $env:SESSION_EXPIRED = 'redirect'; $env:ERROR_RATE = '0'; npm start

# Connexion protégée par CSRF (jeton de la session anonyme, changé à la connexion), sans erreur aléatoire
Remove-Item Env:CSRF_MAX_USES -ErrorAction SilentlyContinue; $env:CSRF_MODE = 'session'; $env:CSRF_LOGIN = '1'; $env:ERROR_RATE = '0'; npm start

# Revenir au comportement par défaut
Remove-Item Env:SESSION_TTL_SECONDS, Env:SESSION_EXPIRED, Env:CSRF_LOGIN, Env:CSRF_MODE, Env:ERROR_RATE -ErrorAction SilentlyContinue; npm start
```

Vérifié avec le moteur de LoadPilot (3 utilisateurs virtuels de `users-login.csv`, un solde et un versement par itération) : sans réglage, 4 connexions (dont la connexion d'essai) pour 2 itérations, aucune erreur ; avec des sessions de 2 s et `SESSION_EXPIRED=redirect` (pause de 0,7 s par étape, 3 itérations), 6 reconnexions après redirection, aucune étape en échec ; avec `CSRF_MODE=session` et `CSRF_LOGIN=1`, 4 connexions et 10 récupérations du jeton (une avant chaque connexion, puis une par itération pour le versement), aucune erreur.

### OAuth2 Client Credentials (démo du type OAuth2 de LoadPilot)

Toujours disponible, sans réglage : `POST /oauth/token` est un point de jeton OAuth2 simulé (flux Client Credentials, RFC 6749). Le jeton obtenu est accepté en `Authorization: Bearer …` par toutes les routes protégées, au nom du compte de service `AG001`, puis refusé après `expires_in` : `401` avec `WWW-Authenticate: Bearer error="invalid_token"`.

- Corps en **formulaire** : `grant_type=client_credentials`, `scope` facultatif (`banking:read`, `banking:write`, les deux par défaut).
- Client authentifié par l'en-tête `Authorization: Basic base64(client_id:client_secret)` (`client_secret_basic`), ou par `client_id` et `client_secret` dans le corps (`client_secret_post`), jamais les deux.
- Réponse : `{"access_token": "OAUTH-…", "token_type": "Bearer", "expires_in": 300, "scope": "banking:read banking:write"}`, avec `Cache-Control: no-store`.
- Erreurs au format OAuth2 (`{"error", "error_description"}`) : `401 invalid_client` (client inconnu, secret faux ou absent), `400 unsupported_grant_type`, `400 invalid_scope`, `400 invalid_request`.

| Variable | Rôle | Défaut |
|---|---|---|
| `OAUTH_CLIENT_ID` | Identifiant du client de démonstration | `loadpilot-demo` |
| `OAUTH_CLIENT_SECRET` | Son secret (fictif) | `demo-secret-2026` |
| `OAUTH_TOKEN_TTL_SECONDS` | Durée de vie d'un jeton, annoncée dans `expires_in` (une petite valeur montre le renouvellement avant expiration de LoadPilot) | `300` |

Les réglages appliqués sont affichés au démarrage (ligne « OAuth2 Client Credentials (POST /oauth/token) »), sans le secret. Démonstration guidée : `docs/demo/GUIDE_DEMO_OAUTH2.md`. Réglages côté LoadPilot (application, onglet Authentification, type **OAuth2**) :

| Champ | Valeur |
|---|---|
| Point de jeton | `/oauth/token`, ou `http://localhost:8888/oauth/token` |
| Identifiant du client | `loadpilot-demo` |
| Secret du client | `demo-secret-2026` |
| Authentification du client | En-tête Basic (ou « Dans le corps ») |
| Portée | vide, ou `banking:read banking:write` |
| Endpoint de vérification | `/api/auth/verify` |

```powershell
# Jetons de 20 s (renouvelés par LoadPilot vers 18 s), sans erreur aléatoire
$env:OAUTH_TOKEN_TTL_SECONDS = '20'; $env:ERROR_RATE = '0'; npm start

# Revenir au comportement par défaut
Remove-Item Env:OAUTH_TOKEN_TTL_SECONDS, Env:ERROR_RATE -ErrorAction SilentlyContinue; npm start
```

## Routes

| Méthode | Route | Authentification |
|---|---|---|
| GET | `/`, `/health` | Non |
| GET | `/metrics` | Non : métriques Prometheus du processus Node (CPU, mémoire), lues par le monitoring de LoadPilot |
| POST | `/api/auth/login` | Non (renvoie un jeton) |
| POST | `/oauth/token` | Client OAuth2 (Basic ou corps) : jeton Client Credentials (voir « OAuth2 Client Credentials ») |
| GET | `/session/login` | Non : page de connexion (formulaire HTML) |
| POST | `/session/login` | Non : ouvre une session, cookie `BANK_SESSION` (voir « Connexion par cookie de session ») |
| GET | `/session/home` | Oui : page d'accueil de l'agent connecté |
| POST | `/session/logout` | Non : ferme la session de l'appelant |
| GET | `/api/csrf` | Selon `CSRF_MODE` : jeton CSRF (404 si désactivée, authentification exigée en mode `login`) |
| GET | `/api/auth/verify` | Oui : renvoie `{"authenticated":true,"method":"session\|bearer\|oauth2\|api_key\|basic"}`, ou 401 (ou 302 avec `SESSION_EXPIRED=redirect` et un cookie de session expiré). Sans latence ni erreur aléatoire |
| GET | `/api/account/balance`, `/api/agent/history` | Oui |
| POST | `/api/transfers/national`, `/api/transfers/international` | Oui |
| PUT / PATCH / DELETE | `/api/transfers/:id` | Oui |
| POST | `/api/bills/pay`, `/api/deposits` | Oui |
| POST | `/api/admin/reset` | En-tête `X-Admin-Key` = `ADMIN_RESET_KEY` : remise à zéro entre deux exécutions (voir ci-dessous) |
| POST | `/api/reset` | Non (restaure les données de démo et oublie les sessions ; jamais dans un scénario de charge, voir ci-dessous) |
| GET | `/demo/accounts`, `/demo/accounts/:id/session`, `/demo/transfer-form` | Oui : démonstration des captures (voir ci-dessous) |
| POST | `/demo/transfer-form` | Oui : formulaire `application/x-www-form-urlencoded` |

## Repartir d'un état propre (`POST /api/reset`)

Sans clé ni configuration : vide toute la base, la repeuple avec les [données de démo](#données-de-démo), toujours identiques, et oublie les sessions en mémoire (jetons de connexion, sessions `BANK_SESSION`, sessions `/demo` et CSRF). Le jeton fixe `TEST-TOKEN-123` reste valide. Environ 25 ms, en une transaction.

```powershell
Invoke-RestMethod -Method Post http://localhost:8888/api/reset
# ou
curl.exe -s -X POST http://localhost:8888/api/reset
```

Réponse :

```json
{"success":true,"message":"Données de test réinitialisées.",
 "summary":{"agents":20,"accounts":20,"transactions":431,"transfers":1,"unpaidInvoices":6000,"paidInvoices":20,"billPayments":0,"deposits":0},
 "sessionsCleared":2}
```

Au démarrage, la base n'est peuplée que si elle est vide : après une mise à jour de ces données, appeler `/api/reset` une fois.

## Remise à zéro entre deux exécutions (`POST /api/admin/reset`)

Remet la base dans son état de départ, en une transaction (environ 100 ms) :

- **vidées** : `transfers`, `bills`, `deposits`, `transactions` (tout ce que créent les tests), puis réinsertion de `TRF001` et de l'historique de départ ;
- **restaurées** : `accounts` (soldes de départ) et `invoices` (6 000 factures impayées, 20 déjà payées) ;
- **oubliées** : sessions en mémoire (jetons de connexion, sessions `/demo` et CSRF). Le jeton fixe `TEST-TOKEN-123` reste valide ;
- **inchangées** : `users`, `agents`, `clients`. Les identifiants de démo restent valides.

Protection :

- désactivée (403) tant que `ADMIN_RESET_KEY` n'est pas définie ;
- refusée (403) si `NODE_ENV=production`, même avec la clé ;
- en-tête `X-Admin-Key` égal à `ADMIN_RESET_KEY` obligatoire, sinon 401.

Ne jamais l'ajouter à un scénario de charge.

```powershell
# Démarrage avec la remise à zéro activée (choisir sa propre clé)
$env:ADMIN_RESET_KEY = 'ma-cle-locale'; npm start

# Appel, entre deux exécutions
curl.exe -s -X POST http://localhost:8888/api/admin/reset -H "X-Admin-Key: ma-cle-locale"
```

Réponse :

```json
{"status":"reset_ok","tables_cleared":["transfers","bills","deposits","transactions"],
 "tables_restored":["accounts","invoices"],"deleted_rows":{"transfers":10666,…},"sessions_cleared":1,"duration_ms":100}
```

## Démonstration des captures (`/demo/*`)

Quatre routes enchaînées pour montrer les 3 types de capture de LoadPilot (corps JSON, en-tête de réponse, page HTML). Chaque route **vérifie** la valeur reçue : une capture ratée fait échouer l'étape suivante, avec la raison. Latence simulée comme ailleurs, **jamais d'erreur aléatoire** (`ERROR_RATE` ne s'applique pas). Guide pas à pas : `docs/demo/GUIDE_DEMO_CAPTURES.md`.

| # | Route | Renvoie | Vérifie |
|---|---|---|---|
| 1 | `GET /demo/accounts` | `{"data":{"agent":"AG001","accounts":[{"id":"ACC001","access":"gestion",…},{"id":"ACC002","access":"lecture",…}]}}` : le compte de l'agent en premier | authentification |
| 2 | `GET /demo/accounts/:id/session` | en-tête `X-CSRF-Token`, cookie `DEMO_SESSION` (`Path=/demo`, `HttpOnly`) | compte existant (404), géré par l'agent (403 pour un compte en lecture) |
| 3 | `GET /demo/transfer-form` | page HTML avec `<input type="hidden" name="form_token" value="…">` | cookie `DEMO_SESSION` de l'agent **et** en-tête `X-CSRF-Token` de la session (403 sinon) |
| 4 | `POST /demo/transfer-form` (`form_token`, `account`, `amount`) | `{"status":"accepted","reference":"DEMO-…"}` | cookie, `form_token` émis pour cette session et **à usage unique**, même compte, montant > 0 (403 / 400 sinon) |

Sessions et jetons en mémoire : 10 minutes de validité, 100 000 au plus chacun (les plus anciens sont oubliés au-delà). Ils repartent à vide au redémarrage. Aucune donnée bancaire n'est modifiée : le virement de l'étape 4 est fictif.

## Données de démo

Créées au premier démarrage et restaurées à l'identique par `POST /api/reset` (`src/db.js`). Toutes fictives.

| Donnée | Contenu |
|---|---|
| Agents | `agent001` … `agent020` (utilisateurs `AG001` … `AG020`) |
| Mots de passe de démo | `agent001` / `test123`, puis `agentNNN` / `testNNN` (ex. `agent007` / `test007`) |
| Clients | `CL001` … `CL020` : l'agent `agentNNN` gère le client `CLNNN` |
| Comptes | `ACC001` … `ACC020` : le client `CLNNN` possède le compte `ACCNNN` (30 000 à 49 000 MAD). C'est le compte de `GET /api/account/balance` pour `agentNNN` |
| Factures impayées | 6 000 : `FAC-2026-00001` … `FAC-2026-06000`, 300 par client (facture *k* → client `CL((k−1) mod 20 + 1)`), de 20 à 800 MAD |
| Factures déjà payées | 20 : `FAC-2025-000NN` pour le client `CLNNN` (ex. `FAC-2025-00003` → `CL003`) ; leur paiement renvoie toujours 409 |
| Historique | 13 à 32 mouvements par compte, de juin à novembre 2026, lus par `GET /api/agent/history` : `card_payment`, `transfer` (dont quelques-uns en EUR), `deposit`, `transfer_in`, `withdrawal`, `bill_payment` ; la plupart `completed`, quelques `rejected`, et `pending` pour certains de la dernière semaine. `TRX001` à `TRX431` au total |
| Transfert | `TRF001` (`ACC001` → `ACC002`, 500 MAD). Les tests créent ensuite `TRF002`, `BILL001`, `DEP001`… |

Les CSV de `docs/samples/` (`parcours-bancaire-5000.csv`, `users-login*.csv`) et `docs/demo/scenarios/data/transactions.csv` sont générés à partir de ces données par
`docs/samples/generate-parcours-bancaire.mjs`.

## Règles métier et codes de réponse

| Opération | Règle | Code si non respectée |
|---|---|---|
| Toutes les écritures | Champs requis présents, montant > 0 | 400 |
| Virement | Compte source existant ; destinataire existant pour un virement national | 404 |
| Virement | Source et destinataire différents | 400 |
| Virement, PATCH, PUT | Solde suffisant : le virement débite la source et crédite le destinataire | 422 |
| DELETE d'un virement | Annule le virement : la source est remboursée, le destinataire débité | — |
| Paiement de facture | La facture existe et appartient au `clientId` | 404 |
| Paiement de facture | Montant égal à celui de la facture | 400 |
| Paiement de facture | **Facture déjà payée** | **409** |
| Dépôt | Compte existant ; crédite le compte | 404 |

Déclencheurs volontaires : `destinationAccount` = `LOCKED` (409), `NOTFOUND` (404), `ERROR500` (500) ; `billNumber` = `NOTFOUND` (404) ou une facture `FAC-2025-000NN` du client (409) ; un montant supérieur au solde (ex. 100 000 MAD) donne 422.
En plus, les erreurs aléatoires de `ERROR_RATE` (ci-dessus) s'appliquent aux virements, factures et dépôts.

## Authentification : modes acceptés

Toute route protégée accepte l'un des modes suivants, sinon elle répond `401`.

| Mode | Ce qu'il faut envoyer |
|---|---|
| Jeton de session | `Authorization: Bearer <token>`, le jeton étant renvoyé par `POST /api/auth/login` |
| Jeton fixe | `Authorization: Bearer TEST-TOKEN-123` |
| Jeton OAuth2 | `Authorization: Bearer <access_token>`, le jeton étant renvoyé par `POST /oauth/token`, valable `OAUTH_TOKEN_TTL_SECONDS` |
| Cookie de session | `Cookie: BANK_SESSION=…`, posé par `POST /session/login` |
| Clé API | En-tête `X-API-Key: DEMO-API-KEY-2026`, ou paramètre `?api_key=DEMO-API-KEY-2026` |
| Basic | `Authorization: Basic base64(agent001:test123)` |

## Configuration dans LoadPilot

Dans **Applications → Ajouter une application**, avec l'URL `http://localhost:8888` :

| Mode | Endpoint | Identifiants corrects → CONNECTED | Identifiants faux → FAILED |
|---|---|---|---|
| Aucune | — | — | — |
| Connexion auto | `POST /api/auth/login` | corps `{"username":"agent001","password":"test123"}`, chemin du token `$.token` | `{"username":"agent001","password":"mauvais"}` → « Identifiants refusés (401) » |
| Jeton Bearer | `GET /api/auth/verify` | `TEST-TOKEN-123` | `FAUX-TOKEN` → « Jeton refusé (401) » |
| Clé API | `GET /api/auth/verify` | `X-API-Key` = `DEMO-API-KEY-2026` (ou paramètre `api_key`) | `X-API-Key` = `MAUVAISE-CLE` → « Clé API refusée (401) » |
| Basic | `GET /api/auth/verify` | `agent001` / `test123` | `agent001` / `mauvais` → « Identifiants Basic refusés (401) » |
| OAuth2 | `POST /oauth/token`, puis `GET /api/auth/verify` | client `loadpilot-demo` / `demo-secret-2026` | secret `mauvais` → « Demande de jeton refusée (401 : invalid_client — Client inconnu ou secret incorrect.) » |

**Ce que vérifie le bouton « Tester »** :
- **Aucune** : `GET` sur l'URL de l'application.
- **Connexion auto** : le `POST` réel sur l'endpoint de connexion. Il faut un 2xx et un token trouvé au chemin indiqué.
- **OAuth2** : la demande de jeton réelle, puis, si un endpoint de vérification est indiqué, les deux `GET` ci-dessous avec le jeton obtenu.
- **Jeton Bearer, Clé API, Basic** : deux `GET` sur l'endpoint de vérification.
  1. Sans identifiants, la réponse doit être 401 ou 403. Une route publique comme `/health` est refusée (« Endpoint non protégé »).
  2. Avec les identifiants, la réponse doit être 2xx.

Des identifiants faux ne donnent jamais CONNECTED.

**En exécution**, LoadPilot ajoute l'authentification à chaque étape des scénarios : une étape `GET /api/account/balance` n'a besoin d'aucun en-tête.
- Avec **Connexion auto**, LoadPilot se connecte une seule fois par exécution. Le token est aussi disponible dans les étapes via `${authToken}`.
- Avec **OAuth2**, LoadPilot demande un jeton au lancement, le partage entre les utilisateurs virtuels et le renouvelle avant son expiration (et après un 401). Il est aussi disponible via `${authToken}`.
- Un en-tête défini dans une étape remplace celui de l'application.
