// ============================================================
// Sonde de capacité — mesure la « vérité terrain » d'une cible témoin, hors
// de LoadPilot, pour juger ensuite ce que LoadPilot en retrouve.
//
// Charge en boucle ouverte : les requêtes partent à rythme fixe, sans attendre
// les réponses (pas de limite d'utilisateurs). Chaque palier est tenu
// --settle + --seconds secondes ; seules les requêtes envoyées après la
// stabilisation sont mesurées, jusqu'à leur réponse.
//
// Outil de test uniquement : LoadPilot ne lit jamais ses résultats.
//
//   node scripts/capacity-probe.mjs --url http://localhost:8889/api/account/balance \
//     --header "Authorization: Bearer TEST-TOKEN-123" --rates 40,80,100,120 [--seconds 15]
//     [--settle 3] [--pause 5] [--timeout 10000] [--json resultats.json]
// ============================================================

import { writeFileSync } from 'node:fs'

function parseArgs(argv) {
  const options = { headers: {}, rates: [], seconds: 15, settle: 3, pause: 5, timeout: 10000, json: null, url: null }
  for (let i = 0; i < argv.length; i++) {
    const name = argv[i]
    const value = argv[i + 1]
    switch (name) {
      case '--url': options.url = value; i++; break
      case '--header': {
        const separator = value.indexOf(':')
        if (separator < 1) throw new Error(`En-tête invalide : "${value}" (attendu "Nom: valeur").`)
        options.headers[value.slice(0, separator).trim()] = value.slice(separator + 1).trim()
        i++
        break
      }
      case '--rates': options.rates = value.split(',').map(Number); i++; break
      case '--seconds': options.seconds = Number(value); i++; break
      case '--settle': options.settle = Number(value); i++; break
      case '--pause': options.pause = Number(value); i++; break
      case '--timeout': options.timeout = Number(value); i++; break
      case '--json': options.json = value; i++; break
      default: throw new Error(`Option inconnue : ${name}`)
    }
  }
  if (!options.url) throw new Error('--url est obligatoire.')
  if (!options.rates.length || options.rates.some((r) => !Number.isFinite(r) || r <= 0)) {
    throw new Error('--rates attend des débits positifs séparés par des virgules, ex. 40,80,120.')
  }
  return options
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/** Percentile au rang le plus proche ; null sans valeur. */
function percentile(sorted, percent) {
  if (!sorted.length) return null
  return sorted[Math.max(0, Math.ceil(percent / 100 * sorted.length) - 1)]
}

function errorKind(error) {
  if (error?.name === 'TimeoutError' || error?.name === 'AbortError') return 'timeout'
  const code = error?.cause?.code
  if (code === 'ECONNREFUSED') return 'connexion refusée'
  return code ? `réseau (${code})` : 'réseau'
}

/** Un palier : envoi à "rate" req/s pendant settle + seconds, mesure des requêtes envoyées après settle. */
async function runLevel(rate, options) {
  const measured = []
  const pending = []
  let inFlight = 0
  let maxInFlight = 0
  const total = Math.round(rate * (options.settle + options.seconds))
  const start = performance.now()
  for (let i = 0; i < total; i++) {
    const due = start + (i / rate) * 1000
    const wait = due - performance.now()
    if (wait > 1) await sleep(wait)
    const sentAt = performance.now()
    const counted = sentAt - start >= options.settle * 1000
    inFlight++
    maxInFlight = Math.max(maxInFlight, inFlight)
    const request = fetch(options.url, { headers: options.headers, signal: AbortSignal.timeout(options.timeout) })
      .then(async (response) => {
        await response.arrayBuffer()
        return { status: response.status, ms: performance.now() - sentAt }
      })
      .catch((error) => ({ error: errorKind(error), ms: performance.now() - sentAt }))
      .then((outcome) => {
        inFlight--
        if (counted) measured.push(outcome)
      })
    pending.push(request)
  }
  const sendSeconds = (performance.now() - start) / 1000
  await Promise.all(pending)

  const counts = {}
  for (const outcome of measured) {
    const key = outcome.status ?? outcome.error
    counts[key] = (counts[key] ?? 0) + 1
  }
  const successes = measured.filter((o) => o.status >= 200 && o.status < 400).length
  const latencies = measured.filter((o) => o.status !== undefined).map((o) => o.ms).sort((a, b) => a - b)
  const round = (v) => (v === null ? null : Math.round(v))
  return {
    targetRps: rate,
    sentRps: Math.round(measured.length / options.seconds * 10) / 10,
    successRps: Math.round(successes / options.seconds * 10) / 10,
    successPercent: measured.length ? Math.round(successes * 1000 / measured.length) / 10 : null,
    outcomes: counts,
    p50Ms: round(percentile(latencies, 50)),
    p95Ms: round(percentile(latencies, 95)),
    p99Ms: round(percentile(latencies, 99)),
    maxInFlight,
    // Envoi en retard sur le rythme demandé (machine de la sonde trop chargée) : palier à refaire.
    sendLagSeconds: Math.round((sendSeconds - (total - 1) / rate) * 100) / 100,
  }
}

function printLevel(level) {
  const outcomes = Object.entries(level.outcomes).map(([k, v]) => `${k}×${v}`).join(' ')
  console.log([
    `${String(level.targetRps).padStart(6)} req/s`,
    `envoyé ${String(level.sentRps).padStart(6)}`,
    `réussi ${String(level.successRps).padStart(6)} (${level.successPercent ?? '—'} %)`,
    `P50 ${level.p50Ms ?? '—'} ms`,
    `P95 ${level.p95Ms ?? '—'} ms`,
    `P99 ${level.p99Ms ?? '—'} ms`,
    `en vol ≤ ${level.maxInFlight}`,
    outcomes,
    level.sendLagSeconds > 0.5 ? `⚠ envoi en retard de ${level.sendLagSeconds} s` : '',
  ].join(' | '))
}

async function main() {
  const options = parseArgs(process.argv.slice(2))
  console.log(`Sonde : ${options.url}, paliers ${options.rates.join(', ')} req/s, `
    + `${options.settle} s de stabilisation + ${options.seconds} s mesurées, ${options.pause} s de pause`)
  const levels = []
  for (const [index, rate] of options.rates.entries()) {
    if (index > 0) await sleep(options.pause * 1000)
    const level = await runLevel(rate, options)
    levels.push(level)
    printLevel(level)
  }
  if (options.json) {
    writeFileSync(options.json, JSON.stringify({ url: options.url, at: new Date().toISOString(), options: {
      seconds: options.seconds, settle: options.settle, pause: options.pause, timeout: options.timeout,
    }, levels }, null, 2))
    console.log(`Résultats écrits dans ${options.json}`)
  }
}

main().catch((error) => {
  console.error(error.message)
  process.exit(1)
})
