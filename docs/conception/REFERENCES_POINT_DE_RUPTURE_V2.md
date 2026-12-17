# Références du mode « Point de rupture » — vérité terrain et essais V1 / V2

Base de comparaison de la V2 ([POINT_DE_RUPTURE_V2.md](POINT_DE_RUPTURE_V2.md)) :

1. **Vérité terrain** : ce que chaque cible témoin tient réellement, mesuré **hors de LoadPilot** par la sonde de banking-test-api.
2. **Essais V1** : ce que le mode actuel en retrouve, avant toute modification.
3. **Essais V2** : observation (P3), puis décision (P5), sur les mêmes profils.

LoadPilot ne lit jamais ces chiffres : ils servent à le juger, pas à le régler.

---

## 1. Profils de référence

Route commune : `GET /api/account/balance` (latence propre de 100 à 300 ms, moyenne 200 ms), authentification `Authorization: Bearer TEST-TOKEN-123`, sauf R8. Toujours `ERROR_RATE=0`, sauf R6.

| # | Profil | Variables de banking-test-api | Vitesse de montée (V1 et V2) | Ce qu'il vérifie |
|---|---|---|---|---|
| R1 | Sans limite | — | +10 | aucune fausse limite jusqu'aux plafonds de LoadPilot |
| R2 | Ralentissement | `CAPACITY_RPS=50` (modèle `delay`) | +1 | dégradation par la latence, continuité avec la V1 |
| R3 | Vraie saturation | `CAPACITY_MODEL=queue MAX_CONCURRENCY=20` (file de 100) | +1 | plateau du débit, distinction dégradation / saturation / défaillance |
| R4 | Échecs rapides | `CAPACITY_MODEL=errors CAPACITY_RPS=60` | +2 | faux négatif V1 (500 rapides) |
| R5 | Limitation de débit | `CAPACITY_MODEL=ratelimit CAPACITY_RPS=80` | +1 | 429 nommés comme limitation de débit |
| R6 | Bruit | `CAPACITY_RPS=50 ERROR_RATE=7 ERROR_RATE_READS=1` | +1 | 409 / 500 aléatoires (5 % + 2 %) sur la route lue, sans lien avec la charge : aucun faux diagnostic. `ERROR_RATE_READS` (D16) étend aux lectures les erreurs de `ERROR_RATE`, qui ne touchaient que les écritures |
| R7 | Limite de LoadPilot | sans limite ; étape `…/balance?latency=500` ; limite applicative de 10 VUs | +1 | une limite de LoadPilot n'est jamais une saturation |
| R8 | Requêtes auxiliaires | `CAPACITY_RPS=50 CSRF_MODE=session CSRF_LOGIN=1`, application en mode Session | +1 | auxiliaires mesurées à part, charge totale reçue |

---

## 2. Vérité terrain (sonde, P0)

Mesures du 17/12/2026, poste de développement, banking-test-api sur le port 8889 (une instance par profil), sonde sur la même machine.

```powershell
cd banking-test-api
npm run probe -- --url http://localhost:8889/api/account/balance --header "Authorization: Bearer TEST-TOKEN-123" --rates <paliers> --seconds 10 --pause 4
```

Chaque palier : 3 s de stabilisation, puis 10 s mesurées. « Réussi » = 2xx-3xx. « En vol » = requêtes envoyées sans réponse, au plus. Aucun palier n'a signalé de retard d'envoi de la sonde.

### R1 — sans limite

| Envoyé (req/s) | Réussi (req/s) | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 189 | 309 | 311 | 1 | 200 × 20 |
| 99,9 | 99,9 | 208 | 301 | 312 | 27 | 200 × 999 |
| 250 | 250 | 209 | 299 | 309 | 63 | 200 × 2 500 |
| 400,2 | 400,2 | 209 | 300 | 309 | 100 | 200 × 4 002 |
| 500 | 500 | 213 | 301 | 311 | 130 | 200 × 5 000 |

