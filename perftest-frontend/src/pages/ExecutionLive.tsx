import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { executionsBackendApi } from '../services/api/executionsBackend'
import { ApiError } from '../services/api/httpClient'
import { useAuth } from '../context/AuthContext'
import { useToast } from '../context/ToastContext'
import { liveStatusLabel, isTerminal, useExecutionMonitor } from '../context/ExecutionMonitorContext'
import { SERIES_RUN_CANCEL_WARNING } from '../utils/stressSeries'
import { executionStatusMeta } from '../utils/executionStatus'
import { formatPause, formatStartedAt } from '../utils/dateFormat'
import { formatNumber, formatShare } from '../utils/numberFormat'
import { NoFailedSteps, OnlyFailedToggle, StepPagerFooter, useStepPaging } from '../components/StepTablePager'
import LiveResources from '../components/application-monitoring/LiveResources'
import InjectorAlert from '../components/InjectorAlert'
import LiveProgress from '../components/LiveProgress'
import LiveStress from '../components/LiveStress'
import StressResultCard from '../components/StressResultCard'
import StressSeriesPanel from '../components/StressSeriesPanel'

// Suivi en direct d'une exécution (/executions/live/:id).

/** Message pour un refus d'action (annuler, mettre en pause, reprendre). */
export function describeActionError(err: unknown, action: 'cancel' | 'pause' | 'resume'): string {
  const verb = action === 'cancel' ? 'Annulation' : action === 'pause' ? 'Mise en pause' : 'Reprise'
  if (err instanceof ApiError) {
    const serverExplained = !err.message.startsWith(`Erreur ${err.status} sur`)
    if (serverExplained) return err.message
    if (err.status === 404) {
      return action === 'cancel'
        ? 'Exécution introuvable (elle a peut-être été supprimée).'
        : `${verb} indisponible : le serveur LoadPilot ne connaît pas encore cette action. Redémarrez le backend avec la dernière version.`
    }
    if (err.status === 403) return `${verb} refusée : votre rôle ne le permet pas.`
    if (err.status === 0) return err.message
  }
  return `${verb} impossible.`
}

interface LiveStepRow {
  key: string
  name: string
  method: string | null
  total: number
  ok: number
  ko: number
  avg: number | null
}

function Tile({ tone, icon, value, label, extra, valueTone, testId }: {
  tone: 'primary' | 'success' | 'danger' | 'info' | 'warning'
  icon: string
  value: string
  label: string
  extra?: string | null
  valueTone?: 'ok' | 'ko'
  testId: string
}) {
  return (
    <div className={`em-tile tone-${tone}`} data-testid={testId}>
      <span className="em-tile-icon" aria-hidden="true"><i className={`bi ${icon}`}></i></span>
      <div>
        <strong className={valueTone}>{value}{extra && <em>{extra}</em>}</strong>
        <span>{label}</span>
      </div>
    </div>
  )
}

