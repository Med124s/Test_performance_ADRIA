// ============================================================
// Banking Test API — serveur HTTP isolé, cible de test pour PERFTEST.
// Node.js + Express + SQLite (node:sqlite), CORS, données 100% fictives.
// Aucun lien avec PERFTEST côté code : PERFTEST l'appelle uniquement via
// de vraies requêtes HTTP (fetch), comme n'importe quelle API cible réelle.
// ============================================================

import express from 'express'
import cors from 'cors'
import promClient from 'prom-client'
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { db, nextId, resetDatabase, resetTestData, dataSummary } from './db.js'
import {
  latencyConfig, rollSimulatedOutcome, errorSimulationConfig, capacityConfig, csrfConfig, sessionConfig,
  oauthConfig, OAUTH_SCOPES,
} from './config.js'
import { capacityMiddleware, describeCapacity } from './capacity.js'
import { createReadErrorSimulator, READ_ERROR_ROUTES } from './readErrors.js'

const app = express()

// CORS — PERFTEST tourne dans le navigateur (http://localhost:3000), donc
// toute requête vers ce serveur (http://localhost:8888) est cross-origin.
// cors() gère automatiquement le preflight OPTIONS pour les POST avec
// Content-Type: application/json et Authorization.
app.use(cors())
app.options('*', cors())
app.use(express.json())

// ------------------------------------------------------------
// Capacité simulée (CAPACITY_MODEL, CAPACITY_RPS, MAX_CONCURRENCY, voir
// config.js et capacity.js) : au-delà, l'API ralentit, refuse ou met en
// file, comme un vrai serveur saturé. Désactivée par défaut.
// ------------------------------------------------------------
app.use(capacityMiddleware(capacityConfig))

// ------------------------------------------------------------
// Latence simulée — configurable via ?latency=<ms> (plafonnée), sinon
// aléatoire réaliste (voir config.js). PERFTEST attend réellement la
// réponse : ce n'est pas une fausse valeur injectée dans responseTimeMs,
// c'est le serveur qui met réellement ce temps à répondre.
// ------------------------------------------------------------
function pickLatencyMs(req) {
  const requested = Number(req.query.latency)
  if (Number.isFinite(requested)) {
    return Math.min(Math.max(requested, 0), latencyConfig.maxAllowedMs)
  }
  const route = latencyConfig.routes[req.path]
  const minMs = route ? route.minMs : latencyConfig.defaultMinMs
  const maxMs = route ? route.maxMs : latencyConfig.defaultMaxMs
  return minMs + Math.round(Math.random() * (maxMs - minMs))
}
function simulateLatency(req) {
  return new Promise((resolve) => setTimeout(resolve, pickLatencyMs(req)))
}

// ------------------------------------------------------------
// Auth — 5 modes acceptés sur toutes les routes protégées, pour tester
// chaque type d'authentification d'Application de LoadPilot :
//   1. Bearer (session)  : jeton obtenu via POST /api/auth/login
//                          (type LoadPilot "Connexion automatique").
//   2. Bearer (fixe)     : TEST-TOKEN-123, toujours valide ("Jeton Bearer").
//   3. Clé API           : DEMO-API-KEY-2026 dans l'en-tête X-API-Key ou le
//                          paramètre ?api_key= ("Clé API").
//   4. Basic             : identifiants d'un utilisateur, ex. agent001 /
//                          test123 ("Basic").
//   5. Cookie de session : BANK_SESSION posé par POST /session/login
//                          (type LoadPilot "Session", voir plus bas).
//   6. Bearer (OAuth2)   : jeton obtenu via POST /oauth/token, valable
//                          OAUTH_TOKEN_TTL_SECONDS ("OAuth2 Client Credentials").
// Les jetons et sessions sont en mémoire (redémarrent à vide avec le
// serveur, pas de persistance voulue pour une démo).
// ------------------------------------------------------------
const tokens = new Map() // token -> user id
const STATIC_TOKEN = 'TEST-TOKEN-123'
tokens.set(STATIC_TOKEN, 'AG001')
const API_KEYS = new Map([['DEMO-API-KEY-2026', 'AG001']]) // clé -> user id
const oauthTokens = new Map() // jeton OAuth2 -> { userId, expiresAt }, oubliés par /api/reset et /api/admin/reset
const OAUTH_CLIENT_USER = 'AG001' // compte de service du client de démonstration

/** Jeton OAuth2 envoyé en Bearer, connu mais expiré. */
function expiredOAuthToken(req) {
  const entry = oauthTokens.get(getBearerToken(req))
  return !!entry && entry.expiresAt <= Date.now()
}

function getBearerToken(req) {
  const header = req.headers['authorization'] || ''
  const match = header.match(/^Bearer\s+(.+)$/i)
  return match ? match[1] : null
}
function getBasicUserId(req) {
  const match = (req.headers['authorization'] || '').match(/^Basic\s+(.+)$/i)
  if (!match) return undefined
  const decoded = Buffer.from(match[1], 'base64').toString('utf8')
  const separator = decoded.indexOf(':')
  if (separator < 0) return undefined
  const user = db.prepare('SELECT * FROM users WHERE username = ?').get(decoded.slice(0, separator))
  return user && user.password === decoded.slice(separator + 1) ? user.id : undefined
}
/** Session en cours de l'appelant (cookie BANK_SESSION non expiré), sinon null. */
function bankSessionOf(req) {
  const id = readCookie(req, SESSION_COOKIE)
  const session = id && bankSessions.get(id)
  return session && session.expiresAt > Date.now() ? session : null
}
/** Identifie l'appelant par l'un des modes acceptés ; null si aucun n'est valide. */
function authenticate(req) {
  const session = bankSessionOf(req)
  if (session) return { userId: session.userId, method: 'session' }
  const token = getBearerToken(req)
  if (token && tokens.get(token)) return { userId: tokens.get(token), method: 'bearer' }
  const oauth = token && oauthTokens.get(token)
  if (oauth && oauth.expiresAt > Date.now()) return { userId: oauth.userId, method: 'oauth2' }
  const apiKey = req.headers['x-api-key'] || req.query.api_key
  if (apiKey && API_KEYS.get(String(apiKey))) return { userId: API_KEYS.get(String(apiKey)), method: 'api_key' }
  const basicUserId = getBasicUserId(req)
  if (basicUserId) return { userId: basicUserId, method: 'basic' }
  return null
}
const AUTH_REQUIRED_ERROR = 'Authentification requise : Bearer, X-API-Key (ou ?api_key=), Basic ou cookie de session BANK_SESSION.'
/**
 * Refus d'un appelant non authentifié : 401, ou, avec SESSION_EXPIRED=redirect, 302 vers la page de connexion quand il
 * envoie un cookie de session expiré ou inconnu (comme Spring Security).
 */