**Reprise du 17/12/2026 à 19:00** (même commande, instance P0 avec `ERROR_RATE=0` et sans capacité simulée, juste avant l'essai V1 R1) :

| Envoyé (req/s) | Réussi (req/s) | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 204 | 285 | 311 | 1 | 200 × 20 |
| 99,9 | 99,9 | 212 | 301 | 313 | 28 | 200 × 999 |
| 250 | 250 | 207 | 300 | 312 | 66 | 200 × 2 500 |
| 399,9 | 399,9 | 215 | 302 | 314 | 101 | 200 × 3 999 |
| 500 | 500 | 212 | 303 | 314 | 126 | 200 × 5 000 |

**Lecture** : stable jusqu'à 500 req/s (plafond de LoadPilot), identique à la première mesure (écarts ≤ 4 ms sur le P95). Aucune limite ne doit être rapportée.

### R2 — `delay`, `CAPACITY_RPS=50`

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 196 | 292 | 293 | 1 | 200 × 20 |
| 44,9 | 44,9 | 216 | 301 | 310 | 13 | 200 × 449 |
| 50 | 50 | 235 | 334 | 350 | 17 | 200 × 500 |
| 55 | 55 | 429 | 525 | 549 | 28 | 200 × 550 |
| 60 | 60 | 634 | 736 | 755 | 43 | 200 × 600 |
| 63 | 63 | 761 | 856 | 869 | 53 | 200 × 630 |
| 65 | 65 | 824 | 930 | 952 | 60 | 200 × 650 |
| 69,9 | 69,9 | 1 032 | 1 133 | 1 154 | 79 | 200 × 699 |

**Lecture** : stable jusqu'à 50 ; dégradé dès 55 (P95 ×1,8) ; P95 ×3 vers 63-65 (seuil V1) ; aucun plateau ni erreur avant 100 req/s (503 au-delà du double). **Capacité soutenable ≈ 50**, défaillance par latence vers 63-65, saturation non atteinte dans cette plage.

### R3 — `queue`, `MAX_CONCURRENCY=20`, `MAX_QUEUE=100`

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 209 | 276 | 289 | 1 | 200 × 20 |
| 60 | 60 | 214 | 302 | 311 | 19 | 200 × 600 |
| 79,9 | 79,9 | 216 | 302 | 312 | 22 | 200 × 799 |
| 89,9 | 89,9 | 214 | 304 | 318 | 25 | 200 × 899 |
| 95 | 95 | 226 | 313 | 332 | 27 | 200 × 950 |
| 100 | 100 | 482 | 667 | 725 | 67 | 200 × 1 000 |
| 105 | 101,6 | 1 043 | 1 313 | 1 348 | 122 | 200 × 1 016, 503 × 34 |
| 109,9 | 102,4 | 1 148 | 1 315 | 1 353 | 122 | 200 × 1 024, 503 × 75 |
| 120 | 100,7 | 1 189 | 1 327 | 1 350 | 123 | 200 × 1 007, 503 × 193 |

**Lecture** : stable jusqu'à 95 ; dégradé à 100 (une file se forme, P95 ×2,4) ; **plateau du débit réussi ≈ 101 req/s** (théorie : 20 / 0,2 s = 100) ; 503 dès 105 (3,2 %), 6,8 % à 110, 16 % à 120 (file pleine). **Capacité soutenable ≈ 95**, saturation ≈ 101, défaillance ≈ 110.

### R4 — `errors`, `CAPACITY_RPS=60`

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 226 | 310 | 315 | 1 | 200 × 20 |
| 40 | 40 | 202 | 301 | 312 | 12 | 200 × 400 |
| 55 | 55 | 214 | 303 | 315 | 16 | 200 × 550 |
| 60 | 58,9 | 211 | 302 | 309 | 17 | 200 × 589, 500 × 11 |
| 65 | 59,1 | 205 | 301 | 307 | 19 | 200 × 591, 500 × 59 |
| 70 | 59,4 | 194 | 297 | 309 | 20 | 200 × 594, 500 × 106 |
| 80 | 60 | 177 | 297 | 308 | 21 | 200 × 600, 500 × 200 |
| 100 | 60 | 143 | 289 | 305 | 26 | 200 × 600, 500 × 400 |

**Lecture** : la latence **ne bouge pas** (la médiane baisse même, les 500 sont rapides) ; le débit réussi plafonne à 60 ; 500 dès 60 (1,8 %), 9 % à 65, 15 % à 70. **Capacité soutenable ≈ 55-60**, défaillance par erreurs techniques ≈ 62-65. La V1 ne peut pas le voir (ni P95, ni refus, ni débit brut, qui compte les 500).

### R5 — `ratelimit`, `CAPACITY_RPS=80`

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 212 | 305 | 310 | 1 | 200 × 20 |
| 60 | 60 | 218 | 303 | 311 | 18 | 200 × 600 |
| 75 | 75 | 211 | 300 | 307 | 22 | 200 × 750 |
| 80 | 78,5 | 205 | 301 | 310 | 23 | 200 × 785, 429 × 15 |
| 85 | 78,8 | 206 | 300 | 307 | 24 | 200 × 788, 429 × 62 |
| 90 | 79,1 | 189 | 299 | 308 | 25 | 200 × 791, 429 × 109 |
| 100 | 79,8 | 186 | 293 | 306 | 28 | 200 × 798, 429 × 202 |

**Lecture** : plateau à 80 ; 429 dès 80 (1,9 %), 7,3 % à 85, 20 % à 100 ; latence inchangée. **Capacité soutenable ≈ 75-80**, défaillance « limitation de débit » ≈ 82-85.

### R7 — sans limite, `GET /api/account/balance?latency=500`

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 512 | 518 | 527 | 2 | 200 × 20 |
| 20 | 20 | 509 | 519 | 524 | 11 | 200 × 200 |
| 50 | 50 | 509 | 519 | 534 | 29 | 200 × 500 |
| 100 | 100 | 510 | 520 | 543 | 58 | 200 × 1 000 |

**Lecture** : la cible tient au moins 100 req/s à 500 ms ; toute limite trouvée en dessous avec 10 VUs (10 / 0,5 s = 20 req/s) est celle de LoadPilot.

### R8 — `delay` 50, Session + CSRF (instance du port 8888), endpoint métier avec une session déjà ouverte

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 2 | 188 | 301 | 308 | 1 | 200 × 20 |
| 45 | 45 | 204 | 299 | 310 | 13 | 200 × 450 |
| 50 | 50 | 234 | 333 | 351 | 16 | 200 × 500 |
| 55 | 55 | 441 | 539 | 557 | 28 | 200 × 550 |
| 59,9 | 59,9 | 642 | 742 | 758 | 43 | 200 × 599 |
| 65 | 65 | 828 | 937 | 952 | 59 | 200 × 650 |

**Lecture** : sans connexions supplémentaires, la cible se comporte exactement comme R2. Cette mesure montre aussi que l'instance 8888 (code d'avant P0) et le code P0 du modèle `delay` sont équivalents.

