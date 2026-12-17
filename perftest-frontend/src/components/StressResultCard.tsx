import { ReactNode } from 'react'
import { BackendBreakpointCriterion, BackendStressOutcome, BackendStressResult } from '../types/backendContracts'
import InfoTip from './InfoTip'
import {
  LIMIT_LABELS, formatElapsed, formatMsValue, formatRps, stressPrecisionAdvice, stressPrecisionOf, stressRampLabel, stressSynthesisLine,
} from '../utils/stressResult'
import { formatNumber } from '../utils/numberFormat'
import './StressResultCard.css'

// Résultat d'un test de stress sur trois niveaux : la valeur et sa précision ; au moment de la rupture, les valeurs brutes
// (temps de réponse, débit obtenu, refus) avec la cause en évidence ; en pied de carte, le début de l'anomalie et la montée.

const OUTCOME: Record<BackendStressOutcome | 'NONE', { tone: string; icon: string; label: string; tip?: string }> = {
  BREAKPOINT: {
    tone: 'warning', icon: 'bi-lightning-charge-fill', label: 'Point de rupture',
    tip: 'Débit envoyé à l’application quand la rupture a commencé. Plus la montée est lente, plus ce point est précis.',
  },
  NO_BREAKPOINT: {
    tone: 'success', icon: 'bi-shield-check', label: 'Aucune rupture',
    tip: 'L’application a tenu jusqu’à une limite du serveur : elle supporte au moins cette charge, peut-être davantage.',
  },
  INCONCLUSIVE: { tone: 'neutral', icon: 'bi-cpu', label: 'Non concluant : LoadPilot saturé' },
  BASELINE_UNUSABLE: { tone: 'danger', icon: 'bi-x-octagon', label: 'Mesure de référence impossible' },
  NONE: { tone: 'neutral', icon: 'bi-slash-circle', label: 'Test de stress interrompu' },
}

const SIGNS_TIP = 'Valeurs mesurées pendant les 5 secondes où la rupture a commencé. '
  + 'Temps de réponse : 95 % des requêtes ont répondu plus vite. « Normalement » : mesuré au début du test, à faible charge. '
  + 'Requêtes refusées : délais dépassés, connexions refusées, réponses 429, 502, 503 ou 504.'

function Sign({ label, value, foot, cause, testId }: { label: string; value: string; foot?: string | null; cause: boolean; testId: string }) {
  return (
    <div className={`sr-sign${cause ? ' cause' : ''}`} data-testid={testId}>
      <div className="sr-sign-head"><span>{label}</span>{cause && <span className="sr-cause">cause de la rupture</span>}</div>
      <div className="sr-sign-value">{value}</div>
      {foot && <div className="sr-sign-foot">{foot}</div>}
    </div>
  )
}