function rejectUnauthenticated(req, res, body = { success: false, error: AUTH_REQUIRED_ERROR }) {
  if (sessionConfig.expired === 'redirect' && readCookie(req, SESSION_COOKIE)) {
    return res.redirect(302, LOGIN_PAGE)
  }
  // Jeton OAuth2 expiré : 401 avec l'erreur normalisée (RFC 6750), le client en demande un nouveau.
  if (expiredOAuthToken(req)) {
    res.set('WWW-Authenticate', 'Bearer error="invalid_token", error_description="Jeton OAuth2 expiré"')
    return res.status(401).json({ ...body, error: 'Jeton OAuth2 expiré : demandez-en un nouveau (POST /oauth/token).' })
  }
  return res.status(401).json(body)
}
function requireAuth(req, res) {
  const auth = authenticate(req)
  if (!auth) {
    rejectUnauthenticated(req, res)
    return null
  }
  return auth.userId
}

function agentAccountFor(userId) {
  const agent = db.prepare('SELECT * FROM agents WHERE user_id = ?').get(userId)
  return agent ? agent.account_id : 'ACC001'
}

// ------------------------------------------------------------
// Soldes — un virement débite le compte source et crédite le compte
// destinataire (s'il est dans cette banque : un virement international vers
// un IBAN externe ne crédite rien ici). PATCH/PUT ajustent la différence,
// DELETE annule le virement (remboursement). Tout se fait sans `await`
// entre la lecture et l'écriture : node:sqlite est synchrone, donc chaque
// opération est atomique même avec beaucoup de requêtes simultanées.
// ------------------------------------------------------------
const findAccount = (id) => db.prepare('SELECT * FROM accounts WHERE id = ?').get(id)
const addToBalance = (id, delta) => db.prepare('UPDATE accounts SET balance = balance + ? WHERE id = ?').run(delta, id)
const INSUFFICIENT_FUNDS = (account, balance, amount) =>
  `Solde insuffisant sur ${account} : ${balance.toFixed(2)} MAD disponibles, ${Number(amount).toFixed(2)} MAD demandés.`

/** Exécute fn dans une transaction SQL ; annule tout si fn renvoie une erreur ({ status, error }) ou lève. */
function inTransaction(fn) {
  db.exec('BEGIN')
  try {
    const result = fn()
    db.exec(result && result.error ? 'ROLLBACK' : 'COMMIT')
    return result
  } catch (err) {
    db.exec('ROLLBACK')
    throw err
  }
}

/** Retire l'effet d'un virement sur les soldes (source remboursée, destinataire débité). */
function reverseTransfer(transfer) {
  addToBalance(transfer.source_account, transfer.amount)
  if (findAccount(transfer.destination_account)) addToBalance(transfer.destination_account, -transfer.amount)
}

/** Applique un virement aux soldes ; { status, error } si le solde de la source ne suffit pas. */
function applyTransfer(source, destination, amount) {
  const account = findAccount(source)
  if (account.balance < amount) return { status: 422, error: INSUFFICIENT_FUNDS(source, account.balance, amount) }
  addToBalance(source, -amount)
  if (findAccount(destination)) addToBalance(destination, amount)
  return null
}

// ============================================================
// Protection CSRF simulée (CSRF_MODE, voir config.js) — désactivée par défaut.
//   GET /api/csrf : donne le jeton (en-tête X-CSRF-Token et JSON {"token"} ; cookie XSRF-TOKEN en double-submit).
//   Écritures /api/* (POST, PUT, PATCH, DELETE), sauf connexion et remises à zéro : jeton exigé, sinon 403.
// Un appelant non authentifié passe : la route répond 401 d'abord (reconnexion avant le jeton CSRF).
// Jetons en mémoire, expiration 10 min, nombre plafonné (aucune croissance sous charge).
// ============================================================
const CSRF_TTL_MS = 10 * 60 * 1000
const CSRF_EXEMPT = new Set(['/api/auth/login', '/api/reset', '/api/admin/reset'])
const CSRF_WRITES = new Set(['POST', 'PUT', 'PATCH', 'DELETE'])
const csrfSessions = new Map() // cookie CSRF_SESSION (mode session) ou identifiants (mode login) -> { token, uses, expiresAt }

/** Clé du jeton de l'appelant : son cookie de session, ou ses identifiants (jamais journalisés) ou sa session BANK_SESSION. */
function csrfKey(req) {
  if (csrfConfig.mode === 'session') return readCookie(req, 'CSRF_SESSION')
  const credential = req.headers['authorization'] || req.headers['x-api-key'] || (bankSessionOf(req) && readCookie(req, SESSION_COOKIE))
  return credential ? `auth:${createHash('sha256').update(String(credential)).digest('hex')}` : null
}

app.get('/api/csrf', (req, res) => {
  if (csrfConfig.mode === 'off') {
    return res.status(404).json({ success: false, error: 'Protection CSRF désactivée : démarrer le serveur avec CSRF_MODE.' })
  }
  if (csrfConfig.mode === 'double-submit') {
    const token = randomBytes(16).toString('hex')
    res.cookie('XSRF-TOKEN', token, { path: '/', sameSite: 'lax', maxAge: CSRF_TTL_MS })
    return res.status(200).json({ success: true, token })
  }
  let key = csrfKey(req)
  if (csrfConfig.mode === 'login' && (!key || !authenticate(req))) {
    return res.status(401).json({ success: false, error: `Jeton CSRF lié à la connexion : ${AUTH_REQUIRED_ERROR}` })
  }
  const existing = key && csrfSessions.get(key)
  let entry = existing && existing.expiresAt > Date.now() && (!csrfConfig.maxUses || existing.uses < csrfConfig.maxUses) ? existing : null
  if (!entry) {
    if (csrfConfig.mode === 'session' && !existing) {
      key = randomBytes(16).toString('hex')
      res.cookie('CSRF_SESSION', key, { path: '/', httpOnly: true, sameSite: 'lax', maxAge: CSRF_TTL_MS })
    }
    entry = { token: randomBytes(16).toString('hex'), uses: 0, expiresAt: Date.now() + CSRF_TTL_MS }
    demoRemember(csrfSessions, key, entry)
  }
  res.set('X-CSRF-Token', entry.token)
  res.status(200).json({ success: true, token: entry.token })
})

