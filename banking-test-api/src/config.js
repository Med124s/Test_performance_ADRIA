// ============================================================
// Configuration centralisée — latence simulée et probabilités des codes
// d'erreur "métier" (409/500) appliqués aux requêtes déjà valides et déjà
// authentifiées. Rien de codé en dur dans les routes : tout se règle ici.
//
// 400 (validation) et 401 (auth) restent DÉTERMINISTES — ils dépendent des
// vraies données envoyées (champs manquants, token absent/invalide), pas
// du hasard. Seuls 409/500 sont simulés aléatoirement en plus, pour
// représenter une vraie API qui échoue parfois même sur une requête
// valide (conflit métier, panne ponctuelle) — c'est ça qui rend les
// mesures de PERFTEST (error rate, etc.) réalistes plutôt que 100% vertes.
// ============================================================

export const latencyConfig = {
  // Latence par défaut si la requête n'envoie pas ?latency=<ms>.
  defaultMinMs: 100,
  defaultMaxMs: 300,
  // Routes plus lentes que la valeur par défaut. Virement international : contrôles de
  // conformité (sanctions, anti-blanchiment) et passage par le réseau interbancaire,
  // d'où 400 à 900 ms au lieu de 100 à 300 ms.
  routes: {
    '/api/transfers/international': { minMs: 400, maxMs: 900 },
  },
  // Plafond dur, même si ?latency= demande plus (évite qu'un scénario mal
  // configuré ne bloque indéfiniment un test PERFTEST).
  maxAllowedMs: 5000,
}

// Capacité simulée — démonstration du mode stress de LoadPilot (recherche du point de rupture).
// Sans elle, cette API tient bien plus que les plafonds de LoadPilot et aucune rupture n'apparaît.
//
//   CAPACITY_RPS  requêtes par seconde que l'API tient sans ralentir ; non défini ou 0 = désactivée (défaut).
//
// Au-delà, chaque requête attend OVERLOAD_STEP_MS de plus par tranche de 10 % de dépassement
// (+200 ms à 110 % de la capacité, +1 s à 150 %) ; au-delà du double, réponse 503 immédiate.
// Les routes de santé, de métriques et de remise à zéro ne sont jamais concernées.
export const OVERLOAD_STEP_MS = 200

export function buildCapacityConfig(env = process.env) {
  const raw = env.CAPACITY_RPS
  if (raw === undefined || String(raw).trim() === '') return { capacityRps: 0 }
  const value = Number(String(raw).trim())
  if (!Number.isFinite(value) || value < 0) {
    console.warn(`[config] CAPACITY_RPS="${raw}" ignoré : attendu un nombre de requêtes par seconde (0 = désactivée).`)
    return { capacityRps: 0 }
  }
  return { capacityRps: value }
}

export const capacityConfig = buildCapacityConfig()

/** Effet de la surcharge pour "arrivals" requêtes reçues dans la dernière seconde (capacité 0 = aucun effet). */
export function overloadOutcome(arrivals, capacityRps) {
  if (!capacityRps || arrivals <= capacityRps) return { extraMs: 0, unavailable: false }
  const load = arrivals / capacityRps
  if (load > 2) return { extraMs: 0, unavailable: true }
  return { extraMs: Math.round((load - 1) * 10 * OVERLOAD_STEP_MS), unavailable: false }
}

// Protection CSRF simulée — démonstration de la protection CSRF d'une application dans LoadPilot.
// Désactivée par défaut : les scénarios existants ne changent pas.
//
//   CSRF_MODE       off (défaut) | session | login | double-submit
//                     session        jeton lié au cookie CSRF_SESSION (portée « par utilisateur virtuel ») ;
//                     login          jeton lié à la connexion (en-tête Authorization ou X-API-Key) : portée « partagée » possible ;
//                     double-submit  cookie XSRF-TOKEN à recopier dans l'en-tête X-XSRF-TOKEN.
//   CSRF_MAX_USES   écritures acceptées par jeton avant qu'il soit refusé (403) ; 0 ou non défini = illimité.
//                   Modes session et login : montre le renouvellement du jeton après un 403.
export const CSRF_MODES = ['off', 'session', 'login', 'double-submit']

