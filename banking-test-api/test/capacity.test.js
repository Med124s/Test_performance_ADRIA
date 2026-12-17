// Capacité simulée : lecture de la configuration, décisions de chaque modèle et middleware sur un vrai serveur HTTP.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import express from 'express'
import { buildCapacityConfig, overloadOutcome, DEFAULT_MAX_QUEUE } from '../src/config.js'
import { capacityMiddleware, ConcurrencyLimiter, SlidingSecond, rejectsExcess, describeCapacity } from '../src/capacity.js'

const OFF = { model: 'off', capacityRps: 0, maxConcurrency: 0, maxQueue: 0 }

test('configuration : désactivée par défaut, CAPACITY_RPS seul garde le modèle delay', (t) => {
  t.mock.method(console, 'warn', () => {})
  assert.deepEqual(buildCapacityConfig({}), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_RPS: '0' }), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_RPS: '50' }), { model: 'delay', capacityRps: 50, maxConcurrency: 0, maxQueue: 0 })
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'ERRORS', CAPACITY_RPS: '60' }),
    { model: 'errors', capacityRps: 60, maxConcurrency: 0, maxQueue: 0 })
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'ratelimit', CAPACITY_RPS: '80' }),
    { model: 'ratelimit', capacityRps: 80, maxConcurrency: 0, maxQueue: 0 })
  assert.equal(console.warn.mock.callCount(), 0)
})

test('configuration : modèle queue, file par défaut, CAPACITY_RPS ignoré', (t) => {
  t.mock.method(console, 'warn', () => {})
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '20' }),
    { model: 'queue', capacityRps: 0, maxConcurrency: 20, maxQueue: DEFAULT_MAX_QUEUE })
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '20', MAX_QUEUE: '0' }),
    { model: 'queue', capacityRps: 0, maxConcurrency: 20, maxQueue: 0 })
  assert.equal(console.warn.mock.callCount(), 0)
  assert.equal(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '20', CAPACITY_RPS: '50' }).maxConcurrency, 20)
  assert.match(console.warn.mock.calls[0].arguments[0], /CAPACITY_RPS ignoré avec CAPACITY_MODEL=queue/)
})

test('configuration : valeurs invalides signalées, simulation désactivée plutôt qu\'un autre modèle', (t) => {
  t.mock.method(console, 'warn', () => {})
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'errors' }), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'queue' }), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '0' }), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '2.5' }), OFF)
  assert.deepEqual(buildCapacityConfig({ CAPACITY_RPS: 'beaucoup' }), OFF)
  // Modèle inconnu : ignoré, CAPACITY_RPS garde son comportement historique.
  assert.equal(buildCapacityConfig({ CAPACITY_MODEL: 'spike', CAPACITY_RPS: '50' }).model, 'delay')
  // File invalide : valeur par défaut.
  assert.equal(buildCapacityConfig({ CAPACITY_MODEL: 'queue', MAX_CONCURRENCY: '4', MAX_QUEUE: '-1' }).maxQueue, DEFAULT_MAX_QUEUE)
  assert.equal(console.warn.mock.callCount(), 7)
})

test('modèle delay : effet historique inchangé', () => {
  assert.deepEqual(overloadOutcome(50, 50), { extraMs: 0, unavailable: false })
  assert.deepEqual(overloadOutcome(55, 50), { extraMs: 200, unavailable: false })
  assert.deepEqual(overloadOutcome(75, 50), { extraMs: 1000, unavailable: false })
  assert.deepEqual(overloadOutcome(101, 50), { extraMs: 0, unavailable: true })
})

test('fenêtre glissante d\'une seconde et refus des requêtes en trop', () => {
  const window = new SlidingSecond()
  window.add(0)
  window.add(500)
  window.add(999)
  assert.equal(window.count(999), 3)
  assert.equal(window.count(1000), 2)
  assert.equal(window.count(1999), 0)
  assert.equal(rejectsExcess(59, 60), false)
  assert.equal(rejectsExcess(60, 60), true)
  assert.equal(rejectsExcess(2, 2.5), false)
  assert.equal(rejectsExcess(3, 2.5), true)
})

