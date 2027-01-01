# Mode « Point de rupture » V2 — conception et plan d'implémentation

| | |
|---|---|
| **Statut** | Plan validé ; phase P0 réalisée, P1 réalisée, revue terminée ; P2 réalisée et validée (21/12/2026) ; conception P3 largement validée (24/12/2026) mais **non close** : critère d'erreurs formalisé le 28/12/2026 avec une garantie conditionnelle dont le domaine reste à mesurer sur des cibles réelles ; décisions D-ERR restantes et C_eff ouvertes ; réalisation non commencée, sauf la sous-phase **P3-ERR** (29/12/2026, hors de l'ordre prévu) : critère d'erreurs techniques en observation, avec des valeurs provisoires fixées avant les mesures M0 à M13 ; P4 réalisée en partie avec la sous-phase **P4-QI** (30/12/2026) : fidélité d'injection en observation ; synthèse provisoire **CAP-OBS** (30/12/2026) : capacité maximale soutenable en observation, à partir des fenêtres déjà jugées ; critère de saturation **SAT-OBS** en observation (31/12/2026) |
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
6. Les charges sont exprimées en **opérations métier lancées par seconde** (charge présentée), avec, quand des requêtes auxiliaires existent, les tentatives lancées vers la cible (au plus) et les réponses HTTP obtenues (§3.3 ; vocabulaire en P3.2). Le mot « reçu » n'est pas employé pour une charge : aucune mesure ne prouve la réception par l'application.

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
- **Code V1 intact** : `BreakpointDetector`, `BreakpointWatcher` (chemin V1), `StressRamp` (rampe V1), `StressSynthesis`, `StressResultCard` restent le chemin des exécutions V1. Aucune modification de leur comportement ; leurs tests restent inchangés et verts. Seules exceptions, sans effet sur le comportement (P3, autorisées le 24/12/2026) : écritures passives du journal de la montée dans `StressRamp`, des accesseurs en lecture seule sur `PacingGate` (prochain créneau, horloge) et sur `LiveStats` (horloge, origine), et une seule instance d'horloge par exécution stress, créée par le moteur et passée à la porte comme à `LiveStats` : même source `System::nanoTime`, même ordre de création (garantie structurelle, P3.3).
- **Code V2 dans un paquet séparé** : `com.loadpilot.backend.service.execution.capacity` (backend), composants `Capacity*` (frontend).
- **Activation** : variable serveur `LOADPILOT_STRESS_ALGORITHM` = `v1` (défaut jusqu'à la fin de P5) ou `v2`. L'observation V2 (P3) se calcule après le test, sur l'historique des exécutions stress V1 (mesures de version 2), sans rien décider.
- **Séries** : une série ne mélange pas les versions (sinon `NOT_COMPARABLE`).
- **Données ajoutées, jamais modifiées** : nouvelles tables et colonnes nullables ; les exécutions existantes ne sont pas réécrites.

---

## 3. Mesures

### 3.1 Une fenêtre de 5 s (`WindowMetrics`)

| Groupe | Champs |
|---|---|
| Charge métier | consigne moyenne, **envoyé réel** (créneaux pris), utilisateurs virtuels, réservoir en retard, requêtes en vol (moyenne, pente) |
| Charge auxiliaire | envoyé par type (connexion Session, jeton CSRF, jeton OAuth2 / Connexion auto), P95, échecs ; tentatives lancées vers la cible (métier + auxiliaires, au plus) ; VUs créés et vagues (§3.4) |
| Réponses métier | terminées/s, **réussies/s**, **traitées sans erreur technique/s** |
| Classes de résultats | comptes par classe (§3.2) |
| Latence métier | P50, P95, P99, moyenne (réponses HTTP obtenues), histogramme à 5 % |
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
- **Unité des critères d'erreurs : l'opération, pas la tentative** (décision du 28/12/2026). Une tentative terminée par un 429 respecté et suivie d'un rejeu de l'étape n'est comptée ni dans eₖ ni dans nₖ : elle relève du critère des refus, qui continue de compter toutes les tentatives. Détail en P3.6.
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
3. **Jamais ignorées** : les **tentatives lancées vers la cible** = métier + auxiliaires, au plus, affichées à côté de chaque point (« 98 opérations métier + 6 requêtes auxiliaires lancées par seconde = au plus 104 tentatives par seconde »), avec les réponses HTTP obtenues (P3.2).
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
| Débits | débit auxiliaire (somme des trois types), **tentatives lancées vers la cible** (métier + auxiliaire, au plus) |
| Réservoir | VUs actifs, **VUs créés** (dans la fenêtre et à la seconde), besoin calculé, croissance maximale à la seconde, VUs en attente de leur connexion |
| Vagues | pour chaque type auxiliaire : nombre dans la seconde la plus chargée de la fenêtre, et rapport à la moyenne de la fenêtre |

Les compteurs globaux existants (`session_*`, `csrf_*`, `auth_token_*`) restent inchangés. Ces mesures sont aussi enregistrées pour la V1 (P2), ce qui permet d'analyser R8 a posteriori.

**Corrélation et causalité** :

- **Aucune attribution automatique** : la V2 n'écrit jamais qu'une dégradation est « due aux requêtes auxiliaires ». Les détecteurs (§4) jugent les requêtes métier seules, et le garde-fou du §3.3 (règle 5) marque seulement une saturation « à confirmer ».
- **Constat daté seulement** : le rapport affiche les faits au moment du point, par exemple « pendant cette fenêtre, LoadPilot a lancé 58 opérations métier et 41 requêtes auxiliaires par seconde, dont 64 connexions dans la seconde la plus chargée ; la dégradation a commencé 2 s après le début de cette vague ». Le lecteur juge, et les données lui permettent de le faire.
- **Preuve par expérience contrôlée** : l'effet ne s'établit qu'en comparant deux essais où seules les requêtes auxiliaires changent.
  - R8 et R2 : même cible, même vitesse, l'un avec connexions, l'autre sans.
  - À refaire en P3 avec les mesures ci-dessus, et sur plusieurs essais, car un seul écart de 5 req/s reste dans la précision de la V1.
  - Un écart reproductible, accompagné des vagues mesurées, peut justifier une décision. Une coïncidence observée une fois, non.
- **Décision reportée en P5** : limiter la croissance du réservoir quand un nouveau VU coûte des connexions (par exemple au plus +N VUs par seconde en mode Session), ou seulement signaler. Cette décision ne se prend qu'avec les données de P3.

---

## 4. Détecteurs

Mécanique commune : un verdict par fenêtre (vrai / faux / non jugée), une série de **3 fenêtres vraies** par critère (un pic isolé tient dans une fenêtre), fenêtre non jugée sous 20 requêtes métier. Différence voulue avec la V1 : au plus **2 fenêtres non jugées consécutives** entre deux fenêtres vraies d'une même série (G = 2) ; une troisième consécutive rompt la continuité, et une nouvelle série ne commence qu'à la fenêtre vraie suivante (P3.6). Une probabilité p de fausse alerte par fenêtre ne devient p³ que si les fenêtres sont indépendantes ; la garantie réelle se mesure par exécution (P3.9). Le détail validé des critères (référence, stabilité, erreurs, saturation, défaillance) est en « P3 en détail » ; les tableaux ci-dessous en donnent l'origine.

### 4.1 Dégradation

| Critère | Règle par défaut | Justification | Réglage |
|---|---|---|---|
| Latence | P95 > max(**1,5** × P95 réf. × bruit, P95 réf. + **50 ms**) | 1,5 couvre plusieurs classes d'histogramme à 5 % ; « bruit » = max/min des P95 des trois tranches de 10 s de la référence (≥ 1) : une cible instable élargit son seuil ; + 50 ms évite qu'une référence de quelques ms déclenche sur du bruit réseau | `degradation.latency-factor`, `degradation.latency-margin-ms` |
| Erreurs techniques | sur les opérations (rejeux après un 429 exclus) ; critère A, jugé fenêtre par fenêtre : écart ≥ **1 point** **et** test de la part binomiale **et** test qui inclut une variabilité naturelle bornée a priori (échelle logit si elle est multiplicative), sans aucune estimation sur l'exécution ; critère B et zone grise supprimés le 28/12/2026 ; garantie conditionnelle à un domaine à mesurer ; formalisation du 28/12/2026 en P3.6 | Φ(−3) : environ 0,1 % de fenêtres saines au-delà par hasard ; 1 point : hausse qui compte en pratique, pas seulement détectable sur gros volume ; taux de référence lissé (e + 1) / (n + 2) ; la référence cumulée corrige le risque d'une référence courte sans erreur | `degradation.error-delta-points`, `degradation.error-z` |
| P99 (D6) | même règle que le P95, à partir de 100 réponses | un P99 n'a de sens qu'avec au moins 100 valeurs | `degradation.p99-enabled` |

Vérité terrain P0 : `delay` — P95 ×1,8 à 55 req/s (dégradé), ×1,1 à 50 (stable) ; `queue` — ×2,4 à 100 req/s, stable à 95.

### 4.2 Saturation

| Critère | Règle | Justification |
|---|---|---|
| Pente | régression du **débit traité** sur l'**envoyé réel** aligné, sur **6 fenêtres fixes** (30 s) : pente < **0,5**, jugée seulement si l'envoyé varie d'au moins max(10 req/s, 20 % de sa moyenne), sans fenêtre limitée par LoadPilot, avec au moins 20 résultats par fenêtre | pente = 1 tant que la cible suit. Si l'envoyé n'a pas assez varié (LoadPilot bloqué, maintien, palier), non jugée → **pas de fausse saturation** |
| Efficacité | traité / envoyé aligné (décalé de la latence moyenne) de la dernière fenêtre < **0,9** | confirme que la pente faible coûte des réponses |
| File | pente de « en vol » > 0 au-delà de 3 erreurs standard | renforce le diagnostic (file qui se remplit), non exigée : une cible qui rejette ne le montre pas |
| Règle | pente **et** efficacité, persistance sur 3 fenêtres ; début de l'anomalie = genou (ajustement en deux segments), plateau = médiane du traité après le genou | |

Une première règle (régression allongée jusqu'à une erreur standard ≤ 0,15) a été abandonnée : près du genou, une droite unique s'ajuste mal, l'erreur standard grossit et la fenêtre s'allonge, ce qui retardait ou empêchait la détection au moment utile. Les 3 fenêtres de la série partagent l'essentiel de leurs données : elles prouvent une persistance, pas une indépendance (P3.6).

Vérité terrain P0 : `queue` plafonne à ≈ 101 req/s traitées (105 → 101,6 ; 120 → 100,7) ; `errors` à 60 ; `ratelimit` à 80. `delay` ne plafonne pas avant 100 req/s.

Écarts validés le 31/12/2026 (variation de 10 req/s seulement, indice de file normalisé par la charge, convention du genou) : voir « SAT-OBS » en P3.

**Protection clé** : la saturation se juge sur l'envoyé réel. Si c'est LoadPilot qui n'envoie plus davantage, l'envoyé plafonne aussi, la pente reste ≈ 1 : la limite de LoadPilot ne peut pas passer pour une saturation de la cible.

### 4.3 Défaillance

| Critère | Règle | Justification |
|---|---|---|
| Latence sévère (V1, D2) | P95 > 3 × réf. et > réf. + 200 ms | continuité : `delay` 50 → vers 63-65 req/s, comme les essais V1 |
| Refus (V1) | ≥ 5 % de `TIMEOUT`, `CONNECTION_REFUSED`, `RATE_LIMITED`, `UNAVAILABLE` | inchangé |
| Débit (V1) | obtenu < 80 % de l'envoyé, mêmes suspensions | inchangé, mais sur l'envoyé réel |
| **Erreurs techniques** | ≥ **5 %** d'erreurs techniques (dont `SERVER_5XX`) sur les opérations, et mêmes tests que le critère A sans l'écart minimal (formalisation du 28/12/2026 en P3.6, qui remplace la règle z ≥ 3) | même seuil que les refus V1 ; corrige le faux négatif des 500 rapides (`errors` : 1,8 % à 60, 9 % à 65, 15 % à 70 req/s) |
| **Effondrement** | débit traité < **80 %** du meilleur débit traité des 60 dernières secondes réelles (12 fenêtres du calendrier) ; non jugé si elles ne sont pas assez couvertes (P3.6) | une cible qui traite **moins** qu'avant alors qu'on lui envoie plus |
| Arrêt d'urgence | ≥ **50 %** d'erreurs techniques sur 2 fenêtres, ou P99 ≥ timeout de l'étape | défaillance évidente, continuer abîmerait la cible. En P3 : seulement enregistré, sans la règle du P99 (le scénario a pu changer depuis l'exécution) |

Les points peuvent arriver dans n'importe quel ordre : `delay` atteint la défaillance (latence) sans saturation ; `errors` et `ratelimit` saturent et défaillent presque ensemble.

### 4.4 Capacité maximale soutenable

- **Valeur** = charge présentée (opérations métier lancées par seconde) de la dernière fenêtre stable (définition en P3.6) avant le plus précoce des débuts d'anomalie confirmés ; toujours affichée avec le débit traité, le débit réussi et l'efficacité (P3.7). Le débit traité maximal est réservé à la saturation.
- **Encadrement** = [dernier stable, début de l'anomalie] ; resserré par l'affinage (D3).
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
  └─ V2 (P5) : capacity.CapacityAnalyzer décide
        ├─ BaselineProfile    P95, P99, taux d'erreurs techniques et fonctionnels, bruit
        ├─ DegradationDetector / SaturationDetector / FailureDetector
        ├─ LoadPilotHealth    non concluant
        └─ DiscoveryPlan ──► StressRamp (phases V2)
                 ▼
StressResult V2 ──► stress_point (+ colonnes breakpoint_* depuis la défaillance)
```

Observation P3, après le test (P3.1) — rien ne tourne pendant le test, sauf des écritures passives :

```
Pendant le test (V1 seule décide)                 Après le test, à la lecture ou au rejeu
StressRamp.tick ──► journal de la montée          StressWindowStore (fenêtres, N1, N2, journal)
WindowSampler ──► stress_window (N1, N2)                ▼
StressWindowRecorder ──► stress_ramp_tick         CapacityWindow (mesures seules, sans verdict V1)
                                                        ▼
                                                  CapacityAnalyzer (fonction pure)
                                                        ▼
                                                  observation non décisionnelle ──► endpoint
                                                  ObservationComparison (V2 / V1 / vérité terrain)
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
| `service/execution/LiveStats.java` | envoyées, auxiliaires par type (envoyées, échecs, P95, à la seconde), VUs créés, classes, P99, en vol, retard de réveil ; `Window` enrichi en gardant ses constructeurs (P1). P3, signalé : composant histogramme fin dans `Measures` (N1) ; autorisé le 24/12/2026 : accesseurs en lecture seule de l'horloge (instance `nanoClock`, origine `startedNanos`) pour le journal de la montée ; demandé par la décision du 28/12/2026, à autoriser : compte par seconde des résultats de tentatives rejouées après un 429 (`throttled` déjà passé à `record`), mesure V2 seulement (N3) | P1 / P3 |
| `service/execution/LatencyHistogram.java` | classes de 5 % (`FINE`) **en plus** des classes de 15 % de la V1, inchangées (P1). P3, signalé : échelle `FINE` lisible hors du paquet | P1 / P3 |
| `service/execution/PacingGate.java` | retard de réveil (P1). P3, autorisé le 24/12/2026 : accesseurs en lecture seule du prochain créneau réservé et de l'instance d'horloge, sans effet sur le rythme | P1 / P3 |
| `service/execution/HttpClientExecutionEngine.java`, `RunningExecutionHandle.java` (surcharge de `startLiveStats`) | P3, garantie structurelle demandée le 24/12/2026 : une seule horloge `System::nanoTime` par exécution stress, passée à la porte et à `LiveStats`, dans le même ordre de création qu'aujourd'hui ; comportement inchangé (P3.3). P6 : état d'analyse en direct | P3 / P6 |
| `service/execution/VirtualUserLoop.java` | `live.requestLaunched()` avant la remise de l'étape au client HTTP | P1 |
| `SessionLogin`, `CsrfProtection`, `RenewableApplicationAuth` | signalent chaque requête auxiliaire à `LiveStats` | P1 |
| `service/monitoring/InjectorMonitor.java`, `InjectorTrack.java` | CPU machine, temps GC | P1 / P4 |
| `service/execution/BreakpointDetector.java` | `judge()` visible dans le paquet, accesseur `streak()` ; aucune logique modifiée | P2 |
| `service/execution/BreakpointWatcher.java` | récepteur passif des fenêtres jugées (photographie V1) (P2) ; aiguillage V1 / V2 (P5) ; non modifié en P3 | P2 / P5 |
| `service/execution/StressRamp.java` | P3, autorisé le 24/12/2026 : journal passif des ticks et entrée de sortie de `run`, jamais lus par la V1 ; P5 : phases V2 (`slowDown`, `recover`, `holdPlateau`) ; rampe V1 inchangée | P3 / P5 |
| `service/execution/capacity/WindowMetrics`, `WindowSampler`, `StressWindowStore`, `StressWindowRecorder` | N1, N2, `measures_version = 2`, écriture progressive du journal de la montée | P3 |
| `service/impl/DeletionServiceImpl.java`, `ExecutionDeletionService.java` | suppression du journal de la montée avec l'exécution, comme `stress_window` | P3 |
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
| `StressWindowRecorder`, `WindowAssembler`, `StressWindowStore` (JDBC, sans entité) ; `V1WindowSnapshot` (paquet `service.execution`) | écriture par lots, lecture de l'API | P2 |
| Journal de la montée (paquet `service.execution`, écrit par `StressRamp`) | entrées des ticks et de sortie, tableaux primitifs alloués au démarrage | P3 |
| `CapacityWindow` | vue des mesures d'une fenêtre, sans verdict V1 | P3 |
| `BaselineProfile` | référence de départ, diagnostic de stabilité | P3 |
| `ThroughputTrend` | régression sur 6 fenêtres, genou et plateau, efficacité alignée | P3 |
| `ProportionTest` | queues binomiales exactes, critères A et B, borne de Wilson, comparaisons en entiers | P3 |
| `DegradationDetector`, `SaturationDetector`, `FailureDetector` | verdicts et séries (G = 2) | P3 |
| `CapacityAnalyzer` | fonction pure : combinaison, capacité soutenable, encadrements, état de l'analyse | P3 |
| `ObservationComparison`, endpoint `GET /api/executions/{id}/capacity-observation` | comparaison V2 / V1 / vérité terrain ; observation non décisionnelle | P3 |
| Simulateur de fenêtres (tests) | campagne F3 (P3.9), générateur SplitMix64 | P3 |
| `LoadPilotHealth` | santé de LoadPilot | P4 |
| `StressTuning` | seuils (`loadpilot.stress.v2.*`) | P3 / P5 |
| `DiscoveryPlan` | phases, budgets, arrêt d'urgence | P5 |
| `RefinementPlanner` | paliers d'affinage | P8 |
| `CapacityPoint`, `StressPointKind` + entité / repository `StressPoint` | points décidés et figés (pas de table `stress_point` en P3 : l'observation se recalcule) | P5 |
| `StressWindowResponse`, `CapacityResultResponse` | DTO | P2 / P5 |
| Endpoint `GET /api/executions/{id}/stress-windows` | historique | P2 |
| Migrations `052-stress-window.xml` (P2) ; `053-stress-window-measures-v2.xml` (P3 : N1, N2, table `stress_ramp_tick`) ; `054-stress-point.xml`, `055-execution-stress-v2.xml` (P5) | | P2 / P3 / P5 |

### 6.3 Frontend

| Fichier | Changement | Phase |
|---|---|---|
| `types/backendContracts.ts`, `services/api/…` | types V2, fenêtres | P5 / P6 |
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
| **P2** | Historique des fenêtres | `WindowMetrics`, `WindowSampler`, `StressWindowRecorder`, photographie passive des verdicts V1, migration 052, endpoint ; exécutions stress seulement, **V1 comprise** ; `ReportSnapshot` et types frontend reportés (voir « P2 en détail ») | P1 | M | réalisée, validée le 21/12/2026 |
| **P3** | **Observation seule** (précision E) | N1, N2 et journal de la montée (migration 053) ; `BaselineProfile`, `ThroughputTrend`, `ProportionTest`, détecteurs, `CapacityAnalyzer` calculé après le test, endpoint d'observation ; validation statistique hors charge ; calibrage ; courbe de capacité (P3e-A) ; la V1 décide seule (voir « P3 en détail ») | P2 | L | conception non close : critère d'erreurs formalisé (28/12/2026), domaine de garantie à mesurer ; D-ERR restantes et C_eff ouverts ; sous-phase P3-ERR réalisée hors ordre (29/12/2026, voir « P3-ERR ») ; capacité soutenable provisoire en observation (30/12/2026, voir « CAP-OBS ») ; critère de saturation en observation (31/12/2026, voir « SAT-OBS ») |
| **P4** | Santé de LoadPilot | `LoadPilotHealth`, fenêtres « limitées par LoadPilot » | P1 (parallèle à P3) | S | en partie : fidélité d'injection Qi en observation (sous-phase P4-QI, 30/12/2026, voir « P4-QI ») ; `LoadPilotHealth` non commencé |
| **P5** | Moteur V2 | `StressTuning`, `stress_algorithm` (055), points `stress_point` (054), `DiscoveryPlan`, phases `StressRamp`, résultat et statut V2, `breakpoint_*` depuis la défaillance, correctif durée maximale ; activé par `LOADPILOT_STRESS_ALGORITHM=v2` | P3 (sortie validée), P4 | L | |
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

### P2 en détail : historique des fenêtres (conception validée le 18/12/2026, réalisée le 19/12/2026, débits de la fenêtre partielle corrigés le 20/12/2026, validée le 21/12/2026)

**But** : garder, pour chaque exécution en mode stress, l'historique de ses fenêtres de 5 s (mesures de P1, santé de LoadPilot, photographie passive de ce que la V1 a jugé), pour analyser a posteriori et pour l'observation de P3. Aucune décision n'en dépend.

**Décisions validées (18/12/2026)** :

| Sujet | Décision |
|---|---|
| Périmètre | exécutions en mode stress seulement, V1 maintenant, V2 à partir de P5 (même enregistreur) ; mode manuel inchangé, rien n'est enregistré |
| Conservation | fenêtres gardées avec leur exécution, **pas de purge à 90 jours** (`ResultsRetentionJob` n'y touche pas) ; supprimées seulement avec l'exécution |
| `ReportSnapshot` | reporté à P7 : le rapport figé garde ce qui est calculé à partir des résultats détaillés, qui sont purgés ; les fenêtres sont des agrégats écrits une fois, jamais purgés ni recalculés, qu'un rapport ultérieur lira directement ; aucune fidélité perdue |
| Mesure d'impact | test comparatif contre un serveur HTTP local lancé par le test (jamais une application cible) : débit, retard des départs, CPU, mémoire allouée, GC ; écart de débit < 1 % |
| Frontend | aucun changement en P2 ; types de `backendContracts.ts` reportés à P6 |
| Verdicts V1 | photographie passive gardée en P2, sans modifier la logique de décision (voir plus bas) |

**Fenêtres**

- **Grille** : fenêtres disjointes de 5 s sur l'horloge de `LiveStats` (secondes écoulées depuis son démarrage), à partir de la seconde 0. La V1 juge à partir de la seconde 40 (10 s de chauffe + 30 s de baseline, multiples de 5) : chaque fenêtre jugée par la V1 est exactement une fenêtre de la grille.
- **Identifiant** : `(execution_id, window_index)`, `window_index` = seconde de début / 5 ; bornes `start_second` (incluse), `end_second` (exclue) ; instants absolus `started_at`, `ended_at` calculés à partir d'un instant d'ancrage noté une seule fois au démarrage de l'échantillonnage (`Instant.now()` moins le temps déjà écoulé sur l'horloge de `LiveStats`), jamais relus sur l'horloge murale.
- **Lecture** : `WindowSampler`, fil virtuel `stress-window-sampler`, réveillé toutes les 500 ms ; il lit la fenêtre k une seconde après sa fin (délai de grâce pour les événements de la dernière seconde enregistrés juste après le changement de seconde), et rattrape dans l'ordre les fenêtres en retard. L'anneau de `LiveStats` garde 301 s : une fenêtre non lue 290 s après sa fin est comptée perdue (`RING_OVERWRITTEN`), cas théorique.
- **Dernière fenêtre** : à la fin (fin normale, arrêt, annulation, rupture, erreur interne), la fenêtre en cours est enregistrée avec `partial = true` et sa durée réelle (`duration_ms`, `ended_at`), mesurée à la fin du moteur ; ses débits sont calculés sur cette durée, et valent `null` si elle dure moins de 1 000 ms (débit indisponible, durée et comptes enregistrés ; corrigé le 20/12/2026, voir « Réalisation et écarts »).
- **Base de temps** (même période, deux bases, écrites dans la documentation de chaque champ) : une opération lancée est comptée à la seconde de son lancement, un résultat à la seconde de son arrivée. Une fenêtre décrit « ce qui s'est passé pendant [début, fin[ », pas une cohorte où chaque lancement aurait son résultat.
- **Nature et unité de chaque champ** (suffixe dans le nom de colonne et du DTO) :

| Nature | Calcul | Champs |
|---|---|---|
| Compte (`_count`) | événements de la fenêtre, jamais un cumul depuis le début | lancées, rejeux après un 429, nouveaux essais, réussites, échecs par nature, indices de réception, annexes par type, VUs créés |
| Débit (`_rps`) | compte / durée réelle de la fenêtre ; `null` sous 1 000 ms (fenêtre partielle) | lancées, résultats, débit V1 (`throughputRps`) |
| Jauge | agrégation nommée sur les secondes : `_max`, `_last`, `_mean` | en cours (`in_flight_max`, `in_flight_last`), débit offert moyen sur les secondes notées (`offered_rps_mean`, avec `load_levels_noted`), VUs actifs à la dernière seconde notée |
| Distribution (`_ms`) | histogramme de la fenêtre | P50, P95, P99 à 5 %, avec `latency_samples` ; P95 à 15 % de la V1 et temps moyen |
| Retard des départs (`_us`) | réveils et prises en retard de la fenêtre | `PaceLateness` de P1 |
| Lecture de l'injecteur (`_pct`, `_mb`) | lectures datées de la fenêtre (une toutes les 2 s en stress) | `injector_readings`, CPU processus max et moyen, CPU machine max, temps en GC (`gc_ms_total`, `gc_pct_max`), mémoire utilisée max |
| Par seconde | 5 entrées (ou moins pour la fenêtre partielle) | lancées, résultats, annexes lancées par type, VUs créés, en cours max : vagues de D15 |

- **Zéro, null, indisponible** : un compte n'est jamais null (0 = observé zéro). Toute valeur qui peut être nulle est accompagnée du nombre sur lequel elle repose : percentiles et moyennes null si `latency_samples = 0` (aucune réponse) ; mesures de l'injecteur null si `injector_readings = 0` (aucune lecture), ou si `injector_readings > 0` (capteur indisponible : système qui ne fournit pas la mesure, première lecture sans temps en GC). Aucune valeur sentinelle, aucun zéro par défaut.
- **Hors fenêtre en P2** : besoin calculé du réservoir et VUs en attente de leur connexion (§3.4) ne sont pas mesurés en P1 ; les ajouter serait une nouvelle mesure, hors périmètre. CPU / RAM de la cible : déjà enregistrés en courbe (`saveResources`), rapprochés des fenêtres en P7 si besoin.
- **Stockage** : colonnes typées pour l'identification, la charge, les totaux, la latence, les départs, l'injecteur et la photographie V1 ; trois colonnes texte JSON pour les groupes à clés (`failures_json` par `FailureKind`, `auxiliary_json` par `AuxiliaryKind`, `per_second_json`), clés en toutes lettres avec unité, et `measures_version` (1). Un type ajouté en V2 ne demande pas de migration. Environ 1 Ko par fenêtre : moins de 1 Mo pour un test d'une heure (720 fenêtres).

**Photographie passive des verdicts V1**

- **Faisable, à condition de la prendre au moment où la V1 juge.** La `WindowView` jugée contient l'état *instantané* de la montée (`rising`, `poolAtLimit`), lu au moment de la lecture par `BreakpointWatcher`, pas une valeur par seconde. Une réévaluation à un autre moment, par `WindowSampler`, peut donner un autre verdict sur le débit, et recopier `judge()` dans le code V2 dupliquerait la logique de décision (risque de divergence). Les deux sont exclues.
- **Deux modifications sans effet sur la logique** :
  - `BreakpointDetector` : `judge()` passe de `private` à visible dans le paquet (fonction pure de la fenêtre et de la baseline, sans effet de bord : l'appeler de nouveau sur la même fenêtre donne le même résultat) ; accesseur en lecture `streak(Criterion)`.
  - `BreakpointWatcher` : récepteur passif facultatif (null par défaut : comportement identique), appelé après `onWindow` avec la fenêtre jugée, les trois verdicts, les séries et la phase ; puis une fois à la fin de la surveillance (rupture, baseline inexploitable, LoadPilot saturé, arrêt) avec sa raison. L'appel est protégé : une exception du récepteur est journalisée une fois et ignorée, la détection continue ; le récepteur ne fait que déposer en mémoire, sans attente ni accès à la base. C'est le crochet que P3 prévoyait déjà (« `CapacityAnalyzer` reçoit les mêmes fenêtres que `BreakpointDetector` »), posé une phase plus tôt.
- **Contenu enregistré** (colonnes `v1_*` de la même ligne) :
  - état de la fenêtre pour la V1 : `JUDGED` ou `NOT_JUDGED`, avec la raison (`BEFORE_BASELINE_END`, `BASELINE_UNUSABLE`, `WATCH_ENDED` après une décision ou un arrêt, `PARTIAL_WINDOW`) ;
  - par critère (`RESPONSE_TIME`, `REFUSALS`, `THROUGHPUT`) : `TRUE`, `FALSE` ou `NOT_JUDGED`, en texte, jamais un booléen faux par défaut ; série après cette fenêtre ; raison d'un « non jugé » (fenêtre trop maigre, P95 absent, montée arrêtée, réservoir à la limite ou en retard), déduite des entrées enregistrées ;
  - entrées exactes de la décision : P95 (15 %), réponses terminées, débit obtenu, part de refus, débit offert moyen, `rising`, `poolAtLimit`, `poolBehind`, P95 de la baseline ;
  - phase au moment du jugement : `WARMUP`, `BASELINE`, `RAMP`, `HOLD` (limite atteinte, en maintien, avec la limite : débit cible ou VUs), lue sur les accesseurs publics existants de `StressRamp` ;
  - seconde du jugement (`v1_judged_at_second`), qui montre le retard de lecture.
- **Garanties testées** : décisions identiques avec et sans récepteur sur les suites synthétiques (même `Breakpoint`, même instant) ; tests V1 existants inchangés ; une raison de « non jugé » existe si et seulement si `judge()` rend null, sur toutes les combinaisons d'entrées.
- **Écart possible avec les mesures de la fenêtre** : la V1 lit la fenêtre dès sa fin (toutes les 500 ms), `WindowSampler` une seconde plus tard. Les deux lectures sont gardées (`v1_*` = ce que la V1 a vu, le reste = lecture de P2) ; un écart vient d'événements arrivés entre les deux lectures.

**Assemblage, file et transactions**

- **Assemblage** (`WindowAssembler`, en mémoire, par `window_index`) : une ligne est prête quand ses mesures sont lues **et** que sa partie V1 est définitive : photographie reçue, ou fenêtre que la V1 ne jugera pas (avant la seconde 40, exécution V2, surveillance terminée). Aucun délai d'abandon : une surveillance en retard retarde l'écriture, sans perte.
- **Échantillonnage et écriture séparés** : le fil d'échantillonnage ne touche jamais à la base ; il dépose les lignes prêtes dans une file bornée (1 000 lignes, au-dessus des 721 lignes d'un test d'une heure). Une ligne refusée par une file pleine est comptée perdue (`QUEUE_FULL`), jamais attendue : le moteur n'est jamais bloqué.
- **Écriture** (`StressWindowRecorder`, fil virtuel `stress-window-writer`) : un lot toutes les 6 lignes prêtes ou toutes les 30 s, puis à la fermeture. Un lot = une transaction, insertion JDBC par lots. Avant d'insérer, les `window_index` déjà présents pour l'exécution sont relus dans la même transaction et sautés : un lot réécrit après une validation dont la confirmation s'est perdue ne crée pas de doublon (un seul écrivain par exécution).
- **Base indisponible** : le lot reste en tête de file et est réessayé (attente de 0,5 s doublée jusqu'à 5 s) aussi longtemps que dure le test. À la fermeture : 3 tentatives à 0,5 s, comme `ResultStream`, pour ne pas retarder la finalisation ; les lignes restantes sont comptées perdues (`WRITE_FAILED`).
- **Fermeture** : après l'arrêt du moteur et de la surveillance, avant `finalizeExecution`, dans les trois chemins de `ExecutionServiceImpl` (fin normale, erreur inattendue, `finally`), idempotente, comme `closeResultStream`.

**Pertes : jamais silencieuses**

- **Colonnes de l'exécution** (nullables, aucune réécriture des exécutions existantes) : `stress_window_status` (null = pas d'historique : mode manuel ou exécution antérieure à P2 ; `RECORDING` posé au démarrage ; `COMPLETE` ou `INCOMPLETE` à la fermeture), `stress_windows_written`, `stress_windows_lost` (avec la cause dans le journal, en erreur).
- **Redémarrage du serveur pendant un test** : les lignes déjà écrites restent ; au plus 30 s de lignes non écrites sont perdues ; le statut reste `RECORDING` sur une exécution terminée, ce que l'endpoint présente comme « historique interrompu ».
- **Endpoint** `GET /api/executions/{id}/stress-windows` (mêmes droits que le rapport de l'exécution) : statut de l'historique, nombres écrits et perdus, et un historique marqué incomplet aussi s'il manque un `window_index` dans la suite ou si la dernière fenêtre s'arrête avant la fin réelle. Exécution sans historique : liste vide, `available = false`, sans erreur.

**Intégrité**

- Table `stress_window` (migration `052-stress-window.xml`, qui ajoute aussi les trois colonnes nullables de `execution`) : clé étrangère `execution_id` avec `ON DELETE CASCADE`, unicité `(execution_id, window_index)`, contraintes `window_index >= 0` et `end_second > start_second`.
- `ExecutionDeletionService` et `DeletionServiceImpl`, qui suppriment les tables liées explicitement, suppriment aussi `stress_window`.
- L'identifiant de l'exécution est donné une fois à la création de l'enregistreur ; chaque essai d'une série a le sien.

**Isolation du moteur**

- Garanti par construction : fils virtuels séparés ; aucun appel aux méthodes de `StressRamp` qui changent son état (lecture de `poolBehind()` une fois par fenêtre, 5 itérations sous son verrou) ; une lecture de `LiveStats` par fenêtre, plus 5 lectures d'une seconde pour la colonne par seconde, sous le verrou existant ; aucune attente du moteur sur la file.
- Mesuré :
  - durée de prise du verrou de `LiveStats` par lecture (fenêtre complète, histogramme à 5 % compris) ;
  - test comparatif avec et sans enregistreur, contre un serveur HTTP local lancé par le test (latence fixe), à débit fixe (200 et 500 req/s) et en montée de stress ; alternance A/B/A/B sur 5 paires, comparaison des médianes : lancées par seconde (écart < 1 %), retard des départs (P95, max), CPU du processus, mémoire allouée par les fils d'échantillonnage et d'écriture (`getThreadAllocatedBytes`), temps en GC ; en montée, mêmes décisions de `StressRamp` (débit offert par seconde, maintien) ;
  - test long, lancé seulement avec `-Dloadpilot.impact=true` (`@EnabledIfSystemProperty`, sans changement de configuration Maven), poste éveillé ; résultats reportés ici.

**Fichiers**

- Créés (paquet `service.execution.capacity`, sauf mention) : `WindowMetrics`, `WindowSampler`, `WindowAssembler`, `StressWindowRecorder`, `StressWindowStore` ; `V1WindowSnapshot` (paquet `service.execution`) ; DTO `StressWindowResponse`, `StressWindowHistoryResponse` ; migration `052-stress-window.xml` (voir « Réalisation et écarts »).
- Modifiés : `ExecutionServiceImpl` (démarrage, fermeture dans les trois chemins), contrôleur des exécutions (endpoint), `ExecutionDeletionService`, `DeletionServiceImpl`, `BreakpointDetector` (visibilité de `judge()`, `streak()`), `BreakpointWatcher` (récepteur passif).
- Inchangés : frontend, `StressRamp`, `ResultsRetentionJob`, `ReportSnapshot`, règles et seuils de la V1, mode manuel.

**Risques et compromis restants**

- `BreakpointDetector` et `BreakpointWatcher` sont modifiés (visibilité, accesseur, récepteur facultatif) alors que §2.3 les déclare intacts : comportement inchangé, garanti par les tests de décision identique.
- Deux lectures d'une même fenêtre (V1 et P2) peuvent différer légèrement ; les deux sont gardées et l'écart est expliqué.
- Les groupes à clés sont en JSON : moins faciles à interroger en SQL, mais sans migration quand un type s'ajoute.
- Un redémarrage du serveur pendant un test perd au plus 30 s de fenêtres ; la perte est visible (`RECORDING` sur une exécution terminée).
- Une écriture toutes les 30 s s'ajoute à celles des résultats sur la même base ; charge négligeable, mesurée par le test comparatif.
- Les instants absolus dérivent de l'ancrage : un réglage de l'horloge du serveur pendant le test ne les déplace pas, mais ils peuvent alors s'écarter des horodatages des résultats.
- Le test comparatif est long et sensible à la machine (mise en veille, autres programmes) : lancé à part, poste éveillé, sur des paires alternées.

**Réalisation et écarts (19/12/2026)**

Écarts à la conception, tous sans effet sur les décisions :

- `V1WindowSnapshot` est dans le paquet `service.execution`, pas `capacity` : il appelle `judge()`, visible seulement dans ce paquet (seule source des verdicts, aucune copie de la logique).
- Pas d'entité ni de repository `StressWindow` : écriture et lecture en JDBC dans un seul `StressWindowStore`. Les trois colonnes de l'exécution ne sont pas mappées sur `Execution` (fichier inchangé) : l'entité n'a pas `@DynamicUpdate`, chaque sauvegarde réécrit toutes ses colonnes et remettrait le statut de l'historique à une valeur périmée (cas testé).
- `BreakpointWatcher` : énumération `WatchEnd` (RUPTURED, BASELINE_UNUSABLE, INCONCLUSIVE, STOPPED, ERROR) ; la fin est signalée au récepteur avant l'appel de la décision. Avec un récepteur, `stop()` attend la fin du fil de surveillance (au plus 2 s), pour que la fin soit connue avant la fermeture de l'historique. Conséquence de calendrier seulement : sur « Non concluant », la finalisation attend que l'annulation lancée par la surveillance se termine au lieu de tourner en parallèle.
- `ExecutionServiceImpl`, chemin d'erreur inattendue : la surveillance est arrêtée avant la fermeture de l'historique (elle l'était quelques millisecondes plus tard dans `finally`, appel idempotent).
- Fenêtre partielle : `duration_ms` réelle, `end_second` arrondie à la seconde supérieure. Débits (`launched_rps`, `results_rps`, `throughput_rps`, colonnes nullables) calculés sur la durée réelle à partir de 1 000 ms, `null` en dessous. Première version (19/12) : durée de calcul d'au moins 1 s, qui sous-estimait le débit de la dernière fenêtre quand elle durait moins d'une seconde (environ une exécution sur cinq) et aurait montré une fausse chute de débit en fin de courbe ; corrigée le 20/12, avant toute application de la migration 052. Durée réelle, `ended_at`, `partial` et comptes bruts inchangés ; fenêtres complètes : débit = compte / 5, identique bit à bit à la première version.
- Colonnes ajoutées : `read_at_second` (seconde de lecture par P2), `p95_coarse_ms` (P95 à 15 % de la V1, relu par P2), `pool_behind` (lu par P2), `v1_limit` ; `v1_phase` renseignée aussi pour les fenêtres de la chauffe et de la baseline (calendrier fixe de la V1).
- Cause de perte ajoutée : `READ_FAILED` (lecture en échec à la fermeture). Une photographie V1 perdue (file de dépôt pleine, au-delà de 1 000, ou arrivée après la fermeture) rend l'historique `INCOMPLETE`.
- Le statut `INTERRUPTED` de l'endpoint est déduit (`RECORDING` sur une exécution qui n'est plus active), jamais écrit.
- Mémoire allouée : `getThreadAllocatedBytes` ne mesure pas les fils virtuels ; mesurée par l'allocation totale de la JVM (`getTotalThreadAllocatedBytes`) dans le test comparatif, et par fenêtre sur un fil de plateforme (lecture et mise en colonnes).

Aucune modification de P0 / P1 (`LiveStats`, `InjectorTrack`, `StressRamp` inchangés). Fichier de test `StressTestSupport` ajouté dans le paquet `service.execution` (accès de test à l'horloge simulée).

Tests (50 nouveaux, dont 6 ajoutés le 20/12 pour les débits de la fenêtre partielle : 400, 999, 1 000 et 1 500 ms, fenêtre complète identique bit à bit, colonnes NULL et `null` explicite dans le JSON) : `V1WindowSnapshotTest` (raison de non-jugement si et seulement si `judge()` rend null sur plus de 10 000 combinaisons), `BreakpointWatcherObserverTest` (décisions identiques à chaque passage, sans récepteur, avec récepteur et avec récepteur en erreur, sur 8 scénarios ; conditions d'arrêt avec le fil réel), `StressWindowRecorderTest` (fenêtres, parties V1, pertes, lots, panne de la base pendant le test et à la fermeture, confirmation perdue sans doublon, base bloquée sans blocage de la surveillance), `StressWindowStoreIntegrationTest` (H2 : migration, contraintes, endpoint, suppressions), `StressWindowEndToEndTest` (moteur réel, serveur local : photographie de la fenêtre du début de l'anomalie égale à la rupture décidée), `StressWindowImpactTest` (lancé à part).

Mesure d'impact (`StressWindowImpactTest`, serveur local à 5 ms, 12 cœurs, médianes, A sans historique / B avec) :

| Essai | Lancées/s A → B | Écart | CPU processus A → B | Mémoire allouée A → B | GC A → B |
|---|---|---|---|---|---|
| Débit fixe 200 req/s, 5 paires de 20 s | 200,00 → 199,94 | −0,03 % | 7,22 → 7,80 s | 135 → 135 Mo | 20 → 16 ms (2 → 2) |
| Débit fixe 500 req/s, 5 paires de 20 s | 500,00 → 499,94 | −0,01 % | 10,30 → 10,52 s | 321 → 323 Mo | 37 → 54 ms (6 → 6) |
| Montée de stress jusqu'à 200 req/s, 3 paires | 199,55 → 199,60 | +0,03 % | 9,31 → 9,91 s | 219 → 219 Mo | 23 → 14 ms (3 → 3) |

Retard de réveil P95 identique (15,4 ms, résolution de la minuterie de Windows) ; départs en retard 10 → 9 en montée, 0 à débit fixe. Montée : débit offert identique seconde par seconde sur les 6 essais, fin `TARGET_RPS` à 79 s pour tous. Lecture d'une fenêtre sur un anneau plein (300 s à 500 req/s) : `LiveStats.window` 16 µs en médiane (P99 97 µs) ; lecture complète `WindowMetrics.read` 66 µs (P99 268 µs), 37,6 Ko alloués ; mise en colonnes 16 Ko ; une fois toutes les 5 s. Les écarts de CPU et de GC sont dans la dispersion entre paires (par exemple GC à 500 req/s : 33 à 57 ms sans historique, 40 à 75 ms avec).

### P3 en détail : observation seule (précision E) — conception non close, réalisation non commencée (sauf P3-ERR)

Conception arrêtée au fil de revues contradictoires (21 au 24/12/2026). Le 24/12/2026, plusieurs décisions l'ont complétée : horloge unique par exécution (garantie structurelle), règle G = 2, statuts V / F / NA / DM par critère, définition conservatrice de « stable » avec la condition 4, DM avant NA. Le 28/12/2026, quatre décisions ont fixé le critère d'erreurs : unité « opération », verdict par fenêtre (une fenêtre seule ne confirme jamais), échelle logit si la variabilité est multiplicative, aucune estimation de la variabilité sur l'exécution et une garantie explicitement conditionnelle et bornée (P3.6). Après l'audit et le contre-audit de cette formalisation, la zone grise et le critère B ont été supprimés le même jour. **Décisions ouvertes** :
- D-ERR restantes : test de la part binomiale A2, variance de A3 (Wald ou sous l'hypothèse nulle), κ, découplage de l'admissibilité ;
- part des critères d'erreurs dans le budget ;
- C_eff, retenu provisoirement à 6, à confirmer.

Le calibrage de conception du 24/12/2026 (P3.12) et les revues du 28/12/2026 les documentent. **La conception reste ouverte jusqu'à la mesure réelle du domaine de garantie** (P3.6, « Ce qui reste à mesurer ») et jusqu'à ces décisions. Elle remplace la version courte précédente. Seule la sous-phase P3-ERR (critère d'erreurs en observation, 29/12/2026, voir « P3-ERR » après P3.11) a du code ; chaque autre sous-phase (P3.11) attend une autorisation explicite.

Repères utilisés ci-dessous : **[M]** garantie démontrée ; **[C]** garantie lue dans le code ; **[E]** hypothèse externe (JVM, système, modèle de simulation).

#### P3.1 Principe et séparation d'avec la V1

- **Analyse après le test, sur l'historique enregistré.** `CapacityAnalyzer` est une fonction pure, incrémentale (`onWindow(fenêtre) → état`) et déterministe : ni horloge, ni base, ni état partagé. Elle se calcule à la lecture (endpoint d'observation) ou par rejeu (calibrage). P5 la branchera en direct sans la réécrire.
- **Rien de V2 ne décide pendant le test.** `BreakpointWatcher`, `BreakpointDetector` et `ExecutionServiceImpl` ne changent pas. Seules s'ajoutent des écritures passives (N1, N2 et journal de la montée, P3.3), que la V1 ne lit jamais.
- **L'analyseur ne voit jamais les verdicts V1** (`v1_*`) : son type d'entrée (`CapacityWindow`) ne les contient pas. La comparaison V2 / V1 / vérité terrain est faite à part (`ObservationComparison`).
- **Pas de table `stress_point` en P3** : elle est reportée en P5, où les points sont décidés et figés. Les lignes `stress_window` ne sont jamais modifiées.
- **États de l'analyse** : `COMPLETE` ; `TRUNCATED_BY_V1_STOP` (la V1 a arrêté le test pendant une série V2) ; `INCOMPLETE_HISTORY` (fenêtres ou journal de la montée manquants) ; `BASELINE_UNUSABLE` ; `NOT_AVAILABLE` (pas d'historique, mesures de version 1, ou test terminé avant 40 s).
- **API** : `GET /api/executions/{id}/capacity-observation`, avec l'état, la version des réglages et la mention « observation, non décisionnelle ».
- **Preuves de séparation** : un test lit le code source et refuse tout import du paquet `capacity` par le code V1 (sauf le branchement de l'enregistreur P2) ; tests V1 inchangés et verts ; test d'impact (écart de débit < 1 %).
- **Limite connue** : la V1 s'arrête à sa rupture ; ce qui vient après n'est pas observable en P3. Les points au-delà (saturation tardive, défaillance) se vérifient en P5, sous `LOADPILOT_STRESS_ALGORITHM=v2`, sur le banc de test uniquement.

#### P3.2 Vocabulaire des charges

Toutes les grandeurs sont vues de LoadPilot. Le mot « reçu » n'est jamais employé pour une charge : aucune mesure ne prouve la réception par l'application.

| Terme | Calcul (colonnes P2) | Ce que cela prouve | Ce que cela ne prouve pas |
|---|---|---|---|
| **Opérations métier lancées** (charge présentée) | `launched_count`, hors rejeux après un 429 et nouveaux essais | créneau pris, étape remise à l'envoi | un envoi réseau (un `NOT_SENT` peut l'arrêter avant) |
| **Tentatives lancées vers la cible** (au plus) | lancées + rejeux + nouveaux essais + annexes lancées − `NOT_SENT` | ce que LoadPilot a confié au client HTTP, au plus | une écriture réseau, une réception |
| **Réponses HTTP obtenues** | métier : `http_responses_count` ; annexes : encadrement [`completed` − `failures`, `completed`] | un serveur HTTP a répondu | que ce soit l'application plutôt qu'un intermédiaire (proxy, passerelle) |
| **Traitées** | réussites + `HTTP_4XX` + `ASSERTION` (résultats − erreurs techniques − `NOT_SENT` − `INTERRUPTED`) | une réponse HTTP non technique | une réponse correcte du point de vue métier |
| **Réussies** | `successes_count` | réponse conforme à l'étape | — |

- Les lancements sont comptés à la seconde du lancement ; les réponses à la seconde de leur arrivée.
- Dénominateur des taux d'erreurs : résultats − `NOT_SENT` − `INTERRUPTED` (échecs côté LoadPilot, signalés à part).
- Les points s'expriment en opérations métier lancées par seconde ; à côté : tentatives lancées vers la cible (métier et annexes séparées, « au plus ») et réponses HTTP obtenues par seconde.

#### P3.3 Données ajoutées (migration 053, ajouts seulement)

Nouvelle migration `053-stress-window-measures-v2.xml`, après la 052 (commitée, jamais modifiée). Colonnes nullables et nouvelle table ; aucune donnée existante réécrite ; `measures_version = 2` pour les nouvelles lignes.

**N1 — histogramme fin de chaque fenêtre**

- `stress_window.latency_fine_json` : histogramme FINE en JSON creux `{classe : compte}`, avec l'identifiant de l'échelle (FINE, rapport 1,05). Environ 250 octets à 1,3 Ko par fenêtre.
- Source **[C]** : le tableau de la **même** instance `Measures` que celle dont P2 tire `p50_ms`, `p95_ms` et `p99_ms`, calculés sous le même verrou (`LiveStats.measures()`). Jamais un second appel.
- Modifications P1 signalées : un composant immuable ajouté à `LiveStats.Measures` (`Measures` n'est construit que dans `LiveStats`) ; l'échelle `FINE` rendue lisible hors de son paquet. Les classes de 15 % de la V1 ne changent pas.

| Comparaison | Résultat |
|---|---|
| Recalcul d'une fenêtre depuis le JSON, comparé à `p50_ms` / `p95_ms` / `p99_ms` | égalité (tolérance 0) **[C]** : mêmes comptes, même échelle, même fonction |
| Fusion de fenêtres enregistrées (référence, tranches, plateau) | cohérente et reproductible **[M]** ; égale à `LiveStats.window(a, b)` seulement avec une horloge contrôlée : en production, la seconde d'un résultat est calculée hors du verrou, et une écriture tardive peut tomber dans une seconde déjà lue |
| Avec `p95_coarse_ms` (classes de 15 %, autre histogramme) | jamais d'égalité affirmée |
| Lignes de version 1 | ni recalcul ni fusion |

- **Précision [M]** : pour un temps entier x ≥ 2 ms, la valeur rendue v vérifie x ≤ v < 1,05·x ; v = 1 si x ≤ 1 ; plafond à 600 000 ms. Le rang ⌈p·n⌉ est exact (l'erreur du produit flottant, 4,4·10⁻¹⁷·n, reste sous le demi-ulp). Échantillons : réponses avec statut HTTP seulement (les délais dépassés relèvent des refus).
- **Indépendance de la JVM [M]** : d = 4728779608739021/2⁵², le double de 1,05.
  - Distance minimale de dᵐ à un entier, m = 1 à 273 : 1,6·10⁻³ (m = 109), contre 1 ulp(6·10⁵) ≈ 1,2·10⁻¹⁰ : ⌊`Math.pow`(d, m)⌋ est identique sur toute JVM qui respecte la tolérance d'un ulp.
  - Distance relative minimale : 1,16·10⁻⁸ (m = 271), d'où |log_d(ms) − m| ≥ environ 2,4·10⁻⁷, contre une erreur de calcul d'environ 10⁻¹³ : l'indice initial de `bucketOf` est le plafond exact ; sa boucle, qui ne fait que monter, n'a jamais à corriger.
  - Ces marges prouvent aussi l'inégalité stricte v < 1,05·x.
  - Test : recalcul de ces marges en entiers exacts (BigInteger), indépendant de la JVM. L'échelle STANDARD (1,15) n'a pas été vérifiée ainsi : elle n'entre dans aucune décision P3.

**N2 — niveau de charge par seconde et limites de la montée (affichage)**

- `per_second_json` : `offered_rps` et `active_virtual_users` par seconde, lus par `live.loadLevelAt(s)` (déjà lus par `WindowMetrics.read`).
- Colonnes `ramp_max_virtual_users`, `ramp_max_rps`, `ramp_max_duration_seconds` (lues dans `ramp.limits()`).
- `ramp_state_at_read` : `holding()` et `limitReached()` au moment de la lecture, un indice seulement.
- **Limite [C]** : ces niveaux sont datés par la seconde de notation (`recordLoadLevel` lit `elapsedSeconds()` au moment de l'appel). Elle peut suivre la seconde du tick sans borne haute dans le code (verrou partagé, création de VUs, pause du GC, veille), la précéder d'une seconde si `sleep` rendait la main avant son échéance, et deux ticks notés dans la même seconde se remplacent. Ces valeurs servent à l'affichage ; **elles ne servent jamais à déduire une phase**. La même limite vaut pour la moyenne `offered_rps` de P2 et pour le niveau noté par la V1 à la rupture (inchangés).

**N3 — tentatives rejouées après un 429 (décision du 28/12/2026 sur l'unité des critères d'erreurs ; modification de `LiveStats` à autoriser)**

- **Besoin** : les critères d'erreurs comptent des opérations (P3.6). Il faut donc connaître, par fenêtre, les résultats de tentatives terminées par un 429 respecté et suivies d'un rejeu.
- **État actuel [C]** :
  - `LiveStats.record(stepIndex, outcome, throttled)` reçoit déjà l'indicateur, mais les mesures V2 rangent ces tentatives dans `failures[RATE_LIMITED]` sans les distinguer ;
  - `throttle_replays_count` compte les **lancements** de rejeux, datés à leur départ, après le délai demandé, donc parfois dans une autre fenêtre que le 429.
- **Ajout proposé** :
  - un compte par seconde `throttledResults` (résultat enregistré avec `throttled = true`), à la seconde du résultat comme les autres comptes ;
  - colonne nullable `stress_window.throttled_results_count` et champ de `per_second_json`.
- **Effet sur la V1** : aucun. La V1 garde son propre compteur, `bucketThrottled`.
- **Lignes antérieures** : sans cette colonne, l'unité « opération » n'est qu'approchée par `RATE_LIMITED − throttle_replays_count`, avec un décalage possible d'une fenêtre. Ces lignes sont signalées comme telles dans la mesure du domaine et dans le rejeu.

**Journal de la montée — source exacte des phases**

- Une entrée par appel à `StressRamp.tick(s)`, écrite par le tick lui-même :

| Champ | Lu |
|---|---|
| s | argument du tick |
| t_début | à l'entrée du tick |
| t_réglage | juste après `gate.setRate` |
| R | prochain créneau réservé de la porte, lu juste après `setRate` |
| consigne | `target` |
| taille du réservoir | après la croissance du tick |
| t_fin | en sortie du tick |
| état après le tick | `holding`, `limitReached` |

- Le tick de durée maximale a son entrée (`DURATION`, sans consigne). Une **entrée de sortie** de `run` donne l'instant et le motif (limite, arrêt, annulation, interruption).
- **Horloge du journal : garantie structurelle (demandée le 24/12/2026)**
  - **Constat [C]** : `LiveStats` lit le temps sur sa source `nanoClock` et compte ses secondes depuis `startedNanos` (champ final) : `elapsedSeconds()` = ⌊(`nanoClock` − `startedNanos`) / 10⁹⌋. La porte du mode stress lit le sien sur sa propre source. Aujourd'hui, ces deux sources sont deux références `System::nanoTime` distinctes, créées à deux endroits : `PacingGate.adjustable(rps)` (moteur, ligne 169) et `new LiveStats(steps)` (`RunningExecutionHandle.startLiveStats`). Elles sont égales en production par configuration, pas par construction, et un test peut injecter deux horloges différentes.
  - **Instance unique** : pour une exécution stress, le moteur crée une seule horloge (`LongSupplier clock = System::nanoTime`) avant la porte. Il la passe à `PacingGate.adjustable(BASELINE_RPS, clock)`, puis à `handle.startLiveStats(steps, clock)` (nouvelle surcharge). L'ordre de création ne change pas : la porte d'abord, puis `LiveStats`.
  - **Comportement V1 inchangé [C]** : `PacingGate.adjustable(rps)` est déjà exactement `adjustable(rps, System::nanoTime)`, et `LiveStats(steps)` exactement `LiveStats(steps, System::nanoTime)`. Seul l'objet est partagé ; les lectures d'horloge restent les mêmes, en même nombre et dans le même ordre. Le mode manuel (`new PacingGate(int)`) ne change pas.
  - **Accesseurs en lecture seule** : `PacingGate.clock()` et `LiveStats.clock()` rendent l'instance ; `LiveStats.startedNanos()` rend l'origine. Aucun n'écrit de champ ni ne lit l'horloge.
  - **Vérification à la création du journal** : le journal exige `gate.clock() == live.clock()` (identité d'objet). Si ce n'est pas le cas, aucun journal n'est écrit : le motif « horloges distinctes » est compté, l'analyse passe en `INCOMPLETE_HISTORY` et la V1 continue sans effet. Le journal n'a pas d'horloge à lui : il lit t_début, t_réglage et t_fin sur `live.clock()`, et R sur la porte. Par construction, ces quatre instants proviennent donc de la même source. Sur l'échelle de `LiveStats`, un instant t vaut t − `startedNanos`.
  - **Tests** : la même horloge contrôlée passe par le même chemin que la production ; il n'existe aucun moyen d'en injecter une seconde au journal. S'y ajoutent un test du moteur (exécution stress lancée avec une horloge contrôlée : la porte et `LiveStats` partagent l'instance) et un test de refus (porte et `LiveStats` avec deux instances : pas de journal, `INCOMPLETE_HISTORY`).
- **Modifications V1 signalées** :
  - autorisées le 24/12/2026 : écritures passives dans `StressRamp.tick` et `run` ; accesseurs en lecture seule sur `PacingGate` (prochain créneau, horloge) et sur `LiveStats` (horloge, origine) ;
  - découlant de la garantie structurelle, **autorisée le 24/12/2026 pour P3a** : création de l'horloge unique dans `HttpClientExecutionEngine` et surcharge de `RunningExecutionHandle.startLiveStats`. Conditions :
    - aucun comportement observable de la V1 ne change ;
    - le changement se limite au partage d'une même instance d'horloge ;
    - des tests de compatibilité V1 l'accompagnent : suites V1 inchangées et vertes, et décisions identiques sous une horloge contrôlée ;
    - il fait l'objet d'un diff isolé et révisable, présenté à part. Aucun comportement observable de la V1 ne change : la V1 ne lit pas le journal, et rien n'est écrit dans l'état de la porte ni de la montée. « Décisions identiques » se prouve avec une horloge contrôlée ; en production, le coût ajouté (3 à 4 lectures d'horloge et une lecture atomique par seconde) perturbe le minutage de façon négligeable mais non nulle.
- **Mémoire [M]** : au plus maxDurée + 1 entrées de tick (s croît strictement et la montée s'arrête au tick ≥ maxDurée). Tableaux primitifs alloués au démarrage, aucune allocation pendant un tick, environ 64 octets par entrée : environ 230 Ko pour 3 600 s. La durée maximale vient de `LOADPILOT_MAX_DURATION_SECONDS` (3 600 par défaut, sans plafond dans le code). Un seul stress test tourne à la fois : la borne vaut pour tout le serveur.
- **Publication [M, modèle mémoire Java]** : un seul écrivain ; les champs d'une entrée sont écrits, puis un compteur volatile est incrémenté ; le lecteur lit le compteur, puis les champs.
- **Persistance** : nouvelle table `stress_ramp_tick` (053), écrite **progressivement par numéro de séquence** par l'écrivain de P2 (toutes les entrées complètes depuis la dernière écriture : aucun tick tardif perdu, un crash ne perd que la fin) ; dernière écriture dans `close`. Échecs comptés, jamais levés ; le statut V1 n'en dépend pas. La durée ajoutée à la fermeture est mesurée par le test d'impact.
- **Suppression** : `stress_window` est supprimée explicitement dans `DeletionServiceImpl` (deux endroits) et `ExecutionDeletionService` ; la table du journal y est ajoutée, sinon la clé étrangère bloquerait la suppression. Conservation comme `stress_window` (pas de purge à 90 jours).

**Compatibilité des exécutions**

| Exécutions | Historique | Courbe P3e-A | Analyse V2 |
|---|---|---|---|
| Avant P2 | aucun | « historique non disponible » | `NOT_AVAILABLE` |
| P2, mesures de version 1 | sans N1, N2 ni journal | phases du jugement V1 (`v1_phase`), présentées comme telles | `NOT_AVAILABLE` (« mesures de version 1 insuffisantes ») ; pas de mode dégradé, qui ne serait pas calibré |
| Mesures de version 2 | complet | phases du journal | complète |

#### P3.4 Phases de la montée

Hypothèses externes, écrites et vérifiées quand c'est possible :
- **H1 [E]** : `sleep` ne rend pas la main avant son échéance. Vérifiée sur chaque entrée (t_début ≥ t₀ + s) ; une violation est signalée.
- **H2 [E]** : `System.nanoTime` est monotone et cohérent entre cœurs (QPC sous Windows). `LiveStats` en dépend déjà.
- **H3 [E]** : les lectures de l'horloge restent dans l'ordre du programme autour de l'écriture volatile de la porte (le modèle mémoire de Java ne l'impose pas).

Règles :
- **Temps du tick (exact, d'après le journal)** : h = s de la première entrée où `holding` est défini ; s_L = s de l'entrée où `limitReached` est défini ; un tick sauté est un trou dans s (la porte garde sa consigne : rien n'appelle `setRate` entre deux ticks).
- **Transitions de phase** — seules elles changent la phase : BASELINE → RAMPING (premier tick ≥ 40), RAMPING → HOLDING (tick h), HOLDING → LIMIT_REACHED (tick s_L, ou tick de durée maximale), puis fin (sortie de `run`). Un changement de valeur de la consigne pendant la montée n'est **pas** une transition (sinon toute seconde de montée serait mixte). WARMUP [0, 10[ et BASELINE [10, 40[ suivent le calendrier de la V1, exact par définition. Avant le premier tick, la consigne vaut `BASELINE_RPS` (porte créée ainsi), même si maxRps < 2.
- **Intervalle d'une transition** : [t_début, t_fin] du tick concerné.
- **Classification d'une seconde réelle** :
  - **PURE** si aucun intervalle de transition ne la touche ;
  - **MIXED** sinon, avec les deux phases nommées ;
  - **UNKNOWN** si le journal manque pour cette période, après une entrée sans t_fin (exception dans le tick : intervalle ouvert), ou après le dernier tick sans entrée de sortie.
- **Transition effective [C]** : `setRate` ne change que l'intervalle de la porte, « pris en compte au créneau suivant » ; les créneaux déjà réservés gardent l'ancien espacement, et chaque VU en détient au plus un (il appelle `acquire`, puis dort). Le rythme réel change donc dans [t_réglage, R + Δ_ancien] : au plus un créneau est encore réservé avec l'ancien intervalle après l'écriture. Les secondes de cet intervalle reçoivent l'étiquette « transition effective ». Exemple : pendant la référence, 11 VUs presque tous en attente à 2 req/s réservent jusqu'à environ 5,5 s d'avance.
- Les phases étiquettent la **commande** ; la charge réelle reste celle des lancements mesurés chaque seconde (P1).
- **Garantie [M, sous H2 et H3]** : jamais de faux PURE. Une pause du GC élargit les intervalles sans fausser la classification.
- **Réservoir à sa limite** (suspension des critères de débit) : prouvé par la taille du réservoir du journal ≥ maxVU, ou par un maintien `VIRTUAL_USERS`. Les VUs actifs (`active_virtual_users`) ne prouvent rien : ils peuvent être en retard sur le réservoir.

#### P3.5 Référence de départ

- Fenêtres 2 à 7 ([10, 40[, calendrier de la V1), fusionnées grâce à N1. La V2 ne réutilise jamais la référence de la V1 (lue sans délai de grâce, elle peut différer de quelques résultats écrits en retard).
- **Diagnostic de stabilité**, mesuré et non supposé, sur trois tranches de 10 s (P50 de chaque tranche ; un P95 sur 20 réponses est trop variable). Seuils candidats, à fixer par simulation, version incluse :

| Cas | Règle candidate | Comportement |
|---|---|---|
| Inexploitable | moins de 30 réponses (comme la V1), ou moins de 90 % de réussites (D9) | `BASELINE_UNUSABLE`, aucun point |
| Échauffement inachevé | P50 de [10, 20[ > 1,3 × la médiane des deux autres tranches, ces deux tranches cohérentes (rapport ≤ 1,2) | référence sur [20, 40[, mention « échauffement prolongé » |
| Instable | max/min des P50 des tranches > 1,5, ou tendance continue | analyse faite, points marqués « référence instable, à confirmer » ; facteur de bruit plafonné à 1,5 |
| Limitée par LoadPilot | départs en retard ou CPU de l'injecteur élevé pendant la référence | signalé |
| Test terminé avant 40 s, fenêtres 2 à 7 absentes | — | `NOT_AVAILABLE` |

- La latence garde la référence de départ (elle dépend normalement de la charge, une référence cumulée l'absorberait). Seul le taux d'erreurs techniques a une référence cumulée (P3.6).

#### P3.6 Détecteurs

**Mécanique commune**

- Fenêtre k = [5k, 5k + 5[ en secondes. **Fenêtres jugeables** : k ≥ 8 (à partir de la seconde 40), complètes et présentes dans l'historique. Une fenêtre partielle n'est jamais jugée.
- Un statut par fenêtre et par critère (définitions validées le 24/12/2026) :
  - **V** : jugé vrai ;
  - **F** : jugé faux ;
  - **NA**, non applicable par construction : la règle n'a pas de sens pour cette fenêtre, quelles que soient les données ;
  - **DM**, données manquantes : la règle s'applique, mais les données enregistrées ne suffisent pas pour la juger.
- NA et DM sont les deux formes de « non jugé » (noté N pour les séries). F ⟺ ni NA, ni DM, ni V.
- **Ordre d'évaluation (DM avant NA, validé le 24/12/2026)** : d'abord le NA structurel (le critère n'existe pas pour cette fenêtre : saturation pour k < 13 ; le cas « B quand p* ≥ 1 » a disparu avec B, le 28/12/2026), puis DM, puis le NA lié à la charge (variation insuffisante, suspensions). Une donnée manquante pour une règle applicable n'est jamais assimilée à une non-applicabilité : le statut est DM, même si une suspension liée à la charge s'appliquerait aussi.

**Séries et règle G = 2 (validée le 24/12/2026)**

- **Règle** (début de série validé le 24/12/2026 : seule une fenêtre V commence une série, une fenêtre F la rompt) : une série est faite de 3 fenêtres vraies pour un même critère. Entre deux fenêtres vraies consécutives d'une même série, il y a au plus **2 fenêtres non jugées consécutives**. Une troisième fenêtre non jugée consécutive rompt la continuité ; une nouvelle série ne commence qu'à la fenêtre vraie suivante. Une fenêtre fausse rompt la série. Une fenêtre absente de l'historique la remet à zéro. La V1 saute les fenêtres non jugées sans limite ; la V2 s'en écarte volontairement.
- **Définition** : la série d'un critère est confirmée en k₃ s'il existe k₁ < k₂ < k₃, trois fenêtres vraies, telles que, pour i = 1 et 2, toutes les fenêtres strictement comprises entre kᵢ et kᵢ₊₁ sont présentes et non jugées, et qu'il y en a au plus 2 (kᵢ₊₁ − kᵢ − 1 ≤ 2). La **confirmation** est le plus petit k₃ qui vérifie cela ; le **début de l'anomalie** est le k₁ correspondant.
- **Automate équivalent**, appliqué fenêtre par fenêtre (c : nombre de fenêtres vraies de la série en cours ; g : nombre de fenêtres non jugées consécutives depuis la dernière vraie ; d : début) :

| Fenêtre k | Sans série en cours (c = 0) | Série en cours (c ≥ 1) |
|---|---|---|
| vraie | c = 1, g = 0, d = k | c = c + 1, g = 0 ; confirmée si c = 3 (début d) |
| fausse | rien | c = 0, g = 0 (série rompue) |
| non jugée (NA ou DM) | rien | g = g + 1 ; si g = 3 : c = 0, g = 0 (continuité rompue) |
| absente de l'historique | rien | c = 0, g = 0 |

- **Équivalence [M]**. Prenons le plus petit k₃ qui vérifie la définition. Seules des fenêtres non jugées séparent k₂ de k₃ : k₂ est donc la dernière fenêtre vraie avant k₃. Pour la même raison, k₁ est la dernière vraie avant k₂. Le triplet est donc unique. Supposons qu'une fenêtre vraie k₀ soit reliée à k₁ par au plus 2 non jugées. Alors (k₀, k₁, k₂) vérifierait la définition avec une confirmation en k₂ < k₃, ce qui contredit la minimalité. k₁ est donc la première vraie depuis la dernière remise à zéro, c'est-à-dire le d de l'automate.
- **Étendue** : une série confirmée couvre de 3 à 7 fenêtres (V N N V N N V). L'encadrement de la capacité s'élargit d'autant (P3.7).
- Les deux causes de « non jugé » (NA et DM) comptent de la même façon pour la série. Seule l'absence d'une fenêtre dans l'historique remet la série à zéro.
- **Série partielle** : c ≥ 1 après la dernière fenêtre de l'historique (« 2 sur 3 », par exemple). Après une continuité rompue (c = 0), il n'y a pas de série partielle.
- **Pourquoi G** : sans limite, W20 est vraie par hasard, W21 à W28 ne sont pas jugées (cible figée, moins de 20 résultats), puis W29 et W30 sont vraies. Elles confirmeraient une série qui commence en W20, alors que l'anomalie commence vers W29 : la capacité tomberait sur W19 au lieu de W28. Avec G = 2, W23 rompt la continuité ; W29 ouvre une nouvelle série, confirmée au plus tôt en W31.

Exemples aux limites, repris tels quels dans les tests (fenêtres numérotées 1, 2, … ; V vraie, F fausse, N non jugée, ∅ absente de l'historique) :

| # | Suite | Résultat attendu |
|---|---|---|
| G1 | V V V | confirmée en 3, début 1 |
| G2 | V N V N V | confirmée en 5, début 1 |
| G3 | V N N V N N V | confirmée en 7, début 1 : étendue maximale |
| G4 | V N N N V V V | continuité rompue en 4 ; nouvelle série confirmée en 7, début 5 |
| G5 | V V N N N V V | continuité rompue en 5 ; 6 et 7 : 2 vraies, non confirmée ; série partielle (2 sur 3) |
| G6 | V N N V N N N V V | 1 et 4 enchaînées, continuité rompue en 7 ; 8 et 9 : non confirmée, série partielle (2 sur 3) |
| G7 | N N N V V V | non jugées sans série en cours : sans effet ; confirmée en 6, début 4 |
| G8 | V N F V V V | série rompue en 3 (fausse) ; confirmée en 6, début 4 |
| G9 | V V ∅ V V V | remise à zéro en 3 ; confirmée en 6, début 4 |
| G10 | V N(NA) N(DM) V V | NA et DM comptent pareil ; confirmée en 5, début 1 |
| G11 | V V N N | fin de l'historique : non confirmée, série partielle (2 sur 3) |
| G12 | V V N N N | non confirmée, aucune série partielle |
| G13 | V F V F V F … | jamais confirmée |
| G14 | rejeu tronqué de G3 à 6 | non confirmée, série partielle (2 sur 3) ; complet : confirmée en 7 (P3.8) |

**Statuts par critère**

Critères **décisionnels**, ceux qui peuvent produire un point (liste validée provisoirement le 24/12/2026). Pour chacun : V si la règle est vérifiée, F si elle est jugée et non vérifiée, DM et NA comme ci-dessous. Notations : nₖ, résultats de la fenêtre hors `NOT_SENT` et `INTERRUPTED` ; rₖ, réponses avec statut HTTP ; fenêtre **utilisable** : présente, jugeable (j ≥ 8), avec au moins 20 résultats.

| Critère | V si | DM si | NA si | Justification |
|---|---|---|---|---|
| Dégradation, latence P95 | P95 fin > max(1,5 × P95 réf. × bruit, P95 réf. + 50 ms) | rₖ < n_lat (20, ou 50 si le calibrage le fixe) | jamais | la règle a un sens sur toute fenêtre jugeable ; seul le nombre de réponses peut manquer, et un P95 sur moins de 20 valeurs n'est pas exploitable |
| Dégradation, erreurs techniques | A (formalisation du 28/12/2026 ci-dessous ; B supprimé) | nₖ < 20, nₖ en opérations | jamais | une référence existe toujours (sinon `BASELINE_UNUSABLE`) ; seule la taille de la fenêtre peut manquer |
| Saturation | pente < 0,5 ∧ η de k < 0,9, sur le bloc [k − 5, k] | k ≥ 13 et une fenêtre du bloc absente, partielle ou avec moins de 20 résultats | k < 13 (structurel) ; charge présentée qui varie moins que max(10 req/s, 20 % de sa moyenne) sur le bloc ; une fenêtre du bloc limitée par LoadPilot | une pente demande 6 points et une charge qui varie : sans variation (maintien, palier), elle n'est pas définie ; une fenêtre limitée par LoadPilot mesure LoadPilot, pas la cible. Une fenêtre maigre rend la pente non mesurable alors que la règle s'applique : c'est DM, pas NA |
| Défaillance, latence sévère | P95 fin > 3 × réf. ∧ > réf. + 200 ms | comme la latence P95 | jamais | mêmes données que la latence P95 |
| Défaillance, refus | 20 × (`RATE_LIMITED` + `UNAVAILABLE` + `TIMEOUT` + `CONNECTION_REFUSED`) ≥ nₖ | nₖ < 20 | jamais | proportion définie sur toute fenêtre ; même minimum que la V1 |
| Défaillance, débit | réponses HTTP obtenues par seconde < 0,8 × charge présentée | nₖ < 20, ou moins de 20 opérations lancées | montée arrêtée (maintien) ; réservoir en retard ou à sa limite | suspensions reprises de la V1 : le déficit viendrait de LoadPilot ou d'une charge qui ne monte plus, pas de la cible |
| Défaillance, erreurs techniques | 20·eₖ ≥ nₖ ∧ A2 ∧ A3 (formalisation du 28/12/2026 ci-dessous ; remplace z ≥ 3) | nₖ < 20, nₖ en opérations | jamais | comme les erreurs de la dégradation |
| Défaillance, effondrement | traité de k < 0,8 × max des traités des fenêtres utilisables de [k − 12, k − 1] | nₖ < 20 ; ou moins de C_eff fenêtres utilisables parmi les 12 de [k − 12, k − 1] | jamais | voir ci-dessous |

**Effondrement : 60 secondes réelles (précisé le 24/12/2026)**

- La période de comparaison est celle des **60 secondes réelles** qui précèdent k, soit les 12 fenêtres du calendrier [k − 12, k − 1], c'est-à-dire [5k − 60, 5k[ en secondes. Ce ne sont pas les 12 dernières fenêtres jugées : après des trous, celles-ci remonteraient loin dans le passé, et un maximum ancien ne dit rien d'un effondrement récent.
- **Couverture** : seules les fenêtres utilisables comptent. S'il y en a moins de **C_eff** parmi les 12, le critère est **DM**, y compris au début de la montée : il n'y a plus de NA structurel. Une couverture faible rend le maximum trop bas, ce qui ferait manquer un effondrement ; une fausse alerte n'est pas en cause. Le critère n'est pas jugé tant que la période n'est pas assez couverte.
- **C_eff = 6** (30 s sur 60), **retenu provisoirement le 24/12/2026**, à confirmer par le calibrage comparatif avec C_eff = 3 (P3.12). Conséquence : la première fenêtre stable possible est 8 + C_eff = 14 (secondes 70 à 75), soit une charge présentée d'environ 2 + 30 × la vitesse de montée : environ 32 req/s à 1 req/s par seconde, 62 à 2 req/s, 302 à 10 req/s. Une cible qui se dégrade plus tôt donne « capacité soutenable non établie » (P3.7). Avec C_eff = 3, ce serait la fenêtre 11 et environ 2 + 15 × la vitesse.

- **Signaux hors stabilité**, ni requis ni bloquants : P99 (D6, tant qu'il n'est pas calibré), échecs fonctionnels (D12), file, arrêt d'urgence enregistré. Ils ne produisent pas de point en P3.
- La dégradation par la latence P95 et par les erreurs techniques n'est **jamais** NA. Toute fenêtre jugeable doit donc fournir des données pour ces deux critères.

**Fenêtre stable — définition conservatrice (validée le 24/12/2026)**

La fenêtre k est stable si et seulement si les cinq conditions suivantes sont réunies :
0. k est jugeable, et l'analyse n'est ni `BASELINE_UNUSABLE` ni `NOT_AVAILABLE` ;
1. la latence P95 et les erreurs techniques de la dégradation sont **jugées fausses** (F). C'est une preuve positive, jamais déduite d'une absence ;
2. chaque critère décisionnel est F ou NA : aucun n'est V, **aucun n'est DM** ;
3. k n'est pas limitée par LoadPilot (réservoir en retard ou à sa limite, départs en retard, CPU de l'injecteur) ;
4. après traitement de k, aucune série d'un critère décisionnel n'est en cours (c = 0 pour tous).

Lecture des conditions :
- Un critère NA par construction ne bloque pas la stabilité. Une donnée manquante pour un critère décisionnel applicable la bloque (condition 2).
- Aucune stabilité n'est déduite d'une absence de données. Une fenêtre sans mesures n'est jamais stable, et la condition 1 l'impose explicitement : elle est redondante avec la condition 2, puisque ces deux critères ne sont jamais NA, mais elle est écrite pour qu'une modification ultérieure de la table ne puisse pas l'affaiblir.
- Condition 4 (validée le 24/12/2026) : une fenêtre non jugée, même NA, qui suit une fenêtre vraie d'une série en cours n'est pas stable, car on ne sait pas encore si l'anomalie se confirme. Aucune fenêtre d'une série en cours ne peut donc enrichir la référence cumulée.
- La stabilité utilise uniquement les statuts **au fil de l'eau**, calculés avec les fenêtres ≤ k : bloc [k − 5, k], plage [k − 12, k − 1], état des séries, référence pₖ. Elle n'utilise jamais une localisation rétroactive comme le genou de la saturation.
- **Conséquences voulues** :
  - la première fenêtre stable possible est la 8 + C_eff (14 avec C_eff = 6), à cause de la couverture de l'effondrement ;
  - une fenêtre maigre (nₖ < 20) n'est jamais stable ;
  - après une fenêtre absente, partielle ou maigre j, la saturation est DM pour k de max(13, j) à j + 5 : ces fenêtres ne sont pas stables (ci-dessous).

**Effet du DM de saturation sur les fenêtres suivantes et sur la capacité (validé le 24/12/2026)**

- **Règle [M]** : si la fenêtre j est absente, partielle ou maigre, chaque bloc [k − 5, k] qui la contient (k de j à j + 5) est DM. Pour k ≥ 13, la saturation y est DM, et ces fenêtres ne sont pas stables (condition 2). La fenêtre j + 6 redevient stable si ses autres critères le permettent. L'effondrement n'est touché que si la couverture tombe sous C_eff.
- **Effet sur la capacité** : le dernier niveau stable est la dernière fenêtre stable avant le début de l'anomalie. Si ce début tombe dans [j, j + 6], le dernier stable recule avant j, et l'encadrement s'élargit d'autant. Il ne se resserre jamais. Si le début est après j + 6, rien ne change.
- **Affichage** : pour chaque fenêtre entre le dernier niveau stable et le début de l'anomalie, l'observation donne la raison de non-stabilité : critère V ou DM, avec la donnée manquante, fenêtre limitée par LoadPilot, ou série en cours. Par exemple : « encadrement élargi : fenêtres 20 à 23 non stables (fenêtre 20 maigre ; saturation non jugeable jusqu'à 25) ».

Exemple chiffré, repris dans les tests (vitesse 2 req/s par seconde ; autres critères F ; fenêtre 20 maigre, n₂₀ = 12, pause de la cible) :

| Cas | Début de l'anomalie | Dernier stable | Sans la règle DM (DM traité comme NA) | Encadrement |
|---|---|---|---|---|
| a | latence V en 24, 25, 26 : confirmée en 26, début 24 | 19 | 23 | [19, 24] : 5 fenêtres, environ 50 req/s au lieu de 10 |
| b | début en 22 | 19 | 21 | [19, 22] |
| c | début en 30 | 29 | 29 | [29, 30] : inchangé |

Cas limites :
- T-DM1 : fenêtre maigre j = 20. La saturation est DM de 20 à 25, et la fenêtre 26 est stable.
- T-DM2 : j = 10, avant le premier bloc. La saturation est NA jusqu'à 12 et DM de 13 à 15. L'effondrement est DM jusqu'à 14 (5 fenêtres utilisables sur [8, 13] sans la 10). La première fenêtre stable est donc la 16.
- T-DM3 : fenêtre absente de l'historique. Même effet qu'une fenêtre maigre, et les séries sont remises à zéro.
- T-DM4 : maintien (variation insuffisante) et fenêtre maigre dans le bloc. Le statut est DM, pas NA.
- T-DM5 : la fenêtre maigre tombe dans une série de saturation en cours. Elle compte comme non jugée pour la règle G.
- T-DM6 : capacité et raisons affichées des cas a, b et c.

**Dégradation (premier signe confirmé)**

| Critère | Règle | Remarque |
|---|---|---|
| Latence | P95 fin > max(1,5 × P95 de réf. × bruit, réf. + 50 ms) | bruit = max/min des P95 des 3 tranches (au moins 1, au plus 1,5) ; jugé à partir de 20 réponses (20 ou 50, fixé au calibrage) |
| Erreurs techniques | critère A (ci-dessous), en série ; B supprimé le 28/12/2026 | — |
| P99 (D6) | même règle que le P95, à partir de 100 réponses | observé et enregistré ; ne compte pas dans les points tant qu'il n'est pas calibré |
| Échecs fonctionnels (D12) | même test, sur `HTTP_4XX` et `ASSERTION` | signal seulement, jamais un point |

**Critère d'erreurs techniques — formalisation du 28/12/2026 (fait foi ; domaine de garantie provisoire)**

Décisions du 28/12/2026, prises après la revue contradictoire qui a rejeté l'estimation de la variabilité sur l'exécution (P3.12, « Revues contradictoires des 25 et 28/12/2026 ») :
1. les critères d'erreurs comptent des **opérations**, pas des tentatives ;
2. **chaque fenêtre** d'une série de 3 doit être vraie individuellement ; aucune statistique ne regroupe plusieurs fenêtres ;
3. le test se fait sur l'**échelle logit** si la variabilité naturelle est jugée multiplicative ;
4. **aucune estimation de la variabilité sur l'exécution**, et une garantie explicitement conditionnelle et bornée. Hors de son domaine, aucune garantie n'est donnée.

**Portée de ce texte :**
- **Il remplace**, pour les critères d'erreurs, la définition de eₖ et nₖ, le test A2 seul, et la règle z ≥ 3 de la défaillance.
- **Il reprend sans changement** A0, A1 (forme entière), la référence cumulée, le gel et la mécanique des séries (3 vraies, G = 2), décrits plus bas.
- **Décidé ensuite le 28/12/2026**, après l'audit et le contre-audit de cette formalisation (P3.12) :
  - **zone grise supprimée** définitivement, avec la limite « escalier et dérive lente sous le seuil » assumée (point 6) ;
  - **critère B supprimé** : le critère de dégradation par les erreurs vaut A.
- **Restent ouverts (D-ERR)** :
  - le test de la part binomiale A2 : Fisher, proposé en P3.12 ; la queue binomiale X actuelle reste en place tant que la décision n'est pas prise ;
  - la variance de A3 : Wald ou sous l'hypothèse nulle (point 2), jusqu'aux mesures M0 à M13 ;
  - κ (point 2), jusqu'aux mesures M6, M10 et M12 ;
  - le découplage de l'admissibilité à la référence.

*1. Comptes : l'unité est l'opération*

- **Tentative rejouée** : résultat enregistré avec `throttled` = vrai (429 respecté, suivi d'un rejeu de la même étape). tₖ est leur nombre dans k (mesure N3, P3.3).
- **nₖ** = résultats de k, hors `NOT_SENT`, `INTERRUPTED` et tentatives rejouées. Chaque opération y compte une fois, par son résultat final.
- **eₖ** = erreurs techniques (§3.2) parmi ces nₖ. Un 429 final (non respecté, ou dernier essai) reste une erreur technique, comme aujourd'hui.
- **p̂ₖ** = eₖ/nₖ. La référence de départ (e₀, n₀) et la référence cumulée (E, N) sont comptées dans la même unité.
- **Critère des refus** : il garde son unité, toutes les tentatives, rejeux compris. Il est inchangé.
- **Pourquoi** : une opération limitée produisait plusieurs résultats en échec. Avec 3 tentatives refusées en moyenne, cela donnait environ 10 % de fausses alertes par exécution, quels que soient les réglages (revue du 28/12/2026).

*2. Test d'une fenêtre : A3, qui inclut la variabilité naturelle*

Notations : a = E + 1, b = N + 2, p = a/b (taux lissé de la référence, inchangé).

- **Échelle logit** (S = logit) :
  - ℓₖ = ln((eₖ + ½)/(nₖ − eₖ + ½)) et ℓ_réf = ln((E + ½)/(N − E + ½)) ;
  - Δₖ = ℓₖ − ℓ_réf ;
  - Vₖ = 1/(eₖ + ½) + 1/(nₖ − eₖ + ½) + 1/(E + ½) + 1/(N − E + ½) + κ·τ² ;
  - **A3 ⟺ Δₖ ≥ z*·√Vₖ**.

  Les quatre premiers termes approchent la variance binomiale de la fenêtre et de la référence. La correction de ½ garde le calcul défini pour eₖ = 0 ou eₖ = nₖ. Le dernier terme porte la variabilité naturelle.

  **Vₖ n'est pas la variance exacte de Δₖ.** C'est une approximation au premier ordre (méthode delta), sous trois hypothèses : grands comptes, référence binomiale homogène, poids d'admission fixes.
- **Échelle des taux** (S = taux, si la mesure montre une variabilité additive) : Δₖ = p̂ₖ − p, Vₖ = p(1 − p)·(1/nₖ + 1/N) + κ·τ², avec τ exprimé en taux.
- **Variance de la part binomiale : arbitrage ouvert jusqu'aux mesures M0 à M13.** Deux variantes sont documentées.
  - **Wald** (formule ci-dessus) : la variance est calculée avec les comptes observés.
    - **Défaut démontré [M]** : une fenêtre anormalement haute a un eₖ plus grand, donc une variance plus petite. Le niveau par fenêtre dépasse alors α_w sur les petits effectifs. Calcul exact, avec une référence fixée et z* = 4,19 :
      - avec τ = 0 : jusqu'à ×700 (nₖ = 30, N = 100 000, p = 0,5 %) ;
      - avec τ = 0,1 et κ = 4 : ×2 à ×320 pour nₖ ≤ 50. L'excès disparaît vers nₖ ≥ 100 à 300 ;
      - le critère complet A1 ∧ A2 ∧ A3 reste jusqu'à ×43 au-dessus.
    - **Conséquence** : la démonstration de la garantie par la borne d'union (point 5) n'est pas possible avec Wald.
    - **Effet sur une exécution [S]** : aucun dans les scénarios testés sans zone grise (S30, S100, cas long ; erreurs indépendantes, φ = 2, persistance à la frontière). La série de 3 fenêtres absorbe l'excès quand les erreurs d'échantillonnage sont indépendantes.
  - **Sous l'hypothèse nulle** : Vₖ = (1/nₖ + 1/N)/(q(1 − q)) + κ·τ², avec q = (E + eₖ + ½)/(N + nₖ + 1).
    - **Niveau** : jamais au-dessus de α_w dans les cas calculés exactement [M, sur la grille calculée].
    - **Coût en sensibilité [S]** : sur le cas long, sans zone grise, avec κ = 1, un saut de +2 points depuis 2 % est détecté dans 57 % des exécutions, contre 100 % avec Wald. Avec 100 opérations par fenêtre et une base de 0 %, la détection d'un saut de +2 points tombe à 0 %.
  - Une troisième voie, un test exact contre un taux décalé de la marge naturelle, n'est pas évaluée.
- **Ce que A3 ne fait pas seul [M]** : A3 peut être vrai pour une fenêtre **sans aucune erreur**. Exemple : eₖ = 0, nₖ = 20, E = 0, N = 10⁶ donne Δ/√V = 5,36, à cause de la correction de ½ entre des tailles très différentes. A1 et la condition de 5 % bloquent ce cas.

  Avec E = 0, le terme 1/(E + ½) vaut toujours 2, quelle que soit la taille de la référence : l'information « taux proche de zéro sur un gros volume » est perdue. Près de 0 %, l'échelle logit perd sa sensibilité (point 6 ; M5, M13).
- **τ** : écart type maximal de la variabilité naturelle d'une fenêtre sur l'échelle S, part binomiale retirée.
  - C'est une **constante du domaine** de garantie.
  - Elle n'est **jamais estimée pendant l'exécution** et elle est copiée sur l'exécution avec les autres réglages.
  - Si la mesure M3 montre une variabilité qui décroît en 1/nₖ (surdispersion φ), il faudra multiplier les termes binomiaux par φ_max : un τ constant ne la représente pas.
- **κ** : facteur de la variance de l'écart naturel entre la fenêtre et la référence. **Valeur ouverte**, jusqu'aux mesures M6, M10 et M12.
  - **Borne de variance [M], sous quatre hypothèses** :
    - H1 : chaque écart naturel xⱼ, référence de départ comprise, a une variance ≤ τ² ;
    - H2 : les poids de la référence sont ≥ 0, de somme 1, et fixés sans dépendre des données ;
    - H3 : tous les taux naturels sont < 50 % ;
    - H4 : les écarts sont de moyenne nulle, sans décalage de niveau entre la référence de départ (2 req/s) et la montée.
  - **Preuve** :
    1. Pour une moyenne linéaire à poids fixes, Minkowski donne ‖Σwⱼxⱼ‖₂ ≤ τ, d'où Var(xₖ − x̄) ≤ (τ + τ)² = 4τ².
    2. La référence est le logit d'un taux regroupé. Comme la fonction expit est convexe sous 50 %, Jensen donne logit(Σwⱼπⱼ) − μ ≥ Σwⱼxⱼ. Donc xₖ − (écart de la référence) ≤ xₖ − x̄ en tout point.
    3. La borne passe ainsi au côté testé, par domination d'un seul côté.
  - **Vérification numérique [S]** : aucune violation sur 200 000 tirages quand tous les taux sont < 50 %, mais 1 461 dès qu'un taux dépasse 50 %. H3 est nécessaire.
  - **Ce que κ = 4 ne borne pas** :
    - **La sélection.** Quand l'admission dépend des données, H2 tombe. Contre-exemple : une référence réduite à la plus basse de 20 fenêtres indépendantes donne E[(X − Y)²] = 4,763 τ². La zone grise, supprimée, était le mécanisme de sélection qui comptait. Sans elle, aucun effet n'a été observé en simulation.
    - **La queue de la loi.** Une borne de variance ne donne que Cantelli : P ≤ 1/(1 + z*²), soit 5,4 % à z* = 4,19.
      - Contre-exemple à trois points (±Mτ avec une probabilité 1/(2M²) chacun, avec M = 2z*) : 0,71 % par fenêtre.
      - Cas extrême, quand la variance réelle vaut τ² sous la borne de 4τ² : 1/(1 + 4z*²) = 1,4 % par fenêtre.
      - [S] Queues de Student à 3 degrés avec persistance, à la frontière, sans zone grise : 1,1 à 1,6 % de fausses alertes sur le cas long avec κ = 4.
    - **Un décalage de niveau** (contraire à H4) : c'est un biais, que κ ne couvre jamais (M11).
  - **Compromis mesuré [S]** (sans zone grise ; variance de Wald ; erreurs simulées) :

    | | κ = 1 | κ = 4 |
    |---|---|---|
    | Fausses alertes à la frontière (AR ρ = 0,8 et 0,95, σ = τ = 0,2 ; cas long, S30, S100) | 0 à 0,05 % | 0 % |
    | Fausses alertes hors du domaine (σ = 0,2 pour τ = 0,1, 5 % d'erreurs, cas long) | **21,6 %** | 0 % |
    | Fausses alertes avec des queues lourdes (Student 3 et AR, frontière, cas long) | **9,4 à 11,7 %** | 1,1 à 1,6 % |
    | Plus petite hausse détectable à gros effectif, τ = 0,1, z* = 4,19 (depuis 2 % / 5 %) | +1,0 / +2,4 pts | **+2,5 / +5,9 pts** |
    | Même chose avec τ = 0,2 | +2,5 / +5,9 pts | **+7,8 / +17 pts** |
    | Saut de +2 pts depuis 2 % (cas long) | 100 %, en 2 fenêtres | **0 %** |
    | Dérive de +0,05 pt par fenêtre dès la fenêtre 14 (hausse au moment de la détection) | +9 pts | **+34 pts** |

    Plus petite hausse détectable : π_min = expit(logit p + z*·√κ·τ).

    Lecture : **κ = 1 est sensible mais vulnérable hors du domaine mesuré ; κ = 4 est robuste mais coûteux en sensibilité, et il laisse la référence apprendre les dérives.**
  - L'ancienne affirmation « κ = 4 est une borne valable pour toute corrélation » est **retirée** : c'est une borne de variance, valable sous H1 à H4.
- **z*** : seuil de la garantie, z* = Φ⁻¹(1 − α/T), où α est la part des critères d'erreurs dans le budget (1 % si elle reçoit tout) et T la durée maximale en fenêtres jugées (point 5).
  - Valeurs exactes pour α = 1 % : T = 25 → 3,3528 ; T = 300 → 3,9879 ; T = 712 → 4,1884 ; T = 1 500 → 4,3546.
  - Le niveau par fenêtre est discret et n'évolue pas régulièrement avec z* : passer de 4,19 à 4,1884 fait passer un cas de ×14 à ×66. Ce niveau se **calcule exactement**, il ne s'approche pas.
  - Aucune valeur n'est retenue avant les mesures.
- **Échelle par défaut** tant que M5 n'est pas faite : logit, provisoirement, parce que l'asymétrie constatée vient d'une variabilité multiplicative. Le choix définitif suit M5.
- **Calcul** :
  - double, avec `StrictMath.log` et `StrictMath.sqrt` ;
  - règle d'égalité prudente : A3 est vrai seulement si Δₖ − z*·√Vₖ ≥ 10⁻¹²·max(1, |Δₖ|). Un écart plus petit compte comme non significatif ;
  - les entrées sont les comptes entiers, jamais des taux enregistrés.

*3. Verdicts d'une fenêtre*

- **Dégradation** : A = A0 ∧ A1 ∧ A2 ∧ A3, avec :
  - A0 : nₖ ≥ 20 ;
  - A1 : p̂ₖ − p ≥ 0,01, en forme entière (inchangée) ;
  - A2 : test de la part binomiale, P(X ≥ eₖ) ≤ Φ(−3). Fisher conditionnel proposé : X hypergéométrique, M = N + nₖ, K = E + eₖ, nₖ tirages. Le test X actuel s'applique tant que la décision n'est pas prise ;
  - A3, ci-dessus.

  Le critère de dégradation par les erreurs vaut A. **Le critère B est supprimé** (28/12/2026) : voir plus bas « référence et admissibilité ».
- **Défaillance** : vrai ⟺ nₖ ≥ 20 ∧ 20·eₖ ≥ nₖ ∧ A2 ∧ A3. Statut DM si nₖ < 20, jamais NA.
- **Aucune variance n'est comptée deux fois** : A2 et A3 sont deux tests séparés, tous deux exigés.
  - A3 n'est pas valable seul (point 2).
  - A2 est exact pour la part binomiale, mais au niveau Φ(−3) ≈ 1,35·10⁻³, bien au-dessus de α_w = α/T. **Il ne suffit pas à garantir le niveau par fenêtre** exigé par la garantie.
- **Points relevés par l'audit du 28/12/2026, non tranchés** :
  - **Trois estimations de la référence** dans une même décision : (E + 1)/(N + 2) pour A1, (E + ½)/(N − E + ½) pour A3, (E, N) bruts pour A2. À unifier ou à justifier.
  - **Défaillance au-dessus de 5 %.** Si la référence dépasse 5 %, la condition 20·eₖ ≥ nₖ est toujours vraie. La défaillance peut alors se déclencher pour un écart plus petit que l'écart minimal de la dégradation (1 point). À trancher : une condition relative à la référence, ou A1.
  - **Égalités.** A1 compte une égalité comme vraie ; A3 compte une égalité à 10⁻¹² près comme non significative. Cette différence est assumée.

*4. Séries*

- Le verdict de la fenêtre k ne dépend que de ses comptes (eₖ, nₖ) et de la référence (E, N). Aucune statistique ne regroupe plusieurs fenêtres.
- Un point exige 3 fenêtres vraies chacune, selon la mécanique commune (G = 2). Elles ne sont pas forcément contiguës : au plus 2 fenêtres non jugées peuvent séparer deux fenêtres vraies. Une fenêtre extrême isolée ne donne qu'une vraie : elle ne confirme jamais seule [S : pic d'une fenêtre à 20 % d'erreurs, 0 confirmation sur 20 000 exécutions].
- **Pourquoi** : avec des blocs chevauchants de 3 fenêtres, une seule fenêtre à 10 % d'erreurs, sur une base de 2 %, confirmait un point dans plus de 99 % des exécutions (revue du 28/12/2026).

*5. Garantie conditionnelle et bornée*

**Domaine 𝒟**, provisoire, à chiffrer d'après la mesure du point 7. Une cible saine est dans 𝒟 si :
- 𝒟1 : sa variabilité est de la nature retenue pour l'échelle S (multiplicative → logit ; additive → taux) ;
- 𝒟2 : l'écart type naturel d'une fenêtre sur l'échelle S est ≤ τ_max ;
- 𝒟3 : l'autocorrélation des écarts entre fenêtres est ≤ ρ_max au retard 1, avec un temps de corrélation ≤ L_max ;
- 𝒟4 : la variabilité suit la loi mesurée avec la taille de la fenêtre (constante, ou décroissante comme une surdispersion φ ≤ φ_max) ;
- 𝒟5 : son taux d'erreurs de référence est couvert par F3 (0 à 5 %) ;
- 𝒟6 : la durée jugée est ≤ T fenêtres ;
- 𝒟7 : son profil de montée est couvert par F3 ;
- 𝒟8 : la queue des écarts naturels est gaussienne, ou bornée par la mesure M10 (une borne de variance ne suffit pas, point 2) ;
- 𝒟9 : pas de décalage de niveau entre la référence de départ et la montée, au-delà de ce que mesure M11 (hypothèse H4).

**Énoncé** : pour une cible saine dans 𝒟, la probabilité qu'une exécution confirme au moins un point par les critères d'erreurs (dégradation ou défaillance) est ≤ α. α vaut 1 % si ces critères reçoivent tout le budget ; leur part exacte dans le budget global de 1 % (P3.9) reste à fixer.

**Démonstration par la borne d'union [M], sans aucune hypothèse d'indépendance entre fenêtres** :
- Depuis la suppression de B, toute confirmation, de dégradation comme de défaillance, exige au moins une fenêtre où A3 est vrai.
- Donc P(au moins un point sur l'exécution) ≤ Σₖ P(fenêtre k jugée et A3ₖ vrai) ≤ T·α_w, avec α_w = α/T et au plus T fenêtres jugées.
- La borne vaut quels que soient l'autocorrélation, les fenêtres manquantes, la règle G = 2 et le profil.
- **La série de 3 fenêtres n'entre pas dans la preuve.** Sous persistance, P(3 vraies de suite) peut valoir presque P(1 vraie). En pratique, la série réduit les fausses alertes, mais rien ne le garantit sans hypothèse de dépendance.
- **La garantie repose donc sur une seule condition** : P(A3ₖ vrai) ≤ α_w pour chaque fenêtre, en probabilité marginale, la référence étant elle-même aléatoire. Cela exige :
  - une variance de la part binomiale qui ne sous-estime pas la queue (point 2 : la variance de Wald ne l'assure pas sur les petits effectifs) ;
  - une queue des écarts naturels gaussienne ou bornée (𝒟8) ;
  - l'absence de biais de sélection dans la référence ;
  - les hypothèses H1 à H4 de κ.
- Le niveau par fenêtre se vérifie par calcul exact sur la grille du domaine, et non par simulation seule. F3 contrôle ensuite le résultat à l'échelle de l'exécution.
- **Tant que ces conditions ne sont pas établies, la garantie n'est pas démontrée.**

**Hors de 𝒟, aucune garantie n'est donnée**, et aucun mécanisme adaptatif ne l'étend. Conséquences :
- LoadPilot ne peut pas vérifier pendant l'exécution qu'une cible respecte 𝒟1 à 𝒟4 : il faudrait l'estimer sur l'exécution. La garantie est donc une hypothèse sur la cible, affichée comme telle ;
- au-delà de T fenêtres jugées, les verdicts restent calculés, mais l'observation indique « au-delà de T fenêtres : hors du domaine de garantie » ;
- 𝒟, τ, κ et z* restent **provisoires** tant que la mesure n'est pas faite. Aucun n'est validé.

*6. Limites assumées, non corrigées par un seuil*

- **Indiscernabilité [M]** : une variabilité naturelle d'amplitude A qui dure T et une dégradation de même amplitude et de même durée produisent les mêmes comptes. Seule la définition du domaine les sépare.
- **Escalier et dérive lente sous le seuil (conséquence assumée de la suppression de la zone grise, 28/12/2026)**.
  - **Mécanisme** : chaque marche, ou chaque fenêtre d'une dérive, qui reste sous le seuil de A est admise dans la référence, qui monte d'autant. Le critère mesure alors un **changement par rapport au passé appris**, et non par rapport au début de la montée.
  - **Mesures [S]** : cas long, 3 000 exécutions ; erreurs binomiales ; τ = 0,1, variance de Wald. Détection sans zone grise, pour κ = 4 / κ = 1 :
    - escalier de 4 marches de +1,5 point (fenêtres 14, 40, 80, 120), soit +6 points : **0 / 6 %** à 0,5 % d'erreurs et **0 / 0 %** à 2 %. Avec l'ancienne zone grise : 99 / 99 % et 84 / 86 % ;
    - escalier de 3 marches de +1 point (fenêtres 14, 30, 50) : **0 / 0 %** à 0,5 % comme à 2 %. Avec zone grise : 82 / 100 % et 8 / 82 % ;
    - dérive de +0,02 point par fenêtre dès la fenêtre 14, base 2 % : **0 %** avec κ = 4 ; avec κ = 1, 100 %, mais après 324 fenêtres (+6,5 points). Avec zone grise : 99,8 %, après 89 à 145 fenêtres ;
    - dérive de +0,05 point par fenêtre dès la fenêtre 14 : vue à +34 points (κ = 4) ou +9 points (κ = 1). Avec zone grise : +3,6 et +2,7 points ;
    - saut de +5 points dès la fenêtre 18, base 2 % : 6 / 23 %, contre 54 / 87 % avec zone grise.
  - **Pourquoi la zone grise est supprimée malgré tout** : elle était la première cause de fausses alertes. Avec elle : 16 à 70 % sur les petits effectifs, 13 % hors du domaine, et des biais de la référence qui rendaient la garantie impossible. Sans elle, avec κ = 4 : 0 à 0,2 % dans les mêmes scénarios [S, contre-audit du 28/12/2026].
  - **Aucun mécanisme ne couvre actuellement cette limite.** Elle est à étudier séparément si besoin, **hors P3**. L'exigence de K₂ sur les dérives est à reformuler en conséquence (décision ouverte).
- **Dégradation présente dès le début de la montée** : la référence l'apprend avant qu'elle soit visible. Mesures [S] :
  - un saut de +2 à +5 points dès les fenêtres 12 à 14 n'est détecté que dans 0 à 0,4 % des exécutions, **avec ou sans zone grise** (P2, P3, cas long) ;
  - dès la fenêtre 8 : au plus 0,1 %.

  Les premières fenêtres sont jugées contre la seule référence de départ (60 opérations). Cette limite ne vient pas de la suppression de la zone grise.
- **Dilution par le regroupement des étapes** : +8 points sur une étape d'un scénario de 4 étapes donnent environ +2,1 points sur le taux agrégé. Calcul exact avec l'arrêt au premier échec : taux agrégé = q/(4 − 2q) quand seule l'étape 2 échoue avec la probabilité q.

*7. Ce qui reste à mesurer avant de chiffrer 𝒟*

Ces mesures se font en P3a, avant F3. Aucune valeur n'est déclarée validée d'ici là.

| # | Mesure | Source | Fixe |
|---|---|---|---|
| M0 | Comptes en opérations | N3 pour les nouvelles exécutions ; approximation signalée pour les lignes antérieures (P3.3) | l'unité |
| M1 | Corpus de **cibles réelles**, pas banking-test-api, dont les erreurs sont binomiales par construction. Règle de sélection des segments sains fixée **avant** la mesure, sans utiliser les critères d'erreurs (par exemple segments déclarés sains par l'opérateur, ou charge sous un niveau fixé à l'avance). Nombres minimaux de cibles, d'exécutions et de fenêtres fixés avant la mesure | historique P2 (`stress_window`) | la représentativité |
| M2 | Part des tentatives rejouées et taille des grappes de 429 | N3, `throttle_replays_count` | le contrôle de l'unité |
| M3 | Loi de la variance extra-binomiale selon nₖ (constante, ou proportionnelle à 1/nₖ) | fenêtres de tailles différentes du corpus | 𝒟4 |
| M4 | Écart type naturel par fenêtre, part binomiale retirée, sur les deux échelles, avec un estimateur fixé avant la mesure ; distribution entre cibles | corpus | τ_max (𝒟2) |
| M5 | Relation entre la dispersion et le niveau du taux : pente du log de l'écart type contre le log du taux | corpus | l'échelle S (𝒟1) |
| M6 | Autocorrélation des écarts (retards 1 à 24 fenêtres), temps de corrélation, corrélation entre une fenêtre et la moyenne des fenêtres antérieures | corpus | ρ_max et L_max (𝒟3) ; κ |
| M7 | Stationnarité selon la charge : τ par niveau de charge et par phase (montée, maintien) | corpus | la validité d'une constante unique |
| M8 | Fréquence et amplitude des excursions isolées (1, 2 ou 3 fenêtres consécutives au-delà d'un écart fixé à l'avance) | corpus | les familles de rafales de F3 (S3) |
| M9 | Durée des exécutions stress, en fenêtres jugées | corpus | T (𝒟6) |
| M10 | Forme de la queue des écarts naturels : quantiles extrêmes, aplatissement, excursions au-delà de 3 et 4 écarts types | corpus | 𝒟8 ; la validité du seuil z* (une borne de variance ne suffit pas) |
| M11 | Décalage de niveau entre la référence de départ (2 req/s) et les premières fenêtres de la montée | corpus | 𝒟9 (hypothèse H4) |
| M12 | Corrélation entre une fenêtre et la moyenne pondérée des fenêtres admises ; signe de l'autocorrélation | corpus | κ, entre 1 et 4 |
| M13 | Part des fenêtres à petits effectifs (moins de 100 opérations, moins de 5 erreurs attendues) dans les exécutions réelles | corpus | le poids réel du défaut de la variance de Wald, et l'arbitrage entre Wald et l'hypothèse nulle |

**Ensuite** :
1. Calcul exact du niveau par fenêtre sur la grille du domaine, puis F3 à la frontière de 𝒟, avec κ, la variance de A3 et z* = Φ⁻¹(1 − α/T) ; la sensibilité est rapportée (K₂) ;
2. résultats écrits dans le journal de calibrage ;
3. décision explicite.

L'historique P2 ne conserve pas les erreurs par seconde : `per_second_json` ne contient que les lancements, les rejeux et les résultats. La surdispersion à l'intérieur d'une fenêtre n'y est donc pas mesurable à part. Pour le test, seule compte la variance totale par fenêtre, que M3 et M4 mesurent.

**Critère d'erreurs techniques — référence et admissibilité (24/12/2026 ; zone grise et critère B supprimés le 28/12/2026)**

Depuis le 28/12/2026, ce qui suit se lit avec eₖ et nₖ comptés en opérations, et A = A0 ∧ A1 ∧ A2 ∧ A3 (formalisation ci-dessus). La zone grise et le critère B sont supprimés. Le découplage de l'admissibilité reste une décision D-ERR ouverte.

Notations : eₖ et nₖ, erreurs techniques et opérations de la fenêtre k (résultats hors `NOT_SENT`, `INTERRUPTED` et tentatives rejouées après un 429) ; p̂ₖ = eₖ/nₖ ; (e₀, n₀) pour la référence de départ.

- **Référence cumulée** : E et N cumulent (e₀, n₀) et les fenêtres de l'ensemble admissible 𝒜ₖ ; taux lissé pₖ = (E + 1)/(N + 2), toujours dans ]0, 1[.
- **Admissibilité** : j ∈ 𝒜ₖ si j ≤ k − 3 et si j, j + 1 et j + 2 sont stables. Après le premier point confirmé k_c, quel que soit le détecteur : **𝒜ₖ = 𝒜_{k_c}** (gel définitif).
  - La condition de zone grise (p̂ⱼ − pⱼ ≤ 0,005) est **supprimée** le 28/12/2026.
  - **Pourquoi** : en n'admettant que les fenêtres proches de la référence, elle tirait la référence vers le bas. C'était la première cause de fausses alertes dans toutes les campagnes (P3.12).
  - **Ce que la suppression coûte** : la limite « escalier et dérive lente sous le seuil » (point 6 de la formalisation), qu'aucun mécanisme ne couvre.
- **Critère A** = A0 ∧ A1 ∧ A2, et ∧ A3 depuis le 28/12/2026 (ci-dessus) :
  - A0 : nₖ ≥ 20 ;
  - A1, écart minimal (condition supplémentaire, effet qui compte en pratique) : p̂ₖ − pₖ ≥ 0,01 ;
  - A2, significativité : P(X ≥ eₖ | X ~ Bin(nₖ, pₖ)) ≤ Φ(−3) ≈ 1,35·10⁻³, en queue binomiale exacte (la référence y est traitée comme connue).
- **Critère B : supprimé le 28/12/2026.** C'était un filet fixe : U₀ = borne haute de Wilson (z = 1,96) de e₀/n₀, p* = U₀ + 0,02, vrai si P(X ≥ eₖ | Bin(nₖ, p*)) ≤ Φ(−3). Trois raisons :
  1. il **ne s'est jamais déclenché** dans aucune simulation depuis P3.12 ; ses seuils effectifs sont de 10 à 34 % d'erreurs ;
  2. le garder dans la garantie (point 5) exigeait plus qu'un niveau α_w : il lui fallait aussi un terme κ·τ². Cela revenait à créer un second A3, jugé contre la seule référence de départ, avec son propre calibrage ;
  3. **il ne couvrait pas l'apprentissage par la référence**. Ses seuils valent 6 + 2 = 8 % à 0,5 % d'erreurs, et environ 8,9 + 2 = 10,9 % à 2 %. Les escaliers mesurés finissent à 6,5 et 8 %, sous ces seuils.

  Sans B, toute confirmation par les erreurs passe par A3, ce qui permet la borne d'union.
- **Série** : fenêtres où A est vrai, selon la mécanique commune (3 vraies, G = 2).
- Sans fenêtre admissible, la référence vaut celle de départ, et l'observation affiche « référence non enrichie (0 fenêtre) ».

| Seuil | Rôle |
|---|---|
| 1 point (A1) | effet minimal d'une anomalie |
| Φ(−3) (A2) | significativité de la part binomiale, au-dessus de α_w (formalisation, point 3) |
| z* = Φ⁻¹(1 − α/T) (A3) | seuil de la garantie, provisoire (formalisation, point 2) |
| 20 opérations (A0) | taille minimale |

Propriétés **[M]** :
- **Causalité** : pₖ ne dépend que des fenêtres 1 à k − 1 (récurrence : l'admissibilité de j utilise ses données, pⱼ, les verdicts de j à j + 2 ≤ k − 1, et k_c < k). La fenêtre k n'entre jamais dans sa propre référence.
- **Aucune fenêtre d'une série n'enrichit la référence**, quel que soit le critère de la série : une fenêtre d'une série en cours est vraie pour ce critère (condition 2 fausse) ou non jugée avec c ≥ 1 (condition 4 fausse), donc elle n'est pas stable ; elle exclut aussi ses deux prédécesseurs.
- **Référence figée pendant une série**, par l'admissibilité seule : pour k entre le début k_s et la confirmation, tout nouveau candidat j = k − 3 a j + 2 = k − 1 dans [k_s, k − 1], où la série est en cours (c ≥ 1), donc non stable. Le gel définitif est donc redondant jusqu'à k_c, mais **nécessaire après** : sans lui, des fenêtres stables postérieures entreraient dans la référence et changeraient les verdicts suivants.

Exemple de référence pour les tests (référence de départ 0/70, nₖ = 100 ; fenêtres jugeables renumérotées 1, 2, … ; latence P95 jugée fausse partout, autres critères décisionnels F ou NA, aucune fenêtre limitée par LoadPilot).

Les verdicts ci-dessous sont ceux de A0 ∧ A1 ∧ A2. A3 y est supposé vrai là où A1 ∧ A2 l'est, puisque τ, κ et z* ne sont pas fixés. Aucune fenêtre n'y était écartée par la zone grise : l'exemple est donc identique sans elle.

| Fenêtres | eₖ | 𝒜ₖ | E/N | pₖ | Verdicts |
|---|---|---|---|---|---|
| 1 à 3 | 0, 1, 0 | ∅ | 0/70 | 1,389 % | stables |
| 4, 5 | 1, 0 | {1}, {1,2} | 0/170, 1/270 | 0,581 %, 0,735 % | stables ; jamais admises ensuite (la 6 est dans leur horizon) |
| 6, 7 | 6, 5 | {1,2,3} | 1/370 | 0,538 % | A vrai (queues 1,9·10⁻⁵ et 2,2·10⁻⁴) ; série 1, 2 |
| 8 | 1 | {1,2,3} | 1/370 | 0,538 % | stable : série rompue |
| 9, 10 | 0, 0 | {1,2,3} | 1/370 | 0,538 % | stables |
| 11 | 1 | {1,2,3,8} | 2/470 | 0,636 % | stable : l'enrichissement reprend |
| 12 à 14 | 7, 8, 9 | {1,2,3,8,9} | 2/570 | 0,524 % | A vrai ; **confirmé en 14, début en 12** |
| 15 à 18 | 0 | gelé | 2/570 | 0,524 % | stables ; sans gel, p₁₈ vaudrait 3/672 = 0,446 % |

Historique du filet B, supprimé le 28/12/2026 : son seuil de détection par fenêtre valait p_min ≈ p* + 3·√(p*(1 − p*)/nₖ). Avec la référence 0/70, cela donnait environ 11,7 % à n = 300 et 9,7 % à n = 1 000 ; avec 1/70, environ 14,8 % et 12,5 %. Il n'était vrai nulle part dans l'exemple ci-dessus (queues de 0,29 à 1).

**Saturation (le débit traité ne suit plus)**

- **Régression** du traité sur la charge présentée alignée (F1, ci-dessous), sur 6 fenêtres fixes (30 s).
- **Jugée seulement si** la charge présentée varie d'au moins max(10 req/s, 20 % de sa moyenne) sur ces 6 fenêtres (ce qui écarte R7, les maintiens et les paliers), si aucune fenêtre n'est limitée par LoadPilot, et si chacune compte au moins 20 résultats.
- **Verdict vrai** si la pente est < 0,5 **et** l'efficacité η de la dernière fenêtre est < 0,9.
- **Confirmation** : 3 verdicts vrais. Les trois régressions partagent l'essentiel de leurs données : la série prouve une **persistance** (le traité reste à plat 15 s de plus pendant que la charge monte), pas une indépendance ; le raisonnement en p³ ne s'applique pas.
- **Localisation** : ajustement en deux segments jusqu'à la confirmation, qui donne le genou à ± 1 fenêtre ; le plateau (débit traité maximal) est la médiane du traité après le genou. **Le début d'anomalie de la saturation est la fenêtre du genou** ; ce genou n'est jamais utilisé pour juger la stabilité (verdict au fil de l'eau seulement).
- **Délai** : premier verdict vrai environ 3 fenêtres après le genou, confirmation 2 fenêtres plus tard, soit environ 25 s après le genou.
- **File** (appui, jamais exigée) : pente de `in_flight_last` > 0 au-delà de 3 erreurs standard.
- **Série partielle** à l'arrêt de la V1 : jamais promue en point ; « saturation en cours de confirmation (2 sur 3) à l'arrêt de la V1 ; plateau observé ≈ X ; genou ≈ Y » ; état `TRUNCATED_BY_V1_STOP`. R3 et R5 ne peuvent pas la confirmer en P3 (vérifié en P5).

**Alignement et efficacité (F1)**

- Lancements par seconde (`per_second_json.launched_count`), supposés uniformes dans chaque seconde (cadence pilotée).
- Traité T par fenêtre [t0, t1[, à la seconde d'arrivée.
- Décalage unique L̄ = temps de réponse moyen exact des réponses de la fenêtre (`avg_response_ms`, somme / nombre, pas l'histogramme).
- Charge présentée alignée : E_al = lancements sur [t0 − L̄, t1 − L̄[ / (t1 − t0), fractions de seconde au prorata ; on compare des débits, pas des comptes appariés (un appariement donnerait ≈ 1 même au plateau d'une file FIFO).
- Efficacité η = T / E_al. Biais connu : T ≈ E_al·(1 − dL/dt) quand la latence monte vite (R2 : η ≈ 0,94, sans fausse saturation car la pente reste > 0,5).
- Contrôle croisé, diagnostic seulement : « lancées − terminées = variation des opérations en cours » (`in_flight_last` est approché sous concurrence).

**Défaillance**

| Critère | Règle |
|---|---|
| Latence sévère (D2) | P95 fin > 3 × réf. et > réf. + 200 ms (écart avec la V1 ≤ 1 fenêtre) |
| Refus | ≥ 5 % de `RATE_LIMITED`, `UNAVAILABLE`, `TIMEOUT`, `CONNECTION_REFUSED` ; libellé « limitation de débit » si les 429 dominent |
| Débit | obtenu < 80 % de la charge présentée, mêmes suspensions que la V1 |
| Erreurs techniques | ≥ 5 % ∧ A2 ∧ A3, sur les opérations (formalisation du 28/12/2026 ; la règle z ci-dessous est remplacée) |
| Effondrement | traité < 80 % du meilleur traité des fenêtres de [max(8, k − 12), k − 1] présentes avec au moins 20 résultats (60 dernières secondes) |
| Arrêt d'urgence | en P3, seulement enregistré (« l'aurait déclenché ») : ≥ 50 % d'erreurs techniques sur 2 fenêtres. La règle « P99 ≥ délai maximal de l'étape » est retirée de P3 : le scénario a pu changer depuis l'exécution |

**Critère d'erreurs techniques de la défaillance : règle z (remplacée le 28/12/2026 par 20·eₖ ≥ nₖ ∧ A2 ∧ A3 ; conservée pour l'historique de l'analyse)**

- **Définition** : vrai en k ⟺ nₖ ≥ 20 ∧ p̂ₖ ≥ 0,05 ∧ zₖ ≥ 3, avec zₖ = (p̂ₖ − pₖ) / √(pₖ(1 − pₖ)/nₖ). pₖ = (E + 1)/(N + 2) est la référence cumulée du critère A, avec la même admissibilité et le même gel. Le statut est DM si nₖ < 20 ; le critère n'est jamais NA. Les séries suivent la mécanique commune (3 vraies, G = 2).
- **Calcul en entiers, sans racine** (a = E + 1, b = N + 2, d = eₖ·b − nₖ·a) :
  - p̂ₖ ≥ 0,05 ⟺ 20·eₖ ≥ nₖ ;
  - zₖ ≥ 3 ⟺ d ≥ 0 ∧ d² ≥ 9·nₖ·a·(b − a).

  Les égalités sont comprises (z = 3 exactement donne vrai). Calcul avec `Math.multiplyExact`, BigInteger en cas de dépassement. pₖ est dans ]0, 1[, donc b − a ≥ 1 et le calcul est toujours défini. Le double donne le même résultat sur les cas d'égalité essayés (ci-dessous) ; la forme entière est retenue pour que l'égalité soit exacte par construction, comme pour A1.
- **Ce que la règle ne garantit pas** : z ≥ 3 est une approximation normale. Quand nₖ·pₖ est petit, la probabilité qu'une fenêtre saine la déclenche dépasse nettement Φ(−3) ≈ 0,135 %. Calcul exact en rationnels, sous l'hypothèse d'un vrai taux égal à pₖ :

| Référence (pₖ) | nₖ | eₖ minimal (taux) | Condition qui décide | P(critère vrai) par fenêtre |
|---|---|---|---|---|
| 0/70 (1,389 %) | 20 | 2 (10 %) | z | 3,1 % |
| 0/70 | 50 | 4 (8 %) | z | 0,52 % |
| 0/70 | 100 | 5 (5 %) | 5 % | 1,3 % |
| 0/70 | 300 | 15 (5 %) | 5 % | 2,6·10⁻⁵ |
| 2/570 (0,524 %) | 20 | 2 (10 %) | z | 0,49 % |
| 2/570 | 30 | 2 (6,7 %) | 5 % | 1,1 % |
| 2/570 | 100 | 5 (5 %) | 5 % | 2,0·10⁻⁴ |
| 2/70 (4,17 %) | 20 | 4 (20 %) | z | 0,85 % |
| 2/70 | 1 000 | 61 (6,1 %) | z | 0,24 % |
| 5/70 (8,33 %) | 100 | 17 (17 %) | z | 0,37 % |

- La série de 3 réduit ce risque par exécution, sans que l'on puisse le calculer en multipliant (fenêtres non indépendantes). La campagne F3 inclut ce critère (« tous critères confondus ») et mesure son effet réel par exécution ; son taux par critère est rapporté à part. Si F3 échoue à cause de ce critère, son remplacement par une queue binomiale exacte (comme A2) sera proposé et décidé à part ; il n'est pas prévu d'ici là.
- **Cas aux limites, repris tels quels dans les tests** :

| # | Référence E/N | nₖ | eₖ | Attendu | Ce que le cas vérifie |
|---|---|---|---|---|---|
| D1 | 0/70 | 19 | 19 | DM | taille minimale |
| D2 | 0/70 | 20 | 2 | vrai (z = 3,29) | taille minimale atteinte |
| D3 | 0/70 | 20 | 1 | faux (5 % atteint, z = 1,38) | z décide |
| D4 | 1/370 | 100 | 4 | faux (z = 4,73, taux 4 %) | le seuil de 5 % décide |
| D5 | 1/370 | 100 | 5 | vrai (taux exactement 5 %) | égalité 20·eₖ = nₖ |
| D6 | 3/30 | 175 | 35 | vrai (d = 420, d² = 176 400 = 9·175·4·28) | égalité z = 3 exacte. **Cas mathématique limite, non opérationnel** : 10 % d'erreurs sur une référence de 30 résultats, à la limite de l'exploitabilité (D9) ; il ne sert qu'à vérifier l'égalité exacte |
| D7 | 3/30 | 175 | 34 | faux (d² = 150 544 < 176 400) | juste sous z = 3 |
| D8 | 2/70 | 100 | 10 | faux (taux 10 %, z = 2,92) | 5 % atteint, z insuffisant |
| D9 | 2/70 | 100 | 11 | vrai (z = 3,42) | seuil de z franchi |
| D10 | 0/70 | 20 | 0 et 20 | faux (d < 0) et vrai | bornes de eₖ |
| D11 | 10⁹ erreurs sur 10¹⁰ | 10⁶ | valeurs aux deux côtés de l'égalité | identique au calcul rationnel | dépassement de `long`, passage par BigInteger |
| D12 | table des probabilités ci-dessus | | | valeurs exactes reproduites (à 10⁻³ près en relatif) | documente le défaut sur petits échantillons, sans changer la règle |

**Étude préliminaire du critère d'erreurs (demandée le 24/12/2026)**

Il s'agit d'un calcul exact par conditionnement, pas d'une simulation. Il a été fait en double (log-gamma) et sera refait en arithmétique exacte en P3a.

- **Modèle** :
  - vrai taux d'erreurs p, constant ;
  - référence de départ seule : N₀ résultats, E ~ Bin(N₀, p), sans enrichissement ;
  - fenêtres de n résultats, indépendantes sachant la référence ;
  - exécution de 100 fenêtres jugées ; série = 3 vraies consécutives.
- **Grandeurs calculées**, en moyenne sur la référence tirée : la probabilité qu'une fenêtre soit vraie, et celle qu'une exécution confirme au moins une série (chaîne de Markov exacte pour chaque valeur de E).

Règles comparées (les trois premières avec la condition de 5 %) :
- **z** : règle provisoire ;
- **X** : queue binomiale exacte P(X ≥ eₖ | nₖ, pₖ) ≤ Φ(−3), où la référence est traitée comme connue ;
- **BB** : queue bêta-binomiale prédictive, P(X ≥ eₖ) ≤ Φ(−3) avec X ~ BetaBin(nₖ, E + 1, N − E + 1). Elle tient compte de l'incertitude de la référence ;
- **A** : critère A de la dégradation (A1 ∧ A2), déjà validé, pour comparaison.

Chaque case donne « par fenêtre / par exécution ».

| N₀ | p | n | z | X | BB | A |
|---|---|---|---|---|---|---|
| 70 | 0,5 % | 20 | 0,32 % / 6·10⁻⁶ | 2·10⁻⁶ / < 10⁻¹⁰ | 3·10⁻⁸ / < 10⁻¹⁰ | comme X |
| 70 | 1 % | 20 | 0,87 % / 0,023 % | 2·10⁻⁵ / < 10⁻¹⁰ | 7·10⁻⁷ / < 10⁻¹⁰ | comme X |
| 70 | 2 % | 100 | 1,3 % / 0,30 % | 0,10 % / 1,6·10⁻⁶ | 2·10⁻⁷ / < 10⁻¹⁰ | comme X |
| 70 | 2 % | 1 000 | < 10⁻⁸ | < 10⁻⁸ | < 10⁻⁸ | **1,8 % / 0,94 %** |
| 70 | 5 % | 20 | **1,9 % / 2,5 %** | 0,13 % / 1,1·10⁻⁵ | 0,017 % / 5·10⁻⁸ | comme X |
| 70 | 5 % | 100 | **3,1 % / 4,4 %** | **1,0 % / 1,8 %** | 0,012 % / 2·10⁻⁷ | **1,0 % / 1,8 %** |
| 70 | 5 % | 1 000 | **8,0 % / 13 %** | **7,4 % / 13 %** | < 10⁻⁹ | **11 % / 13 %** |
| 1 000 | 0,5 % | 20 | **2,9 % / 2,0 %** | 0,031 % / 3,5·10⁻⁷ | 0,030 % / 3,5·10⁻⁷ | comme X |
| 1 000 | 1 % | 1 000 | < 10⁻¹⁹ | < 10⁻¹⁹ | < 10⁻¹⁹ | 0,77 % / 0,43 % |
| 1 000 | 5 % | 1 000 | **2,1 % / 2,8 %** | **1,4 % / 1,7 %** | 0,098 % / 0,054 % | **1,4 % / 1,7 %** |

En gras : au-delà de Φ(−3) par fenêtre, ou au-delà du budget de 1 % par exécution pour ce seul critère.

Constats :
1. **Petits échantillons, approximation normale** : la règle z dépasse Φ(−3) par fenêtre jusqu'à 20 fois, même avec une référence précise : 2,9 % pour N₀ = 1 000, n = 20, p = 0,5 %. Avec ce seul critère, une exécution sur 50 serait une fausse alerte. La queue exacte X corrige ce défaut.
2. **Incertitude de la référence, cause dominante dès n ≥ 100** : z et X traitent la référence comme connue. Avec N₀ = 70 et p = 5 %, la référence sous-estime souvent le vrai taux : E ≤ 2 avec une probabilité d'environ 31 %. Les fenêtres suivantes paraissent alors anormales, et le taux de fausses alertes par exécution atteint 1,8 à 13 %. X ne corrige pas ce défaut, BB le corrige.
3. **Le critère A, déjà validé, a le même défaut** (A2 traite aussi la référence comme connue) : jusqu'à 13 % par exécution dans ce modèle, et 0,4 à 1,7 % avec N₀ = 1 000 et n = 1 000. La référence cumulée réduit l'incertitude en cours d'exécution, mais :
   - pas avant k = j + 3, où j est la première fenêtre stable (admissibilité j ≤ k − 3) : la fenêtre 17 avec C_eff = 6. Les fenêtres 8 à 16 sont donc toutes jugées sur la seule référence de départ, et trois d'entre elles suffisent à confirmer une série ;
   - la zone grise écarte les fenêtres au-dessus de la référence, ce qui biaise la référence vers le bas. Ce biais de sélection n'est pas quantifié.
4. **BB** reste sous 0,1 % par fenêtre et sous 0,06 % par exécution dans tous les cas calculés. Elle est plus prudente, donc moins sensible : sa puissance reste à mesurer (K₂, R4).
5. **Limites de l'étude** : n constant, fenêtres indépendantes sachant la référence, pas d'enrichissement, pas de fenêtre non jugée. Elle **ne remplace pas F3**. En l'état, la campagne F3 a un risque élevé d'échouer sur S1 à E = 5 % : fenêtres de plus de 100 résultats et référence de 60 à 80 résultats.

**Décision D-ERR, en partie tranchée le 28/12/2026. F3 n'est pas validable tant qu'elle n'est pas complète et que le domaine de garantie n'est pas mesuré.** Le calibrage comparatif de conception a été fait le 24/12/2026 (P3.12). Il confirme le diagnostic et l'étend à la zone grise, sans rien décider.

- **Tranché le 28/12/2026** : unité « opération », verdict par fenêtre, échelle logit si la variabilité est multiplicative, aucune estimation de la variabilité sur l'exécution, garantie conditionnelle et bornée (formalisation ci-dessus). La règle z de la défaillance est remplacée ; la question 1 ci-dessous ne porte donc plus que sur le test de la part binomiale (A2), commun aux deux critères.
- **Tranché ensuite le 28/12/2026**, après l'audit et le contre-audit :
  - zone grise supprimée définitivement ; la limite « escalier et dérive lente sous le seuil » est assumée et documentée ;
  - critère B supprimé, sans mécanisme de remplacement. L'ancre figée, envisagée pour le remplacer, n'est donc pas retenue dans P3.
- **Encore ouvert** :
  - A2 : Fisher (proposé) ou X ;
  - variance de A3 : Wald ou sous l'hypothèse nulle, jusqu'aux mesures M0 à M13 ;
  - κ : 1 (sensible, vulnérable hors du domaine) ou 4 (robuste, coûteux en sensibilité), jusqu'aux mesures M6, M10 et M12 ;
  - découplage de l'admissibilité ;
  - défaillance au-dessus de 5 %, et estimations de la référence à unifier (points relevés par l'audit) ;
  - part des critères d'erreurs dans le budget ;
  - reformulation de K₂ pour les dérives, compte tenu de la limite assumée ;
  - puis les valeurs de 𝒟, τ, κ et z*, après la mesure M0 à M13.
- **Question 1** : quel test pour le critère d'erreurs de la défaillance ? z (provisoire), X ou BB.
- **Question 2** : faut-il aussi revoir A2 (X → BB) ? Cela modifie un critère déjà validé et demande une décision explicite.
- **Protocole de calibrage avant F3** (P3a), sur la grille N₀ ∈ {30, 70, 200, 1 000}, p ∈ {0 ; 0,5 ; 1 ; 2 ; 5 %}, n ∈ {20, 30, 50, 100, 300, 1 000} :
  1. les quatre règles, en arithmétique exacte ;
  2. puis une simulation avec la référence cumulée, la zone grise et les profils réels (S1 à S3), qui mesure les fausses alertes par exécution, le biais de la référence et la sensibilité (K₂, dérives, R4) ;
  3. un résultat écrit dans le journal de calibrage, puis une décision avant toute campagne F3 déclarée.

#### P3.7 Capacité soutenable et encadrement

| Notion | Définition |
|---|---|
| **Début de l'anomalie** | erreurs, latence, défaillance : première fenêtre vraie de la série confirmée ; saturation : fenêtre du genou |
| **Confirmation** | fenêtre qui complète la série : horodatage seulement, jamais un niveau |
| **Dernier niveau stable** | dernière fenêtre stable (P3.6) avant le plus précoce des débuts confirmés |
| **Capacité soutenable** | charge présentée (opérations métier lancées par seconde) du dernier niveau stable ; encadrement [dernier stable, début] |

- Toujours affichée avec le débit traité, le débit réussi et l'efficacité η de cette fenêtre ; « absorption partielle (efficacité X) » si η < 0,95. Le traité peut être jusqu'à 10 % sous la charge présentée.
- Le **débit traité maximal** est réservé à la saturation, jamais présenté comme la capacité.
- Sans aucun point : « au moins X ». Série encore partielle à l'arrêt de la V1 : « non conclu, anomalie en cours de confirmation ; dernier niveau stable X » (jamais « au moins »).
- **Aucune fenêtre stable avant le début de l'anomalie** (anomalie avant la première fenêtre stable possible, la 14 avec C_eff = 6, ou fenêtres précédentes toutes non stables) : « capacité soutenable non établie ; anomalie dès Y ». La référence de départ (2 req/s) n'est jamais présentée comme un niveau stable. Même règle pour « au moins X » : X est la charge présentée de la dernière fenêtre stable ; sans fenêtre stable, aucune valeur n'est affichée.
- Largeur normale de l'encadrement : une fenêtre, soit 5 × la vitesse de montée ; plus large si des fenêtres non stables s'intercalent (non jugées, ou saturation DM après une fenêtre maigre : P3.6), affichée telle quelle avec la raison de chaque fenêtre non stable.
- **Les essais P3 sont jugés sur l'encadrement** (il doit contenir la vérité terrain, à 5 × la vitesse près), pas sur la valeur ponctuelle : à +2 req/s par seconde, une fenêtre couvre 10 req/s.

Encadrements attendus (vérité terrain P0) : `delay` [50 ; 55] ; `queue` [95 ; 100] si la saturation est confirmée, sinon [100 ; 105] (biais de la montée continue, corrigé en P8) ; `errors` [58 ; 68] ; `ratelimit` [75 ; 80] ou [80 ; 85].

#### P3.8 Causalité, rejeu et calcul numérique

Hypothèses de la preuve de causalité :
- **HC1** : chaque détecteur rend en j un verdict au fil de l'eau, qui ne dépend que des fenêtres ≤ j.
- **HC2** : les données jusqu'à k sont les fenêtres 1 à k **telles qu'enregistrées**, les entrées du journal avec t_début < fin de k (y compris celles dont t_fin tombe après), la référence de départ et les limites. Le rejeu se fait après le test, sur les données enregistrées ; il n'est pas égal à un calcul en direct.
- **HC3** : le calcul est déterministe (règles ci-dessous).

Sous HC1 à HC3 **[M]** : le rejeu tronqué à k donne exactement les mêmes **verdicts par fenêtre** que l'analyse complète jusqu'à k. **Pas le même résumé** : un début d'anomalie plus précoce peut être confirmé plus tard (X : 11, 13 et 15 vraies, 12 et 14 non jugées, confirmé en 15 ; Y : confirmé en 14 avec un début en 12 ; tronqué à 14, le début vaut 12 ; complet, 11). Test : pour chaque k, `analyse(fenêtres 1..k)` = `analyse(toutes)` restreinte à 1..k, sur l'exemple de P3.6 et sur des tirages aléatoires.

Règles de calcul :
- Calculs flottants stricts depuis Java 17 (JEP 306) : opérations de base et `sqrt` correctement arrondies, sans contraction en FMA. Ordre des opérations fixé (sommes dans un ordre défini).
- **Comparaisons de seuils en entiers**, pour suivre exactement la règle : A1 ⟺ 100·(eₖ(N+2) − nₖ(E+1)) ≥ nₖ(N+2), avec `Math.multiplyExact` (la comparaison de la zone grise a disparu avec elle, le 28/12/2026). Contre-exemple qui l'impose : p̂ = 3/100, p = 2/100 ; l'écart vaut exactement 1 point, mais en double 0,03 − 0,02 = 0,0099999999999999985 < 0,01.
- **Queues binomiales** calculées avec `StrictMath` (`Math.log` et `Math.exp` peuvent différer d'un ulp selon la JVM). Seuil Φ(−3) fixé comme constante décimale. Si |queue − seuil| ≤ 10⁻⁹ × seuil, nouveau calcul exact en rationnels (pₖ rationnel). Le même principe s'applique au niveau par fenêtre de A3, qui se calcule exactement (P3.6, point 2).
- η, pente, alignement, Wilson : reproductibles, approchés par nature aux limites ; documentés comme tels. Les entrées sont les comptes entiers, jamais les débits enregistrés.

#### P3.9 Validation statistique hors charge (F3)

**Exigence** : au plus **1 % de fausses alertes par exécution, tous critères confondus**, c'est-à-dire la probabilité qu'une exécution sur une cible saine produise au moins un point confirmé, quel que soit le détecteur. La grandeur simulée est l'indicateur « au moins un point confirmé » calculé sur la suite complète des fenêtres : les séries qui se chevauchent et la règle G = 2 sont conservées ; on ne multiplie ni n'additionne jamais des probabilités par fenêtre ou par triplet. Le taux par critère est aussi rapporté, sans rien décider.

**Générateur** : cadence pilotée ; arrivée = lancement + latence ; référence tirée du même processus. Profils P (4) : +1 jusqu'à 60 req/s, +2 jusqu'à 200, +10 jusqu'à 500 (maintien de 30 s), et un cas long de 712 fenêtres. Axes : E, erreurs techniques 0 ; 0,5 ; 2 ; 5 % ; F, erreurs fonctionnelles 0 ou 5 % ; L, latence uniforme ou lognormale (σ = 0,3 ou 0,8).

**Fausses alertes — K = 432 configurations nominales**, une affirmation chacune :

| Famille | Niveaux | Nombre |
|---|---|---|
| S1, sain indépendant | P × E × F × L | 4 × 4 × 2 × 3 = 96 |
| S2, corrélation AR(1) (logit du taux d'erreurs, échelle de latence) | ρ ∈ {0,5 ; 0,8} × P × E × L, F = 0 | 2 × 4 × 4 × 3 = 96 |
| S3, rafales | (φ bêta-binomial, pauses de 1 s de la cible) ∈ {(2, non), (2, oui), (1, oui)} × P × E × L | 3 × 4 × 4 × 3 = 144 |
| S4, limites de LoadPilot | {VUs plafonnés, réservoir en retard} × P × E × L | 2 × 4 × 4 × 3 = 96 |

Hors de K, rapportés sans décider : ρ = 0 (identique à S1) ; hors nominal ρ = 0,95 et φ = 5 ; variante « référence de départ seule ».

**Critères d'erreurs (28/12/2026)** :
- **Domaine nominal** : les niveaux nominaux de S2 et S3 pour les critères d'erreurs sont **provisoires**. Ils seront remplacés par la frontière du domaine 𝒟 mesuré (P3.6, M3 à M9) : écart type naturel τ_max sur l'échelle S, persistance (ρ_max, L_max), loi selon nₖ, durée T, avec l'amplitude σ de S2 enfin définie (aujourd'hui seul ρ est fixé).
- **Familles ajoutées** :
  - 429 rejoués, pour contrôler l'unité « opération » ;
  - excursions d'une seule fenêtre, pour vérifier qu'une fenêtre seule ne confirme jamais ;
  - durées 100, 300, 712 fenêtres et T.
- **Acceptation** : elle porte sur la garantie conditionnelle (≤ 1 % à la frontière de 𝒟). Au-delà de 𝒟, les résultats sont rapportés sans rien affirmer.
- **Niveau par fenêtre** : la garantie se démontre par la borne d'union (P3.6, point 5), avec z* = Φ⁻¹(1 − α/T). Le niveau par fenêtre se vérifie d'abord par **calcul exact** sur la grille du domaine ; F3 contrôle ensuite le résultat à l'échelle de l'exécution. Une simulation ne remplace pas ce calcul : le niveau est discret, et il est sensible à de très petites variations de z*.
- **Familles à garder** (contre-audit du 28/12/2026) : queues lourdes (Student 3, avec et sans persistance), hors du domaine (σ > τ), petits effectifs (30 et 100 opérations par fenêtre), escalier et dérive lente (sensibilité, pour suivre la limite assumée).

**Sensibilité — K₂ = 33** : 4 modèles (`delay`, `queue`, `errors`, `ratelimit`, simulés d'après la sonde) × 3 profils courts × capacité placée à 30 % ou 70 % de maxRps = 24 (l'encadrement contient le point simulé à 5 × la vitesse près) ; plus 9 dérives (+0,05, +0,1, +0,2 point par fenêtre × taux de départ 0, 0,5, 2 %), sur le cas long seulement (détectée avant +3 points).

**Contrôle du simulateur — K₃ = 64** : S1 avec latence constante (nₖ déterministe : le calcul exact n'est sinon que conditionnel) × P × E × F = 32 configurations, × 2 statistiques calculables exactement (B, et A avec la référence de départ seule). En **mode aux seuils abaissés** (z = 1 au lieu de 3), pour que les événements soient fréquents (10 à 40 %) : aux seuils réels, une fausse alerte de 0,5 % ne se contrôle qu'à environ 50 % près. Calcul exact par chaîne de Markov sur l'automate de P3.6 : états (c, g, confirmé) ; à chaque fenêtre jugée, passage à V avec la probabilité qₖ = P(critère vrai | nₖ, p_vrai), sinon à F ; fenêtre non jugée : g + 1 si c ≥ 1, continuité rompue à g = 3, sans effet si c = 0 ; somme sur la référence tirée, Σ_{e₀} Bin(e₀ ; n₀, p_vrai)·P(confirmé | e₀).

**Taille et acceptation** — N = **20 000** exécutions par configuration, taux visé **0,5 %** :
- Bornes de Clopper-Pearson unilatérales, Bonferroni par famille, α = 0,05 (valide quelle que soit la dépendance entre configurations) ; bilatérales pour le contrôle.
- F(x ; N, p) décroît avec p, donc la borne haute est ≤ 1 % si et seulement si F(x ; N, 0,01) ≤ α/K : **acceptation ⟺ x ≤ x_max**, entier publié avant les simulations. Calcul préliminaire en double : x_max = 149 (F(149) = 9,03·10⁻⁵ < α/K = 1,157·10⁻⁴ < F(150) = 1,23·10⁻⁴), à confirmer en arithmétique exacte au début de P3a. Borne pour x = 0 : 0,045 %.
- Puissance (les 432 configurations doivent passer) : vrai taux 0,5 % partout → 0,9992 ; 0,55 % → 0,93 ; 0,6 % → 0,15. Avec N = 10 000, il aurait fallu environ 0,4 % (à 0,5 %, la campagne échouait 999 fois sur 1 000).
- Sensibilité : au moins 19 091 détections sur 20 000 (95,46 %) ; une vraie sensibilité de 96 % donne 0,99995 par configuration et 0,998 pour les 33 ; 95,5 % donne 0,63 par configuration.
- **Garanties** : les affirmations sur la règle (fausses alertes et sensibilité) sont vraies conjointement avec une probabilité d'au moins 90 % **[M]**, dans le modèle simulé **[E]**, avec un générateur supposé idéal **[E]**. Le α du contrôle est le risque de rejeter à tort un simulateur correct (au plus 5 %), pas une affirmation sur la règle.
- **Coût** : environ 2·10⁹ évaluations de fenêtres, surtout le cas long ; exécution à part, en parallèle, résultats écrits dans un fichier. La suite normale garde une version réduite à graines fixes.
- **Reproductibilité** : générateur SplitMix64 et transformations (avec `StrictMath`) écrits dans le projet, sans dépendre des méthodes dérivées du JDK ; graines enregistrées avec les résultats.
- **Préalable (24/12/2026)** : la campagne F3 n'est pas déclarée tant que la décision D-ERR n'est pas tranchée sur la base du calibrage des critères d'erreurs (P3.6). F3 n'est **pas validée** ; l'étude préliminaire de P3.6 annonce un risque élevé d'échec sur S1 à E = 5 % avec les règles actuelles (A2 comprise), et le calibrage de P3.12 le confirme : 11 à 41 % de fausses alertes par exécution à 5 % d'erreurs. Le simulateur F3 (Java, P3a) reprendra les scénarios de P3.12 pour vérifier la règle retenue.
- **Préalable (28/12/2026)** : pour les critères d'erreurs, aucune campagne F3 n'est déclarée avant la mesure du domaine (P3.6, M0 à M13) et les décisions D-ERR restantes. Les valeurs de τ, κ et z* ne sont fixées qu'à ce moment-là.
- **Si un critère échoue** : correctif tracé dans le journal de calibrage (facteur de surdispersion φ estimé sur les fenêtres saines, écart minimal, minimum de réponses), puis nouvelle simulation. Aucun seuil relâché sans justification écrite ; rien n'est déclaré validé avant exécution.

#### P3.10 Calibrage sur le banc de test (P3d)

- **Relance des essais V1 avec les mesures de version 2**, sur banking-test-api en local, selon le protocole de P0 : R1 trois essais, R2 à R5 une série de 3, R6 à R8 un essai chacun (environ 35 à 45 minutes de charge). **Autorisation explicite requise** ; aucun essai n'est lancé avant.
- **Comparaison produite par essai** : point V1 ; points observés V2 ; vérité terrain de la sonde ; écarts (biais, dispersion entre essais, faux positifs, « non observable »).
- **Domaine de garantie des critères d'erreurs** : banking-test-api tire chaque erreur indépendamment des autres (binomiale par construction). R1 à R8 ne mesurent donc ni la variabilité naturelle, ni la persistance, ni le domaine 𝒟 : cette mesure se fait sur des cibles réelles (P3.6, M1).
- **Faux positifs** : fenêtres de R1 (cible saine) et de R6 (bruit `ERROR_RATE_READS`) jugées vraies, par critère. Le cas R6 (référence courte sans erreur, taux lissé ≈ 1,2 %, fenêtre ordinaire à 3,3 % au-delà du seuil d'origine) est traité par la référence cumulée et vérifié par S1 et par R6.
- **Auxiliaires (D15)** : en R8, relation dans le temps entre les vagues de connexions et le début de la dégradation, sur plusieurs essais, sans conclusion causale automatique (§3.4).
- **Faux négatifs** : R4 (`errors`) — la V1 rate, la V2 doit voir les erreurs techniques ; R7 (limite de LoadPilot) — aucune saturation.
- **Calibrage** : un seuil ne change qu'avec une justification écrite (mesure, calcul) dans le journal de calibrage des références ; chaque changement relance le rejeu de toutes les exécutions enregistrées et la simulation.
- **Sortie de P3 (go / no-go pour P5)** :
  - décision D-ERR prise après le calibrage des critères d'erreurs (P3.6), puis simulation F3 acceptée (P3.9) ;
  - R1 (3 essais) et R6 : aucun point confirmé (nécessaire, pas suffisant) ;
  - R2 à R5 : encadrement de la capacité contenant la vérité terrain, à 5 × la vitesse près ;
  - R4 : défaillance observée par les erreurs techniques ;
  - R7 : aucune saturation ;
  - saturation : confirmée, ou tronquée par l'arrêt de la V1 avec un plateau dans l'encadrement ;
  - aucun écart inexpliqué entre V1 et V2 sur R2 (même rupture V1 = défaillance V2 à ± 5 req/s).

#### P3.11 Découpage, ordre et démonstration

| Sous-phase | Contenu | Dépend de | Taille |
|---|---|---|---|
| **P3a** Données et outils | migration 053 (N1, N2, N3, journal de la montée, accesseurs passifs signalés, horloge unique par exécution) ; `ProportionTest`, `ThroughputTrend`, `BaselineProfile`, `CapacityWindow` ; mesure du domaine des critères d'erreurs sur des cibles réelles (P3.6, M0 à M13) ; décisions D-ERR restantes ; puis simulateur et campagne F3 | P2 | M |
| **P3b** Détecteurs et analyseur | les trois détecteurs, `CapacityAnalyzer`, `StressTuning` (version incluse), tests synthétiques | P3a | M-L |
| **P3c** Observation consultable | endpoint d'observation, `ObservationComparison`, outil de rejeu | P3b | S-M |
| **P3d** Calibrage | P3.10 | P3c | M |
| **P3e** Visuel | A : courbe de capacité ; B : points V2 observés | A : 053 ; B : go de P3d | S-M |

- **Ordre** : N1, N2 et journal (053) ; puis P3e-A ; puis l'exécution de démonstration (scénario `queue`, lancée par l'utilisateur le moment venu) ; puis la suite de P3a, P3b, P3c, P3d ; P3e-B seulement après le go.
- **P3e-A** (prioritaire, indépendante des résultats V2) : courbe dans le rapport d'une exécution stress qui a un historique — opérations lancées, réponses traitées et réussies, réponses HTTP obtenues (par seconde), P95 face à la référence de la V1, phases de la montée (journal, ou `v1_phase` pour la version 1), repères de la décision V1. Aucun verdict V2. Frontend seulement, avec l'endpoint existant ; `StressResultCard`, le suivi en direct et le PDF ne changent pas.
- **P3e-B** : points V2 observés superposés, libellés « observation expérimentale, non décisionnelle », seulement après un go sur R2, R3 et R4.
- **Minimum pour la démonstration** : P3a à P3c, P3e-A, calibrage réduit (R1, R2, R3, R4 une fois chacun) ; P3e-B si le go est obtenu à temps.
- **Estimation** : 6 à 7 jours de travail, cycles de validation compris ; le principal risque de calendrier est P3d.
- Chaque sous-phase suit le cycle de P2 : validation, réalisation, tests verts, commit isolé proposé et validé avant poussée.

#### P3-ERR — critère d'erreurs techniques en observation (29/12/2026, hors de l'ordre prévu)

**Déviation assumée, décidée le 29/12/2026.** Cette sous-phase est réalisée avant P3a, donc avant la campagne de mesures M0 à M13 et avant les décisions D-ERR. P3.6 disait qu'« aucune valeur n'est retenue avant les mesures » : ici, des valeurs **provisoires** sont fixées dans le code, pour que le critère soit calculable et observable dès maintenant. Elles sont **à recalibrer sur une cible réelle** quand M0 à M13 seront faites ; jusque-là, aucune garantie du point 5 n'est établie.

**Ce qui est fait**

- Calcul **à la lecture**, sur l'historique P2 (`stress_window`), sans stockage : mêmes fenêtres (jamais modifiées) et même version de réglages donnent le même résultat. Aucune migration.
- Paquet `service.execution.capacity.observation` : `StatMath` (Φ⁻¹ par AS241, queue binomiale en `StrictMath`, recalcul exact en rationnels près du seuil, P3.8), `ErrorCriterionSettings`, `ErrorWindow` (entrée sans aucun champ V1), `TechnicalErrorCriterion` (A1 en entiers, A2, A3, verdicts V / F / DM, absente, séries G = 2), `ErrorObservationService`.
- API : `GET /api/executions/{id}/error-observation`, mêmes droits que `stress-windows`. Réponse avec `decisional: false`, le libellé « Observation expérimentale V2 — critère d'erreurs techniques, sans effet sur le statut de l'exécution », l'état (`COMPLETE`, `TRUNCATED_BY_V1_STOP`, `INCOMPLETE_HISTORY`, `BASELINE_UNUSABLE`, `NOT_AVAILABLE`), les réglages et leur version, la référence, les verdicts par fenêtre et les points observés.
- Aucun affichage : ni carte de résultat, ni page Détail, ni rapport, ni PDF, ni série, ni comparaison. Aucun champ ajouté à `execution`.
- **V1 inchangée** : aucun fichier de la V1 ni de P2 n'est modifié (seul `ExecutionController` reçoit l'endpoint) ; le calcul ne tourne jamais pendant un test. `ObservationSeparationTest` vérifie dans le code source que seul le contrôleur utilise le paquet, et que l'observation ne lit jamais les verdicts V1.

**Valeurs provisoires (version `P3-ERR-1`)**

| Choix ouvert | Valeur | Raison |
|---|---|---|
| Variance de A3 | sous l'hypothèse nulle | niveau par fenêtre jamais au-dessus de α/T dans les cas calculés ; Wald le dépasse sur les petits effectifs |
| κ | 4 | robuste hors du domaine et avec des queues lourdes ; coûteux en sensibilité |
| τ | 0,1 (logit) | valeur des simulations de référence |
| α | 1 % | tout le budget au critère d'erreurs, seul critère V2 existant |
| T | 712 fenêtres (3 600 s), z* = 4,18842 | durée maximale par défaut ; au-delà de 712 fenêtres jugées, la réponse signale « garantie non applicable » |
| A2 | queue binomiale X au seuil Φ(−3) | test en place tant que Fisher n'est pas décidé |
| Échelle | logit | défaut provisoire en attendant M5 |

**Autres choix de cette sous-phase**

- **Référence non enrichie** : seulement la référence de départ (fenêtres 2 à 7). L'admissibilité de la référence cumulée exige des fenêtres « stables » pour tous les critères V2, qui n'existent pas encore. Conséquences : l'apprentissage d'un escalier par la référence (point 6) ne se produit pas ; un écart de niveau naturel entre 2 req/s et la montée (contraire à H4) peut, lui, ressembler à une hausse. Les deux points sont rappelés dans la réponse.
- **Mesures de version 1 acceptées**, avec la mention « mesures de version 1 » : le critère n'utilise que les comptes par nature d'échec, les résultats et le marqueur de fenêtre partielle, déjà présents en version 1. Cela s'écarte du tableau de compatibilité de P3.3 (`NOT_AVAILABLE` pour l'analyse complète), qui reste valable pour les autres détecteurs.
- **Unité « opération » sans N3** : en mode stress, le rejeu après un 429 est désactivé (`ThrottlePolicy.DISABLED`), donc une tentative est une opération. Garde-fou : une fenêtre avec `throttle_replays_count > 0` est DM. nₖ = résultats − `NOT_SENT` − `INTERRUPTED` ; eₖ = résultats en erreur technique (`FailureKind.technical()`).
- **Fenêtres non jugées (DM)** : partielle, moins de 20 opérations, ou rejeux après un 429. Une fenêtre absente de l'historique remet les séries à zéro.
- **Référence inexploitable** : moins de 30 réponses ou moins de 90 % de réussites sur les fenêtres 2 à 7 (D9) ; fenêtre de référence absente ou partielle : `INCOMPLETE_HISTORY`, sans verdict.

**Sensibilité constatée avec ces valeurs**

Avec une référence propre de 60 opérations (30 s à 2 req/s), le terme 1/N de la variance domine : A3 n'est vrai qu'à partir d'environ 28 % d'erreurs pour une fenêtre de 25 opérations, 12 % pour 100, 8,6 % pour 325 et 7,7 % pour 1 000 (calcul exact sur la formule, hors Java). Un cas comme R4 (9 % d'erreurs vers 65 req/s, environ 325 opérations par fenêtre) est donc vu de justesse en défaillance ; une hausse de quelques points ne l'est pas. C'est une conséquence directe de la référence courte et non enrichie, à reprendre avec la référence cumulée (P3b) et le recalibrage.

**Tests** : `StatMathTest` (z* comparé à des valeurs calculées à 80 chiffres hors Java, queues comparées au calcul rationnel exact), `TechnicalErrorCriterionTest` (G1 à G14, A1 entier, valeurs de A3 calculées hors Java, cas R4, « aucune erreur ⇒ jamais vrai »), `ErrorObservationServiceTest` (états, comptes, notes, limite T), `ErrorObservationEndpointTest` (historique réellement enregistré en H2 : 40 % de 500 rapides à partir de 50 s, que la V1 ne voit pas ; dégradation et défaillance confirmées en fenêtre 12, début en 10 ; statut de l'exécution inchangé), `ObservationSeparationTest`.

#### P4-QI — fidélité d'injection en observation (30/12/2026, partie de P4 réalisée avant P3a)

**Ce que c'est.** La part de la charge prévue que LoadPilot a réellement lancée, fenêtre par fenêtre :

> **Qᵢ = opérations lancées / (débit offert moyen × durée de la fenêtre)**

- **Opérations lancées** : `launched_count` de P2 (créneau pris, étape remise à l'envoi ; rejeux après un 429 et nouveaux essais exclus). Ce n'est pas un envoi réseau prouvé (P3.2) : les `NOT_SENT` sont donnés à côté.
- **Débit offert moyen** : `offered_rps_mean`, la consigne notée chaque seconde (avec la limite de datation décrite en N2).
- Les requêtes auxiliaires (connexions Session, jetons CSRF) ne passent pas par la cadence en mode stress : elles n'entrent pas dans Qᵢ, et leur nombre est donné à côté.

**Ce qui est fait.** Même cadre que P3-ERR : calcul **à la lecture** sur l'historique P2, fonction pure, sans stockage ni migration ; aucun fichier V1 ni P2 modifié ; `ObservationSeparationTest` couvre les nouvelles classes du paquet `capacity.observation` (`InjectionFidelitySettings`, `InjectionWindow`, `InjectionFidelity`, `InjectionFidelityService`). API : `GET /api/executions/{id}/injection-fidelity`, `decisional: false`, libellé « Observation expérimentale V2 — fidélité d'injection de LoadPilot (opérations lancées / débit offert planifié), sans effet sur le statut de l'exécution ». Aucun affichage. Mesures de version 1 acceptées (mention dans la réponse).

**Règles provisoires (version `P4-QI-1`, décidées le 30/12/2026)**

| Statut | Condition | Raison |
|---|---|---|
| non jugée | fenêtre partielle ; consigne notée moins de 5 fois ; moins de **20** opérations attendues | sous 20, une opération pèse plus de 5 % |
| **limitée par LoadPilot** | lancées < **0,95** × attendues − **1** | seuil de 7.3 ; tolérance d'une opération, car un créneau peut tomber de l'autre côté de la limite d'une fenêtre |
| rattrapage (information) | lancées > **1,05** × attendues + 1 | jamais observé à ce jour |
| normale | sinon | |

- **Fenêtre 8** : simple mention « transition ». C'est la première fenêtre de la montée : des créneaux y sont encore réservés à l'espacement de la référence (2 req/s, P3.4). Qᵢ y vaut 0,92 à 0,96 sur les trois exécutions mesurées ; avec la tolérance, elle reste « normale ».
- **Indices de cause, sans verdict** : réservoir en retard (`pool_behind`) ; départs en retard sur leur créneau ; retard de réveil au P95 au-delà de max(20 ms, 10 % du plus haut P95 des fenêtres 2 à 7), calculé en entiers ; CPU de LoadPilot ≥ 85 % ; GC > 10 % ; requêtes auxiliaires lancées ; `NOT_SENT` ; VUs actifs.
- **Synthèse** : Qᵢ global (Σ lancées / Σ attendues des fenêtres jugées), Qᵢ minimal et sa fenêtre, nombre de fenêtres limitées et première d'entre elles.
- Comme P3.1 l'impose, l'indicateur ne lit aucun verdict V1 ; la comparaison avec la V1 ci-dessous est faite à part.

**Mesures sur les trois exécutions disponibles** (29/12/2026, mesures de version 1, cibles simulées)

| Exécution | Qᵢ global | Qᵢ minimal | Fenêtres limitées |
|---|---|---|---|
| Démo 3 (429 au-delà de 80 req/s) | 0,995 | 0,920 (fenêtre 8, transition) | aucune |
| Démo 5 (500 au-delà de 60 req/s, cas R4) | 0,999 | 0,925 (fenêtre 8, transition) | aucune |
| **Démo 4** (capacité de 50 req/s, Session + CSRF, cas R8) | 0,947 | **0,743 (fenêtre 19)** | **18 et 19** |

**Exemple concret : Démo 4, fenêtre 19 — LoadPilot n'a pas appliqué la charge prévue**

| Fenêtre | Débit offert | Attendues | Lancées | Qᵢ | Départs en retard | Requêtes auxiliaires | VUs actifs | Réservoir en retard |
|---|---|---|---|---|---|---|---|---|
| 17 | 50 req/s | 250 | 243 | 0,972 | 7 | 2 | 13 | non |
| 18 | 55 req/s | 275 | 241 | **0,876** | 30 | 32 | 24 | non |
| 19 | 60 req/s | 300 | 223 | **0,743** | 28 | 78 | 69 | non |

- **Ce qui s'est passé.** La cible (capacité de 50 req/s) ralentit : P95 de 1 433 ms en fenêtre 19, contre 308 ms à la référence. Les VUs restent bloqués plus longtemps sur chaque réponse, et chaque nouveau VU commence par se connecter : 78 requêtes auxiliaires en fenêtre 19, non pilotées par la cadence, qui chargent aussi la cible. Le réservoir grandit (24 puis 69 VUs), mais à partir d'un temps de réponse moyen en retard sur la réalité : il n'y a pas assez de VUs libres au moment des créneaux. Le moteur ne marque pas le réservoir en retard, puisque la croissance calculée tenait dans la limite permise ; seuls les départs en retard (28 à 30) et Qᵢ le révèlent.
- **Ce que cela veut dire.** Sur cette fenêtre, **la charge prévue n'a pas été appliquée** : LoadPilot n'a lancé que 74 % de la consigne. Le déficit de débit de la fenêtre ne mesure donc pas la cible ; c'est exactement le cas « fenêtre limitée par LoadPilot » de 7.3, où les critères de débit ne doivent pas être jugés. La cause première reste la lenteur de la cible, qui garde les VUs occupés : Qᵢ dit que **l'injection** a décroché, pas que la cible tient.
- **Effet sur la V1.** Sur cette même fenêtre, le critère de débit de la V1 était **vrai** (photographie P2), alors que son déficit venait en partie de LoadPilot. Le point officiel de la V1 (58 req/s, début en fenêtre 19) a pourtant été confirmé par le **temps de réponse** (critère vrai en fenêtres 19 à 21 ; P95 de 1 433 ms, 4,7 × la référence, au début), qui est un vrai signal de la cible : le point n'est donc pas faux, mais le critère de débit de cette fenêtre l'aurait été seul.
- **Pourquoi c'est utile.** Sans Qᵢ, rien dans le résultat ne distingue « la cible ne suit plus » de « LoadPilot n'a pas envoyé ». C'est la donnée qui manquait pour suspendre les critères de débit sur ces fenêtres (P5), et pour signaler que le niveau de charge rapporté n'a pas été réellement appliqué.

**Tests** : `InjectionFidelityTest` (seuil et tolérance, fenêtre 8, rattrapage, fenêtres non jugées, indices de cause, seuil du retard de réveil en entiers, synthèse sur des fenêtres de la forme de Démo 4), `InjectionFidelityServiceTest` (lecture des mesures P2, `NOT_SENT`, états, notes, ordre des fenêtres), `InjectionFidelityEndpointTest` (historique réellement enregistré en H2 : consigne de 10 req/s pour 6 opérations lancées, fenêtres 10 et 11 limitées ; statut de l'exécution inchangé).

#### CAP-OBS — capacité maximale soutenable en observation (30/12/2026, synthèse provisoire avant P3a)

**Ce que c'est.** La définition de 4.4 et P3.7, appliquée aux seuls critères disponibles aujourd'hui : la **charge présentée (opérations métier lancées par seconde) de la dernière fenêtre stable avant le plus précoce des débuts d'anomalie confirmés**, avec l'encadrement [dernier stable ; début]. Aucun détecteur statistique nouveau : c'est une synthèse des fenêtres déjà jugées.

**Ce qui est fait.** Même cadre que P3-ERR et P4-QI : calcul **à la lecture** sur l'historique P2, fonction pure, sans stockage ni migration ; aucun fichier V1 ni P2 modifié ; classes `SustainableCapacitySettings`, `CapacityWindow`, `SustainableCapacity`, `SustainableCapacityService` du paquet `capacity.observation`, couvertes par `ObservationSeparationTest`. API : `GET /api/executions/{id}/sustainable-capacity`, `decisional: false`, libellé « Observation expérimentale V2 — capacité maximale soutenable (opérations lancées par seconde avant le premier point confirmé), sans effet sur le statut de l'exécution ». Aucun affichage.

**Critères pris en compte (variante B ; version `CAP-1`, puis `CAP-2` avec la saturation le 01/01/2027 ; provisoire)**

| Critère | Source | Règle par fenêtre |
|---|---|---|
| Erreurs, dégradation | P3-ERR, sur le même historique | statut V / F / DM / ABSENT de P3-ERR |
| Erreurs, défaillance | P3-ERR | idem |
| **Latence sévère** | seuils de la V1, **recopiés** et recalculés sur P2 | P95 > 3 × P95 de référence **et** > référence + 200 ms ; DM si fenêtre partielle, moins de 20 réponses ou sans référence |
| **Refus** | seuil de la V1, recopié | 20 × (429 + 502 à 504 + délais + connexions refusées) ≥ opérations, en entiers ; DM sous 20 opérations |
| **Saturation** (depuis `CAP-2`) | SAT-OBS, sur le même historique | statut V / F / NA / DM / ABSENT de SAT-OBS ; série déjà calculée par SAT-OBS |

- **P95 de référence** : le plus haut P95 des fenêtres 2 à 7 (mesure P1 à 5 %), comme P4-QI. Ce n'est pas la baseline de la V1 : **aucun verdict V1 n'est lu** (P3.1).
- **Séries** : règle G = 2 de P3-ERR (même automate), pour chacun des critères ; début de l'anomalie = le plus précoce des débuts confirmés, avec les critères qui y commencent.
- **Début d'une saturation** (`CAP-2`) : son **genou** (P3.7), pas sa première fenêtre vraie. Si le genou n'est pas calculable (moins de 5 fenêtres utilisables), repli validé le 01/01/2027 sur la première fenêtre vraie de la série, signalé (`onsetFromFirstTrueWindow`, note). Une saturation en cours de confirmation compte comme une série inachevée (« non conclu » s'il n'y a aucun autre point).
- **Fenêtre stable** : présente, complète, les critères d'erreurs, de latence sévère et de refus **F** (ni V ni DM), la saturation **F ou NA** (« NA seul non bloquant », P3.6 : avant la fenêtre 13, bloc limité par LoadPilot, charge qui varie trop peu), et injection **normale** (P4-QI). Une fenêtre « limitée par LoadPilot » est écartée : la charge prévue n'y a pas été appliquée. Le genou ne sert jamais à juger la stabilité.
- **Effet voulu de la saturation DM** (P3.13, point 14) : une fenêtre absente, partielle ou maigre rend la saturation DM sur les 5 fenêtres suivantes, qui ne sont pas stables ; la capacité peut alors être plus basse ou l'encadrement plus large.
- **P4-QI calculé une seule fois** par le service et transmis à la saturation et à la capacité : elles jugent les fenêtres limitées par LoadPilot de la même façon.
- **Unité** : opérations lancées par seconde, avec à côté le débit offert moyen et les **tentatives** vers la cible (opérations lancées + requêtes auxiliaires). Si la fenêtre du début est limitée par LoadPilot, l'encadrement est donné **en tentatives** (`boundUnit = ATTEMPTS`) : la charge métier lancée y est inférieure à la consigne, et les requêtes auxiliaires chargent aussi la cible.
- **Résultats possibles** : `SUSTAINABLE_CAPACITY` (point confirmé) ; `LOWER_BOUND` (aucun point : « au moins X », X = dernière fenêtre stable) ; `NOT_CONCLUDED` (aucun point, mais une série en cours à l'arrêt : dernier niveau stable, jamais « au moins », P3.7) ; `UNDETERMINED` (aucune fenêtre stable avant le début, ou aucune du tout). États : ceux de P3-ERR quand la référence manque ou est inexploitable (sans résultat), `INCOMPLETE_HISTORY` (calculé quand même), `TRUNCATED_BY_V1_STOP` (aucun point et série en cours), `COMPLETE`.

**Écarts assumés avec la conception complète (P3.6, P3.7)** : pas d'effondrement du débit, pas de dégradation fine de la latence, référence non enrichie, pas d'efficacité η ni de débit traité et réussi à côté de la valeur ; les deux règles ajoutées sont celles de la V1, pas les détecteurs de P3. À reprendre avec P3b ; toute valeur modifiée impose une nouvelle version.

**Pourquoi la variante B.** La variante A (erreurs P3-ERR et P4-QI seulement) a été essayée d'abord sur les mêmes historiques : elle donne « au moins 84,8 op/s » pour Démo 3 et « au moins 68,4 op/s » pour Démo 4, au-delà de la vérité terrain, car ces deux cibles cassent par des refus (429) et par la latence, pas par des erreurs techniques.

**Mesures sur les trois exécutions disponibles** (30/12/2026, mesures de version 1, cibles simulées ; identiques hors serveur et dans le test de la forme de chaque cas ; **inchangées en `CAP-2`**, vérifié le 01/01/2027)

| Exécution | Capacité soutenable | Encadrement | Début, critère | Vérité terrain |
|---|---|---|---|---|
| Démo 3 (429 au-delà de 80 req/s, R5) | **79,4 op/s** (fenêtre 23, offert 80) | [79,4 ; 84,8] op/s | fenêtre 24, refus | 80 |
| Démo 4 (capacité de 50 req/s, Session + CSRF, R8) | **48,6 op/s** (fenêtre 17, offert 50) | **[49,0 ; 60,2] tentatives/s** | fenêtre 19, latence sévère (limitée par LoadPilot) | environ 50 |
| Démo 5 (500 au-delà de 60 req/s, R4) | **57,8 op/s** (fenêtre 13, offert 58) | [57,8 ; 67,6] op/s | fenêtre 14, erreurs (dégradation et défaillance) | 55 à 60 |

- Démo 4 : les fenêtres 18 et 19 sont écartées par P4-QI ; la dernière fenêtre stable est la 17. Dans la fenêtre 19, (223 + 78) / 5 = 60,2 tentatives par seconde contre 44,6 opérations lancées.
- Les trois encadrements contiennent la vérité terrain. Trois exécutions sur des cibles simulées ne valident pas les seuils : ce sont des essais de forme, pas un calibrage.
- **`CAP-2`** : mêmes valeurs, mêmes encadrements, aucune fenêtre stable perdue. Seule différence : dans Démo 5, la saturation (genou en fenêtre 14) rejoint les erreurs parmi les critères du début. Dans Démo 3, la saturation est en cours (1 sur 3) mais les refus sont confirmés ; dans Démo 4, elle n'est pas observée.

**Tests** : `SustainableCapacityTest` (règles de latence sévère et de refus aux bornes, formes de Démo 3, 4 et 5, début le plus précoce même confirmé plus tard, borne basse, « non conclu », fenêtre absente, résultat indéterminé ; saturation depuis `CAP-2` : genou comme début avant la première fenêtre vraie et sans effet sur la stabilité, NA non bloquant et DM bloquant, saturation en cours donnant « non conclu », repli sans genou), `SustainableCapacityServiceTest` (lecture des comptes P2, statuts P3-ERR, P4-QI et SAT-OBS réels, genou de la saturation parmi les critères du début, états et notes), `SustainableCapacityEndpointTest` (historique réellement enregistré en H2 : réponses à 1 s dès 50 s, capacité 5 op/s en fenêtre 9, encadrement [5 ; 10] ; statut de l'exécution inchangé).

#### SAT-OBS — critère de saturation en observation (31/12/2026, partie de P3 réalisée avant P3a)

**Ce que c'est.** Le critère de saturation de 4.2 et P3.6 : le **débit traité** (réponses sans erreur technique) cesse de suivre la **charge présentée alignée** (F1). Cas visé : une cible qui plafonne (file d'attente, refus, erreurs rapides) pendant que LoadPilot continue d'envoyer davantage.

**Ce qui est fait.** Même cadre que P3-ERR, P4-QI et CAP-OBS : calcul **à la lecture** sur l'historique P2, fonction pure, sans stockage ni migration ; aucun fichier V1 ni P2 modifié ; classes `SaturationSettings`, `SaturationWindow`, `SaturationCriterion`, `SaturationObservationService` du paquet `capacity.observation`, couvertes par `ObservationSeparationTest`. API : `GET /api/executions/{id}/saturation-observation`, `decisional: false`, libellé « Observation expérimentale V2 — saturation (le débit traité cesse de suivre la charge présentée), sans effet sur le statut de l'exécution ». Aucun affichage. La capacité soutenable en tient compte depuis la version `CAP-2` (01/01/2027, voir « CAP-OBS »).

**Règles (version `SAT-1`, provisoire)**

| Élément | Règle |
|---|---|
| Débit traité T | (opérations hors `NOT_SENT` et `INTERRUPTED` − erreurs techniques) / durée de la fenêtre |
| Charge présentée alignée E_al | lancements par seconde du détail P2 (`launched_count`), sur [t0 − L̄, t1 − L̄[, au prorata, divisés par la durée ; L̄ = temps de réponse moyen exact de la fenêtre |
| Efficacité η | T / E_al de la fenêtre k |
| Verdict de k (k ≥ 13) | régression de T sur E_al sur le bloc [k − 5, k] : **V** si pente < 0,5 **et** η < 0,9, sinon F |
| Non jugée, dans l'ordre de P3.6 | NA si k < 13 ; DM si une fenêtre du bloc est absente, partielle ou a moins de 20 résultats ; NA si une fenêtre du bloc est **limitée par LoadPilot** (P4-QI) ; NA si E_al varie de moins de **10 req/s** sur le bloc |
| Série | règle G = 2, même automate que P3-ERR ; NA et DM comptent de la même façon |
| Genou | ajustement en deux segments continus (T = a + b·E + c·(E − E_h)₊) sur les fenêtres utilisables de 8 à la confirmation, au moins 2 points de chaque côté ; **genou = première fenêtre après la rupture de pente**, début de l'anomalie |
| Plateau | médiane de T entre le genou et la confirmation |
| Série en cours à l'arrêt | jamais un point : `IN_CONFIRMATION`, état `TRUNCATED_BY_V1_STOP`, genou et plateau observés jusqu'à la dernière fenêtre vraie |
| Indices, sans verdict | file qui se remplit : pente de « en vol / E_al » sur le bloc > 3 erreurs standard ; requêtes auxiliaires « à confirmer » si leur part dépasse 5 % et varie de plus de 20 % de sa valeur haute sur le bloc (3.3, règle 5) |

**Écarts validés le 31/12/2026**

- **Variation de charge : 10 req/s seulement**, sans le terme « 20 % de la moyenne » de 4.2 et P3.6. Sur 6 fenêtres, la montée ne couvre que 25 × la vitesse ; avec ce terme, la saturation devenait non jugeable au-delà d'environ 125 × la vitesse (125 req/s à 1 req/s par seconde). Dans Démo 5, les fenêtres 35 à 62 passaient en NA sur un plateau évident (pente ≈ 0, η de 0,21 à 0,12). Les maintiens, les paliers et LoadPilot bloqué restent écartés par le seuil de 10 req/s et par P4-QI.
- **Indice de file normalisé** : la pente des requêtes en vol seules (4.2) était vraie sur toute montée saine, puisque les requêtes en vol montent avec le débit (loi de Little) ; c'était le cas des fenêtres 13 à 16 de Démo 3. La pente de « en vol / charge présentée », c'est-à-dire du temps passé dans le système, n'est vraie que quand ce temps augmente.
- **Genou** : 4.2 ne fixait pas la convention ; c'est la première fenêtre après la rupture de pente, pour que le début de l'anomalie soit une fenêtre déjà hors de la droite.
- L'erreur standard de la pente est donnée, à titre d'information seulement : une règle fondée sur elle a été abandonnée (4.2).

**Mesures sur les trois exécutions disponibles** (31/12/2026, mesures de version 1, cibles simulées ; Java et essai Python indépendant identiques)

| Exécution | Résultat | Détail | Vérité terrain |
|---|---|---|---|
| **Démo 5** (500 au-delà de 60 req/s, R4) | **saturation confirmée** | premier vrai en fenêtre 16, confirmation en 18 ; genou en **fenêtre 14** (67,3 req/s présentées) ; plateau **59,6 req/s** ; pentes 1,02 puis 0,04 | plateau à 60 |
| **Démo 3** (429 au-delà de 80, R5) | **en cours de confirmation** (1 sur 3), `TRUNCATED_BY_V1_STOP` | fenêtre 26 vraie (pente 0,32, η 0,835) ; genou observé en fenêtre 24 ; plateau observé **79,2** | plateau à 80 |
| **Démo 4** (capacité de 50, Session + CSRF, R8) | **aucune saturation** | fenêtres 13 à 17 : pente ≈ 1 ; **fenêtres 18 à 21 : NA, limitées par LoadPilot** ; indice de file vrai en 20 et 21 | `delay` ne plafonne pas |

- Démo 3 ne peut pas être confirmée en P3, comme prévu (P3.13, point 10). Le genou de Démo 5 (14) est aussi le début des erreurs (P3-ERR).
- **Protection par P4-QI** (contre-essai sans l'exclusion) : dans Démo 4, la fenêtre 20 sortait **vraie** à tort (pente 0,18, erreur standard 0,37), au moment où les requêtes auxiliaires s'envolent (32, 78 puis 104 par fenêtre). Avec P4-QI, elle n'est pas jugée.
- Le vrai cas de file d'attente (R3, `queue`) n'a aucune exécution avec historique P2 ; il reste à mesurer.

**Tests** : `SaturationCriterionTest` (alignement au prorata, moindres carrés, plateau synthétique à 60 req/s confirmé en 18 avec genou en 14, NA avant le premier bloc et en maintien, charge élevée toujours jugée, DM avant NA, fenêtres limitées sans faux plateau, série en cours, fenêtre absente, indice de file faux sur une montée saine, garde-fou des auxiliaires), `SaturationObservationServiceTest` (lecture du détail par seconde et des comptes, P4-QI réel, états et notes), `SaturationObservationEndpointTest` (historique réellement enregistré en H2 : traité plafonné à 30 req/s par des 500 rapides, confirmation en 15, genou en 11, plateau 30 ; statut de l'exécution inchangé).

#### P3.12 Calibrage de conception D-ERR et C_eff (24/12/2026)

Calibrage demandé le 24/12/2026, par simulation hors charge. Il ne remplace pas F3, et **aucune décision n'est prise** : les recommandations sont en fin de section.

**Protocole**

- **Simulateur** : écrit pour la conception (Python, hors dépôt), avec des graines fixes. Les calculs de queues ont été validés contre un calcul exact en rationnels : 20 250 cas, aucun écart.
- **Modèle** :
  - cadence pilotée, calendrier de la V1, maintien de 30 s en fin de montée ;
  - référence de départ de 60 résultats ;
  - erreurs indépendantes ;
  - toutes les fenêtres ont au moins 20 résultats.
- **Profils** :
  - P1 : +1 req/s par seconde jusqu'à 60, 17 fenêtres jugées ;
  - P2 : +2 jusqu'à 200, 25 fenêtres ;
  - P3 : +10 jusqu'à 500, 15 fenêtres ;
  - PL : +1 jusqu'à 500, puis maintien jusqu'à 3 600 s, 712 fenêtres.
- **Critères simulés** : erreurs de la dégradation (A ∨ B) et erreurs de la défaillance, avec les séries, l'admissibilité et le gel. La stabilité est réduite à ces critères : les autres sont supposés F. La latence, la saturation et les autres critères de défaillance ne sont pas simulés.
- **Règles comparées** (A1, la condition de 5 % et B sont les mêmes partout) :
  - **Z** : règles actuelles (A2 en binomiale exacte, défaillance en z) ;
  - **X** : binomiale exacte partout ;
  - **BBU** : bêta-binomiale, prior uniforme ;
  - **BBJ** : bêta-binomiale, prior de Jeffreys ;
  - **FI** : test exact conditionnel de Fisher.
- **Variantes de la référence** :
  - zone grise fixe de 0,5 point (conception actuelle) ;
  - sans zone grise ;
  - zone grise statistique : fenêtre exclue si P(X ≥ eⱼ) ≤ 5 % ;
  - zone grise symétrique : fenêtre exclue si l'une des deux queues est ≤ 2,5 % ;
  - enrichissement à partir de la fenêtre 17 (première stable 14, C_eff = 6), 14 (C_eff = 3) ou 11 (stabilité des erreurs seule) ;
  - référence de départ seule ;
  - référence parfaite (vrai taux connu).
- **Scénarios** :
  - cibles saines, p ∈ {0 ; 0,5 ; 1 ; 2 ; 5 %} : 20 000 exécutions par cas, 2 000 pour PL ;
  - modèle `errors` : +1,5 point par req/s au-delà de λ ;
  - saut de +2 ou +5 points au-delà de λ, avec λ à 30 % ou à 70 % du maximum (2 000 à 4 000 exécutions) ;
  - dérive de +0,1 point par fenêtre, sur PL à partir de la fenêtre 60 et sur P2 à partir de la 14.
- **Grandeurs mesurées** :
  - fausses alertes par exécution : au moins une série confirmée sur une cible saine, avec un intervalle de Wilson à 95 % ;
  - sensibilité : détection après le début ;
  - délai : nombre de fenêtres entre le début et la confirmation ;
  - biais de la référence en fin d'exécution.

**1. Fausses alertes par exécution, conception actuelle** (zone grise fixe, enrichissement à partir de 17), en %

| Profil, p | Z | X | BBU | BBJ | FI |
|---|---|---|---|---|---|
| tous, p ≤ 0,5 % | ≤ 0,01 | ≤ 0,01 | 0 | 0 | 0 |
| P2, 1 % | 0,10 | 0,10 | 0,01 | 0 | 0 |
| P2, 2 % | 1,27 | 1,54 | 0,03 | 0,07 | 0,04 |
| P1, 5 % | 4,96 | 3,89 | 0,01 | 0,03 | 0,01 |
| P2, 5 % | 14,7 | 11,4 | 0,14 | 0,21 | 0,09 |
| P3, 5 % | 20,1 | 19,3 | 0 | 0,01 | 0 |
| PL, 2 % | 4,75 | 6,00 | 2,40 | 2,55 | 2,70 |
| PL, 5 % | 41,0 | 36,9 | 21,3 | 22,8 | 20,6 |

B n'a confirmé aucune série dans aucune simulation : avec 60 résultats de référence, p* vaut environ 9 à 11 %.

**2. Effet de la référence** (fausses alertes en %, X / BBU / FI)

| Variante | P2, 5 % | P3, 5 % | PL, 5 % | Biais de la référence (BBU, p = 5 %) |
|---|---|---|---|---|
| référence parfaite | 0 / — / — | 0 / — / — | — | — |
| départ seule | 10,9 / 0 / 0 | 19,7 / 0 / 0 | — | — |
| zone grise fixe, 17 (actuel) | 11,4 / 0,14 / 0,09 | 19,3 / 0 / 0 | 36,9 / 21,3 / 20,6 | −0,5 à −0,9 point |
| zone grise fixe, 14 | 13,4 / 0,33 / 0,36 | 19,6 / 0,04 / 0,05 | — | |
| zone grise fixe, 11 | 21,0 / 0,77 / 0,73 | 24,1 / 0,25 / 0,17 | — | |
| zone grise statistique, 17 | 6,9 / 0,10 / 0,11 | 19,6 / 0,01 / 0,03 | 5,3 / 0,90 / 0,90 | −0,1 à −0,45 point |
| zone grise symétrique, 17 | 5,9 / 0,05 / 0,07 | 18,8 / 0 / 0,01 | 4,4 / 0,55 / 0,30 | +0,4 à +1,4 point |
| sans zone grise, 17 | 5,5 / 0,01 / 0,01 | 19,3 / 0 / 0,01 | 3,8 / 0 / 0 | ≈ 0 (≤ 0,04) |
| sans zone grise, 14 | 5,0 / 0 / 0,01 | 18,1 / 0,01 / 0,02 | — | |
| sans zone grise, 11 | 3,2 / 0,01 / 0,01 | 14,1 / 0,06 / 0,06 | — / 0 / 0,10 | |

Lecture :
- **Avec la référence parfaite, aucune fausse alerte** : le test de fenêtre n'est pas en cause, tout vient de la référence.
- **Avec la référence de départ seule** (60 résultats), X et Z échouent, BB et FI non. X et Z restent à 3 à 19 % même sans zone grise : ils sont donc écartés quelle que soit la référence.
- **La zone grise fixe biaise la référence vers le bas**, et ce biais se cumule : une référence plus basse exclut davantage de fenêtres. C'est la seule cause des échecs de BB et FI sur PL. Enrichir plus tôt l'aggrave, parce que le biais dure plus longtemps.
- **La zone grise statistique** réduit le biais sans l'annuler : 0,9 % de fausses alertes sur PL, c'est insuffisant. **La zone grise symétrique** biaise vers le haut (la référence de départ, lissée vers le haut, exclut les fenêtres basses) et coûte de la sensibilité : elle est écartée.
- **Sans zone grise**, le biais est nul, et les fausses alertes de BB et FI restent ≤ 0,1 % dans tous les cas, y compris sur PL et avec un enrichissement dès la fenêtre 11.

**3. Sensibilité et délai** (taux de détection en %, X / BBU / FI ; délai médian en fenêtres)

| Scénario | Actuel (zone grise, 17) | Sans zone grise, 17 | Sans zone grise, 11 |
|---|---|---|---|
| modèle `errors`, tous profils, λ = 30 % ou 70 % | 100 / 100 / 100 ; 3 à 4 | — | 100 / 100 / 100 ; 2 à 3 |
| saut de +5 points tôt (λ = 30 %), P2, p = 0,5 % | 93 / 0,4 / 0,3 | 79 / 0 / 0,2 | 100 / 100 / 99,8 ; 3 |
| saut de +5 points tôt, P3, p = 0,5 % | 96 / 0 / 0 | 97 / 0,05 / 0,05 | 100 / 98 / 98 ; 3 |
| saut de +5 points tôt, P1, p = 0,5 % | 72 / 0,4 / 0,3 | 64 / 0 / 0 | 81 / 25 / 25 ; 4 à 6 |
| saut de +2 points tôt, P2, p = 0,5 % | 7,5 / 0,3 / 0,4 | 1,1 / 0 / 0 | 83 / 39 / 42 ; 5 à 6 |
| saut de +2 points tard (λ = 70 %), P2, p = 2 % | 92 / 78 / 77 | 79 / 58 / 54 | 81 / 65 / 66 ; 4 à 5 |
| saut de +2 points tard, P1, p = 2 % | 15 / 1,7 / 1,8 | 10 / 0,5 / 0,9 | 9 / 2,0 / 1,4 |
| dérive de +0,1 point par fenêtre, PL, p = 0,5 % | 100, vue à +1,4 point (médiane) | 100, à +1,5 point | BB et FI : 100, à +1,4 point (P90 +1,7) |
| dérive, PL, p = 2 % | X : 95, avec 4,8 % d'alertes avant le début ; BB et FI : 99, à +1,3 point | 100, à +1,7 point | BB et FI : 100, à +1,7 point (P90 +2,0) |

Lecture :
- **Le modèle `errors`** (celui de l'essai R4) est détecté par toutes les règles en 2 à 4 fenêtres : BB et FI ne perdent rien sur une défaillance franche.
- **Sur un saut modéré**, la sensibilité de BB et FI dépend de la taille de la référence au moment du saut :
  - avec un enrichissement qui ne commence qu'à la fenêtre 17, un saut précoce n'est presque jamais vu ;
  - avec un enrichissement dès la fenêtre 11, sans zone grise, un saut de +5 points est vu dans 98 à 100 % des cas sur P2 et P3, un saut de +2 points dans environ 40 % des cas sur P2.
- **X détecte davantage, mais au prix de 3 à 20 % de fausses alertes** : ses chiffres de sensibilité ne sont pas comparables à ceux de BB et FI.
- **Sur P1** (fenêtres de 25 à 300 résultats), aucune règle sans fausses alertes ne voit un saut de +2 points : c'est une limite d'information, pas un défaut de règle.
- **Contamination de la référence par une dérive** : sans zone grise, la dérive est vue à +1,4 à +2,0 points (P90), sous l'exigence de K₂ (+3 points). La zone grise ne fait gagner qu'environ 0,3 point, au prix des fausses alertes. Sur P2, la montée se termine avant +1,9 point : l'exigence ne s'y applique pas.

**Analyse du modèle et du prior de BB**

- **Modèle** :
  - sous H0, les résultats de la référence et ceux de la fenêtre sont des tirages indépendants d'un même taux θ (échangeabilité) ;
  - prior Beta(α₀, β₀) ; postérieure Beta(E + α₀, N − E + β₀) ;
  - loi prédictive de la fenêtre : BetaBin(n, E + α₀, N − E + β₀).

  La queue est une p-valeur prédictive, c'est-à-dire bayésienne, et non une p-valeur fréquentiste : à θ fixé, seul la simulation garantit son niveau.
- **Prior uniforme** (α₀ = β₀ = 1) : la moyenne postérieure vaut (E + 1)/(N + 2), le taux lissé déjà utilisé ailleurs, ce qui est cohérent. Avec N = 60 et E = 0, elle vaut 1,6 %, avec une longue queue à droite : le test est prudent aux faibles taux.
- **Prior de Jeffreys** (½, ½) : la moyenne vaut (E + ½)/(N + 1). Le test est moins prudent : un peu plus de fausses alertes (P2, 5 % : 0,21 % contre 0,14 %) et un peu plus de sensibilité (P1, saut tardif de +5 points : 86 % contre 81 %).
- **Le prior ne compte plus au-delà de quelques centaines de résultats de référence** : BB tend alors vers X. BB ne protège que là où la référence est petite, c'est-à-dire là où se trouvait le problème.
- **Hors du modèle** : la surdispersion (rafales), la dépendance entre fenêtres et le biais de sélection de la zone grise. BB ne corrige pas ce dernier : sur PL avec la zone grise fixe, 21 % de fausses alertes.
- **Fisher (test exact conditionnel)** : aucun prior. Son niveau est ≤ α pour tout θ sous échangeabilité, sachant le nombre total d'erreurs ; il est prudent à cause de la discrétude. Ses résultats sont indiscernables de ceux de BBU dans toutes les simulations.

**C_eff = 3 contre C_eff = 6**

Simulation de l'effondrement seul. La cible fait des pauses de 1 s avec une probabilité π à chaque seconde ; à partir de λ, sa capacité est ramenée à κ × λ.

| Grandeur | C_eff = 3 | C_eff = 6 |
|---|---|---|
| Fausses alertes, π = 2 % | 0,10 à 0,15 % | identiques |
| Fausses alertes, π = 5 % | 0,79 à 0,90 % | 0,75 à 1,00 % |
| Détection, κ = 0,6, début de la fenêtre 11 à la 16 | 98 à 100 % | identique |
| Délai médian, début en 11 | 2 fenêtres | 5 fenêtres |
| Délai médian, début en 13 | 2 | 3 |
| Délai médian, début en 16 ou plus tard | 2 | 2 |
| Première fenêtre stable | 11 (≈ 2 + 15 v req/s) | 14 (≈ 2 + 30 v req/s) |
| Enrichissement de la référence d'erreurs, si la stabilité complète le commande | dès 14 | dès 17 |

Constats qui ne dépendent pas de C_eff :
- avec κ = 0,75, un effondrement qui commence en 11 ou en 13 n'est détecté que dans 2 à 3 % des cas, parce que la montée rend le maximum des 60 secondes inférieur à λ ; il est détecté à 98 % à partir de la fenêtre 16 ;
- un effondrement qui commence en 9 n'est presque jamais détecté (0 à 1,8 %) ;
- avec des pauses fréquentes de la cible (π = 5 %), l'effondrement consomme à lui seul presque tout le budget de 1 %.

**Limites**

- **Budget « tous critères » non vérifié** : seuls les critères d'erreurs sont simulés, l'effondrement à part ; F3 reste nécessaire.
- **Modèle d'erreurs simple** : taux constant et indépendance, sans AR(1) ni rafales (S2, S3) ; n déterministe ; aucune fenêtre non jugée ou limitée par LoadPilot ; latence nulle.
- **Précision** : calcul en double (log-gamma), validé contre le calcul exact ; intervalles de Wilson à 95 % ; seulement 2 000 exécutions pour PL, soit une borne haute de 0,19 % quand aucune alerte n'est observée.
- **Biais de la référence** : mesuré sur les exécutions sans alerte. La mesure est biaisée pour X et Z, fiable pour BB et FI.
- **Scénarios** : les modèles de dégradation et de pause sont simples, choisis pour la conception, et non calibrés sur banking-test-api.

**Recommandations (aucune n'est décidée)**

1. **Écarter Z et X pour les critères d'erreurs** : 3 à 41 % de fausses alertes par exécution pour un taux d'erreurs constant de 2 à 5 %, sous toutes les variantes de référence.
2. **Pour A2 et pour la défaillance, retenir un test qui tient compte de l'incertitude de la référence** : **Fisher** de préférence (aucun prior, garantie de niveau conditionnelle), BBU en repli (résultats identiques). Cela modifie A2, un critère déjà validé.
3. **Supprimer la zone grise fixe de 0,5 point** de l'admissibilité. C'est elle qui fait échouer BB et Fisher sur le cas long ; sans elle, le biais est nul et une dérive reste vue avant +2 points. Les variantes statistique et symétrique sont moins bonnes. **Tranché le 28/12/2026 : zone grise supprimée.** Le contre-audit a montré qu'elle était la première cause de fausses alertes dans toutes les variantes de A3. La suppression a un coût : la limite « escalier et dérive lente sous le seuil » (P3.6), alors que la mesure ci-dessus (« dérive vue avant +2 points ») portait sur une dérive dès la fenêtre 60 et sans le terme κ·τ².
4. **Découpler l'admissibilité à la référence d'erreurs de la stabilité de la capacité.** Une fenêtre j serait admise si :
   - j ≥ 8 ;
   - j, j + 1 et j + 2 ont les critères d'erreurs (dégradation et défaillance) et la latence jugés F, et aucun critère décisionnel V ;
   - aucune série n'est en cours (condition 4 conservée) ;
   - aucune de ces fenêtres n'est limitée par LoadPilot.

   Le DM d'un autre critère (effondrement, saturation) n'empêcherait plus l'admission. La stabilité complète, avec C_eff, resterait exigée pour la capacité.

   Effet mesuré : la détection d'un saut précoce de +5 points passe d'environ 0 à 98-100 % (P2, P3), avec des fausses alertes ≤ 0,1 %. C'est un écart à la définition conservatrice validée : il demande une décision.
5. **C_eff** : avec le découplage (4), C_eff n'agit plus sur la référence. Il ne joue que sur le délai d'un effondrement précoce (jusqu'à 3 fenêtres de plus) et sur la capacité non établie (sous ≈ 2 + 30 v au lieu de 2 + 15 v) ; fausses alertes et détection sont identiques.
   - Garder 6 privilégie la prudence sur la capacité ; 3 privilégie les cibles qui cèdent tôt.
   - Sans découplage, je recommande 3, pour que la référence s'enrichisse dès la fenêtre 14.
6. **Critère B** : il ne s'est jamais déclenché. Avec une référence de départ de 60 résultats, il ne sert pas de filet. À revoir avec la décision D-ERR ; le conserver ne coûte rien en fausses alertes. **Tranché le 28/12/2026 : B supprimé** (motifs en P3.6, « référence et admissibilité »).
7. **Référence de départ** : sa limite d'information (60 résultats) borne la sensibilité aux sauts modérés précoces. C'est à traiter en P5 (phase de référence V2 plus longue ou plus chargée), pas en P3.
8. **Budget** : avec Fisher et sans zone grise, les critères d'erreurs consomment au plus 0,1 % ; le reste du budget de 1 % revient à la latence, à la saturation et aux autres critères de défaillance, à mesurer dans F3. L'effondrement avec des pauses fréquentes (π = 5 %) l'épuise à lui seul : à examiner dans F3 (S3).

**Revues contradictoires des 25 et 28/12/2026 (critères d'erreurs)**

**Méthode** :
- simulations hors charge, en mémoire ;
- profils P2, P3, et montée à +1 req/s par seconde jusqu'à 500 req/s puis maintien, de 100 à 1 500 fenêtres ;
- 400 à 20 000 exécutions par configuration ; intervalles de Wilson à 95 % ;
- modèles adverses choisis pour la conception, **non calibrés sur des cibles réelles**.

**Résultats** :
- **Fisher et ancre figée** (recommandations du 24/12/2026) :
  - erreurs indépendantes : ≤ 0,25 % de fausses alertes ;
  - cas long avec une variabilité extra-binomiale, à 5 % d'erreurs : φ = 2 → 5,75 % ; ICC = 0,002 → 89 % ; AR(1) logit avec ρ = 0,8 et σ = 0,1 → 47 %.

  Fisher ne contrôle que le hasard binomial. Au-delà de quelques centaines d'opérations par fenêtre, c'est la variabilité naturelle qui domine.
- **Blocs de 3 fenêtres avec τ² estimé sur l'exécution : rejetée**.
  - Une fenêtre isolée à 10 % d'erreurs (base 2 %) confirme un point dans plus de 99 % des exécutions, à cause des blocs chevauchants.
  - Une dérive de 2 % vers plus de 70 % n'est confirmée que dans 2 % des exécutions : τ² l'absorbe. Avec τ fixé, elle est toujours confirmée, mais à +4 à +7 points.
  - En cas de persistance, les fausses alertes croissent avec la durée : AR(1) σ = 0,2 donne 4 % à 100 fenêtres et 20 % à 1 500.
  - Avec des 429 rejoués : environ 10 % de fausses alertes, quels que soient C et z*.
  - Aucun couple (C, z*) ne tient à la fois ≤ 1 % de fausses alertes sous une persistance modérée et la détection de +2 points à 2 % sur P2 et P3.
- **Asymétrie** : à amplitude égale, une variabilité multiplicative (logit) donne 4 à 5 fois plus de fausses alertes qu'une variabilité additive symétrique. D'où l'échelle logit.
- **K₂** : la reformulation proposée le 25/12/2026 (« +3 points, limite d'information ») est écartée. Avec une référence connue, la limite tient vers 1,5 point (CUSUM) ; une fenêtre seule détecte vers 2,4 à 2,7 points. Le reste de l'écart vient de l'apprentissage par la référence. La reformulation reste ouverte.

**Conclusion retenue** : la limite d'indiscernabilité est fondamentale, d'où les décisions du 28/12/2026 (P3.6).

**Constat hors critères d'erreurs, non décidé** :
- **Problème** : le critère d'effondrement est sensible aux pauses de la cible. La fenêtre de rattrapage qui suit une pause gonfle le maximum des 60 s. Résultat : 23 % de fausses alertes sur le cas long avec 2 % de pauses d'une seconde, et jusqu'à 11 % sur les profils courts avec des pauses de 3 s.
- **Correctif simulé** : calculer le maximum sur min(traité, opérations lancées) de chaque fenêtre. Fausses alertes : 0 ; détection inchangée.
- **Statut** : à décider. Le domaine nominal S3 « 2 % de pauses » ne suffit pas.

**Audit, contre-audit et vérification de la zone grise (28/12/2026, formalisation P3.6)**

**Méthode** :
- niveaux par fenêtre calculés exactement, puis recalculés de façon indépendante avec scipy (lois binomiale et hypergéométrique) : identiques ;
- simulations synthétiques en mémoire, avec deux implémentations écrites séparément (vectorielle et scalaire), comparées sur les mêmes données : aucune divergence (4 scénarios, 9 variantes, 1 120 exécutions) ;
- profils P2, P3, cas long (712 fenêtres) ; S30 et S100 (300 fenêtres de 30 ou 100 opérations) ;
- 3 000 à 20 000 exécutions par configuration ; intervalles de Wilson à 95 % ;
- modèles non calibrés sur des cibles réelles ; A2 simulé avec Fisher ; autres critères supposés faux.

**Résultats retenus** (repris en P3.6) :
- **Variance de Wald** : dépassement de α_w par fenêtre démontré sur les petits effectifs ; aucun effet observé sur une exécution sans zone grise.
- **Variance sous l'hypothèse nulle** : niveau respecté dans les cas calculés, mais coûteuse en sensibilité.
- **κ = 4** : borne de variance sous H1 à H4 (Minkowski puis Jensen). Ce n'est ni une borne de queue, ni une protection contre la sélection.
- **Garantie** : démontrable par la borne d'union une fois B supprimé, avec z* = Φ⁻¹(1 − α/T), à condition que le niveau par fenêtre soit exact.

**Résultats du plan factoriel** (zone grise avec ou sans ; variance de Wald, sous l'hypothèse nulle, ou sans A3 ; κ = 4 ou 1), en fausses alertes par exécution :

| Scénario | Zone grise, κ = 4 (texte du 28/12) | Zone grise, sans A3 | Sans zone grise, κ = 4 | Sans zone grise, κ = 1 |
|---|---|---|---|---|
| S30, erreurs indépendantes, 2 / 5 % | 17,0 / 26,7 % | 22,1 / 31,1 % | 0 / 0 % | 0 / 0 % |
| S30, φ = 2, 2 / 5 % | 31,0 / 69,4 % | 39,1 / 73,9 % | 0,21 / 0,04 % | 0,22 / 0,14 % |
| S100, erreurs indépendantes, 5 %, τ = 0 | 8,8 % | 11,4 % | 0 % | 0 % |
| Cas long, AR 0,8 / 0,2 à la frontière, 2 / 5 % | 0,03 / 0 % | 98,2 / 96,7 % | 0 / 0 % | 0 / 0 % |
| Cas long, hors du domaine, 5 % | 13,4 % | 96,3 % | 0 % | 21,6 % |
| Cas long, queues lourdes et AR, 2 / 5 % | 1,8 / 3,8 % | 96 / 98 % | 1,1 / 1,6 % | 9,4 / 11,7 % |

**Corrections apportées au premier audit par le contre-audit** :
- les fausses alertes attribuées à la variance de Wald, à φ et au domaine venaient de la zone grise ;
- « κ = 1 ne tient pas en cas de persistance » est **retiré** ;
- l'apprentissage massif des dérives sans zone grise vient surtout de κ = 4 (+34 points, contre +9 avec κ = 1) ;
- 4,77τ² corrigé en 4,763τ² ;
- z* exact pour T = 712 : 4,1884 ;
- B manquait dans la borne d'union.

**Vérification de la zone grise** : la limite « escalier et dérive lente sous le seuil » est chiffrée en P3.6, point 6. Une dégradation présente dès les fenêtres 12 à 14 n'est vue ni avec ni sans zone grise.

#### P3.13 Risques résiduels

1. **Réception par l'application** : sans mesure côté cible, une réponse peut venir d'un intermédiaire, et une erreur indéterminée reste indéterminée.
2. **Référence courte imposée par la V1** (60 à 80 réponses) : son taux et son P95 gardent une incertitude que l'on ne peut que mesurer et afficher.
3. **Représentativité** : banking-test-api n'a ni échauffement à froid ni latence à queue lourde ; les garanties de la simulation ne valent que pour les familles simulées.
4. **Corrélations et rafales** au-delà du domaine nominal : hors garantie. Pour les critères d'erreurs, ce domaine est 𝒟 (P3.6), provisoire jusqu'à la mesure M0 à M13. Les anciennes bornes ρ ≤ 0,8 et φ ≤ 2 ne valent plus que pour les autres critères.
5. **Rafales longues** d'erreurs, indiscernables d'une vraie défaillance : c'est voulu.
6. **Dérive lente et faible, ou escalier de marches sous le seuil**, sous la puissance du critère A : apprise par la référence depuis la suppression de la zone grise (28/12/2026), donc détectée tard ou pas du tout. Ampleur mesurée en P3.6 (point 6). Aucun mécanisme ne couvre ce risque ; une étude séparée, hors P3, est possible.
7. **Échantillonnage des percentiles** à faible nombre de réponses : il domine la quantification de 5 %.
8. **Alignement par le temps de réponse moyen** : approché quand la file n'est pas FIFO ou que la latence varie vite (biais de 1 − dL/dt).
9. **Phases** : exactes en temps de tick grâce au journal ; en temps réel, sous les hypothèses H1 à H3 ; décalage de la commande au rythme réel borné par la transition effective ; exécutions sans journal présentées avec les phases du jugement V1.
10. **Troncature par la V1** : la saturation de R3 et R5 n'est pas confirmable en P3.
11. **Précision d'une fenêtre** (5 × la vitesse) sans affinage, et biais d'environ +5 req/s de `queue` sur une montée continue : corrigés seulement en P8.
12. **LoadPilot sur la même machine que la cible** (démonstration) : effets signalés, traités seulement en P4.
13. **Critères d'erreurs** :
    - **depuis le 28/12/2026** :
      - la garantie est conditionnelle à un domaine 𝒟 que LoadPilot ne peut pas vérifier pendant l'exécution, puisqu'il faudrait l'estimer ;
      - une cible hors de 𝒟 peut produire de fausses alertes, et rien ne le signale, sauf la durée au-delà de T ;
      - une dérive lente, ou une dégradation présente dès le début de la montée, peut être apprise par la référence et ne jamais être confirmée ;
      - ces limites sont assumées, pas corrigées par un seuil ;
      - la garantie n'est démontrée que si le niveau par fenêtre est exact : ni la variance de Wald (petits effectifs) ni une borne de variance seule (queues lourdes) ne l'assurent. La variance de A3 et κ restent ouverts ;
    - historique de la décision D-ERR :
      - le critère de défaillance (z ≥ 3, provisoire et non validé, remplacé le 28/12/2026) déclenchait une fenêtre saine jusqu'à environ 3 % du temps sur petits échantillons (3,1 % à référence fixée, 2,9 % en moyenne sur la référence tirée) ;
      - avec lui, la référence traitée comme connue (z, et A2 du critère A déjà validé) donne jusqu'à 13 % de fausses alertes par exécution dans l'étude préliminaire (référence de 70 résultats, 5 % d'erreurs vraies, fenêtres de 100 résultats ou plus) ;
      - calibrage de conception (P3.12) : la cause principale est la zone grise fixe, qui biaise la référence de −0,5 à −0,9 point. Fisher ou BBU, sans zone grise, restent sous 0,1 % avec des erreurs indépendantes, mais pas avec une variabilité extra-binomiale (revues des 25 et 28/12/2026) ;
      - la sensibilité aux sauts modérés précoces dépend de la date du premier enrichissement de la référence (découplage proposé), et de la taille de la référence de départ (P5) ;
      - décisions restantes avant F3 : voir « Décision D-ERR » (P3.6).
14. **Stabilité conservatrice** : une fenêtre maigre ou absente rend instables les 5 fenêtres suivantes (bloc de saturation), et la couverture de l'effondrement retarde la première fenêtre stable à la 14 (C_eff = 6). La capacité soutenable peut donc être sous-estimée, encadrée plus largement, ou « non établie » pour une cible qui se dégrade tôt dans la montée. Cela retarde aussi l'enrichissement de la référence d'erreurs (fenêtre 17 au plus tôt).

---

## 9. Tests et critères d'acceptation

### 9.1 Tests unitaires

- `ResultClass` : chaque combinaison statut attendu / statut obtenu / vérification / temps maximal / erreur réseau, dont le 4xx attendu (réussite) et le 409 inattendu (fonctionnel).
- `LiveStats` : envoyées et auxiliaires séparées, classes, en vol, P99 ; tests V1 et mode manuel inchangés.
- `ThroughputTrend` : pente ≈ 1 sur données saines, ≈ 0 au plateau, non jugée si l'envoyé varie trop peu (R7), genou retrouvé à ± 1 fenêtre.
- `ProportionTest` : queues exactes contre des valeurs de référence ; critère A (table de vérité aux seuils, admissibilité sans zone grise, gel, exemple chronologique de P3.6) ; comparaison A1 en entiers (cas 3/100 contre 2/100). B et la zone grise, supprimés le 28/12/2026, n'ont plus de test.
- Séries : exemples G1 à G14 de P3.6 (G = 2 : au plus 2 non jugées consécutives entre deux vraies, la troisième rompt la continuité) ; équivalence entre l'automate et la définition par triplets, vérifiée sur toutes les suites de longueur ≤ 10 sur {V, F, N, ∅}.
- Stabilité : table des statuts V / F / NA / DM par critère (P3.6), ordre d'évaluation (NA structurel, DM, NA lié à la charge) ; fenêtre sans données jamais stable ; NA seul non bloquant ; DM d'un critère décisionnel bloquant ; signaux (P99, D12) sans effet ; fenêtre non jugée dans une série en cours non stable ; saturation DM pendant les 5 fenêtres qui suivent une fenêtre maigre (cas T-DM1 à T-DM6 et exemple chiffré a, b, c de P3.6) ; effondrement sur les 12 fenêtres du calendrier, DM sous C_eff fenêtres utilisables, première fenêtre stable 8 + C_eff ; « capacité non établie » sans fenêtre stable ; raisons de non-stabilité affichées entre le dernier stable et le début.
- Critères d'erreurs (formalisation du 28/12/2026) :
  - **unité** : un 429 respecté suivi d'un rejeu n'entre ni dans eₖ ni dans nₖ, mais reste compté par les refus ; un 429 final reste une erreur technique ; `NOT_SENT` et `INTERRUPTED` sont exclus ;
  - **A3 sur l'échelle logit et sur l'échelle des taux**, pour la variance retenue (Wald ou sous l'hypothèse nulle, décision ouverte) : cas eₖ = 0 et eₖ = nₖ définis grâce à la correction de ½ ; règle d'égalité à 10⁻¹² près ; avec τ = 0, A3 se réduit au test binomial approché (valeurs de référence calculées à la main) ;
  - **A3 ne suffit jamais seul** : eₖ = 0, nₖ = 20, E = 0, N = 10⁶ rend A3 vrai (Δ/√V = 5,36), mais ni la dégradation ni la défaillance ne sont vraies (A1 et la condition de 5 % sont fausses) ;
  - **niveau par fenêtre** : calcul exact de P(A3 vrai) et de P(verdict vrai) sous la loi binomiale, comparé à α_w, sur la grille du domaine. Avec la variance de Wald, le test reproduit les dépassements documentés (par exemple ×710 pour nₖ = 30, N = 100 000, p = 0,5 %, τ = 0, z* = 4,19) ;
  - **sans zone grise ni B** : aucune comparaison de zone grise, aucun appel à B ; la référence admet toute fenêtre stable ;
  - **escalier** : test de caractérisation qui documente la limite assumée (3 marches de +1 point sous le seuil, non confirmées), sans en faire une exigence ;
  - **τ jamais estimé** : deux historiques de dispersion très différente, avec les mêmes comptes en k et la même référence, donnent le même verdict en k ;
  - **séries** : une fenêtre extrême isolée ne confirme jamais ; il faut 3 fenêtres vraies chacune (règle G inchangée) ;
  - **défaillance** : 20·eₖ ≥ nₖ ∧ A2 ∧ A3, et DM sous 20 opérations ;
  - **observation** : « hors du domaine de garantie » affiché au-delà de T fenêtres jugées.
- Défaillance par la règle z (remplacée le 28/12/2026) : les cas D1 à D12 de P3.6 ne sont plus des tests de la règle ; ils restent la documentation de son défaut.
- Calibrage D-ERR (avant F3) : règles z, X, BB et A sur la grille de P3.6, en arithmétique exacte ; reproduction de la table préliminaire ; puis, après la mesure du domaine (M0 à M13), calcul exact du niveau par fenêtre et simulation à la frontière de 𝒟.
- Horloge : porte et `LiveStats` d'une exécution stress partagent la même instance (identité d'objet) ; refus du journal avec deux instances (`INCOMPLETE_HISTORY`, motif « horloges distinctes ») ; tests du journal sans aucune horloge propre.
- Journal de la montée : chronologies imposées (horloge contrôlée) avec tick sauté, exception dans un tick, sortie par limite, arrêt et annulation ; décisions de la montée identiques avec et sans journal ; classification PURE / MIXED / UNKNOWN et transition effective.
- N1 : recalcul égal aux colonnes P2 (tolérance 0), marges des bornes FINE recalculées en entiers exacts.
- Rejeu tronqué : verdicts par fenêtre identiques à l'analyse complète.
- Détecteurs et `CapacityAnalyzer` : suites synthétiques (ordre des points, défaillance sans saturation, fenêtres maigres, séries interrompues, capacité soutenable, encadrements).
- Validation statistique (F3) : campagne à part, version réduite à graines fixes dans la suite normale (P3.9).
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
| R8 | `delay` 50 + Session + CSRF | cible seule = R2 | auxiliaires affichées à part ; points sur les requêtes métier ; tentatives lancées vers la cible affichées ; vagues de connexions mesurées (§3.4) |

Les encadrements tiennent compte de la précision de la montée et seront confirmés ou ajustés en P3 (sans jamais les élargir pour faire passer un essai). En P3, un essai est jugé sur l'encadrement de la capacité (vérité terrain contenue, à 5 × la vitesse près), pas sur la valeur ponctuelle (P3.7).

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
| D12 | Échecs fonctionnels (`ASSERTION`, `CLIENT_4XX`, `AUTH`) : signal seul, ou aussi critère de dégradation quand ils augmentent significativement ? | **validée (conception P3)** : signal seul, jamais un point ; critère activable étudié plus tard (`degradation.functional-errors`) | — |
| D13 | R7 : limite de VUs modifiée temporairement | **validée et réalisée** : sauvegarde, 10 VUs pendant R7, restauration vérifiée en base (références §3.1) | — |
| D14 | Application LoadPilot dédiée aux essais | **validée et réalisée** : « Cible témoin capacité (8889) » ; pour R8, seconde application dédiée « Cible témoin capacité — Session (8888) » (aucune application existante n'avait le jeton CSRF à la connexion) | — |
| D15 | Requêtes auxiliaires des nouveaux VUs et vagues de connexions (R8 : 205 connexions, 220 jetons, point avancé de 5 req/s) | **validée** : mesure séparée par fenêtre et par seconde (métier, Session, CSRF, jeton, échecs, débit auxiliaire et total, VUs créés, vagues), sans attribution automatique (§3.4). Reste à décider, avec les données de P3 : limiter la croissance du réservoir en mode Session, ou seulement signaler | P5 |
| D16 | R6 : bruit d'erreurs sur une route lue | **validée et réalisée** : option `ERROR_RATE_READS` de banking-test-api, désactivée par défaut, mêmes taux que les écritures (R6 : `ERROR_RATE=7`), aucune donnée créée ; R6 refait (références §3) | — |