export function buildCsrfConfig(env = process.env) {
  const rawMode = String(env.CSRF_MODE ?? '').trim().toLowerCase()
  let mode = rawMode === '' ? 'off' : rawMode
  if (!CSRF_MODES.includes(mode)) {
    console.warn(`[config] CSRF_MODE="${env.CSRF_MODE}" ignoré : attendu ${CSRF_MODES.join(', ')}.`)
    mode = 'off'
  }
  const rawUses = String(env.CSRF_MAX_USES ?? '').trim()
  let maxUses = rawUses === '' ? 0 : Number(rawUses)
  if (!Number.isInteger(maxUses) || maxUses < 0) {
    console.warn(`[config] CSRF_MAX_USES="${env.CSRF_MAX_USES}" ignoré : attendu un entier positif (0 = illimité).`)
    maxUses = 0
  }
  return { mode, maxUses }
}

export const csrfConfig = buildCsrfConfig()

// Probabilités appliquées SEULEMENT après validation + auth réussies, sur
// les endpoints d'écriture (transferts, facture, versement).
//
// Réglables au démarrage par variables d'environnement (valeur actuelle par défaut) :
//   ERROR_RATE         taux total d'erreurs aléatoires, réparti 5/7 en 409 et 2/7 en 500 (défaut 0.07)
//   CONFLICT_RATE      taux de 409 seul (prioritaire sur la répartition de ERROR_RATE)
//   SERVER_ERROR_RATE  taux de 500 seul (prioritaire sur la répartition de ERROR_RATE)
// Une valeur s'écrit 0.07, 7 ou 7% (au-dessus de 1, elle est lue comme un pourcentage).
// ERROR_RATE=0 désactive complètement les erreurs aléatoires.
const DEFAULT_CONFLICT = 0.05
const DEFAULT_SERVER_ERROR = 0.02

export function parseRate(name, raw) {
  if (raw === undefined || String(raw).trim() === '') return undefined
  const text = String(raw).trim().replace(/%$/, '').replace(',', '.')
  let value = Number(text)
  if (!Number.isFinite(value) || value < 0) {
    console.warn(`[config] ${name}="${raw}" ignoré : attendu un nombre entre 0 et 1 (ou un pourcentage).`)
    return undefined
  }
  if (value > 1 || String(raw).trim().endsWith('%')) value = value / 100
  return Math.min(value, 1)
}

export function buildErrorSimulationConfig(env = process.env) {
  const total = parseRate('ERROR_RATE', env.ERROR_RATE)
  const share = DEFAULT_CONFLICT / (DEFAULT_CONFLICT + DEFAULT_SERVER_ERROR)
  let conflict = total === undefined ? DEFAULT_CONFLICT : total * share
  let serverError = total === undefined ? DEFAULT_SERVER_ERROR : total - conflict
  conflict = parseRate('CONFLICT_RATE', env.CONFLICT_RATE) ?? conflict
  serverError = parseRate('SERVER_ERROR_RATE', env.SERVER_ERROR_RATE) ?? serverError
  if (conflict + serverError > 1) {
    console.warn('[config] Somme des taux d\'erreur > 100 % : ramenée à 100 %.')
    serverError = 1 - conflict
  }
  return { conflict409Probability: conflict, serverError500Probability: serverError }
}

export const errorSimulationConfig = buildErrorSimulationConfig()

/**
 * Tire un résultat pondéré parmi { 409: proba, 500: proba, success: reste }.
 * Retourne 409, 500, ou null (= succès normal).
 */
export function rollSimulatedOutcome() {
  const r = Math.random()
  if (r < errorSimulationConfig.conflict409Probability) return 409
  if (r < errorSimulationConfig.conflict409Probability + errorSimulationConfig.serverError500Probability) return 500
  return null
}
