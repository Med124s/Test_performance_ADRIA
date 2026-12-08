import { formatDate } from '../utils/dateFormat'
import { useEffect, useState } from 'react'
import { useParams, Link, useNavigate } from 'react-router-dom'
import { Line, Doughnut, Bar } from 'react-chartjs-2'
import {
  Chart as ChartJS,
  CategoryScale,
  LinearScale,
  PointElement,
  LineElement,
  BarElement,
  ArcElement,
  Title,
  Tooltip,
  Legend,
  Filler,
} from 'chart.js'
import TopBar from '../components/TopBar'
import { useAuth } from '../context/AuthContext'
import { BackendExecutionDetailResponse, BackendStepReportEntry } from '../types/backendContracts'
import { useExecutionMonitor } from '../context/ExecutionMonitorContext'
import StepRequestsExplorer from './execution-detail/StepRequestsExplorer'
import { RetentionNotice } from './execution-report/Retention'
import { AuthTokenNotice } from './execution-report/AuthTokenNotice'
import { CsrfNotice } from './execution-report/CsrfNotice'
import { SessionNotice } from './execution-report/SessionNotice'
import StressResultCard from '../components/StressResultCard'
import StressSeriesPanel from '../components/StressSeriesPanel'
import SeriesRunCancelDialog from '../components/SeriesRunCancelDialog'
import { executionsBackendApi } from '../services/api/executionsBackend'
import { ApiError } from '../services/api/httpClient'
import { executionStatusMeta } from '../utils/executionStatus'

ChartJS.register(CategoryScale, LinearScale, PointElement, LineElement, BarElement, ArcElement, Title, Tooltip, Legend, Filler)

/** Réindente le body de réponse en JSON lisible quand c'est possible ;
 * sinon affiche le texte brut tel que reçu de l'API. */
function formatResponseBody(body: string): string {
  try {
    return JSON.stringify(JSON.parse(body), null, 2)
  } catch {
    return body
  }
}

// Les identifiants d'exécution du backend sont des UUID.
const SPRING_UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

function describeApiError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) {
    switch (err.status) {
      case 0:
        return err.message
      case 401:
        return 'Vous devez être connecté pour consulter cette exécution.'
      case 403:
        return "Action refusée : votre rôle ne dispose pas des permissions nécessaires."
      case 404:
        return 'Exécution introuvable (elle a peut-être déjà été supprimée).'
      default:
        return err.status >= 500 ? 'Erreur du serveur LoadPilot. Réessayez plus tard.' : err.message
    }
  }
  return err instanceof Error ? err.message : fallback
}

function formatDurationMs(ms: number | null): string {
  if (ms == null) return '—'
  const totalSec = Math.round(ms / 1000)
  const h = String(Math.floor(totalSec / 3600)).padStart(2, '0')
  const m = String(Math.floor((totalSec % 3600) / 60)).padStart(2, '0')
  const s = String(totalSec % 60).padStart(2, '0')
  return `${h}:${m}:${s}`
}

