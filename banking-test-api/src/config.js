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
// Cible témoin seulement : LoadPilot ne lit jamais ces variables, il doit retrouver la limite par ses mesures HTTP.
//
//   CAPACITY_MODEL  comportement au-delà de la capacité (défaut : delay si CAPACITY_RPS est défini, sinon désactivée)
//                     delay      ralentissement, puis 503 au-delà du double (comportement historique) ;
//                     errors     500 immédiate pour les requêtes en trop (ressource épuisée, sans ralentir) ;
//                     ratelimit  429 immédiate avec Retry-After: 1 pour les requêtes en trop (limitation de débit) ;
//                     queue      MAX_CONCURRENCY traitements simultanés, les autres attendent dans une file de
//                                MAX_QUEUE places, 503 quand elle est pleine : vrai plateau du débit.
//   CAPACITY_RPS    modèles delay, errors et ratelimit : requêtes par seconde tenues sans effet ; non défini ou 0 = désactivée.
//   MAX_CONCURRENCY modèle queue : requêtes traitées en même temps (entier >= 1). La capacité en req/s n'est pas réglée :
//                   elle découle de la latence des routes (MAX_CONCURRENCY / latence moyenne).
//   MAX_QUEUE       modèle queue : places d'attente (entier >= 0, 100 par défaut ; 0 = 503 dès que tout est occupé).
//
// Modèle delay : au-delà de la capacité, chaque requête attend OVERLOAD_STEP_MS de plus par tranche de 10 % de dépassement
// (+200 ms à 110 % de la capacité, +1 s à 150 %) ; au-delà du double, réponse 503 immédiate.
// Les routes de santé, de métriques et de remise à zéro ne sont jamais concernées.
export const OVERLOAD_STEP_MS = 200
export const CAPACITY_MODELS = ['delay', 'errors', 'ratelimit', 'queue']
export const DEFAULT_MAX_QUEUE = 100

const CAPACITY_OFF = { model: 'off', capacityRps: 0, maxConcurrency: 0, maxQueue: 0 }

/** Entier >= min ; undefined si la variable est absente, null si elle est invalide. */
function readInteger(env, name, min) {
  const raw = env[name]
  if (raw === undefined || String(raw).trim() === '') return undefined
  const value = Number(String(raw).trim())
  if (!Number.isInteger(value) || value < min) {
    console.warn(`[config] ${name}="${raw}" ignoré : attendu un entier >= ${min}.`)
    return null
  }
  return value
}