app.use((req, res, next) => {
  if (csrfConfig.mode === 'off' || !CSRF_WRITES.has(req.method) || !req.path.startsWith('/api/') || CSRF_EXEMPT.has(req.path)) return next()
  if (!authenticate(req)) return next()
  if (csrfConfig.mode === 'double-submit') {
    const cookie = readCookie(req, 'XSRF-TOKEN')
    if (cookie && cookie === req.headers['x-xsrf-token']) return next()
    return res.status(403).json({ success: false, error: 'Jeton CSRF absent ou invalide : en-tête X-XSRF-TOKEN égal au cookie XSRF-TOKEN attendu.' })
  }
  const key = csrfKey(req)
  const entry = key && csrfSessions.get(key)
  const received = req.headers['x-csrf-token']
  if (!entry || entry.expiresAt <= Date.now() || !received || received !== entry.token) {
    return res.status(403).json({ success: false, error: 'Jeton CSRF absent ou invalide : en-tête X-CSRF-Token attendu (GET /api/csrf).' })
  }
  if (csrfConfig.maxUses && entry.uses >= csrfConfig.maxUses) {
    return res.status(403).json({ success: false, error: `Jeton CSRF expiré après ${csrfConfig.maxUses} utilisation(s) : en demander un nouveau (GET /api/csrf).` })
  }
  entry.uses += 1
  next()
})

// ============================================================
// Connexion par cookie de session — mode Session de LoadPilot (chaque utilisateur virtuel a sa session).
//   GET  /session/login    page de connexion (formulaire HTML) ; cible des redirections (SESSION_EXPIRED=redirect).
//   POST /session/login    identifiants en formulaire (username, password) ou en JSON :
//                            formulaire : 302 vers /session/home (réussite) ou /session/login?error (refus) ;
//                            JSON       : 200 {success, user} ou 401.
//                          Réussite : cookie BANK_SESSION (HttpOnly), valable SESSION_TTL_SECONDS depuis la connexion.
//                          CSRF_LOGIN : jeton X-CSRF-Token exigé (GET /api/csrf, CSRF_MODE=session), puis changé.
//   GET  /session/home     page d'accueil d'un agent connecté (sinon 401 ou redirection, comme les routes /api/*).
//   POST /session/logout   fin de la session : 302 vers /session/login?logout (formulaire) ou 200 (JSON).
// Le cookie BANK_SESSION est accepté par toutes les routes protégées (/api/*, /demo/*), comme les autres modes.
// Sessions en mémoire, nombre plafonné ; oubliées par /api/reset et /api/admin/reset.
// ============================================================
const SESSION_COOKIE = 'BANK_SESSION'
const LOGIN_PAGE = '/session/login'
const bankSessions = new Map() // id de session -> { userId, expiresAt }

const wantsJson = (req) => req.is('application/json') === 'application/json'

app.get('/session/login', (req, res) => {
  const notice = 'error' in req.query ? '<p role="alert">Identifiants invalides.</p>'
    : 'logout' in req.query ? '<p>Vous êtes déconnecté.</p>' : ''
  res.status(200).type('html').send(`<!doctype html>
<html lang="fr">
<head><meta charset="utf-8"><title>Connexion — Banking Test API</title></head>
<body>
  <h1>Connexion agent</h1>
  ${notice}
  <form method="post" action="/session/login">
    <label>Utilisateur <input type="text" name="username"></label>
    <label>Mot de passe <input type="password" name="password"></label>
    <button type="submit">Se connecter</button>
  </form>
</body>
</html>`)
})

app.post('/session/login', express.urlencoded({ extended: false }), async (req, res) => {
  await simulateLatency(req)
  const json = wantsJson(req)
  // Connexion protégée par CSRF : jeton de la session anonyme (cookie CSRF_SESSION), oublié ensuite.
  if (sessionConfig.csrfLogin) {
    const key = readCookie(req, 'CSRF_SESSION')
    const entry = key && csrfSessions.get(key)
    const received = req.headers['x-csrf-token']
    if (!entry || entry.expiresAt <= Date.now() || !received || received !== entry.token) {
      return res.status(403).json({ success: false, error: 'Connexion refusée : jeton CSRF absent ou invalide (en-tête X-CSRF-Token, GET /api/csrf).' })
    }
    csrfSessions.delete(key)
  }
  const { username, password } = req.body || {}
  const user = username && db.prepare('SELECT * FROM users WHERE username = ?').get(String(username))
  if (!user || user.password !== password) {
    return json
      ? res.status(401).json({ success: false, error: 'Identifiants invalides.' })
      : res.redirect(302, `${LOGIN_PAGE}?error`)
  }
  const id = demoId()
  demoRemember(bankSessions, id, { userId: user.id, expiresAt: Date.now() + sessionConfig.ttlSeconds * 1000 })
  res.cookie(SESSION_COOKIE, id, { path: '/', httpOnly: true, sameSite: 'lax', maxAge: sessionConfig.ttlSeconds * 1000 })
  return json
    ? res.status(200).json({ success: true, user: { id: user.id, role: user.role } })
    : res.redirect(302, '/session/home')
})

app.get('/session/home', (req, res) => {
  const userId = requireAuth(req, res)
  if (!userId) return
  res.status(200).type('html').send(`<!doctype html>
<html lang="fr"><head><meta charset="utf-8"><title>Accueil — Banking Test API</title></head>
<body><h1>Bienvenue, agent ${escapeHtml(userId)}</h1><p>Compte géré : ${escapeHtml(agentAccountFor(userId))}</p></body></html>`)
})

app.post('/session/logout', (req, res) => {
  const id = readCookie(req, SESSION_COOKIE)
  if (id) bankSessions.delete(id)
  res.clearCookie(SESSION_COOKIE, { path: '/' })
  return wantsJson(req) ? res.status(200).json({ success: true }) : res.redirect(302, `${LOGIN_PAGE}?logout`)
})

// ============================================================
// GET /health
// ============================================================
app.get('/health', (_req, res) => {
  res.status(200).json({ status: 'ok' })
})

