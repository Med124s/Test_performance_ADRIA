import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import LiveStress from './LiveStress'
import StressResultCard from './StressResultCard'
import { progressOf } from '../context/ExecutionMonitorContext'
import { bucketIndexAt, stressMarks } from '../pages/execution-report/timelineModel'
import { stressOutcomeTitle, stressPrecisionAdvice, stressProgressLabel } from '../utils/stressResult'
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
    expect(nbsp(stressProgressLabel(LIVE))).toBe('Montée · 57 req/s envoyées')
    expect(stressProgressLabel({ ...LIVE, phase: 'BASELINE', elapsedSeconds: 25 })).toBe('Mesure de référence · 15 s restantes')
    expect(nbsp(stressProgressLabel({ ...LIVE, phase: 'HOLD', holdingLimit: 'TARGET_RPS', offeredRps: 500 })))
      .toBe('Limite atteinte (débit cible maximal) · 500 req/s envoyées')
    const status = { status: 'RUNNING', progressPercent: null, live: { startedVirtualUsers: 3, activeVirtualUsers: 3 }, stressLive: LIVE } as unknown as BackendExecutionStatusResponse
    expect(progressOf(status).percent).toBeNull()
    expect(nbsp(progressOf(status).label)).toBe('Montée · 57 req/s envoyées')
  })

  it('repères du graphique : intervalle de la mesure de référence, début et confirmation de la rupture', () => {
    const t = [0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 220, 225, 230, 235, 240]
    expect(bucketIndexAt(t, -1)).toBe(-1)
    expect(bucketIndexAt(t, 12)).toBe(2)
    expect(bucketIndexAt(t, 999)).toBe(14)
    expect(stressMarks(t, BREAKPOINT, 10, 40)).toEqual({ baseline: { from: 2, to: 7 }, onset: 10, confirmed: 13 })
    expect(stressMarks(t, { ...BREAKPOINT, outcome: 'NO_BREAKPOINT' }, 10, 40)).toEqual({ baseline: { from: 2, to: 7 }, onset: null, confirmed: null })
  })

  it('suivi en direct : frise des phases, débit envoyé, utilisateurs, temps de réponse et référence', () => {
    render(<LiveStress live={LIVE} avgResponseTimeMs={112.4} />)
    const card = screen.getByTestId('live-stress')
    expect(screen.getByText('Montée').getAttribute('aria-current')).toBe('step')
    const phases = screen.getAllByRole('listitem').map((li) => nbsp(li.textContent))
    expect(phases).toEqual(['Échauffement10 s · terminé', 'Mesure de référenceP95 85 ms à 2 req/s', 'Montéemontée automatique', 'Rupture ou limitearrêt automatique'])
    expect(nbsp(screen.getByTestId('gauge-offered').textContent)).toBe('Débit envoyé57 req/s11 % de la limite500 req/s')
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

  it('résultat : la valeur et sa précision, puis les valeurs brutes au moment de la rupture et la cause en évidence', () => {
    const read: BackendStressResult = {
      ...BREAKPOINT, rampRpsPerSecond: 40, precisionRps: 200, windowOfferedRps: 184, p95Ratio: 4.133, throughputPercent: 93.2,
      summary: 'L’application tient jusqu’à environ 182 req/s (± 200 req/s) avec 57 utilisateurs virtuels. Au-delà, les temps de réponse sont multipliés par 4,1.',
      precisionWarning: 'Précision faible : ± 200 req/s pour une rupture vers 182 req/s (montée de +40 req/s par seconde). '
        + 'Relancez avec une vitesse de montée de +7 req/s par seconde ou moins pour la situer à ± 20 % près.',
    }
    const { unmount } = render(<StressResultCard stress={read} />)
    expect(nbsp(screen.getByTestId('stress-value').textContent)).toBe('≈ 182req/s± 200 req/s')
    expect(nbsp(screen.getByTestId('stress-synthesis').textContent)).toBe('L’application tient jusqu’à environ 182 req/s, envoyées par 57 utilisateurs virtuels.')
    // L'alerte sans son début, qui répétait la valeur.
    expect(nbsp(screen.getByTestId('stress-precision-warning').textContent))
      .toBe('Précision faible (montée de +40 req/s par seconde). Relancez avec une vitesse de montée de +7 req/s par seconde ou moins pour la situer à ± 20 % près.')
    // Valeurs brutes comparées directement : ni facteur ni pourcentage calculé.
    expect(nbsp(screen.getByTestId('sign-response').textContent)).toBe('Temps de réponsecause de la rupture1 240 msnormalement 300 ms')
    expect(nbsp(screen.getByTestId('sign-throughput').textContent)).toBe('Débit obtenucause de la rupture171,5 req/ssur 184 req/s envoyées')
    expect(nbsp(screen.getByTestId('sign-refusals').textContent)).toBe('Requêtes refusées1,2 %délais dépassés ou refus du serveur')
    expect(screen.getByTestId('sign-refusals').className).not.toContain('cause')
    expect(nbsp(screen.getByTestId('stress-details').textContent)).toBe('Anomalie à 3 min 42 s, confirmée à 3 min 57 sMontée +40 req/s par seconde')
    const card = nbsp(screen.getByTestId('stress-result').textContent)
    expect(card).not.toMatch(/×|soit 93 %|offertes|Au-delà|P95/)
    expect(card).not.toContain(BREAKPOINT.message)
    unmount()

    // Test plus ancien, sans lecture du serveur : mêmes valeurs brutes, débit envoyé au début de la rupture.
    render(<StressResultCard stress={BREAKPOINT} />)
    expect(screen.getByTestId('stress-synthesis').textContent).toBe('L’application tient jusqu’à environ 182 req/s, envoyées par 57 utilisateurs virtuels.')
    expect(screen.queryByTestId('stress-precision-warning')).toBeNull()
    expect(nbsp(screen.getByTestId('sign-throughput').textContent)).toContain('sur 182 req/s envoyées')
    expect(screen.getByTestId('stress-value').textContent).not.toContain('±')
  })

  it('résultat : alerte de précision au format inattendu affichée en entier ; précision à la vitesse minimale', () => {
    expect(stressPrecisionAdvice('Précision à revoir.')).toBe('Précision à revoir.')
    expect(stressPrecisionAdvice('Précision faible : ± 5 req/s pour une rupture vers 12,5 req/s, même à la vitesse de montée minimale (+1 req/s par seconde) : '
      + 'rupture à faible charge, à présenter comme un ordre de grandeur.'))
      .toBe(', même à la vitesse de montée minimale (+1 req/s par seconde) : rupture à faible charge, à présenter comme un ordre de grandeur.')
    render(<StressResultCard stress={{ ...BREAKPOINT, precisionWarning: 'Précision à revoir.' }} />)
    expect(screen.getByTestId('stress-precision-warning').textContent).toBe('Précision à revoir.')
  })

  it('résultat : aucune rupture, non concluant, mesure de référence impossible, interrompu', () => {
    const noBreak: BackendStressResult = { ...BREAKPOINT, outcome: 'NO_BREAKPOINT', limit: 'TARGET_RPS', peakVirtualUsers: 120, peakOfferedRps: 500, rampRpsPerSecond: 20,
      message: 'Aucune rupture détectée jusqu’à 120 VU / 500 req/s offertes.' }
    const { unmount } = render(<StressResultCard stress={noBreak} />)
    expect(nbsp(screen.getByTestId('stress-value').textContent)).toBe('≥ 500req/sborne basse')
    expect(screen.getByTestId('stress-synthesis').textContent)
      .toBe('L’application a tenu jusqu’à la limite du serveur (débit cible maximal) avec 120 utilisateurs virtuels.')
    expect(nbsp(screen.getByTestId('stress-details').textContent)).toBe('Montée +20 req/s par secondeArrêt à la limite débit cible maximal')
    expect(screen.queryByTestId('sign-response')).toBeNull()
    expect(screen.getByTestId('stress-result').textContent).not.toContain(noBreak.message)
    unmount()

    const inconclusive = render(<StressResultCard stress={{ ...noBreak, outcome: 'INCONCLUSIVE', limit: null, peakVirtualUsers: 80, peakOfferedRps: 310 }} />)
    expect(screen.getByRole('heading').textContent).toBe('Non concluant : LoadPilot saturé')
    expect(screen.queryByTestId('stress-value')).toBeNull()
    expect(nbsp(screen.getByTestId('stress-synthesis').textContent))
      .toBe('LoadPilot a atteint sa propre limite avant l’application (au plus 310 req/s envoyées) : ce n’est pas la capacité de l’application.')
    expect(nbsp(screen.getByTestId('stress-details').textContent)).toBe('Montée +20 req/s par secondeAu plus 80 utilisateur(s) virtuel(s) et 310 req/s envoyées')
    inconclusive.unmount()

    const baseline = render(<StressResultCard stress={{ ...noBreak, outcome: 'BASELINE_UNUSABLE', summary: 'Aucune capacité mesurable.', peakVirtualUsers: null }} />)
    expect(screen.getByRole('heading').textContent).toBe('Mesure de référence impossible')
    expect(screen.getByTestId('stress-synthesis').textContent).toBe('Aucune capacité mesurable.')
    baseline.unmount()

    render(<StressResultCard stress={{ ...noBreak, outcome: null, summary: null, peakVirtualUsers: null }} />)
    expect(screen.getByRole('heading').textContent).toBe('Test de stress interrompu')
    expect(screen.getByTestId('stress-synthesis').textContent).toBe(noBreak.message)
  })

  it('vitesse de montée : dans le suivi en direct et en pied de carte du résultat', () => {
    const { unmount } = render(<LiveStress live={{ ...LIVE, rampRpsPerSecond: 20 }} />)
    expect(nbsp(screen.getByText('Montée').parentElement?.textContent)).toBe('Montée+20 req/s par seconde')
    unmount()

    render(<StressResultCard stress={{ ...BREAKPOINT, rampRpsPerSecond: 20 }} />)
    expect(nbsp(screen.getByTestId('stress-details').textContent)).toContain('Montée +20 req/s par seconde')
    expect(nbsp(screen.getByTestId('stress-value').textContent)).toContain('± 100 req/s')
  })
})
