// Mode stress : libellés du résultat (point de rupture) et de la montée en direct, partagés par le suivi, le détail et le rapport.

import { BackendBreakpointCriterion, BackendStressLive, BackendStressResult } from '../types/backendContracts'

const nf = (v: number, digits = 1) => v.toLocaleString('fr-FR', { maximumFractionDigits: digits })

export const formatRps = (v: number | null | undefined) => (v == null ? '—' : `${nf(v)} req/s`)
export const formatMsValue = (v: number | null | undefined) => (v == null ? '—' : `${nf(v, 0)} ms`)

/** Fenêtre d'évaluation de la rupture (StressSettings.WINDOW_SECONDS). */
const WINDOW_SECONDS = 5

/** Vitesse de montée et précision qui en découle : « +20 req/s par seconde · rupture à ± 100 req/s près ». */
export function stressRampLabel(rampRpsPerSecond: number | null | undefined, withPrecision = true): string | null {
  if (rampRpsPerSecond == null) return null
  const ramp = `+${nf(rampRpsPerSecond, 0)} req/s par seconde`
  return withPrecision ? `${ramp} · rupture située à ± ${nf(WINDOW_SECONDS * rampRpsPerSecond, 0)} req/s près` : ramp
}

/** Précision du début de la rupture (± req/s) : celle du serveur, sinon déduite de la vitesse de montée. */
export function stressPrecisionOf(stress: BackendStressResult): number | null {
  if (stress.precisionRps != null) return stress.precisionRps
  return stress.rampRpsPerSecond == null ? null : WINDOW_SECONDS * stress.rampRpsPerSecond
}

/** « 3 min 42 s » ou « 42 s ». */
export function formatElapsed(seconds: number | null | undefined): string {
  if (seconds == null) return '—'
  return seconds >= 60 ? `${Math.floor(seconds / 60)} min ${seconds % 60} s` : `${seconds} s`
}

export const CRITERION_LABELS: Record<BackendBreakpointCriterion, string> = {
  RESPONSE_TIME: 'temps de réponse (P95)',
  REFUSALS: 'refus (délais, connexions refusées, 429, 502/503/504)',
  THROUGHPUT: 'débit obtenu sous le débit envoyé',
}

export const LIMIT_LABELS: Record<'TARGET_RPS' | 'VIRTUAL_USERS' | 'DURATION', string> = {
  TARGET_RPS: 'débit cible maximal',
  VIRTUAL_USERS: 'utilisateurs virtuels par test',
  DURATION: 'durée maximale d’un test',
}

const usersLabel = (count: number) => `${nf(count, 0)} ${count > 1 ? 'utilisateurs virtuels' : 'utilisateur virtuel'}`

/**
 * Synthèse en une phrase sous la valeur, en valeurs brutes. Mesure de référence impossible ou test interrompu :
 * la synthèse du serveur, ou son message pour une exécution plus ancienne.
 */
export function stressSynthesisLine(stress: BackendStressResult): string | null {
  switch (stress.outcome) {
    case 'BREAKPOINT':
      if (stress.offeredRps == null) break
      return `L’application tient jusqu’à environ ${formatRps(stress.offeredRps)}${stress.virtualUsers == null ? '' : `, envoyées par ${usersLabel(stress.virtualUsers)}`}.`
    case 'NO_BREAKPOINT':
      return `L’application a tenu jusqu’à la limite du serveur${stress.limit ? ` (${LIMIT_LABELS[stress.limit]})` : ''}`
        + `${stress.peakVirtualUsers == null ? '' : ` avec ${usersLabel(stress.peakVirtualUsers)}`}.`
    case 'INCONCLUSIVE':
      return `LoadPilot a atteint sa propre limite avant l’application${stress.peakOfferedRps == null ? '' : ` (au plus ${formatRps(stress.peakOfferedRps)} envoyées)`}`
        + ' : ce n’est pas la capacité de l’application.'
  }
  return stress.summary ?? stress.message ?? null
}

/** Alerte de précision sans son début (« ± 250 req/s pour une rupture vers 52 req/s »), déjà lisible dans la valeur ; texte complet sinon. */
export function stressPrecisionAdvice(warning: string): string {
  const match = /^Précision faible : ± .+? pour une rupture vers .+?req\/s(?=[ ,(])/.exec(warning)
  return match ? warning.slice(match[0].length).replace(/^ /, '') : warning
}

/** Titre court du résultat. */
export function stressOutcomeTitle(stress: BackendStressResult): string {
  switch (stress.outcome) {
    case 'BREAKPOINT': {
      const precision = stressPrecisionOf(stress)
      return `Point de rupture vers ${formatRps(stress.offeredRps)}${precision != null ? ` (± ${formatRps(precision)})` : ''}`
    }
    case 'NO_BREAKPOINT': return `Aucune rupture jusqu’à ${formatRps(stress.peakOfferedRps)}`
    case 'BASELINE_UNUSABLE': return 'Mesure de référence impossible'
    case 'INCONCLUSIVE': return 'Non concluant : LoadPilot saturé'
    default: return 'Test de stress interrompu'
  }
}

export const STRESS_PHASES: { key: BackendStressLive['phase']; label: string }[] = [
  { key: 'WARMUP', label: 'Échauffement' },
  { key: 'BASELINE', label: 'Mesure de référence' },
  { key: 'RAMP', label: 'Montée' },
  { key: 'HOLD', label: 'Limite atteinte' },
]

/** Libellé de progression d'un test de stress en cours. */
export function stressProgressLabel(live: BackendStressLive): string {
  const phase = STRESS_PHASES.find((p) => p.key === live.phase)?.label ?? ''
  if (live.phase === 'WARMUP' || live.phase === 'BASELINE') {
    const end = live.phase === 'WARMUP' ? live.warmupEndSeconds : live.baselineEndSeconds
    return `${phase} · ${Math.max(0, end - live.elapsedSeconds)} s restantes`
  }
  if (live.phase === 'HOLD' && live.holdingLimit) return `${phase} (${LIMIT_LABELS[live.holdingLimit]}) · ${formatRps(live.offeredRps)} envoyées`
  return `${phase} · ${formatRps(live.offeredRps)} envoyées`
}