// ============================================================
// GET /metrics — métriques Prometheus du PROCESSUS Node (prom-client,
// métriques par défaut : process_cpu_seconds_total, process_resident_memory_bytes,
// tas, boucle d'événements...). Lu par LoadPilot pendant une exécution
// (monitoring de l'application « Banking ») pour tracer le CPU et la RAM de
// ce serveur. Sans latence simulée, sans authentification, sans erreur aléatoire.
// ============================================================
promClient.collectDefaultMetrics()
app.get('/metrics', async (_req, res) => {
  res.set('Content-Type', promClient.register.contentType)
  res.end(await promClient.register.metrics())
})

// ============================================================
// GET / — le test de connectivité LoadPilot envoie un GET sur l'URL de
// base de l'Application (http://localhost:8888) : sans cette route, Express
// répond 404 et l'Application passe en FAILED ("Échec").
// ============================================================
app.get('/', (_req, res) => {
  res.status(200).json({ status: 'ok', service: 'banking-test-api' })
})

// ============================================================
// GET /api/auth/verify — endpoint protégé de vérification des identifiants
// (test de connectivité LoadPilot pour Bearer, Clé API et Basic).
// Déterministe : ni latence simulée ni erreur aléatoire. 401 sans
// identifiants ou avec des identifiants faux.
// ============================================================
app.get('/api/auth/verify', (req, res) => {
  const auth = authenticate(req)
  if (!auth) {
    return rejectUnauthenticated(req, res, { authenticated: false, error: AUTH_REQUIRED_ERROR })
  }
  res.status(200).json({ authenticated: true, method: auth.method })
})

// ============================================================
// POST /api/auth/login
// ============================================================
app.post('/api/auth/login', async (req, res) => {
  await simulateLatency(req)
  const { username, password } = req.body || {}
  if (!username || !password) {
    return res.status(400).json({ success: false, error: 'username et password sont requis.' })
  }
  const user = db.prepare('SELECT * FROM users WHERE username = ?').get(username)
  if (!user || user.password !== password) {
    return res.status(401).json({ success: false, error: 'Identifiants invalides.' })
  }
  const token = `TOKEN-${Math.random().toString(36).slice(2)}${Date.now().toString(36)}`
  tokens.set(token, user.id)
  res.status(200).json({ success: true, token, user: { id: user.id, role: user.role } })
})

// ============================================================
// POST /oauth/token — point de jeton OAuth2 simulé, flux Client Credentials
// (RFC 6749, 4.4). Corps en formulaire : grant_type=client_credentials,
// scope facultatif. Client authentifié par l'en-tête Basic
// (client_secret_basic) ou par client_id / client_secret dans le corps
// (client_secret_post). Erreurs au format OAuth2 : { error, error_description }.
// Le jeton est accepté en Bearer par toutes les routes protégées, puis refusé
// en 401 (WWW-Authenticate: Bearer error="invalid_token") après expires_in.
// ============================================================
function oauthError(res, status, error, description) {
  return res.status(status).json({ error, error_description: description })
}

/** Identifiants du client dans l'en-tête Basic (encodés comme un formulaire, RFC 6749 2.3.1) ; null sans en-tête Basic. */
function basicClientCredentials(req) {
  const match = (req.headers['authorization'] || '').match(/^Basic\s+(.+)$/i)
  if (!match) return null
  const decoded = Buffer.from(match[1], 'base64').toString('utf8')
  const separator = decoded.indexOf(':')
  if (separator < 0) return { id: '', secret: '' }
  const formDecode = (value) => {
    try {
      return decodeURIComponent(value.replace(/\+/g, ' '))
    } catch {
      return value
    }
  }
  return { id: formDecode(decoded.slice(0, separator)), secret: formDecode(decoded.slice(separator + 1)) }
}

app.post('/oauth/token', express.urlencoded({ extended: false }), async (req, res) => {
  await simulateLatency(req)
  res.set('Cache-Control', 'no-store')
  res.set('Pragma', 'no-cache')
  const body = req.body || {}
  const basic = basicClientCredentials(req)
  if (basic && (body.client_id !== undefined || body.client_secret !== undefined)) {
    return oauthError(res, 400, 'invalid_request', 'Une seule méthode d\'authentification du client : en-tête Basic ou corps.')
  }
  const client = basic ?? (body.client_id !== undefined ? { id: String(body.client_id), secret: String(body.client_secret ?? '') } : null)
  if (!client || client.id !== oauthConfig.clientId || client.secret !== oauthConfig.clientSecret) {
    if (basic) res.set('WWW-Authenticate', 'Basic realm="banking-test-api"')
    return oauthError(res, 401, 'invalid_client', client ? 'Client inconnu ou secret incorrect.' : 'Authentification du client absente.')
  }
  if (!body.grant_type) return oauthError(res, 400, 'invalid_request', 'Paramètre grant_type manquant.')
  if (body.grant_type !== 'client_credentials') {
    return oauthError(res, 400, 'unsupported_grant_type', `Flux ${body.grant_type} non pris en charge : client_credentials attendu.`)
  }
  const requested = String(body.scope ?? '').trim().split(/\s+/).filter(Boolean)
  const unknown = requested.filter((scope) => !OAUTH_SCOPES.includes(scope))
  if (unknown.length) {
    return oauthError(res, 400, 'invalid_scope', `Portée inconnue : ${unknown.join(' ')} (acceptées : ${OAUTH_SCOPES.join(' ')}).`)
  }
  const scope = (requested.length ? requested : OAUTH_SCOPES).join(' ')
  const accessToken = `OAUTH-${randomBytes(18).toString('base64url')}`
  oauthTokens.set(accessToken, { userId: OAUTH_CLIENT_USER, expiresAt: Date.now() + oauthConfig.tokenTtlSeconds * 1000 })
  res.status(200).json({ access_token: accessToken, token_type: 'Bearer', expires_in: oauthConfig.tokenTtlSeconds, scope })
})

// Erreurs aléatoires sur les lectures (ERROR_RATE_READS, désactivé par défaut) : comptées dans
// banking_simulated_read_errors_total, métrique déclarée seulement quand l'option est active.
const simulatedReadErrors = errorSimulationConfig.reads
  ? new promClient.Counter({
    name: 'banking_simulated_read_errors_total',
    help: 'Erreurs aléatoires envoyées sur les lectures (ERROR_RATE_READS)',
    labelNames: ['route', 'status'],
  })
  : null
const simulateReadError = createReadErrorSimulator(errorSimulationConfig, {
  onError: (route, status) => simulatedReadErrors.inc({ route, status: String(status) }),
})