### R6 — `delay` 50 + `ERROR_RATE=7 ERROR_RATE_READS=1` (mesure du 17/12/2026 à 18:53)

| Envoyé | Réussi | P50 | P95 | P99 | En vol ≤ | Statuts |
|---|---|---|---|---|---|---|
| 2 | 1,9 | 177 | 311 | 312 | 1 | 200 × 19, 409 × 1 |
| 45 | 42,2 | 204 | 299 | 312 | 13 | 200 × 422, 409 × 21, 500 × 7 |
| 50 | 45,8 | 224 | 335 | 356 | 16 | 200 × 458, 409 × 38, 500 × 4 |
| 55 | 50,9 | 439 | 529 | 553 | 29 | 200 × 509, 409 × 29, 500 × 12 |
| 60 | 56,2 | 638 | 737 | 758 | 44 | 200 × 562, 409 × 27, 500 × 11 |
| 63 | 58,6 | 751 | 859 | 872 | 53 | 200 × 586, 409 × 33, 500 × 11 |
| 65 | 61,4 | 842 | 939 | 958 | 60 | 200 × 614, 409 × 20, 500 × 16 |
| 70 | 65,6 | 1 028 | 1 130 | 1 154 | 78 | 200 × 656, 409 × 37, 500 × 7 |

