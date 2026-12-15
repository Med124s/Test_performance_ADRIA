import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import LiveStress from './LiveStress'
import StressResultCard from './StressResultCard'
import { progressOf } from '../context/ExecutionMonitorContext'
import { bucketIndexAt, stressMarks } from '../pages/execution-report/timelineModel'
import { stressOutcomeTitle, stressProgressLabel } from '../utils/stressResult'
import { BackendExecutionStatusResponse, BackendStressLive, BackendStressResult } from '../types/backendContracts'

const nbsp = (s: string | null | undefined) => (s ?? '').replace(/[  ]/g, ' ')

const BREAKPOINT: BackendStressResult = {
  outcome: 'BREAKPOINT', limit: null, message: 'Point de rupture vers 182 req/s offertes et 57 utilisateur(s) virtuel(s), à 3 min 42 s du début.',
  peakVirtualUsers: 64, peakOfferedRps: 197, criteria: ['RESPONSE_TIME', 'THROUGHPUT'], onsetSeconds: 222, detectedSeconds: 237,
  virtualUsers: 57, offeredRps: 182, throughputRps: 171.5, p95Ms: 1240, baselineP95Ms: 300, refusalPercent: 1.2,
}

const LIVE: BackendStressLive = {
  phase: 'RAMP', elapsedSeconds: 95, warmupEndSeconds: 10, baselineEndSeconds: 40, offeredRps: 57, peakOfferedRps: 57, virtualUsers: 12,
  baselineP95Ms: 85, holdingLimit: null, maxVirtualUsers: 200, maxRps: 500, maxDurationSeconds: 3600,
}