// ============================================================
// GET /api/account/balance
// ============================================================
app.get('/api/account/balance', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  if (simulateReadError(req, res)) return
  const accountId = agentAccountFor(userId)
  const account = db.prepare('SELECT * FROM accounts WHERE id = ?').get(accountId)
  if (!account) {
    return res.status(404).json({ success: false, error: 'Compte introuvable.' })
  }
  res.status(200).json({
    success: true,
    account: account.id,
    balance: account.balance,
    currency: account.currency,
    commission: account.commission,
  })
})

// ============================================================
// GET /api/agent/history
// ============================================================
app.get('/api/agent/history', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  if (simulateReadError(req, res)) return
  const accountId = agentAccountFor(userId)
  const rows = db.prepare('SELECT * FROM transactions WHERE account_id = ? ORDER BY date DESC').all(accountId)
  res.status(200).json({
    success: true,
    transactions: rows.map((r) => ({
      id: r.id,
      type: r.type,
      amount: r.amount,
      currency: r.currency,
      status: r.status,
      date: r.date,
    })),
  })
})

// ============================================================
// POST /api/transfers/international | /api/transfers/national
// ============================================================
function makeTransferHandler(kind) {
  return async (req, res) => {
    await simulateLatency(req)
    const userId = requireAuth(req, res)
    if (!userId) return

    const body = req.body || {}
    const { sourceAccount, destinationAccount, amount } = body
    if (!sourceAccount || !destinationAccount || !(Number(amount) > 0)) {
      return res.status(400).json({ success: false, error: 'sourceAccount, destinationAccount et amount (positif) sont requis.' })
    }
    // Déclencheurs déterministes (démo/tests reproductibles), en plus de la
    // simulation aléatoire ci-dessous.
    if (destinationAccount === 'NOTFOUND') {
      return res.status(404).json({ success: false, error: 'Compte destinataire introuvable.' })
    }
    if (destinationAccount === 'LOCKED') {
      return res.status(409).json({ success: false, error: 'Compte destinataire verrouillé.' })
    }
    if (destinationAccount === 'ERROR500') {
      return res.status(500).json({ success: false, error: 'Erreur interne simulée.' })
    }

    const rolled = rollSimulatedOutcome()
    if (rolled === 409) {
      return res.status(409).json({ success: false, error: 'Opération en conflit (simulation).' })
    }
    if (rolled === 500) {
      return res.status(500).json({ success: false, error: 'Erreur interne simulée.' })
    }

    // Écriture SQL protégée : une erreur ici (ex. contrainte UNIQUE) ne doit
    // jamais devenir une exception non gérée dans ce handler async — sans
    // ce try/catch, une erreur synchrone de node:sqlite se transforme en
    // rejet de promesse non intercepté par Express, et Node tue le
    // processus entier (c'est exactement ce qui faisait tomber le port 8000).
    // Règles métier : comptes existants (destinataire dans cette banque pour un virement
    // national), solde suffisant — le virement débite la source et crédite le destinataire.
    if (!findAccount(sourceAccount)) {
      return res.status(404).json({ success: false, error: 'Compte source introuvable.' })
    }
    if (kind === 'national' && !findAccount(destinationAccount)) {
      return res.status(404).json({ success: false, error: 'Compte destinataire introuvable.' })
    }
    if (sourceAccount === destinationAccount) {
      return res.status(400).json({ success: false, error: 'Le compte destinataire doit être différent du compte source.' })
    }

    let id
    try {
      const refused = inTransaction(() => {
        const problem = applyTransfer(sourceAccount, destinationAccount, Number(amount))
        if (problem) return problem
        id = nextId('transfer')
        const createdAt = new Date().toISOString()
        db.prepare(
          `INSERT INTO transfers (id, source_account, destination_account, destination_country, amount, currency, kind, status, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`
        ).run(id, sourceAccount, destinationAccount, body.destinationCountry ?? null, Number(amount), body.currency ?? null, kind, 'completed', createdAt)
        db.prepare(
          `INSERT INTO transactions (id, account_id, type, amount, currency, status, date) VALUES (?, ?, ?, ?, ?, ?, ?)`
        ).run(nextId('transaction'), sourceAccount, 'transfer', Number(amount), body.currency ?? 'MAD', 'completed', createdAt.slice(0, 10))
        return null
      })
      if (refused) return res.status(refused.status).json({ success: false, error: refused.error })
    } catch (err) {
      console.error(`[transfers/${kind}] Erreur SQL :`, err.message)
      return res.status(500).json({ success: false, error: "Erreur interne lors de l'enregistrement du transfert." })
    }

    res.status(201).json({
      success: true,
      transferId: id,
      kind,
      sourceAccount,
      destinationAccount,
      amount: Number(amount),
      status: 'completed',
    })
  }
}
app.post('/api/transfers/international', makeTransferHandler('international'))
app.post('/api/transfers/national', makeTransferHandler('national'))

function serializeTransfer(row) {
  return {
    transferId: row.id,
    kind: row.kind,
    sourceAccount: row.source_account,
    destinationAccount: row.destination_account,
    destinationCountry: row.destination_country,
    amount: row.amount,
    currency: row.currency,
    status: row.status,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  }
}

/** Modifie un virement et ses effets sur les soldes ; { status, error } si le solde ne suffit plus (rien n'est modifié). */
function updateTransfer(existing, destinationAccount, amount, currency, destinationCountry) {
  return inTransaction(() => {
    reverseTransfer(existing)
    const problem = applyTransfer(existing.source_account, destinationAccount, amount)
    if (problem) return problem
    db.prepare(
      `UPDATE transfers SET destination_account = ?, amount = ?, currency = ?, destination_country = ?, updated_at = ? WHERE id = ?`
    ).run(destinationAccount, amount, currency, destinationCountry, new Date().toISOString(), existing.id)
    return null
  })
}

// ============================================================
// PUT /api/transfers/:id — remplacement complet d'un transfert existant
// ============================================================
app.put('/api/transfers/:id', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return

  const existing = db.prepare('SELECT * FROM transfers WHERE id = ?').get(req.params.id)
  if (!existing) {
    return res.status(404).json({ success: false, error: 'Transfert introuvable.' })
  }
  const { destinationAccount, amount, currency, destinationCountry } = req.body || {}
  if (!destinationAccount || !(Number(amount) > 0)) {
    return res.status(400).json({ success: false, error: 'destinationAccount et amount (positif) sont requis.' })
  }
  if (existing.kind === 'national' && !findAccount(destinationAccount)) {
    return res.status(404).json({ success: false, error: 'Compte destinataire introuvable.' })
  }
  const refused = updateTransfer(existing, destinationAccount, Number(amount), currency ?? null, destinationCountry ?? null)
  if (refused) return res.status(refused.status).json({ success: false, error: refused.error })

  const updated = db.prepare('SELECT * FROM transfers WHERE id = ?').get(req.params.id)
  res.status(200).json({ success: true, ...serializeTransfer(updated) })
})