**Lecture** : latence identique à R2 à chaque palier (P95 335 / 529 / 737 / 859 / 939 / 1 130 contre 334 / 525 / 736 / 856 / 930 / 1 133) ; 5,0 à 8,4 % d'erreurs à **tous** les paliers, de 2 à 70 req/s, sans tendance avec la charge (409 : 3,1 à 7,6 % ; 500 : 0 à 2,5 %). **Capacité soutenable ≈ 50**, défaillance par latence vers 63-65, comme R2 ; les erreurs sont du bruit, pas une défaillance.

Vérification de l'option avant la mesure : instance avec `ERROR_RATE=100%` sans `ERROR_RATE_READS` → 80 lectures sur 80 en 200, aucune métrique ajoutée ; instance R6 → 200 lectures : 187 × 200, 8 × 409, 5 × 500, comptées par `banking_simulated_read_errors_total` ; sans jeton → 401 (pas de tirage).

Écart attendu sonde / LoadPilot : la sonde est en boucle ouverte sur des paliers tenus ; LoadPilot monte en continu avec un réservoir de VUs. Ses points sont donc situés à ± 5 × la vitesse de montée près (précision de la V1), et à ± 5 % près après l'affinage V2.

---

## 3. Essais V1 de référence

### 3.1 Conditions

