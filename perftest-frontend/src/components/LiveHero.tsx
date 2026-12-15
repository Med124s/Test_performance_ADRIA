import { ReactNode } from 'react'
import InfoTip from './InfoTip'

// Carte principale du suivi en direct (point de rupture, progression, ressources) : en-tête et jauges.

export function LiveHero({ testId, icon, title, tip, aside, children }: {
  testId: string
  icon: string
  title: string
  tip?: string
  aside?: ReactNode
  children: ReactNode
}) {
  return (
    <section className="pt-card em-hero mb-3" data-testid={testId} aria-labelledby={`${testId}-title`}>
      <div className="em-hero-head">
        <h2 className="em-hero-title" id={`${testId}-title`}>
          <span className="em-hero-icon" aria-hidden="true"><i className={`bi ${icon}`}></i></span>
          {title}
          {tip && <InfoTip text={tip} />}
        </h2>
        {aside && <div className="em-hero-aside">{aside}</div>}
      </div>
      <div className="em-hero-body">{children}</div>
    </section>
  )
}

/** Valeur clé avec, si "percent" est donné, une barre jusqu'à sa limite. */
export function LiveGauge({ testId, icon, label, value, unit, percent, foot, footRight }: {
  testId?: string
  icon: string
  label: string
  value: ReactNode
  unit?: string
  percent?: number | null
  foot?: ReactNode
  footRight?: ReactNode
}) {
  return (
    <div className="em-gauge" data-testid={testId}>
      <div className="em-gauge-label"><i className={`bi ${icon}`} aria-hidden="true"></i>{label}</div>
      <div className="em-gauge-value">{value}{unit && <small> {unit}</small>}</div>
      {percent != null && (
        <div className="em-gauge-bar" aria-hidden="true"><i style={{ width: `${Math.min(100, Math.max(0, percent))}%` }}></i></div>
      )}
      {(foot != null || footRight != null) && (
        <div className="em-gauge-foot"><span>{foot}</span><span>{footRight}</span></div>
      )}
    </div>
  )
}
