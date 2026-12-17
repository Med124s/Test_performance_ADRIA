# LoadPilot — notes pour Claude

Plateforme de tests de performance (projet de stage). Interface et messages en français.

## Architecture et ports

| Composant | Techno | Port |
|---|---|---|
| `backend/` | Spring Boot 3.3, Java 21, Liquibase (`db/changelog/changes/0NN-*.xml`) | 8080 |
| `perftest-frontend/` | React 18, TypeScript, Vite, Vitest | 3000 |
| PostgreSQL | 17, conteneur `loadpilot-db`, base `loadpilot` | 5432 |
| Keycloak | 26, realm `loadpilot`, thème `loadpilot` (`keycloak/`) | 8081 |
| Mailpit | e-mails de développement (rien n'est délivré) | 1025 SMTP, 8025 web |
| `banking-test-api/` | Node / Express, application cible des tests | 8888 |

- Authentification : JWT Keycloak uniquement. Le backend administre Keycloak via le compte de service `loadpilot-backend-admin`.
- Réglages modifiables depuis l'interface : table `app_setting` (`AppSettingsService`).
- Les tests backend utilisent H2 (`application-test.yml`).

## Lancer et tester

```powershell
docker compose up -d --build              # tout, avec .env à la racine (voir .env.example)
cd backend; mvn spring-boot:run           # backend seul
cd perftest-frontend; npm run dev         # frontend seul
cd banking-test-api; npm start            # API cible
cd backend; mvn -o -q test                # tests backend
cd perftest-frontend; npm test; npm run build   # tests et build frontend
```

## Décisions prises

- **Statuts d'une exécution terminée** :
  - « Réussie » ;
  - « Seuils dépassés » (taux d'erreurs ou P95 au-delà des seuils) ;
  - « Échouée » : réservé à un test qui n'a pas pu se dérouler.
- **Limites de charge sur deux niveaux** :
  - plafond du serveur : variables `LOADPILOT_MAX_*`, jamais modifiable depuis l'interface ;
  - limite applicative : réglée par le Super administrateur dans Paramètres > Système, toujours ≤ plafond (par défaut = plafond).
- **Où s'appliquent ces limites** :
  - mêmes règles dans l'interface et sur le serveur (`LoadRules`, `ExecutionLimitsService`) ;
  - vérifiées à l'enregistrement d'un scénario, au lancement et à la planification ;
  - un scénario existant au-delà d'une limite n'est pas modifié, mais son lancement est refusé.
- **Conservation des résultats** :
  - détail des résultats : 90 jours ;
  - en-têtes et corps des requêtes : 30 jours ;
  - un rapport figé est gardé après la purge ;
  - l'option « Conserver » exclut une exécution de la purge.
- **Mode stress** (`loadMode = STRESS`, « Point de rupture » dans l'interface ; le mode manuel reste inchangé ; démo : `docs/demo/GUIDE_DEMO_STRESS.md`) :
  - aucun réglage de charge saisi : le débit offert monte seul, le réservoir de VUs suit (chaque seconde, le plus grand du besoin de la loi de Little sur le débit de la seconde suivante, +20 %, et du déficit mesuré ; croissance au plus ×2 par seconde, 10 VUs au moins) ;
  - seul réglage, optionnel : la vitesse de montée (1 à 50 req/s par seconde, 1 par défaut), copiée sur l'exécution ; précision du début de la rupture ± 5 × la vitesse ;
  - critère de débit suspendu sur une fenêtre où le réservoir manquait de VUs (limite ou retard sur le besoin) : sans cela, une montée rapide sur une cible saine donnait une fausse rupture ;
  - pas de pause pendant un stress test (elle fausserait la comparaison à la baseline) : il se termine ou s'annule ;
  - montée bornée par les limites applicatives en vigueur (VUs par test, débit cible maximal, durée maximale) ;
  - rupture détectée sans seuil saisi, par comparaison à une baseline ; constantes internes dans `StressSettings`, jamais exposées, sauf la vitesse de montée ;
  - rupture → « Seuils dépassés », motif détaillé, niveau de charge enregistré (VUs, débit, temps de réponse, critère) ;
  - aucune rupture avant les limites → « Réussie », note « aucune rupture détectée jusqu'à X VU / Y req/s » ;
  - LoadPilot saturé avant la cible → « Annulée », motif « Non concluant — LoadPilot a atteint sa propre limite technique avant la cible » ; une anomalie de la cible commencée avant la saturation l'emporte si elle se confirme ;
  - baseline inexploitable (moins de 30 réponses en 30 s à 2 req/s) → « Échouée » ;
  - les 429 et 502/503/504 de la cible comptent comme des refus, au même titre que les timeouts et les connexions refusées ;
  - un stress test tourne seul sur le serveur, ne se planifie pas ; think time des étapes conservé, think time global ignoré.
- **Série d'essais de stress** (`StressSeriesService`, table `stress_series`) :
  - 1 (test seul), 3 ou 5 essais au lancement ; pause de 30 s entre deux essais, serveur réservé pendant la pause (`RunningExecutionRegistry.unregisterKeepingReservation`) ;
  - un essai non concluant interrompt la série ; scénario non modifiable pendant la série ; redémarrage du serveur → série interrompue ;
  - consolidé (`StressSeriesSummary`, essais concluants seulement) : « confirmé » si au moins 2 essais, tous en rupture, écart (max − min) / moyenne ≤ 20 % ; même calcul dans la comparaison de tests de stress d'un même scénario.
- **Protection CSRF d'une application** (`ApplicationCsrfSupport`, `CsrfProtection`) :
  - endpoint fixe (GET, sans variable) ; jeton lu dans un en-tête, un cookie, le JSON ou le HTML, envoyé dans un en-tête ;
  - écritures par défaut, ou toutes les requêtes ; seulement vers l'origine de l'application ;
  - portée par utilisateur virtuel (défaut) ou partagée (Connexion auto et OAuth2 Client Credentials seulement, pas avec la source Cookie ; liée au jeton de l'application, récupérée de nouveau après chaque renouvellement) ; « Partagée » invisible dans l'interface pour les autres authentifications (portée par VU envoyée, choix gardé pour un retour à l'un de ces modes), refusée par le serveur ;
  - 403 avec le jeton → jeton renouvelé, un seul nouvel essai ; 401 traité avant ;
  - requêtes de récupération hors résultats, comptées sur l'exécution (`csrf_fetches`, `csrf_failures`, `csrf_renewals`) et signalées dans le rapport et le PDF (pas sur la page Détail), y compris en mode stress ;
  - connexion protégée (case « Envoyer aussi le jeton à la connexion », `application.csrf_login`) : mode Session seulement ; jeton récupéré avec les cookies du VU juste avant la connexion, jamais réutilisé ensuite ; pas de nouvel essai après un 403 de la connexion ;
  - reporté : jeton dans un champ de formulaire ;
  - démo : banking-test-api avec `CSRF_MODE=session|login|double-submit` (`CSRF_MAX_USES` pour forcer des 403).
- **Mode Session** (`authType = SESSION_LOGIN`, « Session » dans l'interface ; `SessionLogin`, `VirtualUserLogin` ; démo : `docs/demo/GUIDE_DEMO_SESSION.md`) :
  - chaque VU se connecte avant sa première requête, avec son propre client et son pot de cookies ; corps JSON ou formulaire (champs d'un objet JSON aux valeurs simples), `${variables}` du CSV ou du scénario acceptées ;
  - connexion réussie : 2xx, ou 3xx qui ne ramène pas à la page de connexion ; cookie de session attendu vérifié s'il est indiqué ;
  - session gardée d'une itération à l'autre (cookies posés par la connexion, avec leur dernière valeur ; les autres oubliés) ; option « Se reconnecter à chaque itération » ;
  - expiration : 401 vers l'origine de l'application, ou redirection vers la page de connexion (défaut : l'endpoint de connexion), sauf si l'étape attend un 3xx (déconnexion, redirections non suivies : réglable par l'API seulement) → reconnexion du VU, jeton CSRF oublié, un seul nouvel essai ;
  - connexion d'essai avant de démarrer les VUs : refusée → « Échouée », sans résultat ; en cours de test, connexion refusée → étape en échec, nouvel essai à l'itération suivante, au plus une fois toutes les 5 s ;
  - connexions hors résultats, comptées sur l'exécution (`session_logins`, `session_login_failures`, `session_renewals`) et signalées dans le rapport et le PDF (pas sur la page Détail) ; en mode stress, elles ne passent pas par le débit piloté ;
  - portée par VU réservée au mode Session (Connexion auto inchangée : un jeton partagé) ; portée CSRF « partagée » non proposée en mode Session ;
  - test de connexion : connexion sans variables de scénario (identifiants fixes), endpoint de vérification facultatif appelé avec les cookies de la session ;
  - démo : banking-test-api, `POST /session/login`, cookie `BANK_SESSION`, `SESSION_TTL_SECONDS` (durée de vie fixe depuis la connexion), `SESSION_EXPIRED=redirect`, `CSRF_LOGIN=1` ;
- **OAuth2 Client Credentials** (`authType = OAUTH2_CLIENT_CREDENTIALS`, « OAuth2 » dans l'interface ; `ApplicationAuthenticator.requestToken`, `RenewableApplicationAuth` ; démo : `docs/demo/GUIDE_DEMO_OAUTH2.md`) :
  - point de jeton : URL http(s) absolue (serveur d'autorisation) ou chemin de l'application ; ni variable ni identifiants dans l'URL ;
  - POST en formulaire, `grant_type=client_credentials`, `scope` facultatif ; client en `client_secret_basic` (défaut, identifiant et secret encodés en formulaire avant le Base64) ou `client_secret_post` ; redirections non suivies ;
  - réponse : `access_token` obligatoire, `token_type` Bearer ou absent, `expires_in` facultatif ; erreurs OAuth2 (`error`, `error_description`) reprises dans le message ;
  - un jeton partagé par tous les VUs, `Authorization: Bearer`, `${authToken}` ; renouvellement anticipé à 90 % de la durée de vie, au plus 30 s avant l'expiration, par un seul VU (les autres gardent le jeton valide) ; échec → jeton gardé, nouvel essai 5 s plus tard ; sans `expires_in`, sur 401 seulement ; 401 → nouveau jeton, un seul nouvel essai ;
  - demandes de jeton hors résultats, comptées pour OAuth2 et pour la Connexion auto (`auth_token_requests`, `auth_token_failures`, `auth_token_early_renewals`, `auth_token_renewals`), signalées dans le rapport et le PDF (pas sur la page Détail) ;
  - premier jeton refusé → « Échouée », sans résultat ;
  - test de connexion : demande de jeton, puis endpoint de vérification facultatif (sans jeton 401/403, avec jeton 2xx) ;
  - secret du client chiffré ; laissé vide en modification, conservé seulement si le point de jeton reste sur le même serveur (schéma, hôte, port) ;
  - reportés : flux Password et `refresh_token` (lot 6), paramètres supplémentaires (`audience`), authentification du client par JWT ou mTLS ; Authorization Code exclu ;
  - démo : banking-test-api, `POST /oauth/token`, client `loadpilot-demo` (`OAUTH_CLIENT_ID`, `OAUTH_CLIENT_SECRET`), `OAUTH_TOKEN_TTL_SECONDS` (300 par défaut), portées `banking:read banking:write`.
- **Journal d'audit** : 365 jours ; événements Keycloak : 365 jours.
- **Migration de Keycloak vers PostgreSQL** :
  - validée mais pas encore faite : Keycloak tourne en `start-dev` avec H2 dans son conteneur ;
  - sauvegardes (hors dépôt) : `D:\Adria_Stage\backups\keycloak-2026-10-08`.

## Règles

- **Secrets** : jamais dans Git (`.env`, mots de passe, secret client Keycloak, sauvegardes Keycloak). Toujours passer par des variables d'environnement.
- **Secrets des applications testées** : chiffrés en base (AES-GCM), clé `LOADPILOT_SECRETS_KEY` obligatoire au démarrage (voir `docs/SECRETS.md`). Ne jamais la perdre, ni la journaliser.
- **`/api/reset`** de banking-test-api : jamais dans un scénario de charge, car il remet les données de démo à zéro.
- **Erreurs aléatoires** : banking-test-api renvoie des 409/500 aléatoires (7 % par défaut). Lancer avec `ERROR_RATE=0` pour des résultats sans ces erreurs. Écritures seulement, sauf avec `ERROR_RATE_READS=1` (mêmes taux sur les lectures, désactivé par défaut, essai R6).
- **Capacité simulée** : sans `CAPACITY_RPS` ni `CAPACITY_MODEL`, banking-test-api ne casse pas sous les plafonds de LoadPilot. Pour montrer une rupture en mode stress : `CAPACITY_RPS=50` (modèle `delay`, rupture mesurée vers 63 req/s offertes). Autres modèles témoins : `CAPACITY_MODEL=errors|ratelimit` (500 / 429 au-delà de `CAPACITY_RPS`), `queue` (`MAX_CONCURRENCY`, `MAX_QUEUE` : vrai plateau du débit). LoadPilot ne lit jamais ces variables ; vérité terrain mesurée hors de LoadPilot par `npm run probe` (banking-test-api).
- **Mode stress V2** (en cours, phase par phase avec validation) : conception et plan dans `docs/conception/POINT_DE_RUPTURE_V2.md`, références chiffrées dans `docs/conception/REFERENCES_POINT_DE_RUPTURE_V2.md` ; la V1 reste inchangée pour les exécutions existantes.
- **Suites de tests longues** : la mise en veille du poste fige la JVM et fausse les tests de bout en bout du mode stress ; garder la machine éveillée pendant `mvn -o test`.
- **Données** : ne pas supprimer de données existantes, ni lancer `VACUUM FULL`, sans accord.
