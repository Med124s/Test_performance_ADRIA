# Guide de démonstration — OAuth2 Client Credentials

Démonstration guidée, à dérouler dans LoadPilot : une API protégée par un serveur d'autorisation OAuth2, appelée en tant que service. LoadPilot demande un jeton au point de jeton, le partage entre les utilisateurs virtuels, le renouvelle **avant son expiration**, et de nouveau après un refus 401.

- **Partie A** : préparer la cible (banking-test-api, point de jeton simulé).
- **Partie B** : créer l'application OAuth2 et la tester.
- **Partie C** : lancer un scénario et lire les renouvellements dans le rapport.
- **Partie D** : jeton refusé avant son expiration : le renouvellement après un 401.
- **Partie E** : variante avec une protection CSRF partagée.
- **Partie F** : règles à connaître.

Durée : environ 20 minutes. Toutes les données sont fictives.

## Prérequis

| Composant | Commande | Vérification |
|---|---|---|
| PostgreSQL, Keycloak | `docker compose up -d postgres keycloak` | conteneurs `loadpilot-db` et `keycloak` démarrés |
| Backend LoadPilot (version avec OAuth2) | `cd backend; .\start.ps1` | journal : « Started BackendApplication » (applique le changelog 051) |
| Frontend | `cd perftest-frontend; npm run dev` | http://localhost:3000 |

- Compte LoadPilot : **Testeur** ou **Super administrateur**.
- Le scénario fait des versements : remettre les données à zéro après la démo (`POST /api/reset`, voir le README de banking-test-api), **jamais** dans un scénario.

---

## Partie A — La cible

Jetons de 20 s, pour voir les renouvellements pendant un test d'une minute :

```powershell
cd banking-test-api
Remove-Item Env:CSRF_MODE, Env:CSRF_MAX_USES, Env:SESSION_TTL_SECONDS, Env:SESSION_EXPIRED, Env:CSRF_LOGIN -ErrorAction SilentlyContinue
$env:OAUTH_TOKEN_TTL_SECONDS = '20'; $env:ERROR_RATE = '0'; npm start
```

Le démarrage affiche : « OAuth2 Client Credentials (POST /oauth/token) : client loadpilot-demo (OAUTH_CLIENT_ID), jetons valables 20 s (OAUTH_TOKEN_TTL_SECONDS) ».

À montrer dans un second terminal, la demande de jeton telle que LoadPilot l'enverra :

```powershell
$basic = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('loadpilot-demo:demo-secret-2026'))
Invoke-RestMethod -Method Post http://localhost:8888/oauth/token -Headers @{ Authorization = "Basic $basic" } `
  -ContentType 'application/x-www-form-urlencoded' -Body 'grant_type=client_credentials'
