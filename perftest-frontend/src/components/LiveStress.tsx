import { BackendStressLive } from '../types/backendContracts'
import { LiveGauge, LiveHero } from './LiveHero'
import { formatNumber } from '../utils/numberFormat'
import { LIMIT_LABELS, formatElapsed, formatMsValue, formatRps, stressRampLabel } from '../utils/stressResult'
import { STRESS_RAMP, formatApproxSeconds } from '../pages/scenario-wizard/wizardModel'

// Suivi en direct de la montée d'un test de stress : frise des phases, débit offert, utilisateurs virtuels, temps de réponse.

const PHASES: { key: BackendStressLive['phase']; label: string; icon: string }[] = [
  { key: 'WARMUP', label: 'Échauffement', icon: 'bi-thermometer-half' },
  { key: 'BASELINE', label: 'Mesure de référence', icon: 'bi-rulers' },
  { key: 'RAMP', label: 'Montée', icon: 'bi-graph-up-arrow' },
  { key: 'HOLD', label: 'Rupture ou limite', icon: 'bi-flag' },
]

function phaseDetail(key: BackendStressLive['phase'], state: 'done' | 'current' | 'todo', live: BackendStressLive): string {
  const left = (end: number) => `${Math.max(0, end - live.elapsedSeconds)} s restantes`
  switch (key) {
    case 'WARMUP':
      return state === 'current' ? left(live.warmupEndSeconds) : `${live.warmupEndSeconds} s${state === 'done' ? ' · terminé' : ''}`
    case 'BASELINE':
      if (state === 'current') return left(live.baselineEndSeconds)
      if (state === 'done' && live.baselineP95Ms != null) return `P95 ${formatMsValue(live.baselineP95Ms)} à ${STRESS_RAMP.baselineRps} req/s`
      return `${live.baselineEndSeconds - live.warmupEndSeconds} s à ${STRESS_RAMP.baselineRps} req/s`
    case 'RAMP':
      return stressRampLabel(live.rampRpsPerSecond, false) ?? 'montée automatique'
    default:
      return state === 'current' && live.holdingLimit ? `limite atteinte : ${LIMIT_LABELS[live.holdingLimit]}` : 'arrêt automatique'
  }
}

export default function LiveStress({ live, avgResponseTimeMs }: { live?: BackendStressLive | null; avgResponseTimeMs?: number | null }) {
  if (!live) return null
  const current = PHASES.findIndex((p) => p.key === live.phase)
  const offeredPercent = live.maxRps > 0 ? (live.offeredRps / live.maxRps) * 100 : null
  return (
    <LiveHero testId="live-stress" icon="bi-graph-up-arrow" title="Recherche du point de rupture"
      tip="LoadPilot augmente le débit tout seul et compare chaque fenêtre de 5 s à la mesure de référence. Le test s’arrête dès qu’une rupture est confirmée, ou à une limite du serveur."
      aside={<><i className="bi bi-stopwatch" aria-hidden="true"></i><b>{formatElapsed(live.elapsedSeconds)}</b> écoulées · {formatApproxSeconds(live.maxDurationSeconds)} au plus</>}>
      <ol className="em-phases" aria-label="Phases de la montée">
        {PHASES.map((p, i) => {
          const state = i < current ? 'done' : i === current ? 'current' : 'todo'
          return (
            <li key={p.key} className={`em-phase ${state}`}>
              <span className="em-phase-dot" aria-hidden="true"><i className={`bi ${state === 'done' ? 'bi-check-lg' : p.icon}`}></i></span>
              <span className="em-phase-name" aria-current={state === 'current' ? 'step' : undefined}>{p.label}</span>
              <span className="em-phase-detail">{phaseDetail(p.key, state, live)}</span>
            </li>
          )
        })}
      </ol>
      {live.phase === 'HOLD' && live.holdingLimit && (
        <div className="em-hero-note">
          <i className="bi bi-info-circle" aria-hidden="true"></i>Limite du serveur atteinte ({LIMIT_LABELS[live.holdingLimit]}) : la charge est maintenue quelques secondes
          pour confirmer, puis le test se termine s’il n’y a pas de rupture.
        </div>
      )}
      <div className="em-gauges stress">
        <LiveGauge testId="gauge-offered" icon="bi-speedometer2" label="Débit offert" value={formatNumber(live.offeredRps, 1)} unit="req/s"
          percent={offeredPercent} foot={offeredPercent != null ? `${Math.round(offeredPercent)} % de la limite` : null} footRight={formatRps(live.maxRps)} />
        <LiveGauge testId="gauge-vus" icon="bi-people" label="Utilisateurs virtuels" value={formatNumber(live.virtualUsers, 0)}
          percent={live.maxVirtualUsers > 0 ? (live.virtualUsers / live.maxVirtualUsers) * 100 : null}
          foot="ajoutés au besoin" footRight={formatNumber(live.maxVirtualUsers, 0)} />
        <LiveGauge testId="gauge-response" icon="bi-stopwatch" label="Temps de réponse moyen"
          value={avgResponseTimeMs != null ? formatNumber(avgResponseTimeMs, 0) : '—'} unit={avgResponseTimeMs != null ? 'ms' : undefined}
          foot="P95 de référence" footRight={live.baselineP95Ms == null ? 'en cours de mesure' : formatMsValue(live.baselineP95Ms)} />
      </div>
    </LiveHero>
  )
}