// ============================================================
// PATCH /api/transfers/:id — mise à jour partielle d'un transfert existant
// ============================================================
app.patch('/api/transfers/:id', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return

  const existing = db.prepare('SELECT * FROM transfers WHERE id = ?').get(req.params.id)
  if (!existing) {
    return res.status(404).json({ success: false, error: 'Transfert introuvable.' })
  }
  const body = req.body || {}
  const amount = body.amount !== undefined ? Number(body.amount) : existing.amount
  if (!(amount > 0)) {
    return res.status(400).json({ success: false, error: 'amount doit être positif.' })
  }
  const destinationAccount = body.destinationAccount ?? existing.destination_account
  const currency = body.currency ?? existing.currency
  const destinationCountry = body.destinationCountry ?? existing.destination_country
  if (existing.kind === 'national' && !findAccount(destinationAccount)) {
    return res.status(404).json({ success: false, error: 'Compte destinataire introuvable.' })
  }
  const refused = updateTransfer(existing, destinationAccount, amount, currency, destinationCountry)
  if (refused) return res.status(refused.status).json({ success: false, error: refused.error })

  const updated = db.prepare('SELECT * FROM transfers WHERE id = ?').get(req.params.id)
  res.status(200).json({ success: true, ...serializeTransfer(updated) })
})

// ============================================================
// DELETE /api/transfers/:id
// ============================================================
app.delete('/api/transfers/:id', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return

  const existing = db.prepare('SELECT * FROM transfers WHERE id = ?').get(req.params.id)
  if (!existing) {
    return res.status(404).json({ success: false, error: 'Transfert introuvable.' })
  }
  // Annulation : la source est remboursée et le destinataire débité du montant.
  inTransaction(() => {
    reverseTransfer(existing)
    db.prepare('DELETE FROM transfers WHERE id = ?').run(req.params.id)
    return null
  })
  res.status(200).json({ success: true, transferId: req.params.id, status: 'deleted' })
})

// ============================================================
// POST /api/bills/pay
// ============================================================
app.post('/api/bills/pay', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return

  const { clientId, billNumber, amount } = req.body || {}
  if (!clientId || !billNumber || !(Number(amount) > 0)) {
    return res.status(400).json({ success: false, error: 'clientId, billNumber et amount (positif) sont requis.' })
  }
  if (billNumber === 'NOTFOUND') {
    return res.status(404).json({ success: false, error: 'Facture introuvable.' })
  }

  const rolled = rollSimulatedOutcome()
  if (rolled === 409) {
    return res.status(409).json({ success: false, error: 'Facture déjà payée (simulation).' })
  }
  if (rolled === 500) {
    return res.status(500).json({ success: false, error: 'Erreur interne simulée.' })
  }

  // Règles métier : la facture existe, appartient à ce client, n'est pas déjà payée
  // (sinon 409) et le montant payé est exactement celui de la facture.
  const invoice = db.prepare('SELECT * FROM invoices WHERE bill_number = ?').get(billNumber)
  if (!invoice || invoice.client_id !== clientId) {
    return res.status(404).json({ success: false, error: `Facture ${billNumber} introuvable pour le client ${clientId}.` })
  }
  if (invoice.status === 'paid') {
    return res.status(409).json({ success: false, error: `Facture ${billNumber} déjà payée le ${invoice.paid_at}.` })
  }
  if (Math.abs(invoice.amount - Number(amount)) > 0.001) {
    return res.status(400).json({ success: false, error: `Montant différent de la facture : ${invoice.amount.toFixed(2)} MAD attendus.` })
  }

  const id = nextId('bill')
  const paidAt = new Date().toISOString()
  inTransaction(() => {
    db.prepare(`UPDATE invoices SET status = 'paid', paid_at = ? WHERE bill_number = ?`).run(paidAt, billNumber)
    db.prepare(
      `INSERT INTO bills (id, client_id, bill_number, amount, status, paid_at) VALUES (?, ?, ?, ?, ?, ?)`
    ).run(id, clientId, billNumber, Number(amount), 'paid', paidAt)
    return null
  })

  res.status(201).json({ success: true, paymentId: id, clientId, billNumber, amount: Number(amount), status: 'paid' })
})

