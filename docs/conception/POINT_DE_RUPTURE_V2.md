# Mode « Point de rupture » V2 — conception et plan d'implémentation

| | |
|---|---|
| **Statut** | Plan validé ; phase P0 réalisée, P1 réalisée, revue terminée |
| **Objet** | Découvrir automatiquement la capacité réelle d'une application cible, sans connaître ses limites : capacité maximale soutenable, dégradation, saturation, défaillance |
| **Point de départ** | Audit du mode actuel (V1) : mécanique solide mais un seul point (dégradation franche), arrêt immédiat, erreurs 500 ignorées, pas d'affinage |
| **Références chiffrées** | [REFERENCES_POINT_DE_RUPTURE_V2.md](REFERENCES_POINT_DE_RUPTURE_V2.md) (vérité terrain des cibles témoins, essais V1) |

Règle absolue : LoadPilot ne reçoit **aucune** capacité prédéfinie de la cible. Les modèles de capacité de banking-test-api fabriquent des cibles aux limites connues pour **vérifier** LoadPilot ; LoadPilot ne lit jamais leurs réglages.

---

## 1. Ce que le résultat doit dire

### 1.1 Vocabulaire

| Notion | Définition | Question à laquelle elle répond |
|---|---|---|
| **Capacité maximale soutenable** | Le plus haut niveau de charge auquel l'application garde des performances **acceptables** : latence proche de la référence, débit réussi qui suit la charge, pas de hausse significative des erreurs techniques. Concrètement : le **dernier niveau stable** avant le premier point confirmé (dégradation, saturation ou défaillance). | Jusqu'où l'application fonctionne-t-elle correctement ? |
| **Point de dégradation** | Premier niveau où les performances se détériorent de façon confirmée (latence ou erreurs techniques), même si l'application traite encore tout. | À partir d'où les performances baissent-elles ? |
| **Point de saturation** | Premier niveau où le débit de réponses traitées cesse de suivre la charge envoyée (plateau). | À partir d'où l'application ne peut plus absorber plus ? |
| **Point de défaillance** | Premier niveau où l'application échoue réellement ou atteint un état critique : erreurs techniques en masse, refus, effondrement du débit, latence sévère. | À partir d'où ne traite-t-elle plus correctement les requêtes ? |

Pour chaque point : **dernier niveau stable**, **premier niveau dégradé**, critères, mesures au début de l'anomalie, précision.

### 1.2 Règles de présentation (interface, rapport, PDF, comparaison, série)

1. **La capacité maximale soutenable est le chiffre principal.** Elle s'affiche en premier, avec son encadrement (« entre 95 et 100 req/s »).
2. **Le point de défaillance n'est jamais présenté comme la capacité.** Libellé fixe : « Point de défaillance — l'application échoue au-delà ; ce n'est pas une charge à viser ».
3. Un point non atteint est dit explicitement : « Saturation : non observée avant la défaillance », « Défaillance : non atteinte jusqu'à 500 req/s (limite de LoadPilot) ».
4. Les quatre notions apparaissent dans l'ordre des charges, sur une même échelle, pour lire d'un coup d'œil « fonctionne bien → se dégrade → sature → échoue ».
5. Une capacité bornée par LoadPilot est une **borne basse** (« au moins 500 req/s »), jamais une capacité mesurée.
6. Les charges sont exprimées en **requêtes métier par seconde réellement envoyées**, avec la charge totale reçue par la cible quand des requêtes auxiliaires existent (§3.3).

### 1.3 Exemple de lecture attendue (cible témoin `queue`, vérité terrain mesurée en P0)

```
Capacité maximale soutenable   ≈ 95 req/s   (stable à 95, dégradé à 100)
Dégradation                    100 req/s    P95 667 ms (référence 276 ms) — une file se forme
Saturation                     ≈ 101 req/s  le débit traité plafonne alors que l'envoyé monte
Défaillance                    ≈ 110 req/s  7 % de 503 à 110, 16 % à 120 (file pleine)
                               → l'application échoue au-delà ; ce n'est pas une charge à viser
```

---

## 2. Décisions

### 2.1 Décisions D1 à D10 (validées, avec les précisions A à E)

| # | Décision |
|---|---|
| **D1** | **Statut** : « Seuils dépassés » dès qu'une saturation ou une défaillance est confirmée ; dégradation seule → « Réussie » avec mention ; aucun point jusqu'aux limites de LoadPilot → « Réussie », borne basse. Compatibilité : les colonnes V1 `breakpoint_*` sont remplies depuis le **point de défaillance** (séries et comparaisons V1 inchangées), mais pour une exécution V2 l'interface, le rapport, la série et la comparaison utilisent **la capacité maximale soutenable** comme valeur principale (précision A) — jamais `breakpoint_*`. |
| **D2** | Le critère V1 « P95 > 3 × référence et > référence + 200 ms » est conservé comme critère de **défaillance** (latence sévère) : continuité des chiffres avec les essais V1. |
| **D3** | Affinage activé par défaut, désactivable dans le scénario. Il porte **d'abord sur la capacité maximale soutenable** (encadrement dernier stable / premier dégradé) ; les paliers classent aussi la saturation, affinée dans le même passage si le budget le permet (précision A). |
| **D4** | Seuils V2 dans `application.yml` (`loadpilot.stress.v2.*`), copiés sur l'exécution (le rapport cite les seuils appliqués) ; pas d'écran de réglage pour l'instant. |
| **D5** | Fenêtres et points conservés aussi longtemps que l'exécution, comme le rapport figé (au plus 720 lignes par heure de test). |
| **D6** | P99 : mesuré et affiché ; critère de dégradation seulement à partir de 100 réponses dans la fenêtre, après calibrage en P3. |
| **D7** | Ressources de la cible (CPU / RAM) : annotation, jamais critère de décision. |
| **D8** | Budgets après la première dégradation : 180 s et 2 × le niveau de dégradation, puis récupération. |
| **D9** | Référence en échec (moins de 90 % de réussites attendues) → « Échouée — le scénario échoue déjà à faible charge ». |
| **D10** | Débit de référence gardé à 2 req/s (continuité V1). |

### 2.2 Précisions intégrées

| | Précision | Où elle s'applique |
|---|---|---|
| **A** | Capacité soutenable et défaillance distinctes ; défaillance jamais présentée comme capacité | §1, D1, D3, §6.3, §7 |
| **B** | Classification des réponses cohérente avec le scénario : statuts attendus, assertions, erreurs techniques ; les 4xx ne sont pas automatiquement des erreurs de performance | §3.2, §4 |
| **C** | Requêtes auxiliaires (Session, CSRF, OAuth2 / Connexion auto) mesurées et affichées à part, ni ignorées ni comptées deux fois | §3.3 |
| **D** | V1 inchangée pour les anciennes exécutions ; V2 séparée et activée progressivement | §2.3, §5 |
| **E** | P3 en observation seule avant que la V2 décide ; comparaison à la V1 et calibrage | §8 (P3) |

### 2.3 Séparation V1 / V2 (précision D)

