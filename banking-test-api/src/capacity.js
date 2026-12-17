// ============================================================
// Capacité simulée (voir buildCapacityConfig dans config.js) : ce que fait
// l'API quand elle reçoit plus qu'elle ne tient. Quatre modèles, pour
// vérifier que LoadPilot retrouve une limite sans la connaître :
//   delay      ralentit, puis 503 au-delà du double (historique) ;
//   errors     500 immédiate pour les requêtes en trop ;
//   ratelimit  429 immédiate (Retry-After: 1) pour les requêtes en trop ;
//   queue      traitements simultanés limités, file d'attente bornée, 503
//              quand elle est pleine : le débit plafonne réellement.
// ============================================================

import { overloadOutcome } from './config.js'

/** Routes jamais limitées : santé, métriques, remises à zéro. */
export const CAPACITY_EXEMPT = new Set(['/health', '/metrics', '/api/admin/reset', '/api/reset'])

/** Horodatages (ms) de la dernière seconde glissante. */
export class SlidingSecond {
  constructor() {
    this.times = []
  }

  /** Nombre d'horodatages dans ]now - 1000, now]. */
  count(now) {
    while (this.times.length && this.times[0] <= now - 1000) this.times.shift()
    return this.times.length
  }

  add(now) {
    this.times.push(now)
  }
}

/**
 * Modèles errors et ratelimit : la requête passe si moins de "capacityRps" requêtes ont été acceptées dans la dernière
 * seconde, sinon elle est refusée tout de suite. Le débit des requêtes acceptées plafonne ainsi à la capacité.
 */
export function rejectsExcess(acceptedLastSecond, capacityRps) {
  return acceptedLastSecond >= capacityRps
}

/**
 * Modèle queue : au plus maxConcurrency traitements simultanés ; les suivants attendent dans l'ordre d'arrivée, dans
 * une file de maxQueue places.
 */
export class ConcurrencyLimiter {
  constructor(maxConcurrency, maxQueue) {
    this.maxConcurrency = maxConcurrency
    this.maxQueue = maxQueue
    this.active = 0
    this.waiting = []
  }

  /**
   * Demande un créneau de traitement : null si tout est occupé et la file pleine ; sinon { ready, abandon }, ready
   * résolue quand le créneau est obtenu, abandon() retire une demande encore en attente (client parti).
   */
  acquire() {
    if (this.active < this.maxConcurrency) {
      this.active++
      return { ready: Promise.resolve(), abandon: () => {} }
    }
    if (this.waiting.length >= this.maxQueue) return null
    let resolveSlot
    const ready = new Promise((resolve) => { resolveSlot = resolve })
    this.waiting.push(resolveSlot)
    return {
      ready,
      abandon: () => {
        const index = this.waiting.indexOf(resolveSlot)
        if (index >= 0) this.waiting.splice(index, 1)
      },
    }
  }

  /** Libère un créneau obtenu : il passe à la première demande en attente. */
  release() {
    const next = this.waiting.shift()
    if (next) next()
    else this.active--
  }
}

/** Middleware Express du modèle configuré ; "now" : horloge (tests). */
export function capacityMiddleware(config, { now = Date.now } = {}) {
  const exempt = (req) => CAPACITY_EXEMPT.has(req.path)
  switch (config.model) {
    case 'delay': {
      const arrivals = new SlidingSecond()
      return async (req, res, next) => {
        if (exempt(req)) return next()
        const at = now()
        arrivals.add(at)
        const { extraMs, unavailable } = overloadOutcome(arrivals.count(at), config.capacityRps)
        if (unavailable) {
          return res.status(503).json({ success: false, error: 'Service indisponible : capacité dépassée (simulation CAPACITY_RPS).' })
        }
        if (extraMs > 0) await new Promise((resolve) => setTimeout(resolve, extraMs))
        next()
      }
    }
    case 'errors':
    case 'ratelimit': {
      const accepted = new SlidingSecond()
      return (req, res, next) => {
        if (exempt(req)) return next()
        const at = now()
        if (!rejectsExcess(accepted.count(at), config.capacityRps)) {
          accepted.add(at)
          return next()
        }
        if (config.model === 'ratelimit') {
          res.set('Retry-After', '1')
          return res.status(429).json({ success: false, error: 'Trop de requêtes : limite de débit atteinte (simulation CAPACITY_MODEL=ratelimit).' })
        }
        return res.status(500).json({ success: false, error: 'Erreur interne : ressources épuisées (simulation CAPACITY_MODEL=errors).' })
      }
    }
    case 'queue': {
      const limiter = new ConcurrencyLimiter(config.maxConcurrency, config.maxQueue)
      return (req, res, next) => {
        if (exempt(req)) return next()
        const slot = limiter.acquire()
        if (!slot) {
          return res.status(503).json({ success: false, error: 'Service indisponible : file d\'attente pleine (simulation CAPACITY_MODEL=queue).' })
        }
        let acquired = false
        let released = false
        let closed = false
        const release = () => {
          if (acquired && !released) {
            released = true
            limiter.release()
          }
        }
        res.on('finish', release)
        res.on('close', () => {
          closed = true
          if (acquired) release()
          else slot.abandon()
        })
        slot.ready.then(() => {
          acquired = true
          // Client parti pendant l'attente : créneau rendu sans traiter la requête.
          if (closed) release()
          else next()
        })
      }
    }
    default:
      return (req, res, next) => next()
  }
}

/** Ligne de la bannière de démarrage. */
export function describeCapacity(config) {
  switch (config.model) {
    case 'delay':
      return `Capacité simulée : ${config.capacityRps} req/s, puis ralentissement et 503 au-delà du double (CAPACITY_RPS)`
    case 'errors':
      return `Capacité simulée : ${config.capacityRps} req/s, puis 500 pour les requêtes en trop (CAPACITY_MODEL=errors)`
    case 'ratelimit':
      return `Capacité simulée : ${config.capacityRps} req/s, puis 429 (Retry-After: 1) pour les requêtes en trop (CAPACITY_MODEL=ratelimit)`
    case 'queue':
      return `Capacité simulée : ${config.maxConcurrency} traitement(s) simultané(s), file de ${config.maxQueue} place(s), `
        + '503 quand elle est pleine (CAPACITY_MODEL=queue)'
    default:
      return 'Capacité simulée : désactivée (CAPACITY_RPS et CAPACITY_MODEL non définis)'
  }
}