// ============================================================
// POST /api/deposits
// ============================================================
app.post('/api/deposits', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return

  const { account, amount } = req.body || {}
  if (!account || !(Number(amount) > 0)) {
    return res.status(400).json({ success: false, error: 'account et amount (positif) sont requis.' })
  }

  const rolled = rollSimulatedOutcome()
  if (rolled === 409) {
    return res.status(409).json({ success: false, error: 'Versement en conflit (simulation).' })
  }
  if (rolled === 500) {
    return res.status(500).json({ success: false, error: 'Erreur interne simulée.' })
  }

  if (!findAccount(account)) {
    return res.status(404).json({ success: false, error: 'Compte introuvable.' })
  }

  const id = nextId('deposit')
  const createdAt = new Date().toISOString()
  inTransaction(() => {
    db.prepare(
      `INSERT INTO deposits (id, account_id, amount, status, created_at) VALUES (?, ?, ?, ?, ?)`
    ).run(id, account, Number(amount), 'completed', createdAt)
    addToBalance(account, Number(amount))
    db.prepare(
      `INSERT INTO transactions (id, account_id, type, amount, currency, status, date) VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).run(nextId('transaction'), account, 'deposit', Number(amount), 'MAD', 'completed', createdAt.slice(0, 10))
    return null
  })

  res.status(201).json({ success: true, depositId: id, account, amount: Number(amount), status: 'completed' })
})

// ============================================================
// /demo/* — démonstration des 3 types de capture de LoadPilot, enchaînés :
//   1. GET  /demo/accounts                 JSON          -> capture $.data.accounts[0].id
//   2. GET  /demo/accounts/:id/session     en-tête       -> capture X-CSRF-Token (+ cookie DEMO_SESSION)
//   3. GET  /demo/transfer-form            page HTML     -> capture input[name=form_token] (value)
//   4. POST /demo/transfer-form            formulaire    -> réutilise form_token, cookie et compte
// Chaque route VÉRIFIE la valeur reçue : une valeur mal capturée fait échouer l'étape suivante
// (403 / 404 avec la raison), c'est ce qui prouve le chaînage. Authentification comme les autres
// routes (Connexion auto de LoadPilot). Latence simulée, mais jamais d'erreur aléatoire (ERROR_RATE).
// Sessions et jetons en mémoire : expiration 10 min, nombre plafonné (aucune croissance sous charge).
// ============================================================
const DEMO_TTL_MS = 10 * 60 * 1000
const DEMO_MAX_ENTRIES = 100_000
const demoSessions = new Map() // id de session -> { userId, accountId, csrf, expiresAt }
const demoFormTokens = new Map() // jeton -> { sessionId, accountId, expiresAt }

const demoId = (bytes = 16) => randomBytes(bytes).toString('hex')

/** Ajoute une entrée en gardant la table bornée : expirées d'abord, puis les plus anciennes. */
function demoRemember(map, key, value) {
  if (map.size >= DEMO_MAX_ENTRIES) {
    const now = Date.now()
    for (const [k, v] of map) if (v.expiresAt <= now) map.delete(k)
    for (const k of map.keys()) {
      if (map.size < DEMO_MAX_ENTRIES) break
      map.delete(k)
    }
  }
  map.set(key, value)
}

function readCookie(req, name) {
  for (const part of (req.headers.cookie || '').split(';')) {
    const separator = part.indexOf('=')
    if (separator > 0 && part.slice(0, separator).trim() === name) return part.slice(separator + 1).trim()
  }
  return null
}

/** Session de démo valide de l'appelant (cookie DEMO_SESSION), sinon réponse 403 envoyée et null. */
function requireDemoSession(req, res, userId) {
  const sessionId = readCookie(req, 'DEMO_SESSION')
  const session = sessionId && demoSessions.get(sessionId)
  if (!session || session.expiresAt <= Date.now() || session.userId !== userId) {
    res.status(403).json({ success: false, error: 'Session de démo absente ou expirée : cookie DEMO_SESSION manquant ou invalide.' })
    return null
  }
  return { sessionId, session }
}

const escapeHtml = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))

// 1. Comptes de l'agent : le sien en premier (utilisable), un second en lecture seule.
app.get('/demo/accounts', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  const own = findAccount(agentAccountFor(userId))
  const other = db.prepare('SELECT * FROM accounts WHERE id <> ? ORDER BY id LIMIT 1').get(own.id)
  const view = (a, access) => ({ id: a.id, balance: a.balance, currency: a.currency, access })
  res.status(200).json({
    success: true,
    data: { agent: userId, accounts: [view(own, 'gestion'), ...(other ? [view(other, 'lecture')] : [])] },
  })
})

// 2. Ouverture d'une session sur un compte géré : jeton CSRF en en-tête, session en cookie.
app.get('/demo/accounts/:id/session', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  const accountId = req.params.id
  if (!findAccount(accountId)) {
    return res.status(404).json({ success: false, error: `Compte introuvable : ${accountId}.` })
  }
  if (accountId !== agentAccountFor(userId)) {
    return res.status(403).json({ success: false, error: `Compte ${accountId} en lecture seule pour cet agent : session refusée.` })
  }
  const sessionId = demoId()
  const csrf = demoId()
  demoRemember(demoSessions, sessionId, { userId, accountId, csrf, expiresAt: Date.now() + DEMO_TTL_MS })
  res.set('X-CSRF-Token', csrf)
  res.cookie('DEMO_SESSION', sessionId, { path: '/demo', httpOnly: true, sameSite: 'lax', maxAge: DEMO_TTL_MS })
  res.status(200).json({ success: true, account: accountId, message: 'Session ouverte : jeton CSRF dans l’en-tête X-CSRF-Token.' })
})

// 3. Page HTML du formulaire de virement : exige le cookie ET l'en-tête X-CSRF-Token de la session.
app.get('/demo/transfer-form', async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  const demo = requireDemoSession(req, res, userId)
  if (!demo) return
  const csrf = req.headers['x-csrf-token']
  if (!csrf || csrf !== demo.session.csrf) {
    return res.status(403).json({ success: false, error: 'Jeton CSRF absent ou invalide : en-tête X-CSRF-Token attendu (celui de l’ouverture de session).' })
  }
  const formToken = demoId()
  demoRemember(demoFormTokens, formToken, { sessionId: demo.sessionId, accountId: demo.session.accountId, expiresAt: Date.now() + DEMO_TTL_MS })
  res.status(200).type('html').send(`<!doctype html>
<html lang="fr">
<head><meta charset="utf-8"><title>Virement — démo</title></head>
<body>
  <h1>Nouveau virement</h1>
  <form id="virement" method="post" action="/demo/transfer-form">
    <input type="hidden" name="form_token" value="${formToken}">
    <label>Compte <input type="text" name="account" value="${escapeHtml(demo.session.accountId)}" readonly></label>
    <label>Montant <input type="number" name="amount" min="1"></label>
    <button type="submit">Valider</button>
  </form>
</body>
</html>`)
})

// 4. Envoi du formulaire (application/x-www-form-urlencoded) : jeton du formulaire à usage unique.
app.post('/demo/transfer-form', express.urlencoded({ extended: false }), async (req, res) => {
  await simulateLatency(req)
  const userId = requireAuth(req, res)
  if (!userId) return
  const demo = requireDemoSession(req, res, userId)
  if (!demo) return
  const { form_token: formToken, account, amount } = req.body || {}
  const issued = formToken && demoFormTokens.get(formToken)
  if (!issued || issued.expiresAt <= Date.now() || issued.sessionId !== demo.sessionId) {
    return res.status(403).json({ success: false, error: 'Jeton du formulaire absent, invalide, expiré ou déjà utilisé (champ form_token).' })
  }
  demoFormTokens.delete(formToken) // usage unique
  if (account !== issued.accountId) {
    return res.status(403).json({ success: false, error: `Compte ${account || '(absent)'} différent de celui du formulaire (${issued.accountId}).` })
  }
  const value = Number(amount)
  if (!Number.isFinite(value) || value <= 0) {
    return res.status(400).json({ success: false, error: 'Montant invalide : nombre strictement positif attendu.' })
  }
  res.status(200).json({ success: true, status: 'accepted', reference: `DEMO-${demoId(4).toUpperCase()}`, account, amount: value })
})

/** Oublie les sessions en mémoire (connexions sauf le jeton fixe, jetons OAuth2, cookies de session, /demo, CSRF) ; renvoie leur nombre. */
function clearSessions() {
  const cleared = tokens.size - 1 + oauthTokens.size + bankSessions.size + demoSessions.size + demoFormTokens.size + csrfSessions.size
  for (const token of tokens.keys()) if (token !== STATIC_TOKEN) tokens.delete(token)
  oauthTokens.clear()
  bankSessions.clear()
  demoSessions.clear()
  demoFormTokens.clear()
  csrfSessions.clear()
  return cleared
}

// ============================================================
// POST /api/reset — réinitialise toutes les données de test fictives à leur
// état de départ et oublie les sessions en mémoire (aucune authentification
// requise : c'est un utilitaire de test, pas une opération bancaire). Le jeton
// statique TEST-TOKEN-123 reste valide. Renvoie le contenu de la base obtenue.
// ============================================================
app.post('/api/reset', (_req, res) => {
  resetDatabase()
  const sessionsCleared = clearSessions()
  res.status(200).json({ success: true, message: 'Données de test réinitialisées.', summary: dataSummary(), sessionsCleared })
})

// ============================================================
// POST /api/admin/reset — remise à zéro entre deux exécutions de charge :
// vide les virements, paiements, dépôts et mouvements créés par les tests,
// restaure les soldes et les factures impayées, et oublie les sessions en
// mémoire. Utilisateurs, agents et clients ne sont pas touchés.
//
// Protégée, pour ne jamais être appelée par erreur (un scénario LoadPilot ne
// l'atteint pas sans la clé) :
//   - désactivée tant que la variable ADMIN_RESET_KEY n'est pas définie ;
//   - refusée si NODE_ENV=production, même avec la clé ;
//   - en-tête X-Admin-Key égal à ADMIN_RESET_KEY obligatoire (401 sinon).
// La clé n'est jamais journalisée.
// ============================================================
const ADMIN_RESET_KEY = (process.env.ADMIN_RESET_KEY || '').trim()
const IS_PRODUCTION = process.env.NODE_ENV === 'production'

/** Comparaison en temps constant (empreintes de même longueur, quelle que soit la clé reçue). */
function isAdminKey(received) {
  const digest = (value) => createHash('sha256').update(String(value)).digest()
  return timingSafeEqual(digest(received), digest(ADMIN_RESET_KEY))
}

app.post('/api/admin/reset', (req, res) => {
  if (IS_PRODUCTION) {
    return res.status(403).json({ success: false, error: 'Remise à zéro interdite en production (NODE_ENV=production).' })
  }
  if (!ADMIN_RESET_KEY) {
    return res.status(403).json({ success: false, error: 'Remise à zéro désactivée : définir ADMIN_RESET_KEY au démarrage du serveur.' })
  }
  const received = req.headers['x-admin-key']
  if (!received || !isAdminKey(received)) {
    return res.status(401).json({ success: false, error: 'En-tête X-Admin-Key absent ou incorrect.' })
  }
  const started = Date.now()
  const { tablesCleared, tablesRestored, deletedRows } = resetTestData()
  const sessionsCleared = clearSessions()
  res.status(200).json({
    status: 'reset_ok',
    tables_cleared: tablesCleared,
    tables_restored: tablesRestored,
    deleted_rows: deletedRows,
    sessions_cleared: sessionsCleared,
    duration_ms: Date.now() - started,
  })
})

// Port 6000 est délibérément évité : Chrome/Chromium le bloque en dur comme
// "unsafe port" (ancien port X11) et refuse même d'ouvrir la connexion
// (net::ERR_UNSAFE_PORT) — vérifié en conditions réelles : curl fonctionne
// très bien sur 6000, mais AUCUNE requête navigateur ne peut jamais
// l'atteindre. Comme PERFTEST exécute ses fetch() depuis le navigateur,
// ce port aurait rendu tout le Banking Test API inutilisable depuis
// PERFTEST, quel que soit le code écrit ici.
const PORT = process.env.PORT || 8888
app.listen(PORT, () => {
  console.log(`Banking Test API prêt sur http://localhost:${PORT}`)
  const pct = (v) => `${Math.round(v * 1000) / 10} %`
  console.log(`Erreurs aléatoires : ${pct(errorSimulationConfig.conflict409Probability)} de 409, `
    + `${pct(errorSimulationConfig.serverError500Probability)} de 500 (réglable avec ERROR_RATE)`
    + (errorSimulationConfig.reads ? `, aussi sur les lectures ${READ_ERROR_ROUTES.join(' et ')} (ERROR_RATE_READS)` : ''))
  console.log(describeCapacity(capacityConfig))
  console.log(csrfConfig.mode === 'off'
    ? 'Protection CSRF : désactivée (CSRF_MODE non défini)'
    : `Protection CSRF : mode ${csrfConfig.mode}, jeton par GET /api/csrf`
      + (csrfConfig.maxUses ? `, refusé après ${csrfConfig.maxUses} écriture(s) (CSRF_MAX_USES)` : ''))
  console.log(`Sessions (POST /session/login) : ${sessionConfig.ttlSeconds} s depuis la connexion (SESSION_TTL_SECONDS), `
    + `session expirée → ${sessionConfig.expired === 'redirect' ? 'redirection vers /session/login' : '401'} (SESSION_EXPIRED)`
    + (sessionConfig.csrfLogin ? ', connexion protégée par CSRF (CSRF_LOGIN)' : ''))
  console.log(`OAuth2 Client Credentials (POST /oauth/token) : client ${oauthConfig.clientId} (OAUTH_CLIENT_ID), `
    + `jetons valables ${oauthConfig.tokenTtlSeconds} s (OAUTH_TOKEN_TTL_SECONDS)`)
  if (sessionConfig.csrfLogin && csrfConfig.mode !== 'session') {
    console.warn('[config] CSRF_LOGIN suppose CSRF_MODE=session (jeton de la session anonyme) : toute connexion par session sera refusée.')
  }
  const resetState = IS_PRODUCTION ? 'interdite (NODE_ENV=production)'
    : ADMIN_RESET_KEY ? 'activée (en-tête X-Admin-Key)' : 'désactivée (ADMIN_RESET_KEY non définie)'
  console.log(`Remise à zéro POST /api/admin/reset : ${resetState}`)
})