```

Réponse : `access_token` (`OAUTH-…`), `token_type` `Bearer`, `expires_in` `20`, `scope` `banking:read banking:write`. Après 20 s, ce jeton est refusé en `401` (`WWW-Authenticate: Bearer error="invalid_token"`).

## Partie B — L'application OAuth2

**Applications > Ajouter une application** :

| Champ | Valeur |
|---|---|
| Nom | `Démo OAuth2` |
| URL | `http://localhost:8888` |
| Authentification | **OAuth2** |
| Point de jeton (POST) | `/oauth/token` (« Appel réel : POST http://localhost:8888/oauth/token (grant_type=client_credentials) ») |
| Identifiant du client | `loadpilot-demo` |
| Secret du client | `demo-secret-2026` |
| Authentification du client | **En-tête Basic** |
| Portée | vide |
| Endpoint de vérification | `/api/auth/verify` |

À montrer :

- ✔ l'aperçu : « Ajouté à chaque requête : Authorization: Bearer <jeton du point de jeton, partagé, renouvelé avant expiration> » ;
- ✔ le point de jeton accepte aussi une URL complète, comme celle d'un Keycloak (`https://…/realms/…/protocol/openid-connect/token`) ; une URL avec identifiants (`https://user:pass@…`) est refusée.

**Enregistrer et tester** : ✔ « Jeton obtenu (valable 20 s, renouvelé avant expiration) et accepté par /api/auth/verify (HTTP 200). »

Variantes du test de connexion :

- secret `mauvais` → « Demande de jeton refusée (401 : invalid_client — Client inconnu ou secret incorrect.) » ;
- portée `banking:admin` → « Demande de jeton refusée (400 : invalid_scope — Portée inconnue : banking:admin (acceptées : banking:read banking:write).) » ;
- « Dans le corps » au lieu de « En-tête Basic » : toujours accepté (`client_secret_post`).

Remettre ensuite les bonnes valeurs. En modification, le secret laissé vide est conservé ; il faut le ressaisir si le point de jeton passe sur un autre serveur.

## Partie C — Scénario, exécution, rapport

**Scénarios > Nouveau scénario**, application `Démo OAuth2`.

| # | Étape | Méthode et route | Corps | Validation |
|---|---|---|---|---|
| 1 | Solde | `GET /api/account/balance` | — | code `200` |
| 2 | Historique | `GET /api/agent/history` | — | code `200` |
| 3 | Versement | `POST /api/deposits` | `Content-Type: application/json` · `{"account": "ACC001", "amount": 10}` | code `201` |

Aucune étape de connexion et aucun en-tête `Authorization` : l'application s'en charge. Le jeton est aussi disponible dans les étapes via `${authToken}`.

- **Tester** : ✔ « Jeton OAuth2 obtenu (Client Credentials) via POST /oauth/token, valable 20 s (partagé par tous les utilisateurs virtuels, renouvelé avant expiration et après un 401, disponible dans ${authToken}). », puis les 3 étapes vertes.
- **Charge** : 3 utilisateurs virtuels, durée **1 minute**, think time 500 ms.

**Lancer le test.** Résultat attendu : **« Réussie »**, aucune requête refusée.

Dans le **rapport** et le **PDF** de l'exécution, sous les indicateurs (pas sur la page Détail) :

> Jeton de l'application : 4 demandes de jeton ; 3 jetons renouvelés avant expiration. Ces requêtes ne comptent pas dans les résultats.

- 1 demande au lancement, puis une toutes les 18 s environ (90 % de 20 s) : le jeton est remplacé **avant** d'être refusé, aucune étape ne voit de 401.
- Avec les jetons par défaut (300 s), un test d'une minute ne fait qu'une demande.

Mesure avec le moteur de LoadPilot contre banking-test-api (jetons de 20 s, 3 utilisateurs virtuels, 1 minute, pause de 500 ms) : 471 requêtes, aucune en échec, 4 demandes de jeton dont 3 renouvellements avant expiration, aucun 401. À confirmer lors de la répétition dans l'interface.

Avec des jetons très courts (2 s, marge de 200 ms), un 401 reste possible : banking-test-api applique sa latence simulée avant de vérifier le jeton. Il est alors traité comme dans la partie D, sans étape en échec.

## Partie D — Jeton refusé avant son expiration

Un serveur d'autorisation peut révoquer un jeton avant l'heure annoncée (redémarrage, rotation des clés). Pour le simuler sans interrompre la cible, utiliser sa remise à zéro protégée, qui oublie aussi les jetons en mémoire. Relancer la cible avec des jetons de 300 s et une clé de remise à zéro (choisir sa propre clé) :

```powershell
Remove-Item Env:OAUTH_TOKEN_TTL_SECONDS -ErrorAction SilentlyContinue
$env:ADMIN_RESET_KEY = 'ma-cle-de-demo'; $env:ERROR_RATE = '0'; npm start
```

Lancer le test d'une minute, puis, pendant le test, dans un second terminal :

```powershell
Invoke-RestMethod -Method Post http://localhost:8888/api/admin/reset -Headers @{ 'X-Admin-Key' = 'ma-cle-de-demo' }
```

Ce qui se passe : la requête suivante reçoit un `401`. LoadPilot demande un nouveau jeton, une seule fois pour tous les utilisateurs virtuels, et **rejoue l'étape une fois** : elle réussit, rien n'apparaît en erreur.

Dans le rapport : « Jeton de l'application : 2 demandes de jeton ; 1 jeton renouvelé après un refus 401. ».

Mesure avec le moteur (jetons de 300 s, remise à zéro pendant un test de 20 s) : 153 requêtes, aucune en échec, 2 demandes de jeton, 1 renouvellement après un 401.

La remise à zéro efface aussi les versements créés par le test : c'est voulu pour une démo, jamais dans un scénario.

## Partie E — Variante : protection CSRF partagée

Avec OAuth2, la portée **« Partagée »** du jeton CSRF est proposée, comme avec la Connexion auto : un seul jeton CSRF pour tout le test, lié au jeton OAuth2, récupéré de nouveau après chaque renouvellement de celui-ci.

```powershell
$env:CSRF_MODE = 'login'; $env:OAUTH_TOKEN_TTL_SECONDS = '20'; $env:ERROR_RATE = '0'; npm start
```

En mode `login`, banking-test-api lie le jeton CSRF à l'en-tête `Authorization` : un nouveau jeton OAuth2 exige un nouveau jeton CSRF.

Application, onglet Authentification, **Protection CSRF** : endpoint `/api/csrf`, jeton lu dans l'en-tête `X-CSRF-Token`, envoyé dans `X-CSRF-Token`, écritures, portée **Partagée**.

Relancer le test d'une minute. Résultat attendu : **« Réussie »**, avec deux mentions dans le rapport :

- « Jeton de l'application : 4 demandes de jeton ; 3 jetons renouvelés avant expiration. » ;
- « Protection CSRF : 4 requêtes de récupération du jeton. » : une par jeton OAuth2, aucun refus 403. Le jeton CSRF est récupéré de nouveau dès que le jeton OAuth2 change, avant d'être refusé.

Pour comparer, avec la portée **Par utilisateur virtuel** : même résultat, mais environ 150 récupérations du jeton CSRF (une par utilisateur virtuel et par itération).

Mesures avec le moteur (3 utilisateurs virtuels, 1 minute) : portée partagée, 468 requêtes, aucune en échec, 4 récupérations du jeton CSRF ; portée par utilisateur virtuel, 459 requêtes, aucune en échec, 153 récupérations.

## Partie F — Règles à connaître

| Situation | Comportement |
|---|---|
| Premier jeton refusé au lancement | « Échouée », aucun résultat, avec l'erreur OAuth2 (ex : « Authentification : demande de jeton refusée (401 : invalid_client — …) ») |
| Jeton proche de l'expiration | Renouvelé à 90 % de sa durée de vie, au plus 30 s avant l'expiration, par un seul utilisateur virtuel ; les autres gardent le jeton en vigueur, encore valide |
| Renouvellement anticipé refusé | Jeton gardé jusqu'à son expiration, nouvel essai 5 s plus tard ; ensuite, un 401 le fait renouveler |
| Réponse sans `expires_in` | Pas de renouvellement anticipé : seulement après un 401 |
| Refus 401 de l'application | Nouveau jeton, étape rejouée une fois |
| Point de jeton qui redirige | Refusé (« le point de jeton a répondu par une redirection… ») : un POST redirigé deviendrait un GET |
| `token_type` autre que Bearer | Refusé (ex : DPoP) |
| Mode stress | Autorisé : les renouvellements ne passent pas par le débit piloté, le rapport le signale |
| Non pris en charge | Flux Password et `refresh_token` (reportés), Authorization Code, client authentifié par JWT ou certificat, paramètre `audience` |

Après la démo : `Invoke-RestMethod -Method Post http://localhost:8888/api/reset` (efface les versements) et retour aux réglages par défaut de la cible :

```powershell
Remove-Item Env:OAUTH_TOKEN_TTL_SECONDS, Env:CSRF_MODE, Env:ADMIN_RESET_KEY, Env:ERROR_RATE -ErrorAction SilentlyContinue; npm start
```