export default function StressResultCard({ stress }: { stress?: BackendStressResult | null }) {
  if (!stress) return null
  const outcome = OUTCOME[stress.outcome ?? 'NONE']
  const breakpoint = stress.outcome === 'BREAKPOINT'
  const precision = stressPrecisionOf(stress)
  const synthesis = stressSynthesisLine(stress)
  const cause = (c: BackendBreakpointCriterion) => stress.criteria.includes(c)
  const advice = stress.precisionWarning ? stressPrecisionAdvice(stress.precisionWarning) : ''

  let value: ReactNode = null
  if (breakpoint && stress.offeredRps != null) {
    value = (
      <>
        <b>≈ {formatNumber(stress.offeredRps, 1)}</b><span className="sr-unit">req/s</span>
        {precision != null && (
          <span className={`sr-chip${stress.precisionWarning ? ' low' : ''}`} title="Précision du point de rupture">
            <i className="bi bi-crosshair" aria-hidden="true"></i>± {formatRps(precision)}
          </span>
        )}
      </>
    )
  } else if (stress.outcome === 'NO_BREAKPOINT' && stress.peakOfferedRps != null) {
    value = <><b>≥ {formatNumber(stress.peakOfferedRps, 1)}</b><span className="sr-unit">req/s</span><span className="sr-chip">borne basse</span></>
  }

  const details: ReactNode[] = []
  if (breakpoint && stress.onsetSeconds != null) {
    details.push(<span key="onset"><i className="bi bi-clock-history" aria-hidden="true"></i>Anomalie à <b>{formatElapsed(stress.onsetSeconds)}</b>
      {stress.detectedSeconds != null && <>, confirmée à <b>{formatElapsed(stress.detectedSeconds)}</b></>}</span>)
  }
  if (stress.rampRpsPerSecond != null) {
    details.push(<span key="ramp"><i className="bi bi-graph-up-arrow" aria-hidden="true"></i>Montée <b>{stressRampLabel(stress.rampRpsPerSecond, false)}</b></span>)
  }
  if (stress.outcome === 'NO_BREAKPOINT' && stress.limit) {
    details.push(<span key="limit"><i className="bi bi-flag" aria-hidden="true"></i>Arrêt à la limite <b>{LIMIT_LABELS[stress.limit]}</b></span>)
  }
  if (!breakpoint && stress.outcome !== 'NO_BREAKPOINT' && stress.peakVirtualUsers != null) {
    details.push(<span key="peak"><i className="bi bi-people" aria-hidden="true"></i>Au plus <b>{formatNumber(stress.peakVirtualUsers, 0)} utilisateur(s) virtuel(s)</b>
      {stress.peakOfferedRps != null && <> et <b>{formatRps(stress.peakOfferedRps)}</b> envoyées</>}</span>)
  }

  return (
    <section className={`pt-card mb-4 sr-card sr-tone-${outcome.tone}`} data-testid="stress-result" aria-labelledby="stress-result-label">
      <div className="sr-hero">
        <span className="sr-icon" aria-hidden="true"><i className={`bi ${outcome.icon}`}></i></span>
        <div className="sr-hero-text">
          <h2 className="sr-label" id="stress-result-label">{outcome.label}{outcome.tip && <InfoTip text={outcome.tip} />}</h2>
          {value && <div className="sr-value" data-testid="stress-value">{value}</div>}
          {synthesis && <p className="sr-synthesis" data-testid="stress-synthesis">{synthesis}</p>}
        </div>
      </div>
      {stress.precisionWarning && (
        <div className="sr-warning" data-testid="stress-precision-warning">
          <i className="bi bi-exclamation-triangle-fill" aria-hidden="true"></i>
          {advice === stress.precisionWarning ? <span>{advice}</span>
            : <span><b>Précision faible</b>{advice.startsWith(',') ? '' : ' '}{advice}</span>}
        </div>
      )}
      {breakpoint && (
        <div className="sr-signs-block">
          <div className="sr-signs-label">Au moment de la rupture<InfoTip text={SIGNS_TIP} /></div>
          <div className="sr-signs">
            <Sign testId="sign-response" label="Temps de réponse" value={formatMsValue(stress.p95Ms)} cause={cause('RESPONSE_TIME')}
              foot={stress.baselineP95Ms != null ? `normalement ${formatMsValue(stress.baselineP95Ms)}` : null} />
            <Sign testId="sign-throughput" label="Débit obtenu" value={formatRps(stress.throughputRps)} cause={cause('THROUGHPUT')}
              foot={(stress.windowOfferedRps ?? stress.offeredRps) != null ? `sur ${formatRps(stress.windowOfferedRps ?? stress.offeredRps)} envoyées` : null} />
            <Sign testId="sign-refusals" label="Requêtes refusées" cause={cause('REFUSALS')} foot="délais dépassés ou refus du serveur"
              value={stress.refusalPercent == null ? '—' : `${formatNumber(stress.refusalPercent, 1)} %`} />
          </div>
        </div>
      )}
      {details.length > 0 && <div className="sr-details" data-testid="stress-details">{details}</div>}
    </section>
  )
}