function ExecutionLive() {
  const { id = '' } = useParams()
  const { executions, track } = useExecutionMonitor()
  const navigate = useNavigate()
  const { rawRoles } = useAuth()
  const { showToast } = useToast()
  const [confirmCancel, setConfirmCancel] = useState(false)
  const [busy, setBusy] = useState<null | 'cancel' | 'pause' | 'resume'>(null)
  const [now, setNow] = useState(() => Date.now())
  const canWrite = rawRoles.includes('ROLE_SUPER_ADMIN') || rawRoles.includes('ROLE_PERFORMANCE_ENGINEER')

  useEffect(() => { if (id) track(id) }, [id, track])

  const execution = executions[id]
  const status = execution?.status ?? null
  const paused = status?.status === 'PAUSED'

  // Compteur « en pause depuis » rafraîchi chaque seconde entre deux interrogations du serveur.
  useEffect(() => {
    if (!paused) return
    setNow(Date.now())
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [paused])

  const live = status?.live ?? null
  const finished = isTerminal(status)
  const stress = status?.loadMode === 'STRESS'
  const stressLive = !finished ? status?.stressLive ?? null : null
  const total = live ? live.requests : status?.totalRequests ?? 0
  const successes = live ? live.successes : status?.successfulRequests ?? 0
  const failures = live ? live.failures : status?.failedRequests ?? 0
  const report = execution?.report ?? null
  const avg = live?.avgResponseTimeMs ?? report?.statistics.avgResponseTime ?? null
  // Pendant le test, le temps de réponse moyen est une jauge de la carte principale ; sinon, une tuile.
  const avgInHero = !finished && live != null
  const throughput = live ? live.throughputRps : report?.statistics.throughput ?? null
  const steps: LiveStepRow[] = live
    ? live.steps.map((s, i) => ({ key: s.stepId ?? `${i}-${s.name}`, name: s.name, method: s.method, total: s.requests, ok: s.successes, ko: s.failures, avg: s.avgResponseTimeMs }))
    : (report?.steps ?? []).map((s, i) => ({ key: s.stepId ?? `${i}-${s.stepName}`, name: s.stepName, method: s.method, total: s.total, ok: s.success, ko: s.failed, avg: s.avgResponseTime }))
  const paging = useStepPaging(steps, (s) => s.ko > 0)
  const pausedForMs = paused && status?.pausedAt ? Math.max(0, now - new Date(status.pausedAt).getTime()) : 0
  const statusMeta = executionStatusMeta(status?.status)

  const run = async (action: 'cancel' | 'pause' | 'resume') => {
    setBusy(action)
    try {
      if (action === 'cancel') {
        await executionsBackendApi.cancel(id)
        showToast('Annulation demandée : les utilisateurs virtuels s’arrêtent.', 'success')
        setConfirmCancel(false)
      } else if (action === 'pause') {
        await executionsBackendApi.pause(id)
        setNow(Date.now())
        showToast('Exécution en pause : plus aucune nouvelle requête n’est envoyée.', 'success')
      } else {
        await executionsBackendApi.resume(id)
        showToast('Exécution reprise là où elle s’était arrêtée.', 'success')
      }
    } catch (err) {
      showToast(describeActionError(err, action), 'danger')
    } finally {
      setBusy(null)
    }
  }

  return (
    <div className="pt-content">
      <div className="d-flex align-items-start justify-content-between flex-wrap gap-3 mb-3">
        <div>
          <Link to="/executions" className="pt-btn-ghost mb-2" style={{ display: 'inline-flex', gap: '0.35rem' }}>
            <i className="bi bi-arrow-left"></i> Exécutions
          </Link>
          <h1 style={{ fontSize: '22px', fontWeight: 700, margin: 0 }}>{execution?.scenarioName || status?.scenarioName || 'Exécution'}</h1>
          <div className="em-meta" aria-live="polite">
            {status ? (
              <span className={`pt-pill ${statusMeta.pill} em-status-pill`} data-testid="live-status">
                {status.status === 'RUNNING' ? <span className="em-pulse" aria-hidden="true"></span> : <i className={`bi ${statusMeta.icon}`} aria-hidden="true"></i>}
                {liveStatusLabel(status.status)}
              </span>
            ) : <span className="em-muted">Connexion…</span>}
            {stress && <span className="pt-pill em-mode-pill"><i className="bi bi-graph-up-arrow" aria-hidden="true"></i>Point de rupture</span>}
            {status?.series && <span className="pt-pill neutral">Essai {status.series.index} d’une série</span>}
            {status && !stress && (
              <span className="em-muted">
                {status.virtualUsers} utilisateur(s) · ramp-up {status.rampUpSeconds ?? 0} s
                {status.durationSeconds ? ` · durée ${status.durationSeconds} s` : ''}{status.iterations ? ` · ${status.iterations} itération(s)` : ''}
              </span>
            )}
            {status?.startedAt && formatStartedAt(status.startedAt) && <span className="em-muted">{stress ? '' : '· '}lancé {formatStartedAt(status.startedAt)}</span>}
          </div>
          {execution?.connectionError && <div className="sw-field-error">Connexion au serveur perdue : nouvelle tentative chaque seconde…</div>}
        </div>
        <div className="d-flex gap-2 flex-wrap">
          {!finished && canWrite && !stress && (status?.status === 'RUNNING' || paused) && (
            paused ? (
              <button type="button" className="pt-btn-primary" onClick={() => run('resume')} disabled={busy !== null}>
                {busy === 'resume' ? <span className="spinner-border spinner-border-sm"></span> : <i className="bi bi-play-fill"></i>} Reprendre
              </button>
            ) : (
              <button type="button" className="pt-btn-warning" onClick={() => run('pause')} disabled={busy !== null}>
                {busy === 'pause' ? <span className="spinner-border spinner-border-sm"></span> : <i className="bi bi-pause-fill"></i>} Pause
              </button>
            )
          )}
          {!finished && canWrite && (
            <button type="button" className="pt-btn-danger" onClick={() => setConfirmCancel(true)} disabled={!status || busy !== null}>
              <i className="bi bi-stop-circle"></i> Annuler l’exécution
            </button>
          )}
          {finished && (
            <>
              <Link className="pt-btn-outline" to={`/executions/detail/${id}`}>Voir le détail de l’exécution</Link>
              <Link className="pt-btn-primary" to={`/executions/report/${id}`}>Voir le rapport</Link>
            </>
          )}
        </div>
      </div>

      {paused && (
        <div className="em-paused-banner mb-3" role="status">
          <i className="bi bi-pause-circle-fill" aria-hidden="true"></i>
          <span><strong>En pause</strong> depuis {formatPause(pausedForMs)} : plus aucune nouvelle requête n’est envoyée.
            Le temps de pause n’est pas compté dans la durée du test.</span>
        </div>
      )}
      {!finished && <InjectorAlert injector={status?.injector} />}

      {status?.series && (
        <StressSeriesPanel seriesId={status.series.id} executionId={id} canWrite={canWrite}
          onRunStarted={(next) => { track(next); navigate(`/executions/live/${next}`, { replace: true }) }} />
      )}
      {stressLive ? <LiveStress live={stressLive} avgResponseTimeMs={avg} /> : <LiveProgress status={status} avgResponseTimeMs={avg} />}
      {finished && <StressResultCard stress={status?.stress} />}
      <LiveResources resources={status?.resources} finished={finished} />

      <h2 className="em-section-label">Requêtes</h2>
      <div className="em-tiles mb-3">
        <Tile testId="tile-requests" tone="primary" icon="bi-send" value={formatNumber(total, 0)} label="envoyées" />
        <Tile testId="tile-successes" tone="success" icon="bi-check-circle" value={formatNumber(successes, 0)} label="succès" valueTone="ok" />
        <Tile testId="tile-failures" tone="danger" icon="bi-x-circle" value={formatNumber(failures, 0)} label="échecs"
          valueTone={failures ? 'ko' : undefined} extra={failures && total ? formatShare(failures, total) : null} />
        <Tile testId="tile-throughput" tone="info" icon="bi-activity" value={formatNumber(throughput, 1)}
          label={live ? (stress ? 'req/s obtenues (5 dernières s)' : 'req/s (5 dernières s)') : 'req/s (moyenne)'} />
        {!avgInHero && <Tile testId="tile-response" tone="warning" icon="bi-stopwatch" value={avg != null ? `${formatNumber(avg, 0)} ms` : '—'} label="temps de réponse moyen" />}
      </div>

      <h2 className="em-section-label">Détail par étape</h2>
      <div className="pt-card em-steps" style={{ padding: 0 }}>
        <div className="em-steps-head">
          <h3 className="em-steps-title">Étapes{steps.length > 0 && <span className="em-count">{steps.length}</span>}</h3>
          {steps.length > 0 && <OnlyFailedToggle paging={paging} id="live-only-failed" />}
        </div>
        {steps.length === 0 ? (
          <div className="pt-empty-state"><p>{finished ? 'Aucune requête enregistrée.' : 'En attente des premières requêtes…'}</p></div>
        ) : (
          <>
            <div className="pt-table-wrapper">
              <table className="pt-table em-steps-table">
                <thead>
                  <tr><th>Étape</th><th className="num">Requêtes</th><th className="num">Taux de succès</th><th className="num">Échecs</th><th className="num">Temps moyen</th></tr>
                </thead>
                <tbody>
                  {paging.pageItems.length === 0 ? <NoFailedSteps colSpan={5} /> : paging.pageItems.map(({ item: s, number }) => {
                    const state = s.total === 0 ? 'Pas encore exécutée' : s.ko === 0 ? 'Aucun échec' : s.ok === 0 ? 'Toutes en échec' : 'Échecs partiels'
                    return (
                      <tr key={s.key}>
                        <td>
                          <span className="em-step-index">{number}</span>
                          {s.method && <span className={`em-method em-method-${s.method.toLowerCase()}`}>{s.method}</span>}{s.name}
                        </td>
                        <td className="num">{formatNumber(s.total, 0)}</td>
                        <td className="num">
                          {s.total === 0 ? '—' : (
                            <span className="em-rate" title={state}>
                              <span className="em-rate-bar" aria-hidden="true"><i style={{ width: `${(s.ok / s.total) * 100}%` }}></i></span>
                              <span className="em-rate-value">{formatShare(s.ok, s.total)}</span>
                            </span>
                          )}
                        </td>
                        <td className={`num ${s.ko ? 'em-ko' : 'em-zero'}`}>{formatNumber(s.ko, 0)}</td>
                        <td className="num">{s.avg != null ? `${formatNumber(s.avg, 0)} ms` : '—'}</td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
            <StepPagerFooter paging={paging} />
          </>
        )}
      </div>

      {confirmCancel && (
        <div className="modal fade show d-block em-backdrop" tabIndex={-1} role="dialog" aria-modal="true" aria-labelledby="em-cancel-title">
          <div className="modal-dialog modal-dialog-centered">
            <div className="modal-content em-modal">
              <div className="modal-body p-4">
                <h5 id="em-cancel-title">Annuler l’exécution ?</h5>
                <p className="em-muted mb-0">
                  Les utilisateurs virtuels s’arrêtent immédiatement et l’exécution passe à « Annulé ».
                  Ses résultats partiels ne sont pas conservés (ni détail ni rapport).
                </p>
                {status?.series && <p className="em-muted mt-2 mb-0" data-testid="series-cancel-warning"><strong>{SERIES_RUN_CANCEL_WARNING}</strong></p>}
              </div>
              <div className="modal-footer">
                <button type="button" className="pt-btn-ghost" onClick={() => setConfirmCancel(false)} disabled={busy === 'cancel'}>
                  {paused ? 'Garder en pause' : 'Continuer l’exécution'}
                </button>
                <button type="button" className="pt-btn-danger" onClick={() => run('cancel')} disabled={busy === 'cancel'}>
                  {busy === 'cancel' ? <span className="spinner-border spinner-border-sm"></span> : <i className="bi bi-stop-circle"></i>} Annuler l’exécution
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

export default ExecutionLive
