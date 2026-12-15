import { BackendExecutionStatusResponse } from '../types/backendContracts'
import { LiveGauge, LiveHero } from './LiveHero'
import { formatNumber } from '../utils/numberFormat'
import { isTerminal, progressOf } from '../context/ExecutionMonitorContext'
import { executionStatusMeta } from '../utils/executionStatus'
import { formatPause } from '../utils/dateFormat'
import { stressOutcomeTitle } from '../utils/stressResult'

// Progression d'une exécution (charge manuelle, attente du démarrage, fin de test) : barre, utilisateurs, temps de réponse, itérations.

const BAR_TONE = { ok: 'ok', warn: 'warn', ko: 'ko', neutral: 'ko', active: '' } as const

export default function LiveProgress({ status, avgResponseTimeMs }: { status: BackendExecutionStatusResponse | null; avgResponseTimeMs: number | null }) {
  const progress = progressOf(status)
  const finished = isTerminal(status)
  const paused = status?.status === 'PAUSED'
  const live = status?.live ?? null
  const planned = status?.plannedIterations ?? null
  return (
    <LiveHero testId="live-progress" icon="bi-bar-chart-steps" title="Progression"
      aside={<span data-testid="progress-label">{progress.label}</span>}>
      <div>
        {progress.percent != null && <div className="em-progress-value">{progress.percent} %</div>}
        <div className="em-progress lg" role="progressbar" aria-label="Progression" aria-valuemin={0} aria-valuemax={100} aria-valuenow={progress.percent ?? undefined}>
          <div className={`em-progress-bar ${progress.percent == null && !paused ? 'indeterminate' : ''} ${paused ? 'paused' : ''} ${finished ? BAR_TONE[executionStatusMeta(status?.status).tone] : ''}`}
            style={{ width: `${progress.percent ?? 30}%` }}></div>
        </div>
      </div>
      {/* Test de stress : le titre du résultat seulement, le détail est dans la carte de résultat. */}
      {finished && status?.stress ? <div className="em-hero-note" data-testid="progress-outcome">{stressOutcomeTitle(status.stress)}</div>
        : finished && status?.errorMessage && status.status !== 'SUCCESS' && <div className="em-hero-note">{status.errorMessage}</div>}
      {status && status.pausedDurationMs > 0 && !paused && (
        <div className="em-hero-note">Temps passé en pause : {formatPause(status.pausedDurationMs)} (non compté dans la durée ni dans le débit).</div>
      )}
      {live && !finished && status && (
        <div className="em-gauges">
          <LiveGauge testId="gauge-vus" icon="bi-people" label="Utilisateurs actifs" value={formatNumber(live.activeVirtualUsers, 0)} unit={`/ ${formatNumber(status.virtualUsers, 0)}`}
            percent={status.virtualUsers > 0 ? (live.activeVirtualUsers / status.virtualUsers) * 100 : null}
            foot={status.rampUpSeconds ? `démarrage étalé sur ${status.rampUpSeconds} s` : 'tous démarrés d’emblée'} />
          <LiveGauge testId="gauge-response" icon="bi-stopwatch" label="Temps de réponse moyen"
            value={avgResponseTimeMs != null ? formatNumber(avgResponseTimeMs, 0) : '—'} unit={avgResponseTimeMs != null ? 'ms' : undefined} foot="depuis le début du test" />
          <LiveGauge testId="gauge-iterations" icon="bi-arrow-repeat" label="Itérations terminées" value={formatNumber(live.completedIterations, 0)}
            percent={planned ? (live.completedIterations / planned) * 100 : null}
            foot={planned ? `sur ${formatNumber(planned, 0)} prévues` : 'jusqu’à la fin de la durée'} />
        </div>
      )}
    </LiveHero>
  )
}