test('file à concurrence limitée : ordre d\'arrivée, file bornée, abandon', async () => {
  const limiter = new ConcurrencyLimiter(1, 2)
  const order = []
  const first = limiter.acquire()
  const second = limiter.acquire()
  const third = limiter.acquire()
  assert.equal(limiter.acquire(), null, 'file pleine')
  second.ready.then(() => order.push('second'))
  third.ready.then(() => order.push('third'))
  await first.ready
  third.abandon()
  limiter.release()
  await second.ready
  limiter.release()
  await new Promise((resolve) => setImmediate(resolve))
  assert.deepEqual(order, ['second'])
  assert.equal(limiter.active, 0)
  assert.equal(limiter.waiting.length, 0)
})

/** Serveur de test : le middleware puis une route qui répond après "serviceMs". */
async function serve(config, serviceMs = 0) {
  const app = express()
  let running = 0
  let maxRunning = 0
  app.use(capacityMiddleware(config))
  app.get('/health', (req, res) => res.json({ ok: true }))
  app.get('/work', async (req, res) => {
    running++
    maxRunning = Math.max(maxRunning, running)
    await new Promise((resolve) => setTimeout(resolve, serviceMs))
    running--
    res.json({ ok: true })
  })
  const server = await new Promise((resolve) => {
    const s = app.listen(0, '127.0.0.1', () => resolve(s))
  })
  const base = `http://127.0.0.1:${server.address().port}`
  return {
    base,
    maxRunning: () => maxRunning,
    close: () => new Promise((resolve) => {
      server.close(resolve)
      server.closeAllConnections()
    }),
  }
}

async function burst(url, count) {
  return Promise.all(Array.from({ length: count }, () => fetch(url).then(async (r) => ({
    status: r.status, retryAfter: r.headers.get('retry-after'), body: await r.json(),
  }))))
}

function statuses(responses) {
  return responses.map((r) => r.status).sort((a, b) => a - b)
}

test('modèle queue : jamais plus de MAX_CONCURRENCY traitements, 503 quand la file est pleine', async () => {
  const server = await serve({ model: 'queue', maxConcurrency: 2, maxQueue: 2 }, 150)
  try {
    const responses = await burst(`${server.base}/work`, 6)
    assert.deepEqual(statuses(responses), [200, 200, 200, 200, 503, 503])
    assert.equal(server.maxRunning(), 2)
    assert.match(responses.find((r) => r.status === 503).body.error, /file d'attente pleine/)
    // Après la vague, la file est vide : tout repasse.
    assert.deepEqual(statuses(await burst(`${server.base}/work`, 2)), [200, 200])
    // Routes exemptées : jamais mises en file.
    assert.deepEqual(statuses(await burst(`${server.base}/health`, 8)), Array(8).fill(200))
  } finally {
    await server.close()
  }
})

test('modèles errors et ratelimit : requêtes en trop refusées tout de suite, les autres servies', async () => {
  const errors = await serve({ model: 'errors', capacityRps: 5 })
  try {
    const responses = await burst(`${errors.base}/work`, 8)
    assert.deepEqual(statuses(responses), [200, 200, 200, 200, 200, 500, 500, 500])
    assert.match(responses.find((r) => r.status === 500).body.error, /ressources épuisées/)
  } finally {
    await errors.close()
  }
  const limited = await serve({ model: 'ratelimit', capacityRps: 3 })
  try {
    const responses = await burst(`${limited.base}/work`, 5)
    assert.deepEqual(statuses(responses), [200, 200, 200, 429, 429])
    assert.equal(responses.find((r) => r.status === 429).retryAfter, '1')
  } finally {
    await limited.close()
  }
})

test('simulation désactivée : aucune limite', async () => {
  const server = await serve(OFF)
  try {
    assert.deepEqual(statuses(await burst(`${server.base}/work`, 20)), Array(20).fill(200))
  } finally {
    await server.close()
  }
})

test('bannière : une ligne par modèle', () => {
  assert.match(describeCapacity(OFF), /désactivée/)
  assert.match(describeCapacity({ model: 'delay', capacityRps: 50 }), /50 req\/s, puis ralentissement et 503/)
  assert.match(describeCapacity({ model: 'errors', capacityRps: 60 }), /500 pour les requêtes en trop/)
  assert.match(describeCapacity({ model: 'ratelimit', capacityRps: 80 }), /429/)
  assert.match(describeCapacity({ model: 'queue', maxConcurrency: 20, maxQueue: 100 }), /20 traitement\(s\) simultané\(s\), file de 100/)
})
