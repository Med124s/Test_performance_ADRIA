// Erreurs aléatoires sur les lectures (ERROR_RATE_READS) : configuration, option désactivée sans effet,
// option active sur un vrai serveur HTTP (authentification d'abord, puis tirage), compteur des erreurs envoyées.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import express from 'express'
import { buildErrorSimulationConfig } from '../src/config.js'
import { createReadErrorSimulator } from '../src/readErrors.js'

test('configuration : ERROR_RATE_READS désactivé par défaut, mêmes taux que les écritures', (t) => {
  t.mock.method(console, 'warn', () => {})
  const defaults = buildErrorSimulationConfig({})
  assert.equal(defaults.reads, false)
  assert.equal(buildErrorSimulationConfig({ ERROR_RATE: '7' }).reads, false)
  assert.equal(buildErrorSimulationConfig({ ERROR_RATE_READS: '0' }).reads, false)

  // Profil R6 : 7 %, répartis 5/7 en 409 et 2/7 en 500, comme sur les écritures.
  const r6 = buildErrorSimulationConfig({ ERROR_RATE: '7', ERROR_RATE_READS: '1' })
  assert.equal(r6.reads, true)
  assert.ok(Math.abs(r6.conflict409Probability - 0.05) < 1e-9)
  assert.ok(Math.abs(r6.serverError500Probability - 0.02) < 1e-9)
  assert.equal(buildErrorSimulationConfig({ ERROR_RATE_READS: 'true', SERVER_ERROR_RATE: '3%' }).serverError500Probability, 0.03)
  assert.equal(console.warn.mock.callCount(), 0)

  assert.equal(buildErrorSimulationConfig({ ERROR_RATE_READS: 'peut-être' }).reads, false)
  assert.match(console.warn.mock.calls[0].arguments[0], /ERROR_RATE_READS="peut-être" ignoré/)
})

test('option désactivée : aucun tirage ni réponse, même avec 100 % d\'erreurs sur les écritures', () => {
  let draws = 0
  const simulate = createReadErrorSimulator(buildErrorSimulationConfig({ ERROR_RATE: '1' }), {
    random: () => { draws++; return 0 },
    onError: () => assert.fail('aucune erreur attendue'),
  })
  const res = { status: () => assert.fail('aucune réponse attendue') }
  for (let i = 0; i < 100; i++) assert.equal(simulate({ path: '/api/account/balance' }, res), false)
  assert.equal(draws, 0)
})

/** Serveur minimal reproduisant l'ordre d'une route de lecture : authentification, puis erreur simulée, puis réponse. */
async function serve(config, random) {
  const counted = []
  const simulate = createReadErrorSimulator(config, { random, onError: (route, status) => counted.push([route, status]) })
  const app = express()
  app.get('/api/account/balance', (req, res) => {
    if (req.headers.authorization !== 'Bearer TEST-TOKEN-123') return res.status(401).json({ success: false })
    if (simulate(req, res)) return
    res.status(200).json({ success: true })
  })
  const server = await new Promise((resolve) => {
    const s = app.listen(0, '127.0.0.1', () => resolve(s))
  })
  const url = `http://127.0.0.1:${server.address().port}/api/account/balance`
  const close = () => new Promise((resolve) => { server.closeAllConnections(); server.close(resolve) })
  return { url, counted, close }
}

async function statuses(url, count, headers = { Authorization: 'Bearer TEST-TOKEN-123' }) {
  const result = []
  for (let i = 0; i < count; i++) {
    const response = await fetch(url, { headers })
    await response.text()
    result.push(response.status)
  }
  return result
}

test('option active : 409 puis 500 selon les taux, réponse normale au-delà, erreurs comptées', async () => {
  // Tirages fixés : 0,01 → 409 (< 5 %), 0,06 → 500 (< 7 %), 0,5 → réponse normale.
  const draws = [0.01, 0.06, 0.5]
  let i = 0
  const { url, counted, close } = await serve(buildErrorSimulationConfig({ ERROR_RATE: '7', ERROR_RATE_READS: '1' }),
    () => draws[i++ % draws.length])
  try {
    assert.deepEqual(await statuses(url, 6), [409, 500, 200, 409, 500, 200])
    assert.deepEqual(counted, [
      ['/api/account/balance', 409], ['/api/account/balance', 500],
      ['/api/account/balance', 409], ['/api/account/balance', 500],
    ])
    const body = await (await fetch(url, { headers: { Authorization: 'Bearer TEST-TOKEN-123' } })).json()
    assert.match(body.error, /ERROR_RATE_READS/)
  } finally {
    await close()
  }
})

test('option active : un 401 reste déterministe, sans tirage', async () => {
  let draws = 0
  const { url, counted, close } = await serve(buildErrorSimulationConfig({ ERROR_RATE: '100%', ERROR_RATE_READS: '1' }),
    () => { draws++; return 0 })
  try {
    assert.deepEqual(await statuses(url, 3, {}), [401, 401, 401])
    assert.equal(draws, 0)
    assert.deepEqual(counted, [])
  } finally {
    await close()
  }
})

test('option active avec le vrai tirage : proportion proche du taux demandé', () => {
  const config = buildErrorSimulationConfig({ ERROR_RATE: '7', ERROR_RATE_READS: '1' })
  const counts = { 409: 0, 500: 0 }
  const simulate = createReadErrorSimulator(config, { onError: (_route, status) => counts[status]++ })
  const res = { status: () => ({ json: () => {} }) }
  const n = 20_000
  for (let i = 0; i < n; i++) simulate({ path: '/api/account/balance' }, res)
  // Écart type d'une proportion de 7 % sur 20 000 tirages ≈ 0,18 point : tolérance de 5 écarts types.
  assert.ok(Math.abs((counts[409] + counts[500]) / n - 0.07) < 0.009, JSON.stringify(counts))
  assert.ok(Math.abs(counts[409] / n - 0.05) < 0.008, JSON.stringify(counts))
})