export function buildCapacityConfig(env = process.env) {
  const rawModel = String(env.CAPACITY_MODEL ?? '').trim().toLowerCase()
  let model = rawModel === '' ? null : rawModel
  if (model !== null && !CAPACITY_MODELS.includes(model)) {
    console.warn(`[config] CAPACITY_MODEL="${env.CAPACITY_MODEL}" ignoré : attendu ${CAPACITY_MODELS.join(', ')}.`)
    model = null
  }

  if (model === 'queue') {
    if (env.CAPACITY_RPS !== undefined && String(env.CAPACITY_RPS).trim() !== '') {
      console.warn('[config] CAPACITY_RPS ignoré avec CAPACITY_MODEL=queue : la capacité découle de MAX_CONCURRENCY et de la latence.')
    }
    const maxConcurrency = readInteger(env, 'MAX_CONCURRENCY', 1)
    if (!maxConcurrency) {
      if (maxConcurrency === undefined) console.warn('[config] CAPACITY_MODEL=queue sans MAX_CONCURRENCY : capacité simulée désactivée.')
      return CAPACITY_OFF
    }
    const maxQueue = readInteger(env, 'MAX_QUEUE', 0)
    return { model, capacityRps: 0, maxConcurrency, maxQueue: maxQueue ?? DEFAULT_MAX_QUEUE }
  }

  const raw = env.CAPACITY_RPS
  if (raw === undefined || String(raw).trim() === '') {
    if (model) console.warn(`[config] CAPACITY_MODEL=${model} sans CAPACITY_RPS : capacité simulée désactivée.`)
    return CAPACITY_OFF
  }
  const value = Number(String(raw).trim())
  if (!Number.isFinite(value) || value < 0) {
    console.warn(`[config] CAPACITY_RPS="${raw}" ignoré : attendu un nombre de requêtes par seconde (0 = désactivée).`)
    return CAPACITY_OFF
  }
  if (value === 0) return CAPACITY_OFF
  return { model: model ?? 'delay', capacityRps: value, maxConcurrency: 0, maxQueue: 0 }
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

// Connexion par cookie de session — démonstration du mode Session de LoadPilot (POST /session/login).
// Toujours disponible ; ces réglages ne changent rien aux autres modes d'authentification.
//
//   SESSION_TTL_SECONDS  durée de vie d'une session depuis la connexion, en secondes (défaut 1800) ; fixe, même si
//                        la session sert sans arrêt : une petite valeur (ex : 20) montre les reconnexions pendant un test.
//   SESSION_EXPIRED      401 (défaut) | redirect : réponse à une requête dont le cookie de session est expiré ou
//                        inconnu ; redirect = 302 vers la page de connexion /session/login, comme Spring Security.
//                        Sans aucun identifiant, la réponse reste 401.
//   CSRF_LOGIN           1 / true : la connexion exige le jeton CSRF (en-tête X-CSRF-Token, obtenu par GET /api/csrf
//                        avec CSRF_MODE=session) et le jeton change à la connexion, comme Spring Security.
export const DEFAULT_SESSION_TTL_SECONDS = 1800
export const SESSION_EXPIRED_MODES = ['401', 'redirect']

export function buildSessionConfig(env = process.env) {
  const rawTtl = String(env.SESSION_TTL_SECONDS ?? '').trim()
  let ttlSeconds = rawTtl === '' ? DEFAULT_SESSION_TTL_SECONDS : Number(rawTtl)
  if (!Number.isInteger(ttlSeconds) || ttlSeconds <= 0) {
    console.warn(`[config] SESSION_TTL_SECONDS="${env.SESSION_TTL_SECONDS}" ignoré : attendu un nombre entier de secondes.`)
    ttlSeconds = DEFAULT_SESSION_TTL_SECONDS
  }
  const rawExpired = String(env.SESSION_EXPIRED ?? '').trim().toLowerCase()
  let expired = rawExpired === '' ? '401' : rawExpired
  if (!SESSION_EXPIRED_MODES.includes(expired)) {
    console.warn(`[config] SESSION_EXPIRED="${env.SESSION_EXPIRED}" ignoré : attendu ${SESSION_EXPIRED_MODES.join(' ou ')}.`)
    expired = '401'
  }
  const rawCsrfLogin = String(env.CSRF_LOGIN ?? '').trim().toLowerCase()
  const csrfLogin = ['1', 'true', 'yes', 'oui'].includes(rawCsrfLogin)
  if (rawCsrfLogin !== '' && !csrfLogin && !['0', 'false', 'no', 'non'].includes(rawCsrfLogin)) {
    console.warn(`[config] CSRF_LOGIN="${env.CSRF_LOGIN}" ignoré : attendu 1 ou 0.`)
  }
  return { ttlSeconds, expired, csrfLogin }
}

export const sessionConfig = buildSessionConfig()

// OAuth2 Client Credentials simulé (POST /oauth/token), pour le type LoadPilot « OAuth2 » :
//   OAUTH_CLIENT_ID            identifiant du client de démonstration (défaut loadpilot-demo)
//   OAUTH_CLIENT_SECRET        son secret (défaut demo-secret-2026, fictif)
//   OAUTH_TOKEN_TTL_SECONDS    durée de vie d'un jeton, annoncée dans expires_in (défaut 300 s, comme Keycloak) ;
//                              une valeur courte (ex : 20) montre le renouvellement avant expiration.
// Portées acceptées : banking:read et banking:write (les deux si aucune n'est demandée).
export const DEFAULT_OAUTH_TOKEN_TTL_SECONDS = 300
export const OAUTH_SCOPES = ['banking:read', 'banking:write']

export function buildOAuthConfig(env = process.env) {
  const clientId = String(env.OAUTH_CLIENT_ID ?? '').trim() || 'loadpilot-demo'
  const clientSecret = String(env.OAUTH_CLIENT_SECRET ?? '').trim() || 'demo-secret-2026'
  const rawTtl = String(env.OAUTH_TOKEN_TTL_SECONDS ?? '').trim()
  let tokenTtlSeconds = rawTtl === '' ? DEFAULT_OAUTH_TOKEN_TTL_SECONDS : Number(rawTtl)
  if (!Number.isInteger(tokenTtlSeconds) || tokenTtlSeconds <= 0) {
    console.warn(`[config] OAUTH_TOKEN_TTL_SECONDS="${env.OAUTH_TOKEN_TTL_SECONDS}" ignoré : attendu un nombre entier de secondes.`)
    tokenTtlSeconds = DEFAULT_OAUTH_TOKEN_TTL_SECONDS
  }
  return { clientId, clientSecret, tokenTtlSeconds }
}

export const oauthConfig = buildOAuthConfig()

// Probabilités appliquées SEULEMENT après validation + auth réussies, sur
// les endpoints d'écriture (transferts, facture, versement).
//
// Réglables au démarrage par variables d'environnement (valeur actuelle par défaut) :
//   ERROR_RATE         taux total d'erreurs aléatoires, réparti 5/7 en 409 et 2/7 en 500 (défaut 0.07)
//   CONFLICT_RATE      taux de 409 seul (prioritaire sur la répartition de ERROR_RATE)
//   SERVER_ERROR_RATE  taux de 500 seul (prioritaire sur la répartition de ERROR_RATE)
//   ERROR_RATE_READS   1 / true : mêmes taux aussi sur les lectures métier (GET /api/account/balance,
//                      GET /api/agent/history, voir readErrors.js) ; désactivé par défaut. Bruit d'erreurs
//                      sans créer de données de démo (essai de référence R6 du mode stress).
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
  const rawReads = String(env.ERROR_RATE_READS ?? '').trim().toLowerCase()
  const reads = ['1', 'true', 'yes', 'oui'].includes(rawReads)
  if (rawReads !== '' && !reads && !['0', 'false', 'no', 'non'].includes(rawReads)) {
    console.warn(`[config] ERROR_RATE_READS="${env.ERROR_RATE_READS}" ignoré : attendu 1 ou 0.`)
  }
  return { conflict409Probability: conflict, serverError500Probability: serverError, reads }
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