// Détail d'une exécution : résumé, étapes et requêtes.
function SpringExecutionDetail({ id }: { id: string }) {
  const navigate = useNavigate()
  const monitor = useExecutionMonitor()
  const { authProvider, rawRoles } = useAuth()
  const isKeycloak = authProvider === 'keycloak'
  // Relance réservée au Super administrateur et à l'Ingénieur performance.
  const canWrite = isKeycloak && (rawRoles.includes('ROLE_SUPER_ADMIN') || rawRoles.includes('ROLE_PERFORMANCE_ENGINEER'))

  const [execution, setExecution] = useState<BackendExecutionDetailResponse | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [retrying, setRetrying] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  // Essai d'une série : confirmation, l'annulation interrompt la série.
  const [confirmSeriesCancel, setConfirmSeriesCancel] = useState(false)

  useEffect(() => {
    let cancelled = false
    setLoading(true)
    setError(null)
    // Résumé sans la liste complète des requêtes (des milliers en test de charge) :
    // les requêtes s'affichent par étape, paginées côté serveur (StepRequestsExplorer).
    executionsBackendApi.getSummary(id)
      .then((exec) => {
        if (!cancelled) setExecution(exec)
      })
      .catch((err) => setError(describeApiError(err, 'Exécution introuvable.')))
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [id])

  // Rafraîchissement tant que l'exécution est en attente, en cours ou en pause.
  const isActive = execution?.status === 'QUEUED' || execution?.status === 'RUNNING' || execution?.status === 'PAUSED'
  useEffect(() => {
    if (!isActive) return
    const interval = setInterval(() => {
      executionsBackendApi.getSummary(id).then(setExecution).catch(() => {})
    }, 2000)
    return () => clearInterval(interval)
  }, [id, isActive])

  // Étapes (totaux par étape) : rechargées quand le statut change (fin d'exécution comprise).
  const [steps, setSteps] = useState<BackendStepReportEntry[]>([])
  useEffect(() => {
    if (!execution) return
    let alive = true
    executionsBackendApi.getReport(id).then((r) => { if (alive) setSteps(r.steps) }).catch(() => {})
    return () => { alive = false }
  }, [id, execution?.status])

  const handleRetry = async () => {
    if (!canWrite || retrying) return
    setRetrying(true)
    try {
      const result = await executionsBackendApi.retry(id)
      // Même écran que « Enregistrer et lancer » : suivi en direct de la nouvelle exécution.
      monitor.track(result.id, result.scenarioName)
      navigate(`/executions/live/${result.id}`)
    } catch (err) {
      setError(describeApiError(err, 'Erreur lors de la relance.'))
    } finally {
      setRetrying(false)
    }
  }

  const handleCancel = async () => {
    if (!canWrite || cancelling || !isActive) return
    setCancelling(true)
    try {
      const updated = await executionsBackendApi.cancel(id)
      setExecution((prev) => (prev ? { ...prev, status: updated.status, finishedAt: updated.finishedAt, duration: updated.duration } : prev))
    } catch (err) {
      setError(describeApiError(err, "Erreur lors de l'annulation."))
    } finally {
      setCancelling(false)
      setConfirmSeriesCancel(false)
    }
  }

  if (loading) {
    return (
      <div className="pt-content">
        <div className="pt-empty-state">
          <i className="bi bi-arrow-repeat pt-spin" style={{ fontSize: '28px', color: 'var(--pt-primary)' }}></i>
          <p>Chargement de l'exécution...</p>
        </div>
      </div>
    )
  }

  if (error || !execution) {
    return (
      <div className="pt-content">
        <div className="pt-alert-banner danger">
          <i className="bi bi-exclamation-triangle-fill"></i>
          {error ?? 'Exécution introuvable.'}
        </div>
        <Link to="/executions" className="pt-btn-outline mt-3 d-inline-block">
          <i className="bi bi-arrow-left"></i> Retour aux exécutions
        </Link>
      </div>
    )
  }

  // Statut inconnu : affiché en gris.
  const statusInfo = executionStatusMeta(execution.status)
  const meta = { cls: statusInfo.pill, icon: statusInfo.icon, text: statusInfo.detailLabel }
  const executedSteps = execution.successfulSteps + execution.failedSteps
  // Taux de réussite calculé à partir des compteurs du backend.
  const successRateDisplay = executedSteps > 0 ? (execution.successfulSteps / executedSteps) * 100 : null

  // Débit et taux d'erreurs calculés par le serveur.
  const fmt = (v: number | null | undefined, unit = ''): string => (v == null ? 'N/D' : `${Math.round(v * 100) / 100}${unit}`)

  return (
    <div className="pt-content">
      <div className="d-flex align-items-center justify-content-between mb-3 flex-wrap gap-2">
        <nav aria-label="breadcrumb">
          <ol className="breadcrumb mb-0" style={{ fontSize: '13px' }}>
            <li className="breadcrumb-item"><Link to="/executions" className="text-decoration-none text-muted">Exécutions</Link></li>
            <li className="breadcrumb-item active text-primary fw-semibold" aria-current="page">Détail exécution #{id.slice(0, 8)}</li>
          </ol>
        </nav>
        <TopBar searchPlaceholder="" />
      </div>

      <div className="pt-page-header">
        <div className="page-title">
          <div className="d-flex align-items-center gap-3 flex-wrap">
            <h1>Exécution — {execution.scenarioName}</h1>
            <span className={`pt-pill ${meta.cls}`}><i className={`bi ${meta.icon}`}></i> {meta.text}</span>
          </div>
          <p>
            Scénario <Link to={`/scenarios?q=${encodeURIComponent(execution.scenarioName)}`} className="text-decoration-none">{execution.scenarioName}</Link>
            {' '}— lancée le {formatDate(execution.startedAt, { seconds: true })}
          </p>
        </div>
        <div className="header-actions d-flex gap-2">
          {canWrite && isActive && (
            <button className="pt-btn-outline" style={{ color: 'var(--pt-danger)', borderColor: 'var(--pt-danger)' }} onClick={() => (execution.series ? setConfirmSeriesCancel(true) : handleCancel())} disabled={cancelling}>
              <i className={`bi ${cancelling ? 'bi-arrow-repeat pt-spin' : 'bi-slash-circle'}`}></i> {cancelling ? 'Annulation...' : 'Annuler'}
            </button>
          )}
          {canWrite && (
            <button className="pt-btn-primary" onClick={handleRetry} disabled={retrying}>
              <i className={`bi ${retrying ? 'bi-arrow-repeat pt-spin' : 'bi-arrow-repeat'}`}></i> {retrying ? 'Relance...' : 'Relancer le test'}
            </button>
          )}
        </div>
      </div>

      <div className="pt-card mb-3 py-3 px-3 d-flex align-items-center flex-wrap gap-3">
        <span className="pt-pill success" style={{ fontSize: '13px' }}><i className="bi bi-check-circle-fill"></i> {execution.successfulSteps} étape(s) réussie(s)</span>
        <span className="pt-pill danger" style={{ fontSize: '13px' }}><i className="bi bi-x-circle-fill"></i> {execution.failedSteps} étape(s) échouée(s)</span>
        {execution.totalSteps > executedSteps && (
          <span className="pt-pill neutral" style={{ fontSize: '13px' }} title="Le moteur backend s'arrête à la première étape en échec (stop-on-failure)">
            <i className="bi bi-dash-circle"></i> {execution.totalSteps - executedSteps} étape(s) non exécutée(s)
          </span>
        )}
        {execution.loadMode === 'STRESS' ? (
          <span className="pt-pill neutral" style={{ fontSize: '13px' }}><i className="bi bi-graph-up-arrow"></i> Point de rupture : montée jusqu’à {execution.virtualUsers} VU</span>
        ) : (<>
        <span className="pt-pill neutral" style={{ fontSize: '13px' }}><i className="bi bi-people"></i> {execution.virtualUsers} VU</span>
        <span className="pt-pill neutral" style={{ fontSize: '13px' }}><i className="bi bi-graph-up-arrow"></i> Ramp-up {execution.rampUpSeconds}s</span>
        </>)}
        {execution.durationSeconds != null && (
          <span className="pt-pill neutral" style={{ fontSize: '13px' }}><i className="bi bi-stopwatch"></i> Durée {execution.durationSeconds}s</span>
        )}
        {execution.iterations != null && (
          <span className="pt-pill neutral" style={{ fontSize: '13px' }}><i className="bi bi-arrow-repeat"></i> {execution.iterations} itération(s)</span>
        )}
      </div>
      <StressResultCard stress={execution.stress} />
      {execution.series && <StressSeriesPanel seriesId={execution.series.id} executionId={execution.id} canWrite={canWrite} />}

      <div className="d-flex align-items-center gap-2 mb-2" style={{ fontSize: '11.5px', fontWeight: 700, letterSpacing: '0.06em', color: 'var(--pt-text-muted)' }}>
        <i className="bi bi-speedometer2" style={{ color: 'var(--pt-primary)' }}></i> PERFORMANCE
      </div>
      <div className="row g-3 mb-4">
        {[
          { label: 'Durée totale', value: formatDurationMs(execution.duration), icon: 'bi-clock-history', color: 'blue' },
          { label: 'Étapes exécutées', value: `${executedSteps} / ${execution.totalSteps}`, icon: 'bi-list-check', color: 'purple' },
          { label: 'Taux réussite', value: fmt(successRateDisplay, '%'), icon: 'bi-check-circle', color: 'green' },
          { label: 'Débit', value: fmt(execution.throughputRps ?? null, ' req/s'), icon: 'bi-speedometer2', color: 'blue' },
          { label: "Taux d'erreur", value: fmt(execution.errorRatePercent ?? null, '%'), icon: 'bi-exclamation-triangle', color: 'red' },
        ].map((kpi, idx) => (
          <div className="col-12 col-sm-6 col-md-4 col-xl" key={idx}>
            <div className="pt-stat-card">
              <div className="stat-header">
                <span className="stat-label">{kpi.label}</span>
                <div className={`stat-icon ${kpi.color}`}><i className={`bi ${kpi.icon}`}></i></div>
              </div>
              <div className="stat-value" style={{ fontSize: '22px' }}>{kpi.value}</div>
            </div>
          </div>
        ))}
      </div>

      <RetentionNotice retention={execution.retention} />
      <AuthTokenNotice token={execution.authToken} stress={execution.loadMode === 'STRESS'} />
      <CsrfNotice csrf={execution.csrf} stress={execution.loadMode === 'STRESS'} />
      <SessionNotice session={execution.session} stress={execution.loadMode === 'STRESS'} />
      <StepRequestsExplorer
        executionId={id}
        virtualUsers={execution.virtualUsers}
        steps={steps}
        requestDetailMode={execution.requestDetailMode}
        detailSampleCapReached={!!execution.detailSampleCapReached}
        detailedFailures={execution.detailedFailures ?? 0}
        detailedSamples={execution.detailedSamples ?? 0}
      />
      {confirmSeriesCancel && (
        <SeriesRunCancelDialog scenarioName={execution.scenarioName} busy={cancelling} onConfirm={handleCancel}
          onClose={() => setConfirmSeriesCancel(false)} />
      )}
    </div>
  )
}

function ExecutionDetail() {
  const { id } = useParams()
  return <SpringExecutionDetail id={id ?? ''} />
}

export default ExecutionDetail
