import type { BackendCsrfCounters } from '../../types/backendContracts'

// Protection CSRF d'une exécution : requêtes ajoutées par LoadPilot, hors résultats.

const count = (n: number, one: string, many: string): string => `${n.toLocaleString('fr-FR')} ${n > 1 ? many : one}`

/** Texte de la mention ; null sans protection ou si elle n'a envoyé aucune requête. */
export function csrfNoticeText(csrf: BackendCsrfCounters | null | undefined, stress: boolean): string | null {
  if (!csrf || (csrf.fetches === 0 && csrf.failures === 0 && csrf.renewals === 0)) return null
  let text = 'Protection CSRF : '
    + (csrf.fetches > 0 ? count(csrf.fetches, 'requête de récupération du jeton', 'requêtes de récupération du jeton')
      : 'aucune requête de récupération du jeton')
  if (csrf.failures > 0) text += `, dont ${csrf.failures.toLocaleString('fr-FR')} sans jeton`
  if (csrf.renewals > 0) text += ` ; ${count(csrf.renewals, 'jeton renouvelé', 'jetons renouvelés')} après un refus 403`
  text += '. Ces requêtes ne comptent pas dans les résultats.'
  // Mode stress : la récupération n'est pas pilotée par la montée.
  if (stress && csrf.fetches > 0) text += ' Pendant la montée, elles se sont ajoutées au débit offert à la cible.'
  return text
}

export function CsrfNotice({ csrf, stress }: { csrf?: BackendCsrfCounters | null; stress: boolean }) {
  const text = csrfNoticeText(csrf, stress)
  if (!text) return null
  return (
    <div className={`pt-alert-banner ${csrf && csrf.failures > 0 ? 'warning' : 'info'} mb-3`} role="note" data-testid="csrf-notice">
      <i className="bi bi-shield-lock" aria-hidden="true"></i>
      <span>{text}</span>
    </div>
  )
}