describe('Mode stress — affichage du résultat et de la montée', () => {
  it('titres du résultat', () => {
    expect(nbsp(stressOutcomeTitle(BREAKPOINT))).toBe('Point de rupture vers 182 req/s')
    expect(nbsp(stressOutcomeTitle({ ...BREAKPOINT, outcome: 'NO_BREAKPOINT', limit: 'TARGET_RPS', peakOfferedRps: 500 }))).toBe('Aucune rupture jusqu’à 500 req/s')
    expect(stressOutcomeTitle({ ...BREAKPOINT, outcome: 'BASELINE_UNUSABLE' })).toBe('Mesure de référence impossible')
    expect(stressOutcomeTitle({ ...BREAKPOINT, outcome: 'INCONCLUSIVE' })).toBe('Non concluant : LoadPilot saturé')
    expect(stressOutcomeTitle({ ...BREAKPOINT, outcome: null })).toBe('Test de stress interrompu')
  })

  it('progression : phase de la montée au lieu d’un pourcentage', () => {
    expect(nbsp(stressProgressLabel(LIVE))).toBe('Montée · 57 req/s offertes')
    expect(stressProgressLabel({ ...LIVE, phase: 'BASELINE', elapsedSeconds: 25 })).toBe('Mesure de référence · 15 s restantes')
    expect(nbsp(stressProgressLabel({ ...LIVE, phase: 'HOLD', holdingLimit: 'TARGET_RPS', offeredRps: 500 })))
      .toBe('Limite atteinte (débit cible maximal) · 500 req/s offertes')
    const status = { status: 'RUNNING', progressPercent: null, live: { startedVirtualUsers: 3, activeVirtualUsers: 3 }, stressLive: LIVE } as unknown as BackendExecutionStatusResponse
    expect(progressOf(status).percent).toBeNull()
    expect(nbsp(progressOf(status).label)).toBe('Montée · 57 req/s offertes')
  })

  it('repères du graphique : intervalle de la mesure de référence, début et confirmation de la rupture', () => {
    const t = [0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 220, 225, 230, 235, 240]
    expect(bucketIndexAt(t, -1)).toBe(-1)
    expect(bucketIndexAt(t, 12)).toBe(2)
    expect(bucketIndexAt(t, 999)).toBe(14)
    expect(stressMarks(t, BREAKPOINT, 10, 40)).toEqual({ baseline: { from: 2, to: 7 }, onset: 10, confirmed: 13 })
    expect(stressMarks(t, { ...BREAKPOINT, outcome: 'NO_BREAKPOINT' }, 10, 40)).toEqual({ baseline: { from: 2, to: 7 }, onset: null, confirmed: null })
  })

  it('suivi en direct : frise des phases, débit offert, utilisateurs, temps de réponse et référence', () => {
    render(<LiveStress live={LIVE} avgResponseTimeMs={112.4} />)
    const card = screen.getByTestId('live-stress')
    expect(screen.getByText('Montée').getAttribute('aria-current')).toBe('step')
    const phases = screen.getAllByRole('listitem').map((li) => nbsp(li.textContent))
    expect(phases).toEqual(['Échauffement10 s · terminé', 'Mesure de référenceP95 85 ms à 2 req/s', 'Montéemontée automatique', 'Rupture ou limitearrêt automatique'])
    expect(nbsp(screen.getByTestId('gauge-offered').textContent)).toBe('Débit offert57 req/s11 % de la limite500 req/s')
    expect(screen.getByTestId('gauge-vus').textContent).toBe('Utilisateurs virtuels12ajoutés au besoin200')
    expect(screen.getByTestId('gauge-response').textContent).toBe('Temps de réponse moyen112 msP95 de référence85 ms')
    expect(nbsp(card.textContent)).toContain('1 min 35 s écoulées · 1 h au plus')
  })

  it('suivi en direct : phase en cours avec le temps restant, limite atteinte', () => {
    const { unmount } = render(<LiveStress live={{ ...LIVE, phase: 'BASELINE', elapsedSeconds: 25, baselineP95Ms: null }} avgResponseTimeMs={null} />)
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(
      ['Échauffement10 s · terminé', 'Mesure de référence15 s restantes', 'Montéemontée automatique', 'Rupture ou limitearrêt automatique'])
    expect(screen.getByTestId('gauge-response').textContent).toBe('Temps de réponse moyen—P95 de référenceen cours de mesure')
    unmount()

    render(<LiveStress live={{ ...LIVE, phase: 'HOLD', holdingLimit: 'TARGET_RPS', offeredRps: 500 }} />)
    expect(screen.getByText('Rupture ou limite').getAttribute('aria-current')).toBe('step')
    expect(screen.getByTestId('live-stress').textContent).toContain('limite atteinte : débit cible maximal')
    expect(screen.getByTestId('live-stress').textContent).toContain('la charge est maintenue quelques secondes')
  })

  it('résultat : niveau de charge au début de l’anomalie, ou montée jusqu’à la limite', () => {
    const { unmount } = render(<StressResultCard stress={BREAKPOINT} />)
    const card = screen.getByTestId('stress-result')
    expect(card.textContent).toContain('temps de réponse (P95) ; débit obtenu sous le débit offert')
    expect(card.textContent).toContain('à 3 min 42 s (confirmée à 3 min 57 s)')
    expect(nbsp(card.textContent)).toContain('57 utilisateur(s) virtuel(s), 182 req/s offertes')
    expect(nbsp(card.textContent)).toContain('1 240 ms')
    unmount()

    render(<StressResultCard stress={{ ...BREAKPOINT, outcome: 'NO_BREAKPOINT', limit: 'TARGET_RPS', peakVirtualUsers: 120, peakOfferedRps: 500, message: null }} />)
    expect(nbsp(screen.getByTestId('stress-result').textContent))
      .toContain('Montée jusqu’à 120 utilisateur(s) virtuel(s) et 500 req/s offertes, arrêtée à la limite du serveur (débit cible maximal).')
  })

  it('lecture du résultat : synthèse, précision collée à la valeur, alerte, ×N et débit en % de l’offert', () => {
    const read: BackendStressResult = {
      ...BREAKPOINT, rampRpsPerSecond: 40, precisionRps: 200, windowOfferedRps: 184, p95Ratio: 4.133, throughputPercent: 93.2,
      summary: 'L’application tient jusqu’à environ 182 req/s (± 200 req/s) avec 57 utilisateurs virtuels.',
      precisionWarning: 'Précision faible : ± 200 req/s pour une rupture vers 182 req/s (montée de +40 req/s par seconde).',
    }
    expect(nbsp(stressOutcomeTitle(read))).toBe('Point de rupture vers 182 req/s (± 200 req/s)')
    const { unmount } = render(<StressResultCard stress={read} />)
    expect(nbsp(screen.getByTestId('stress-synthesis').textContent)).toBe('L’application tient jusqu’à environ 182 req/s (± 200 req/s) avec 57 utilisateurs virtuels.')
    expect(screen.getByTestId('stress-precision-warning').textContent).toBe(read.precisionWarning)
    const card = nbsp(screen.getByTestId('stress-result').textContent)
    // Une seule phrase de synthèse : ni la phrase technique du serveur ni la suite « Au-delà… » (déjà dans le tableau).
    expect(card).not.toContain('Point de rupture vers 182 req/s offertes et 57 utilisateur(s) virtuel(s)')
    expect(card.split('L’application tient').length).toBe(2)
    expect(card).toContain('182 req/s offertes (± 200 req/s)')
    expect(card).toContain('1 240 ms, ×4,1 la référence (300 ms)')
    expect(card).toContain('171,5 req/s, soit 93 % des 184 req/s offertes en moyenne sur la fenêtre')
    unmount()

    // Test plus ancien, sans lecture du serveur : synthèse reconstruite, valeurs brutes, sans pourcentage ni alerte.
    const { unmount: unmountOld } = render(<StressResultCard stress={BREAKPOINT} />)
    expect(screen.getByTestId('stress-synthesis').textContent).toBe('L’application tient jusqu’à environ 182 req/s avec 57 utilisateurs virtuels.')
    expect(screen.queryByTestId('stress-precision-warning')).toBeNull()
    const old = nbsp(screen.getByTestId('stress-result').textContent)
    expect(old).toContain('Débit obtenu171,5 req/s')
    expect(old).toContain('1 240 ms (référence 300 ms)')
    expect(old).not.toContain(BREAKPOINT.message)
    unmountOld()

    // Autres résultats : la synthèse du serveur, sinon son message (exécution plus ancienne), une seule fois.
    const noBreak = { ...BREAKPOINT, outcome: 'NO_BREAKPOINT' as const, limit: 'TARGET_RPS' as const, message: 'Aucune rupture détectée jusqu’à 120 VU / 500 req/s.' }
    const { unmount: unmountNoBreak } = render(<StressResultCard stress={noBreak} />)
    expect(screen.getByTestId('stress-synthesis').textContent).toBe(noBreak.message)
    expect(screen.getByTestId('stress-result').textContent?.split(noBreak.message).length).toBe(2)
    unmountNoBreak()
    render(<StressResultCard stress={{ ...noBreak, summary: 'Capacité d’au moins 500 req/s.' }} />)
    expect(screen.getByTestId('stress-synthesis').textContent).toBe('Capacité d’au moins 500 req/s.')
    expect(screen.getByTestId('stress-result').textContent).not.toContain(noBreak.message)
  })

  it('vitesse de montée : dans le suivi en direct, et dans le résultat avec la précision du point de rupture', () => {
    const { unmount } = render(<LiveStress live={{ ...LIVE, rampRpsPerSecond: 20 }} />)
    expect(nbsp(screen.getByText('Montée').parentElement?.textContent)).toBe('Montée+20 req/s par seconde')
    unmount()

    const second = render(<StressResultCard stress={{ ...BREAKPOINT, rampRpsPerSecond: 20 }} />)
    expect(nbsp(screen.getByTestId('stress-result').textContent))
      .toContain('Vitesse de montée+20 req/s par seconde · rupture située à ± 100 req/s près')
    second.unmount()

    render(<StressResultCard stress={{ ...BREAKPOINT, outcome: 'NO_BREAKPOINT', limit: 'TARGET_RPS', peakVirtualUsers: 120, peakOfferedRps: 500, message: null, rampRpsPerSecond: 20 }} />)
    expect(nbsp(screen.getByTestId('stress-result').textContent))
      .toContain('500 req/s offertes (+20 req/s par seconde), arrêtée à la limite du serveur')
  })
})