- **Version portée par l'exécution** : `execution.stress_algorithm` (null ou 1 = V1, 2 = V2), copiée au lancement ; une exécution garde sa version pour toujours.
- **Code V1 intact** : `BreakpointDetector`, `BreakpointWatcher` (chemin V1), `StressRamp` (rampe V1), `StressSynthesis`, `StressResultCard` restent le chemin des exécutions V1. Aucune modification de leur comportement ; leurs tests restent inchangés et verts.
- **Code V2 dans un paquet séparé** : `com.loadpilot.backend.service.execution.capacity` (backend), composants `Capacity*` (frontend).
- **Activation** : variable serveur `LOADPILOT_STRESS_ALGORITHM` = `v1` (défaut jusqu'à la fin de P5) ou `v2`. L'observation V2 (P3) tourne sur toutes les exécutions stress V1 sans rien décider.
- **Séries** : une série ne mélange pas les versions (sinon `NOT_COMPARABLE`).
- **Données ajoutées, jamais modifiées** : nouvelles tables et colonnes nullables ; les exécutions existantes ne sont pas réécrites.

---

## 3. Mesures

### 3.1 Une fenêtre de 5 s (`WindowMetrics`)

| Groupe | Champs |
|---|---|
| Charge métier | consigne moyenne, **envoyé réel** (créneaux pris), utilisateurs virtuels, réservoir en retard, requêtes en vol (moyenne, pente) |
| Charge auxiliaire | envoyé par type (connexion Session, jeton CSRF, jeton OAuth2 / Connexion auto), P95, échecs ; débit total reçu par la cible ; VUs créés et vagues (§3.4) |
| Réponses métier | terminées/s, **réussies/s**, **traitées sans erreur technique/s** |
| Classes de résultats | comptes par classe (§3.2) |
| Latence métier | P50, P95, P99, moyenne (réponses reçues), histogramme à 5 % |
| Santé de LoadPilot | CPU processus, CPU machine, temps en GC, retard de réveil (P95) |
| Cible (si monitoring) | CPU, RAM |
| Verdict | phase, état, critères vrais par détecteur, raison si non jugée |

Mesures et justifications :

- **Envoyé réel** : compté dans `VirtualUserLoop` au moment où le créneau est pris, juste avant l'envoi. La consigne n'est plus utilisée pour juger.
- **Décalage envoi / réception** : une pente « traitées / envoyées » n'est pas biaisée par le décalage ; le rapport traitées / envoyées compare à l'envoyé d'une latence moyenne plus tôt (sinon biais = vitesse × latence / envoyé).
- **Histogramme à 5 %** (au lieu de 15 %) : un seuil de 1,5 × la référence doit couvrir plusieurs classes ; environ 320 Ko par exécution. Le mode manuel ne s'en sert que pour le suivi en direct.

### 3.2 Classification des résultats (précision B)

La classification suit **la configuration de l'étape** : statut attendu (`expectedStatus`, sinon 2xx-3xx), vérifications du corps et du JSON, temps maximal de l'étape (`maxResponseTimeMs`). « Inattendu » veut dire « différent de ce que l'étape attend ».

| Classe | Définition | Famille | Débit réussi | Débit traité | Critères |
|---|---|---|---|---|---|
| `SUCCESS` | Statut attendu et vérifications réussies — y compris un 4xx ou 5xx **attendu** par l'étape (ex. étape qui teste un 404) | réussite | oui | oui | — |
| `SLOW_STEP` | Réponse correcte mais au-delà du temps maximal de l'étape | performance (latence) | non | oui | latence uniquement (déjà vue par le P95, jamais comptée comme erreur) |
| `ASSERTION` | Statut attendu, mais vérification du corps / JSON en échec | fonctionnelle | non | oui | signalée ; voir D12 |
| `CLIENT_4XX` | 4xx inattendu hors 429 (404, 409, 422…) | fonctionnelle | non | oui | signalée ; voir D12 |
| `AUTH` | 401 / 403 inattendu restant après le renouvellement de session ou de jeton | fonctionnelle (authentification) | non | oui | signalée ; voir D12 |
| `RATE_LIMITED` | 429 inattendu | technique (refus) | non | non | refus, nommé « limitation de débit » |
| `SERVER_5XX` | 500, 501, 505… inattendu | technique (serveur) | non | non | erreurs techniques |
| `UNAVAILABLE` | 502, 503, 504 inattendu | technique (refus) | non | non | refus |
| `TIMEOUT` | délai dépassé | technique (refus) | non | non | refus |
| `CONNECTION_REFUSED` | connexion refusée | technique (refus) | non | non | refus |
| `NETWORK_OTHER` | autre erreur réseau (réinitialisation, DNS…) | technique | non | non | erreurs techniques |

- **Erreurs techniques** = `RATE_LIMITED`, `SERVER_5XX`, `UNAVAILABLE`, `TIMEOUT`, `CONNECTION_REFUSED`, `NETWORK_OTHER`. Elles seules alimentent les critères d'erreurs de la dégradation et de la défaillance.
- **Échecs fonctionnels** = `ASSERTION`, `CLIENT_4XX`, `AUTH`. Toujours comptés, affichés à part (« échecs fonctionnels »), comparés à la référence ; une hausse significative sous charge est signalée (« les échecs fonctionnels augmentent avec la charge ») sans être, par défaut, une erreur de performance (D12).
- **Débit traité** = réponses sans erreur technique : c'est lui qui sert à la saturation, pour qu'un défaut fonctionnel déjà présent au calme ne ressemble pas à un plateau.
- **Débit réussi** = `SUCCESS` seulement : affiché à côté, c'est le débit utile pour le métier.
- Les classes se déduisent de `StepOutcome` et du résultat des vérifications, sans changer le modèle des résultats enregistrés ; le mode manuel ne change pas.

### 3.3 Requêtes auxiliaires (précision C)

| Type | Origine | Aujourd'hui |
|---|---|---|
| Connexion Session | `SessionLogin` (connexion de chaque VU, reconnexions) | hors résultats, compteurs globaux `session_*` |
| Jeton CSRF | `CsrfProtection` (récupération, renouvellement après 403) | hors résultats, compteurs globaux `csrf_*` |
| Jeton OAuth2 / Connexion auto | `RenewableApplicationAuth` | hors résultats, compteurs globaux `auth_token_*` |

Règles V2 :

1. **Mesurées par fenêtre et par type** : envoyées/s, P95, échecs ; les compteurs globaux existants restent inchangés.
2. **Jamais mélangées aux requêtes métier** : latence, réussite, débit et critères se calculent sur les requêtes métier seules — pas de double comptage.
3. **Jamais ignorées** : la **charge totale reçue par la cible** = métier + auxiliaires, affichée à côté de chaque point (« 98 req/s métier + 6 req/s auxiliaires = 104 req/s reçues »).
4. **Pacing inchangé** : les auxiliaires ne passent pas par le débit piloté (décision existante) ; leur part est mesurée.
5. **Garde-fou** : si la part auxiliaire varie de plus de 20 % de sa valeur sur la fenêtre de régression de la saturation (vague de reconnexions), la saturation de cette fenêtre est marquée « à confirmer » et le motif est affiché.
6. **Signal** : des échecs de connexion ou de jeton en hausse sous charge sont signalés dans le rapport (ils font déjà échouer les étapes concernées).

### 3.4 Croissance des VUs et vagues de requêtes auxiliaires (D15)

**Phénomène observé en R8** (essai V1 `8776a476`, références §3.3) :

1. **Un nouveau VU déclenche des requêtes auxiliaires** avant sa première requête métier. En mode Session avec CSRF à la connexion : `GET /api/csrf`, puis la connexion. Il faut ajouter les reconnexions (session expirée) et les nouveaux jetons CSRF (après un 403). En OAuth2 et en Connexion auto, le jeton est partagé : il n'y a pas de requête par VU, seulement les renouvellements.
2. **La croissance du réservoir crée des vagues** :
   - le réservoir suit la loi de Little (+20 %) et peut doubler chaque seconde ;
   - en R8, il passe de 65 à 130 puis à 194 VUs en quelques secondes ;
   - cela fait des dizaines de connexions et de récupérations de jeton dans la même seconde, en plus d'environ 60 req/s métier.
3. **Ces vagues peuvent dégrader la cible**, et d'abord les requêtes auxiliaires elles-mêmes :
   - en R8, des 503 sur `GET /api/csrf` et sur la connexion ;
   - 63 connexions échouées sur 205, 15 récupérations sans jeton sur 220 ;
   - un débit métier en dents de scie (7 à 122 req/s par seconde) ;
   - un point de rupture 5 req/s plus bas qu'en R2, sur la même cible sans connexions.
4. **Boucle possible** : la dégradation allonge les temps de réponse, la loi de Little réclame plus de VUs, et les nouveaux VUs envoient plus de connexions. C'est une **hypothèse** compatible avec R8, pas un fait établi.

**Mesures exigées en V2** (P1 pour les compteurs, P2 pour l'historique), par fenêtre de 5 s et aussi **par seconde** dans la chronologie, car une vague tient en 1 à 2 s et une fenêtre de 5 s la lisse :

| Groupe | Mesures |
|---|---|
| Requêtes métier | envoyées, terminées, réussies, traitées, échecs par classe (§3.2) |
| Session | connexions envoyées (premières connexions, reconnexions), échecs par classe, P95 |
| CSRF | récupérations envoyées (premières, renouvellements après 403), échecs (sans jeton, statut), P95 |
| Jeton OAuth2 / Connexion auto | demandes envoyées (initiale, anticipée, après 401), échecs, P95 |
| Débits | débit auxiliaire (somme des trois types), **débit total reçu par la cible** (métier + auxiliaire) |
| Réservoir | VUs actifs, **VUs créés** (dans la fenêtre et à la seconde), besoin calculé, croissance maximale à la seconde, VUs en attente de leur connexion |
| Vagues | pour chaque type auxiliaire : nombre dans la seconde la plus chargée de la fenêtre, et rapport à la moyenne de la fenêtre |

Les compteurs globaux existants (`session_*`, `csrf_*`, `auth_token_*`) restent inchangés. Ces mesures sont aussi enregistrées pour la V1 (P2), ce qui permet d'analyser R8 a posteriori.

**Corrélation et causalité** :

- **Aucune attribution automatique** : la V2 n'écrit jamais qu'une dégradation est « due aux requêtes auxiliaires ». Les détecteurs (§4) jugent les requêtes métier seules, et le garde-fou du §3.3 (règle 5) marque seulement une saturation « à confirmer ».
- **Constat daté seulement** : le rapport affiche les faits au moment du point, par exemple « pendant cette fenêtre, la cible a reçu 58 req/s métier et 41 req/s auxiliaires, dont 64 connexions dans la seconde la plus chargée ; la dégradation a commencé 2 s après le début de cette vague ». Le lecteur juge, et les données lui permettent de le faire.
- **Preuve par expérience contrôlée** : l'effet ne s'établit qu'en comparant deux essais où seules les requêtes auxiliaires changent.
  - R8 et R2 : même cible, même vitesse, l'un avec connexions, l'autre sans.
  - À refaire en P3 avec les mesures ci-dessus, et sur plusieurs essais, car un seul écart de 5 req/s reste dans la précision de la V1.
  - Un écart reproductible, accompagné des vagues mesurées, peut justifier une décision. Une coïncidence observée une fois, non.
- **Décision reportée en P5** : limiter la croissance du réservoir quand un nouveau VU coûte des connexions (par exemple au plus +N VUs par seconde en mode Session), ou seulement signaler. Cette décision ne se prend qu'avec les données de P3.

---

## 4. Détecteurs

Mécanique commune (héritée de la V1) : un verdict par fenêtre (vrai / faux / non jugée), une série de **3 fenêtres consécutives** par critère (un pic isolé tient dans une fenêtre ; une probabilité p de fausse alerte par fenêtre devient p³), fenêtre non jugée sous 20 requêtes métier.

### 4.1 Dégradation

| Critère | Règle par défaut | Justification | Réglage |
|---|---|---|---|
| Latence | P95 > max(**1,5** × P95 réf. × bruit, P95 réf. + **50 ms**) | 1,5 couvre plusieurs classes d'histogramme à 5 % ; « bruit » = max/min des P95 des trois tranches de 10 s de la référence (≥ 1) : une cible instable élargit son seuil ; + 50 ms évite qu'une référence de quelques ms déclenche sur du bruit réseau | `degradation.latency-factor`, `degradation.latency-margin-ms` |
| Erreurs techniques | taux − taux de référence ≥ **1 point** **et** test z ≥ **3** | z ≥ 3 : environ 0,1 % de fenêtres saines au-delà par hasard ; 1 point : hausse qui compte en pratique, pas seulement détectable sur gros volume ; taux de référence lissé (e + 1) / (n + 2) | `degradation.error-delta-points`, `degradation.error-z` |
| P99 (D6) | même règle que le P95, à partir de 100 réponses | un P99 n'a de sens qu'avec au moins 100 valeurs | `degradation.p99-enabled` |

Vérité terrain P0 : `delay` — P95 ×1,8 à 55 req/s (dégradé), ×1,1 à 50 (stable) ; `queue` — ×2,4 à 100 req/s, stable à 95.

### 4.2 Saturation

| Critère | Règle | Justification |
|---|---|---|
| Pente | régression par seconde du **débit traité** sur l'**envoyé réel** (au moins 30 s) : pente < **0,5**, jugée seulement si l'erreur standard ≤ **0,15** | pente = 1 tant que la cible suit ; 0,5 est à plus de 3 erreurs standard de 1. Si l'envoyé n'a pas varié (LoadPilot bloqué, palier), l'erreur standard est grande → non jugée → **pas de fausse saturation** |
| Efficacité | traité / envoyé (décalé de la latence) < **0,9** | confirme que la pente faible coûte des réponses |
| File | pente de « en vol » > 0 au-delà de 3 erreurs standard | renforce le diagnostic (file qui se remplit), non exigée : une cible qui rejette ne le montre pas |
| Règle | pente **et** efficacité sur 3 fenêtres | |

Calcul de la fenêtre de régression : à 100 req/s, une seconde compte ≈ 100 ± 10 réponses ; sur 30 s à +2 req/s par seconde, l'envoyé couvre 60 req/s (écart type ≈ 17) → erreur standard ≈ 10 / (17 × √30) ≈ 0,11. À +1, ≈ 0,21 : la fenêtre s'allonge jusqu'à passer sous 0,15.

Vérité terrain P0 : `queue` plafonne à ≈ 101 req/s traitées (105 → 101,6 ; 120 → 100,7) ; `errors` à 60 ; `ratelimit` à 80. `delay` ne plafonne pas avant 100 req/s.

**Protection clé** : la saturation se juge sur l'envoyé réel. Si c'est LoadPilot qui n'envoie plus davantage, l'envoyé plafonne aussi, la pente reste ≈ 1 : la limite de LoadPilot ne peut pas passer pour une saturation de la cible.

### 4.3 Défaillance

| Critère | Règle | Justification |
|---|---|---|
| Latence sévère (V1, D2) | P95 > 3 × réf. et > réf. + 200 ms | continuité : `delay` 50 → vers 63-65 req/s, comme les essais V1 |
| Refus (V1) | ≥ 5 % de `TIMEOUT`, `CONNECTION_REFUSED`, `RATE_LIMITED`, `UNAVAILABLE` | inchangé |
| Débit (V1) | obtenu < 80 % de l'envoyé, mêmes suspensions | inchangé, mais sur l'envoyé réel |
| **Erreurs techniques** | ≥ **5 %** d'erreurs techniques (dont `SERVER_5XX`) et z ≥ 3 | même seuil que les refus V1 ; corrige le faux négatif des 500 rapides (`errors` : 1,8 % à 60, 9 % à 65, 15 % à 70 req/s) |
| **Effondrement** | débit traité < **80 %** du meilleur débit traité de la fenêtre glissante | une cible qui traite **moins** qu'avant alors qu'on lui envoie plus |
| Arrêt d'urgence | ≥ **50 %** d'erreurs techniques sur 2 fenêtres, ou P99 ≥ timeout de l'étape | défaillance évidente, continuer abîmerait la cible |

Les points peuvent arriver dans n'importe quel ordre : `delay` atteint la défaillance (latence) sans saturation ; `errors` et `ratelimit` saturent et défaillent presque ensemble.

### 4.4 Capacité maximale soutenable

- **Valeur** = dernier niveau stable (envoyé réel moyen de la dernière fenêtre jugée saine par **les trois** détecteurs) avant le premier point confirmé.
- **Encadrement** = [dernier stable, premier dégradé] ; resserré par l'affinage (D3).
- **Sans aucun point** jusqu'aux limites de LoadPilot : « au moins X req/s » (borne basse).
- **Option (D11)** : si le scénario porte des seuils (`maxP95Ms`, `maxErrorRatePercent`), afficher aussi « capacité sous vos seuils » — seuils de l'utilisateur, pas capacité prédéfinie de la cible.

---

## 5. Architecture

```
VirtualUserLoop ──acquire──► PacingGate (consigne, créneaux, retard de réveil)
     │ envoi / réception                       InjectorMonitor : CPU processus + machine, GC
     ▼                                          ResourceMonitor : CPU / RAM de la cible
LiveStats (par seconde) : envoyées, auxiliaires par type,         │
  classes de résultats, histogramme 5 %, en vol                   │
     ▼                                                            │
capacity.WindowSampler ──► WindowMetrics (5 s) ◄──────────────────┘
     │                          └──► StressWindowRecorder ──► table stress_window
     ▼
BreakpointWatcher
  ├─ V1 (inchangé) : BreakpointDetector décide
  │     └─ P3 : capacity.CapacityAnalyzer observe et enregistre, sans décider
  └─ V2 : capacity.CapacityAnalyzer décide
        ├─ BaselineProfile    P95, P99, taux d'erreurs techniques et fonctionnels, bruit
        ├─ DegradationDetector / SaturationDetector / FailureDetector
        ├─ LoadPilotHealth    non concluant
        └─ DiscoveryPlan ──► StressRamp (phases V2)
                 ▼
StressResult V2 ──► stress_point (+ colonnes breakpoint_* depuis la défaillance)
```

Machine à états V2 :

```
WARMUP ─► BASELINE ─► RAMP ──(dégradation)──► RAMP_SLOW (vitesse ÷ 4)
                        │                          │
                        └──(défaillance, budget, limite)──► RECOVERY (2 req/s, 30 s)
                                                     │ rétablie       │ non rétablie
                                                     ▼                ▼
                                                PLATEAUS (affinage)   END
                                                     ▼
                                                    END
```

---

## 6. Composants

### 6.1 Backend — fichiers modifiés

| Fichier | Changement | Phase |
|---|---|---|
| `service/execution/LiveStats.java` | envoyées, auxiliaires par type (envoyées, échecs, P95, à la seconde), VUs créés, classes, P99, en vol, retard de réveil ; `Window` enrichi en gardant ses constructeurs | P1 |
| `service/execution/LatencyHistogram.java` | classes de 5 % (`FINE`) **en plus** des classes de 15 % de la V1, inchangées | P1 |
| `service/execution/PacingGate.java` | retard de réveil | P1 |
| `service/execution/VirtualUserLoop.java` | `live.requestLaunched()` avant la remise de l'étape au client HTTP | P1 |
| `SessionLogin`, `CsrfProtection`, `RenewableApplicationAuth` | signalent chaque requête auxiliaire à `LiveStats` | P1 |
| `service/monitoring/InjectorMonitor.java`, `InjectorTrack.java` | CPU machine, temps GC | P1 / P4 |
| `service/execution/BreakpointWatcher.java` | aiguillage V1 / V2 ; observation en V1 | P3 / P5 |
| `service/execution/StressRamp.java` | phases V2 (`slowDown`, `recover`, `holdPlateau`) ; rampe V1 inchangée | P5 |
| `service/execution/RunningExecutionHandle.java` | état d'analyse en direct | P3 / P6 |
| `StressResult`, `ExecutionVerdict` | résultat et statut V2 ; branches V1 inchangées | P5 |
| `service/impl/ExecutionServiceImpl.java` | décisions V2 (défaillance → récupération, pas arrêt) | P5 |
| `service/impl/ExecutionTransactionHelper.java` | version, réglages copiés, fenêtres, points, `breakpoint_*` depuis la défaillance | P2 / P5 |
| `entity/Execution.java` | `stressAlgorithm`, `stressTuning`, récupération, affinage | P5 |
| `StressSeriesSummary`, `StressSeriesService`, `ExecutionComparisonService` | V2 : capacité soutenable ; versions mélangées → `NOT_COMPARABLE` | P7 |
| DTO `StressLiveResponse`, `StressResultResponse`, `ExecutionStatusResponse` | champs ajoutés, nullables | P5 / P6 |
| `service/report/ReportSnapshot.java`, `pdf/ReportPdfWriter.java`, `pdf/ReportConclusion.java`, `pdf/SeriesPdfWriter.java`, `export/ReportTables.java` | points, capacité, fenêtres, CSV | P7 |

### 6.2 Backend — à créer (paquet `service.execution.capacity`)

| Classe | Rôle | Phase |
|---|---|---|
| `FailureKind` (P1, à la place de `ResultClass`) | nature d'un échec, déduite du `StepOutcome` (voir « P1 en détail ») | P1 |
| `AuxiliaryKind` | SESSION_LOGIN, CSRF_TOKEN, APPLICATION_TOKEN | P1 |
| `WindowMetrics`, `WindowSampler` | fenêtre complète | P2 |
| `StressWindowRecorder` + entité / repository `StressWindow` | écriture par lots | P2 |
| `BaselineProfile` | référence | P3 |
| `ThroughputTrend` | régression, erreur standard, efficacité | P3 |
| `ProportionTest` | test z unilatéral | P3 |
| `DegradationDetector`, `SaturationDetector`, `FailureDetector` | verdicts et séries | P3 |
| `CapacityAnalyzer` | combinaison, capacité soutenable, encadrements | P3 |
| `LoadPilotHealth` | santé de LoadPilot | P4 |
| `StressTuning` | seuils (`loadpilot.stress.v2.*`) | P3 / P5 |
| `DiscoveryPlan` | phases, budgets, arrêt d'urgence | P5 |
| `RefinementPlanner` | paliers d'affinage | P8 |
| `CapacityPoint`, `StressPointKind` + entité / repository `StressPoint` | points (mode `OBSERVED` en P3, `DECIDED` en P5) | P3 / P5 |
| `StressWindowResponse`, `CapacityResultResponse` | DTO | P2 / P5 |
| Endpoint `GET /api/executions/{id}/stress-windows` | historique | P2 |
| Migrations `052-stress-window.xml`, `053-stress-point.xml`, `054-execution-stress-v2.xml` | | P2 / P3 / P5 |

### 6.3 Frontend

| Fichier | Changement | Phase |
|---|---|---|
| `types/backendContracts.ts`, `services/api/…` | types V2, fenêtres | P2 / P5 |
| `components/LiveStress.tsx` | état courant, série en cours (« 2 fenêtres sur 3 »), frise V2 | P6 |
| **nouveau** `components/LiveCapacityChart.tsx` | envoyé, traité, réussi en direct : le plateau se voit | P6 |
| **nouveau** `components/CapacityResultCard.tsx` (+ `.css`) | capacité soutenable en tête, puis dégradation, saturation, défaillance sur une échelle (règles §1.2) | P7 |
| **nouveau** `components/StressWindowsTable.tsx` | fenêtres colorées par état, classes de résultats, auxiliaires | P7 |
| **nouveau** `utils/capacityResult.ts` | libellés et phrases V2 | P7 |
| `components/StressResultCard.tsx`, `utils/stressResult.ts` | **inchangés** (exécutions V1) | — |
| `pages/ExecutionLive.tsx`, `ExecutionReport.tsx`, `ExecutionDetail.tsx` | choix V1 / V2 selon `stressAlgorithm` | P6 / P7 |
| `pages/execution-report/TimelineAnalysis.tsx`, `timelineModel.ts` | repères des points, zones par état, envoyé | P7 |
| `components/StressSeriesPanel.tsx`, `utils/stressSeries.ts`, `pages/ExecutionCompare.tsx` | capacité soutenable consolidée | P7 |
| `context/ExecutionMonitorContext.tsx` | titre de fin V2 | P6 |
| `pages/scenario-wizard/LoadSummaryPanel.tsx`, `wizardModel.ts` | frise V2, option d'affinage | P8 |

### 6.4 banking-test-api (cible témoin) — réalisé en P0

`CAPACITY_MODEL=delay|errors|ratelimit|queue` (`src/config.js`, `src/capacity.js`), sonde de vérité terrain (`scripts/capacity-probe.mjs`), tests (`test/capacity.test.js`). Erreurs aléatoires sur les lectures `ERROR_RATE_READS` (D16, `src/readErrors.js`, `test/readErrors.test.js`) : désactivées par défaut ; mêmes taux que les écritures ; comptées par `banking_simulated_read_errors_total`. Voir le README de banking-test-api.

---

## 7. Algorithme de découverte

### 7.1 Déroulement

| Phase | Action | Sortie |
|---|---|---|
| WARMUP, BASELINE | comme la V1 (10 s + 30 s à 2 req/s) ; `BaselineProfile` | référence, ou « Échouée » (moins de 30 réponses, ou D9) |
| RAMP | vitesse du scénario | premier point confirmé |
| RAMP_SLOW | après la dégradation : vitesse ÷ 4 (au moins 1) — précision ± 5 × vitesse là où elle compte | saturation, défaillance |
| Arrêts | défaillance confirmée, arrêt d'urgence, budgets D8, limites de LoadPilot (durée maximale avec marge de confirmation, correctif V1) | → RECOVERY |
| RECOVERY | 2 req/s pendant 30 s, comparaison à la référence | « rétablie en X s » ou « non rétablie » (pas d'affinage, fin) |
| PLATEAUS | affinage (§7.2) | encadrements resserrés |

Limite de VUs atteinte pendant une dégradation : saturation « non jugeable — limite de VUs de LoadPilot », avec conseil.

### 7.2 Affinage (D3)

Escalier fin **montant** (pas de dichotomie : la cible garde sa file après un palier saturé) :

1. Encadrement initial de la capacité soutenable : [dernier stable, premier dégradé].
2. Trois paliers régulièrement espacés, montés dans l'ordre ; chacun tenu 20 s (1ʳᵉ fenêtre ignorée, 3 jugées).
3. Jugement en régime établi : à charge constante, une cible saine traite tout ce qu'elle reçoit ; saturé si `envoyées − traitées` > 3 × √(envoyées du palier), ou file en vol qui grossit ; dégradé selon §4.1.
4. Arrêt au premier palier non stable → encadrement [palier précédent, ce palier]. Les mêmes paliers classent la saturation.
5. Largeur > max(2 req/s, 5 % de la valeur) → récupération, second passage (2 au plus, ≈ 3 min).

Exemple (`queue`, vérité terrain P0) : montée → stable 92, dégradé 100 ; paliers 94,7 / 97,3 / 100 → 97,3 stable, 100 dégradé → **capacité soutenable entre 97 et 100 req/s** ; saturation ≈ 101 (plateau).

### 7.3 Santé de LoadPilot (`LoadPilotHealth`)

| Signal | Seuil | Justification |
|---|---|---|
| CPU processus | ≥ 85 % sur 3 lectures | existant (`app.injector.cpu-warning-percent`) |
| CPU machine | ≥ 95 % sur 3 lectures | latences mesurées faussées ; cible parfois sur la même machine (démo) |
| Retard de réveil (P95) | > max(20 ms, 10 % du P95 de référence) | l'erreur ajoutée dépasserait 10 % de ce qui est mesuré |
| Temps en GC | > 10 % de la fenêtre | seuil courant d'une JVM en difficulté |
| Envoyé < 95 % de la consigne, ou réservoir en retard | fenêtre « limitée par LoadPilot » : critères de débit non jugés, latences signalées | |

Règle V1 conservée : saturation de LoadPilot → « Non concluant », sauf anomalie de la cible commencée avant.

---

## 8. Phases

Chaque phase : suite de tests verte (backend `mvn -o test` poste éveillé, frontend `npm test` + `npm run build`, banking-test-api `npm test`), commit proposé et validé avant poussée.

| # | Phase | Contenu | Dépend de | Taille | État |
|---|---|---|---|---|---|
| **P0** | Préparation | Décisions intégrées (ce document) ; modèles témoins `errors`, `ratelimit`, `queue`, erreurs sur les lectures + tests ; sonde de vérité terrain ; mesures de référence ; essais V1 R1-R8 | — | S | **réalisée** (17/12/2026) : R1 refait (+10), R6 redéfini (`ERROR_RATE_READS`, D16) et refait, D15 intégrée (§3.4) |
| **P1** | Mesures | `FailureKind`, `AuxiliaryKind`, compteurs (lancées, auxiliaires et leurs échecs par type, VUs créés, classes, en cours ; D15), P99, histogramme 5 %, retard de réveil, CPU machine, GC — **aucun changement de comportement** | P0 | M | |
| **P2** | Historique des fenêtres | `WindowMetrics`, `WindowSampler`, `StressWindowRecorder`, migration 052, endpoint, `ReportSnapshot` ; enregistré **aussi pour la V1** | P1 | M | |
| **P3** | **Observation seule** (précision E) | `BaselineProfile`, `ThroughputTrend`, `ProportionTest`, détecteurs, `CapacityAnalyzer`, points `OBSERVED` (migration 053) ; la V1 décide seule | P2 | L | |
| **P4** | Santé de LoadPilot | `LoadPilotHealth`, fenêtres « limitées par LoadPilot » | P1 (parallèle à P3) | S | |
| **P5** | Moteur V2 | `StressTuning`, `stress_algorithm` (054), `DiscoveryPlan`, phases `StressRamp`, résultat et statut V2, `breakpoint_*` depuis la défaillance, correctif durée maximale ; activé par `LOADPILOT_STRESS_ALGORITHM=v2` | P3 (sortie validée), P4 | L | |
| **P6** | Suivi en direct | état, séries en cours, graphe envoyé / traité / réussi, frise V2 | P2, P5 | M | |
| **P7** | Rapport, PDF, série, comparaison | `CapacityResultCard`, fenêtres, repères, PDF, CSV, consolidation sur la capacité soutenable | P5 | M | |
| **P8** | Affinage | `RefinementPlanner`, PLATEAUS, option du scénario | P5 (P7 pour l'affichage) | M | |
| **P9** | Documentation et démo | CLAUDE.md, README, guides, démo `queue` | toutes | S | |

### P1 en détail : mesures seules (réalisée le 17/12/2026, revue terminée le 18/12/2026)

Mesures par seconde dans `LiveStats`, lues par fenêtre dans `Window.measures()` (composant ajouté, constructeurs existants conservés). Aucune n'est lue par `BreakpointDetector`, `BreakpointWatcher`, `StressRamp` ni le frein automatique.

| Mesure | Où elle est prise |
|---|---|
| Nouvelles opérations métier lancées (`launched`) | `VirtualUserLoop`, créneau pris et étape remise au `StepSender` (pas la consigne) |
| Rejeux après un 429 respecté (`throttleReplays`) | `VirtualUserLoop`, nouveau créneau pris pour la même étape, hors `launched` |
| En cours (`inFlight`, maximum et dernière valeur de la seconde) | lancées − terminées, à chaque prise de créneau et chaque résultat |
| Réussites et échecs par `FailureKind` | `LiveStats.record`, à partir du `StepOutcome` |
| Indices de réception : tentatives terminées, réponses HTTP, non reçues (certain), indéterminées | `Measures.businessReceptionEvidence()`, déduits des natures d'échec et des nouveaux essais |
| P50, P95, P99 à 5 % et nombre de réponses qui les fondent (`latencySamples`) | histogramme `LatencyHistogram.FINE` (274 classes) |
| Nouveaux essais dans le même créneau (`retries`) | après un 401 (jeton renouvelé), une session expirée ou un 403 CSRF |
| Requêtes annexes par type : lancées, terminées (hors coupées par l'annulation sans réponse), échecs, temps moyen et maximal | `SessionLogin`, `CsrfProtection`, `RenewableApplicationAuth` (`measureIn`), à partir du démarrage des VUs |
| VUs créés | `LiveStats.virtualUserStarted` |
| Retard des départs : réveil après attente (P95, maximum, µs), départs arrivés après leur créneau | `PacingGate.acquire(Lateness)` |
| CPU machine maximal, temps en pause GC par intervalle, lectures datées | `InjectorMonitor`, `InjectorTrack` |

Écarts avec le plan initial, faits pour que la V1 reste strictement identique :

- **Histogramme à 5 % ajouté, pas substitué** : la V1 compare le P95 de ses fenêtres (classes de 15 %) à la référence ; changer ses classes aurait déplacé ses points (942 ms deviendrait une autre borne). Mémoire : 274 × 4 octets × 301 secondes ≈ 330 Ko par exécution pour l'histogramme fin, alloué à la demande ; avec les autres mesures par seconde, ≈ 520 Ko au plus.
- **`FailureKind` au lieu de `ResultClass`** : HTTP_4XX, HTTP_5XX, RATE_LIMITED, UNAVAILABLE, TIMEOUT, CONNECTION_REFUSED, DNS, TLS, NETWORK_OTHER, ASSERTION, INTERRUPTED et **NOT_SENT** (échec avant que la requête soit confiée au client HTTP : variable introuvable, connexion du VU ou jeton CSRF non obtenus), sans quoi ces échecs passeraient pour des erreurs réseau. DNS et TLS sont séparés de NETWORK_OTHER (connexion coupée…) d'après le type de l'exception (`NetworkErrors.kind`, inchangé) ; INTERRUPTED (envoi interrompu côté LoadPilot, hors annulation) n'est pas technique et n'est plus confondu avec NOT_SENT. Une réponse attendue par l'étape reste une réussite (précision B). Non distingués à partir du seul `StepOutcome` : `AUTH` (401 / 403, dans HTTP_4XX) et `SLOW_STEP` (temps maximal de l'étape, dans ASSERTION) ; à reprendre en P3 si D12 l'exige.
- **Première lecture de l'injecteur inchangée** : sans temps en GC (référence prise juste après), pour ne pas la retarder.

**Signification et limites des compteurs** (vus de LoadPilot seulement : aucune mesure n'est prise côté cible). Vocabulaire : *lancée* = confiée à l'appel du client HTTP (ou, pour une étape, remise au `StepSender`), *terminée* = son issue est connue ; aucun compteur n'atteste une écriture réseau, ni une réception par l'application.

| Compteur | Ce qu'il compte | Ce qu'il ne dit pas |
|---|---|---|
| `launched` (`requestLaunched()`) | créneaux pris pour une nouvelle opération, étape remise au `StepSender` | pas un envoi réseau confirmé : connexion du VU, jeton CSRF ou variable manquante peuvent l'arrêter avant (NOT_SENT) |
| `throttleReplays` (`throttleReplayLaunched()`) | rejeux d'une étape après un 429 respecté (nouveau créneau) | le 429 et le rejeu ont chacun leur résultat ; `launched + throttleReplays` = résultats + opérations coupées par l'annulation (`requestDropped()`), une fois plus rien en cours |
| `inFlight()`, `inFlightMax`, `inFlightLast` | opérations lancées dont le résultat n'est pas encore connu | pas des requêtes « sur le réseau » : une étape qui attend la connexion de son VU y est comptée |
| `retries` (`retryTriggered()`) | réponses (401, session expirée, 403 CSRF) suivies d'un nouvel essai dans le même créneau | le nouvel essai peut s'arrêter avant l'envoi ; seul le résultat final de l'étape est enregistré |
| `businessReceptionEvidence().completedAttempts` | tentatives métier confiées au client HTTP et terminées : résultats hors NOT_SENT + `retries` | ni « envoyées sur le réseau » (un échec DNS en fait partie), ni « reçues par la cible » |
| `…httpResponses` | réponse HTTP revenue (tous codes), dont les réponses suivies d'un nouvel essai | une réponse prouve seulement qu'un serveur HTTP a répondu : l'application, ou un intermédiaire (proxy, répartiteur, passerelle : 502 / 503 / 504, 429 d'un limiteur en frontal) ; elle ne garantit pas que l'application a reçu ni traité la requête |
| `…notReceived` | non-réception certaine : nom non résolu (DNS), connexion refusée | une connexion TCP a pu exister (proxy) : c'est l'application qui n'a rien reçu |
| `…indeterminate` | délai dépassé, connexion coupée, erreur TLS, envoi interrompu | reçue ou non : impossible à dire sans mesure côté cible |
| `auxiliary(type).launched` / `.completed` / `.failures` | annexes lancées (juste avant l'appel HTTP), terminées, terminées en échec | `failures` mêle réponses refusées, jeton absent et erreurs réseau : leur réception n'est pas ventilée |
| `completedAttemptsTotal()` | `completedAttempts` + requêtes annexes terminées | ni un nombre d'envois réseau, ni un nombre de requêtes reçues par la cible |

**Annulation** : une étape coupée par l'annulation sans réponse n'a ni résultat ni échec (`requestDropped()`, V1 inchangée). Une requête annexe coupée de la même façon (connexion, jeton CSRF ou jeton de l'application sans réponse, annulation demandée) est désormais traitée pareil : lancée, mais ni terminée ni en échec. Une annexe ou une étape qui a reçu une réponse reste comptée, même pendant l'annulation. Les compteurs de l'exécution affichés dans le rapport (`session_login_failures`, `csrf_failures`, `auth_token_failures`) ne changent pas : la V1 y compte toujours une requête annexe coupée comme un échec.

Limites connues : un délai de **connexion** dépassé (jamais reçue) et un délai de **réponse** dépassé (peut-être reçue) partagent la catégorie TIMEOUT de la V1 et restent donc « indéterminés » ; de même, une erreur TLS de poignée de main (jamais reçue) n'est pas séparée d'une erreur TLS après l'envoi. Le client HTTP du JDK peut renvoyer une seule fois, sans le signaler, une requête idempotente (GET) dont la connexion réutilisée a été fermée : une tentative peut donc représenter deux envois réseau. Les compteurs d'une seconde notent l'événement quand il a lieu : sur une fenêtre, prises de créneau et résultats ne s'égalent qu'une fois les opérations en cours terminées.

**Précision de l'histogramme et confiance statistique** : les classes de 5 % bornent l'erreur de *mesure* (valeur rendue = borne haute de la classe, au plus 5 % au-dessus du temps réel). Elles ne disent rien de la confiance *statistique*, qui dépend du nombre de réponses : sous 20 réponses, P95 est la réponse la plus lente ; sous 100, P99 aussi. `latencySamples` (égal à `Window.responses()` de la V1) permet à P3 d'exiger un minimum avant de lire un percentile ; ce minimum n'est pas fixé en P1. Le P95 de la V1 (classes de 15 %) est inchangé.

**Concurrence** : `LiveStatsConcurrencyTest` joue la même suite d'opérations sur 64 fils de plateforme, 500 fils virtuels, et avec des changements de seconde pendant les écritures, lecteurs concurrents compris ; chaque compteur doit égaler celui de la même suite jouée sur un seul fil. Seule exception, la dernière valeur « en cours » d'une seconde, approchée sous concurrence (seconde lue hors verrou).

### P3 en détail : observation seule (précision E)

- **Ce qui tourne** : sur chaque exécution stress V1, `CapacityAnalyzer` reçoit les mêmes fenêtres que `BreakpointDetector`, enregistre ses verdicts dans `stress_window` et ses points en mode `OBSERVED`. Il ne peut ni arrêter, ni ralentir, ni changer le statut.
- **Limite connue** : la V1 s'arrête à sa rupture ; ce qui vient après n'est pas observable en P3. Les points au-delà (saturation tardive, défaillance) se vérifient en P5, sous `LOADPILOT_STRESS_ALGORITHM=v2`, sur le banc de test uniquement.
- **Comparaison produite par essai de référence** : point V1 ; points observés V2 ; vérité terrain de la sonde ; écarts.
- **Faux positifs** : fenêtres de R1 (cible saine) et de R6 (bruit `ERROR_RATE_READS`) jugées anormales, par critère.
- **Point de vigilance R6** :
  - la référence ne compte que 60 à 80 réponses ; avec 2 % de 500, elle en contient 0 à 3 ;
  - si elle n'en contient aucune (environ 20 % des cas), le taux de référence lissé vaut ≈ 1,2 % ;
  - une fenêtre de 300 réponses à 3,3 % (10 erreurs, un tirage ordinaire) donne alors un écart de 2,1 points et z ≈ 3,3, et passe le critère du §4.1 ;
  - seule la confirmation sur 3 fenêtres protège : R6 mesure ce risque, à corriger s'il le faut au calibrage (référence plus longue, ou taux minimal de référence).
- **Auxiliaires (D15)** : en R8, relation dans le temps entre les vagues de connexions et le début de la dégradation, sur plusieurs essais, sans conclusion causale automatique (§3.4).
- **Faux négatifs** : R4 (`errors`) — la V1 rate, la V2 doit voir les erreurs techniques ; R7 (limite de LoadPilot) — aucune saturation ne doit apparaître.
- **Calibrage** : un seuil ne change qu'avec une justification écrite (mesure, calcul) dans le journal de calibrage des références ; chaque changement relance les essais concernés.
- **Sortie de P3 (go / no-go pour P5)** :
  - R1 : aucune dégradation observée sur 3 essais ;
  - R2-R5 : capacité soutenable observée dans l'encadrement de vérité terrain (§9), avec la précision de la vitesse de montée ;
  - R4 : défaillance observée par les erreurs techniques ;
  - R7 : aucune saturation ;
  - aucun écart inexpliqué entre V1 et V2 sur R2 (même rupture V1 = défaillance V2 à ± 5 req/s).

---

## 9. Tests et critères d'acceptation

### 9.1 Tests unitaires

- `ResultClass` : chaque combinaison statut attendu / statut reçu / vérification / temps maximal / erreur réseau, dont le 4xx attendu (réussite) et le 409 inattendu (fonctionnel).
- `LiveStats` : envoyées et auxiliaires séparées, classes, en vol, P99 ; tests V1 et mode manuel inchangés.
- `ThroughputTrend` : pente 1 sur données Poisson saines, 0 au plateau, non jugée si l'envoyé est constant, erreur standard conforme au §4.2 sur 1 000 tirages.
- `ProportionTest` : ≤ 0,5 % de faux positifs sur 10 000 fenêtres saines simulées.
- Détecteurs et `CapacityAnalyzer` : suites synthétiques (ordre des points, défaillance sans saturation, fenêtres maigres, séries interrompues, capacité soutenable, encadrements).
- `DiscoveryPlan`, `RefinementPlanner` : transitions, budgets, arrêt d'urgence, récupération ratée, durée maximale en cours de confirmation, précision atteinte.
- **Non-régression V1** : `BreakpointDetectorTest`, `StressRampTest`, `BreakpointWatcherTest`, `StressSynthesisTest`, `stressDisplay.test.tsx` inchangés et verts.

### 9.2 Tests d'intégration (serveur HTTP local programmable, comme `StressBreakpointEndToEndTest`)

Latence croissante, file à concurrence limitée, 500 rapides, 503, 429 avec `Retry-After`, arrêt isolé de 2 s, cible non rétablie, Session + CSRF (auxiliaires séparées), étape qui attend un 404 ; persistance H2 ; migrations sur une base avec des exécutions V1 (affichage inchangé).

### 9.3 Essais de référence banking-test-api (détail et vérité terrain : [références](REFERENCES_POINT_DE_RUPTURE_V2.md))

| # | Cible | Vérité terrain (sonde P0) | Attendu V2 |
|---|---|---|---|
| R1 | sans limite | stable jusqu'à 500 req/s | aucun point ; « au moins 500 req/s » ; 0 fausse dégradation sur 3 essais |
| R2 | `delay` 50 | stable 50, dégradé 55, P95 ×3 vers 65 | soutenable dans [45 ; 55] ; défaillance 63 ± 5 (continuité V1) ; saturation non observée |
| R3 | `queue` 20 / 100 | stable 95, dégradé 100, plateau ≈ 101, 503 dès 105 | soutenable dans [90 ; 100] après affinage ; saturation dans [98 ; 106] ; défaillance ≤ 115 |
| R4 | `errors` 60 | plateau 60, 500 dès 60 (1,8 %) | défaillance par erreurs techniques dans [58 ; 68] ; soutenable dans [52 ; 62] ; latence inchangée signalée |
| R5 | `ratelimit` 80 | plateau 80, 429 dès 80 (1,9 %) | défaillance « limitation de débit (429) » dans [78 ; 88] ; soutenable dans [72 ; 82] |
| R6 | `delay` 50 + `ERROR_RATE=7 ERROR_RATE_READS=1` (5 % de 409, 2 % de 500 sur la route lue) | comme R2 ; 5 à 8,4 % d'erreurs à tous les paliers, sans lien avec la charge | comme R2 : les 409 sont des échecs fonctionnels (signalés, jamais critère) ; les 500, stables, ne déclenchent pas le critère d'erreurs techniques |
| R7 | sans limite, latence 500 ms, limite de 10 VUs | — | limite de LoadPilot ; aucune saturation |
| R8 | `delay` 50 + Session + CSRF | cible seule = R2 | auxiliaires affichées à part ; points sur les requêtes métier ; charge totale reçue affichée ; vagues de connexions mesurées (§3.4) |

Les encadrements tiennent compte de la précision de la montée et seront confirmés ou ajustés en P3 (sans jamais les élargir pour faire passer un essai).

### 9.4 Limites de LoadPilot à ne pas confondre avec la cible

Limite de VUs basse → limite de LoadPilot, jamais saturation ; thread qui sature le CPU → « Non concluant » ; retard de réveil simulé → fenêtres « limitées par LoadPilot » ; CPU machine ≥ 95 % → « Non concluant » ou signalé.

---

## 10. Risques et décisions restantes

### 10.1 Risques

| Risque | Mitigation |
|---|---|
| Ampleur pour la durée du stage | socle P0 → P5 + P7 ; P3 permet de s'arrêter proprement |
| Bruit à faible charge (< 10 req/s) | fenêtres non jugées ; « ordre de grandeur » |
| Seuils mal calibrés | P3, seuils copiés sur l'exécution, tests statistiques |
| Hystérésis de la cible | récupération vérifiée, escalier montant |
| Surcharge prolongée d'une cible partagée | budgets D8, arrêt d'urgence, récupération |
| Coordinated omission (réservoir en retard) | fenêtres marquées, débit non jugé |
| Mélange des étapes qui change sous charge (un échec interrompt l'itération) | part par étape signalée dans le rapport |
| Durée d'un test (+ 2 à 4 min) | loin de la limite d'1 h ; affinage désactivable |
| Compatibilité API / interface | champs nullables, version portée par l'exécution |
| Sonde de vérité terrain sur la même machine que la cible | avertissement de retard d'envoi ; paliers à refaire si signalé |

### 10.2 Décisions encore à prendre (avant les phases concernées)

| # | Question | Recommandation | Avant |
|---|---|---|---|
| D11 | Afficher « capacité sous vos seuils » quand le scénario a des seuils de P95 ou d'erreurs ? | oui, en complément, jamais à la place | P7 |
| D12 | Échecs fonctionnels (`ASSERTION`, `CLIENT_4XX`, `AUTH`) : signal seul, ou aussi critère de dégradation quand ils augmentent significativement ? | signal seul par défaut ; critère activable (`degradation.functional-errors`) | P3 |
| D13 | R7 : limite de VUs modifiée temporairement | **validée et réalisée** : sauvegarde, 10 VUs pendant R7, restauration vérifiée en base (références §3.1) | — |
| D14 | Application LoadPilot dédiée aux essais | **validée et réalisée** : « Cible témoin capacité (8889) » ; pour R8, seconde application dédiée « Cible témoin capacité — Session (8888) » (aucune application existante n'avait le jeton CSRF à la connexion) | — |
| D15 | Requêtes auxiliaires des nouveaux VUs et vagues de connexions (R8 : 205 connexions, 220 jetons, point avancé de 5 req/s) | **validée** : mesure séparée par fenêtre et par seconde (métier, Session, CSRF, jeton, échecs, débit auxiliaire et total, VUs créés, vagues), sans attribution automatique (§3.4). Reste à décider, avec les données de P3 : limiter la croissance du réservoir en mode Session, ou seulement signaler | P5 |
| D16 | R6 : bruit d'erreurs sur une route lue | **validée et réalisée** : option `ERROR_RATE_READS` de banking-test-api, désactivée par défaut, mêmes taux que les écritures (R6 : `ERROR_RATE=7`), aucune donnée créée ; R6 refait (références §3) | — |