| | |
|---|---|
| Date | 17/12/2026, de 14:41 à 15:05 (R3-R8), puis de 18:53 à 19:03 (R6 redéfini, R1 refait) (heure du poste) ; une exécution à la fois ; poste maintenu éveillé (aucun événement de veille 506 / 507 pendant les mesures ; le dernier, à 18:18, précède la seconde série) |
| Moteur | V1, **non modifié** (aucun fichier du backend ni du frontend touché) |
| Compte | `admin-test` (Super administrateur), appels à l'API REST de LoadPilot |
| Application R3-R7 | « Cible témoin capacité (8889) » (`929f53f3-ca1b-4403-8180-66cd6a336478`) : `http://localhost:8889`, Jeton Bearer `TEST-TOKEN-123` (jeton de démo public de banking-test-api), vérification `/api/auth/verify` |
| Application R8 | « Cible témoin capacité — Session (8888) » (`61cfab2a-d3c6-4e33-a281-f2243a454dd1`) : `http://localhost:8888`, Session en formulaire `{"username": "agent001", "password": "test123"}` (compte de démo fictif), cookie `BANK_SESSION`, vérification `/api/auth/verify` ; protection CSRF : `GET /api/csrf`, en-tête de réponse `X-CSRF-Token` envoyé dans `X-CSRF-Token`, écritures, portée par VU, **jeton aussi à la connexion** |
| Scénarios (mode Point de rupture, une étape « Solde du compte » `GET /api/account/balance`, statut attendu 2xx-3xx, aucun autre réglage) | « Référence capacité — solde (+1) » `acfaf4de` (R3, R5, R6) ; « … (+2) » `b4668e3a` (R4) ; « … (+10) » `d0ad5752` (R1, créé pour la reprise) ; « … solde lent (+1) » `bd516a6d`, paramètre `latency=500` (R7) ; « … session (+1) » `6b11f660` (R8) |
| Cible R1, R3-R7 | une instance de banking-test-api par profil sur le port 8889, code P0 (avec `ERROR_RATE_READS` pour R6 et R1), bannière vérifiée avant chaque essai, arrêtée après |
| Cible R8 | instance existante du port 8888 (pid 26252, démarrée le 16/12/2026 à 14:53, **code d'avant P0**) : `CSRF_MODE=session`, `CSRF_LOGIN=1`, `ERROR_RATE=0`, `CAPACITY_RPS=50`, sessions de 1 800 s, expiration → 401. Vérifiée avant l'essai : `/health` 200 ; connexion sans jeton → 403 ; `GET /api/csrf` → jeton et cookie `CSRF_SESSION` ; connexion avec jeton → 302 et `BANK_SESSION` ; solde et vérification → 200. Équivalence avec le code P0 : R6 (code P0) reproduit R2 (ancien code) au chiffre près, et la sonde R8 est identique à celle de R2 |
| Limite de VUs (R7) | sauvegardée avant (`limits.virtual-users-per-test` = 200, les 5 autres limites aussi), **10** pendant R7 (de 14:57:07 à 14:58:07, puis de 14:58:52 à 15:00:29), restaurée et vérifiée en base : 6 valeurs identiques à l'état initial, `updated_by` inchangé (`admin-test`), seules les dates `updated_at` ont changé ; 4 entrées dans le journal d'audit |

### 3.2 Synthèse

| # | Exécution | Statut V1 | Résultat V1 | Vérité terrain | Écart | Diagnostic |
|---|---|---|---|---|---|---|
| R1 | `9ab937bb` (11/2026, existant) | Réussie | aucune rupture jusqu'à 500 req/s, 128 VUs | stable jusqu'à 500 | — | correct ; conditions d'origine non garanties (remplacé par la reprise) |
| R1 | `3efce654` (reprise, +10) | Réussie | « au moins 500 req/s », 132 VUs, limite « débit cible maximal » | stable jusqu'à 500 | — | **correct** : aucune fausse limite ; 30 s tenues à 500 req/s, P95 ≤ 312 ms, 0 erreur |
| R2 | `0ec23b40` (28/11/2026, existant) | Seuils dépassés | 63 req/s (± 5), P95 942 ms (308), 33 VUs | soutenable ≈ 50, P95 ×3 vers 63-65 | +26 % / soutenable | **détection tardive** : point de défaillance par latence, pas capacité |
| R3 | `32ac24a6` | Seuils dépassés | 113 req/s (± 5), P95 1 246 ms (308) et 5,1 % de refus, 74 VUs | soutenable ≈ 95, saturation ≈ 101, défaillance ≈ 110 | +19 % / soutenable, +12 % / saturation | **détection tardive** ; plateau visible dans les données mais non détecté |
| R4 | `6e32181c` | **Réussie** | « au moins 500 req/s », 32 VUs | plateau à 60, 500 dès 60 | — | **faux négatif majeur** : 79,5 % d'échecs sur l'essai |
| R5 | `71d1517e` | Seuils dépassés | 83 req/s (± 5), 7,3 % de refus (429), 21 VUs | limite 80, 7,3 % de 429 à 85 | +4 % | **correct** ; « débit obtenu 99,8 % » trompeur (compte les 429) |
| R6 | `a932913d` (profil d'origine) | Seuils dépassés | 63 req/s (± 5), P95 942 ms (308), 36 VUs | = R2 | 0 / R2 | **reproductible** (identique à `0ec23b40`) ; profil non conforme : 0 erreur, le bruit n'a pas été testé |
| R6 | `5d6869f1` (redéfini, `ERROR_RATE_READS`) | Seuils dépassés | 63 req/s (± 5), P95 942 ms (308), 33 VUs ; critère latence seul, refus 0 % | = R2, 5 à 8,4 % d'erreurs stables | 0 / R2 | **correct, aucun faux diagnostic** : 6,66 % d'erreurs (409 et 500) sans effet sur la référence ni sur le point |
| R7 | `0f6b1ecc` | Échouée | « Application injoignable » | — | — | **essai invalide**, erreur de manipulation : cible non démarrée (lancée dans le mauvais dossier). Réaction de LoadPilot correcte. Exécution laissée dans l'historique |
| R7 | `5468851f` | Réussie | « au moins 22 req/s », limite « utilisateurs virtuels par test » (10 VUs) | la cible tient ≥ 100 req/s | — | **correct** : limite de LoadPilot reconnue, aucune fausse rupture |
| R8 | `8776a476` | Seuils dépassés | 58 req/s (± 5), P95 1 648 ms (308), 29 VUs | cible seule = R2 (P95 ×3 vers 63-65) | −5 req/s / R2 | **point avancé par les requêtes auxiliaires** de LoadPilot, non signalées dans le résultat |

Essai à +40 connu sur R2 : `a54debb7` (30/11/2026), rupture « vers 42 req/s (± 200) », refus 59,2 % — illustre la perte de précision d'une montée rapide.

### 3.3 Détail par essai

Chronologies à l'intervalle de 1 s, débit offert recalculé (2 + vitesse × (t − 39)). Rapports et chronologies bruts conservés hors du dépôt, dans le dossier temporaire de la session.

#### R1 — sans limite, reprise à +10 (`3efce654`, 119 s, 27 380 requêtes, 0 % d'erreurs)

- **Paramètres** : instance P0 sur le port 8889, `ERROR_RATE=0`, sans capacité simulée ; scénario « … (+10) » `d0ad5752` ; limites applicatives inchangées (200 VUs par test, 500 req/s, 3 600 s).
- **Résultat V1** : « Réussie — capacité d'au moins 500 req/s avec 132 utilisateurs virtuels : aucune rupture avant la limite de LoadPilot (débit cible maximal). C'est une borne basse, pas la capacité de l'application. »
- **Chronologie** : 500 req/s offertes à 89 s ; maintien de 89 à 119 s, débit obtenu 486 à 512 req/s par seconde (490,7 en moyenne, 98 %) ; P95 de 296 à 312 ms sur toute la montée et le maintien (308 à la référence) ; 131-132 VUs (loi de Little : 500 × 0,214 s × 1,2 ≈ 128).
- **Écart** : aucun ; la sonde mesure P95 303 ms à 500 req/s.
- **Analyse** : **correct**, aucun faux positif à vitesse rapide sur une cible saine ; borne basse correctement libellée.

#### R6 — `delay` 50 + `ERROR_RATE=7 ERROR_RATE_READS=1` (`5d6869f1`, 117 s, 3 019 requêtes, 6,66 % d'erreurs)

- **Paramètres** : instance P0 sur le port 8889, `CAPACITY_RPS=50 ERROR_RATE=7 ERROR_RATE_READS=1` (taux prévu au §1, non modifié) ; scénario « … (+1) » `acfaf4de`, inchangé depuis R3.
- **Résultat V1** : « Point de rupture vers 63 req/s offertes et 33 utilisateur(s) virtuel(s), à 1 min 40 s du début : P95 de 942 ms, 3,1 × la baseline (308 ms) » ; critère **latence seul** ; refus 0 % ; obtenu 60 req/s (92,3 %, erreurs comprises) ; confirmé à 115 s ; pic 114 VUs, 78 req/s offertes.
- **Erreurs** : 201 = 151 × 409 + 50 × 500 (5,0 % et 1,7 %) ; par phase : référence 5,0 % (4 / 80), montée jusqu'à 50 req/s 7,1 %, de 51 à 63 req/s 7,0 %, après 5,9 % : **aucune tendance avec la charge**.
- **Écart** : 0 avec R2 (`0ec23b40`) et avec R6 d'origine (`a932913d`) : même point, même P95, même référence de 308 ms.
- **Analyse** :
  - **correct, aucun faux diagnostic** : le bruit ne déplace ni la référence ni le point, et n'est jamais pris pour un refus.
  - Nuance importante : la V1 ignore ces erreurs **pour la même raison** qu'elle rate R4. Elle ne regarde ni les 500 ni les 409, donc elle ne peut pas confondre un bruit avec une défaillance, mais elle ne voit pas non plus une vraie défaillance par erreurs.
  - La V2 devra tenir les deux à la fois : rester muette sur R6 et détecter R4. C'est l'objet du test z et de l'écart d'au moins 1 point (conception §4.1), et du point de vigilance sur la référence courte (conception §8, P3).

#### R3 — `queue` (`32ac24a6`, 167 s, 8 132 requêtes, 3,36 % d'erreurs)

- **Résultat V1** : début de l'anomalie à 2 min 30 s (150 s), confirmée à 2 min 45 s ; critères P95 et refus ; offert 113 (115 en moyenne sur la fenêtre), obtenu 101,4 (88 %) ; pic 150 VUs, 128 req/s offertes.
- **Chronologie** : P95 ≈ 300 ms jusqu'à 96 req/s offertes ; 352 à 100, 427 à 105 (×1,4), 638 à 110 (×2,1), 862 à 113, 1 176 à 116 ; débit obtenu **plafonné à 93-103 req/s de 100 à 116 req/s offertes** (saturation) ; premiers 503 à 116 ; VUs 33 → 147 en 15 s.
- **Écart** : le point rapporté (113) est le début de la défaillance (503 ≥ 5 %, P95 ×4), pas la capacité (95) ni la saturation (≈ 101). Le critère « débit » V1 (< 80 % de l'offert) ne s'est jamais déclenché : 85-90 %.
- **Analyse** : pas de faux positif ni de faux négatif, mais un **point tardif** ; la saturation est dans les données et nécessite le critère de pente V2.

#### R4 — `errors` 60 (`6e32181c`, 318 s, 77 220 requêtes, **79,46 % d'erreurs**)

- **Résultat V1** : « Réussie — capacité d'au moins 500 req/s avec 32 utilisateurs virtuels : aucune rupture avant la limite de LoadPilot (débit cible maximal) ».
- **Chronologie** : 500 dès ≈ 60 req/s offertes, 878 erreurs par intervalle de 2 s à 500 req/s (≈ 88 %) ; P95 **en baisse** de 293 à 224 ms (500 rapides) ; « débit obtenu » = offert (il compte les 500) ; 32 VUs suffisent.
- **Écart** : capacité réelle 60, résultat « ≥ 500 ».
- **Analyse** : **faux négatif** : aucun critère V1 ne regarde les erreurs autres que 429 / 502-504 / timeouts / connexions refusées. Le rapport se contredit (« Réussie » à côté de « taux d'erreur 79,46 % »). Corrigé en V2 par la classification B et le débit réussi.

#### R5 — `ratelimit` 80 (`71d1517e`, 136 s, 4 846 requêtes, 3,71 % d'erreurs)

- **Résultat V1** : début à 2 min 0 s, confirmé à 2 min 15 s, critère « refus » 7,3 %, offert 83 (85 sur la fenêtre), P95 308 (×1), 21 VUs.
- **Chronologie** : premiers 429 à 81 req/s offertes, P95 plat (≈ 300 ms).
- **Écart** : +3 à +4 req/s sur la limite (80) ; à 85 req/s, la sonde mesure exactement 7,3 % de 429.
- **Analyse** : **correct**. Deux défauts de lecture : critère nommé « refus » générique (pas « limitation de débit ») ; « débit obtenu 84,8 req/s (99,8 %) » compte les 429 alors que le débit réussi est ≈ 79.

#### R6 d'origine — `delay` 50 + `ERROR_RATE=7` sans `ERROR_RATE_READS` (`a932913d`, 117 s, 2 972 requêtes, 0 % d'erreurs)

- **Résultat V1** : début à 1 min 40 s, P95 942 ms (×3,06), offert 63 (65), obtenu 53,6 (82,5 %), 36 VUs, pic 106 VUs.
- **Écart** : identique à R2 (`0ec23b40`, même 63 req/s, même 942 ms).
- **Analyse** : **reproductibilité confirmée** à trois semaines d'écart, et entre ancien code et code P0. Mais **0 erreur** : `ERROR_RATE` ne concerne que les routes d'écriture (`rollSimulatedOutcome`), le profil n'a donc pas testé l'effet du bruit. Le débit obtenu (82,5 %) était à 2,5 points du critère « débit » V1.

#### R7 — limite de LoadPilot (`5468851f`, 90 s, 887 requêtes, 0 % d'erreurs)

- **Résultat V1** : « Réussie — capacité d'au moins 22 req/s avec 10 utilisateurs virtuels : aucune rupture avant la limite de LoadPilot (utilisateurs virtuels par test) » ; maintien à 22 req/s offertes à partir de 59 s ; P95 de référence 538 ms.
- **Chronologie** : 10 VUs dès 54 s, débit obtenu plafonné à 19-20 req/s (10 / 0,5 s), P95 stable ≈ 518 ms, aucune erreur.
- **Écart** : la cible tient ≥ 100 req/s (sonde) ; le résultat est une borne basse correctement libellée.
- **Analyse** : **correct**, aucune confusion entre la limite de LoadPilot et la cible. Le critère « débit » a bien été suspendu (réservoir à sa limite).

#### R8 — Session + CSRF (`8776a476`, 113 s, 2 569 requêtes, 5,96 % d'erreurs)

- **Résultat V1** : début à 1 min 35 s, P95 1 648 ms (×5,35), offert 58 (60), obtenu 40,4 (67 %), refus 2 %, 29 VUs, pic 194 VUs. **Requêtes auxiliaires** : 205 connexions (63 échouées), 220 récupérations du jeton CSRF (15 échouées), 0 renouvellement.
- **Chronologie** : P95 > 462 ms (1,5 × réf.) dès 53 req/s, ×3 dès 57 ; VUs 14 → 29 (87-94 s), puis 65 → 130 → 194 ; débit obtenu en dents de scie (7 à 122 req/s) ; 503 sur `GET /api/csrf` et sur la connexion (« jeton CSRF de la connexion non obtenu : GET /api/csrf a répondu HTTP 503 »).
- **Écart** : −5 req/s par rapport à R2, pour la même cible.
- **Analyse** : chaque nouveau VU envoie 2 requêtes auxiliaires (jeton, connexion) qui comptent dans la capacité de la cible ; la croissance du réservoir (×2 par seconde) crée des vagues de connexions qui accélèrent la dégradation. Le point n'est pas un faux positif (la cible reçoit réellement plus de 60 req/s au total), mais il est **exprimé en requêtes métier sans mention de la charge auxiliaire** : lecture trompeuse, que la précision C de la V2 corrige.

### 3.4 Bilan des faux positifs et faux négatifs

| Type | Essais | Cause | Correction prévue |
|---|---|---|---|
| Faux négatif | R4 | erreurs 5xx ignorées ; « débit obtenu » compte les erreurs | classification B, erreurs techniques, débit réussi (P1, P3) |
| Détection tardive | R2, R3 | seuils de dégradation franche (×3) ; pas de critère de plateau | dégradation à 1,5 ×, saturation par la pente (P3) |
| Point avancé par LoadPilot, non signalé | R8 | requêtes auxiliaires des nouveaux VUs, croissance ×2 du réservoir | auxiliaires mesurées et affichées (C, P1) ; voir D15 |
| Lecture trompeuse | R4, R5 | « débit obtenu » avec erreurs ; « Réussie » avec 79 % d'erreurs ; critère « refus » générique | débit réussi / traité, classe `RATE_LIMITED` (P1, P7) |
| Faux positif | aucun (R1 sain à +10, R6 avec 6,66 % d'erreurs aléatoires) | — | garder ce résultat en V2 : R1 et R6 sont les essais de non-régression des faux positifs (P3) |
| Correct | R1, R5, R6, R7 | — | — |

### 3.5 Suites à donner

- **R6** : redéfini et refait (D16 validée) ; option `ERROR_RATE_READS` de banking-test-api, aucune donnée de démo créée.
- **R1** : refait avec `ERROR_RATE=0` et +10.
- **D15** : validée ; mesures séparées et règles d'analyse dans la conception (§3.4). La limitation éventuelle de la croissance du réservoir en mode Session se décide en P5, avec les données de P3.

---

## 4. Essais V2

À remplir en P3 (points observés pendant les essais V1) puis en P5 (V2 décisionnelle). Encadrements attendus : [POINT_DE_RUPTURE_V2.md §9.3](POINT_DE_RUPTURE_V2.md).

| # | Exécution | Phase (P3 / P5) | Capacité soutenable | Dégradation | Saturation | Défaillance | Écart à la vérité terrain | Verdict |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |

---

## 5. Journal de calibrage

Chaque changement de seuil V2 : date, seuil, ancienne et nouvelle valeur, mesure ou calcul qui le justifie, essais relancés.

| Date | Seuil | Avant | Après | Justification | Essais relancés |
|---|---|---|---|---|---|
| | | | | | |
