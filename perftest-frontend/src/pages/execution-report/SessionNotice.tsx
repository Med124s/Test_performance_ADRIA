import type { BackendSessionCounters } from '../../types/backendContracts'

// Mode Session d'une exécution : connexions des utilisateurs virtuels, hors résultats.

const count = (n: number, one: string, many: string): string => `${n.toLocaleString('fr-FR')} ${n > 1 ? many : one}`

/** Texte de la mention (même texte que le PDF) ; null hors mode Session ou sans aucune connexion. */
export function sessionNoticeText(session: BackendSessionCounters | null | undefined, stress: boolean): string | null {
  if (!session || (session.logins === 0 && session.failures === 0 && session.renewals === 0)) return null
  let text = 'Mode Session : '
    + (session.logins > 0 ? count(session.logins, 'requête de connexion', 'requêtes de connexion') : 'aucune requête de connexion')
  if (session.failures > 0) text += `, dont ${count(session.failures, 'connexion échouée', 'connexions échouées')}`
  if (session.renewals > 0) text += ` ; ${count(session.renewals, 'reconnexion', 'reconnexions')} après une session expirée`
  text += '. Ces requêtes ne comptent pas dans les résultats.'
  // Mode stress : les connexions des nouveaux utilisateurs virtuels ne sont pas pilotées par la montée.
  if (stress && session.logins > 0) text += ' Pendant la montée, elles se sont ajoutées au débit offert à la cible.'
  return text
}

export function SessionNotice({ session, stress }: { session?: BackendSessionCounters | null; stress: boolean }) {
  const text = sessionNoticeText(session, stress)
  if (!text) return null
  return (
    <div className={`pt-alert-banner ${session && session.failures > 0 ? 'warning' : 'info'} mb-3`} role="note" data-testid="session-notice">
      <i className="bi bi-cookie" aria-hidden="true"></i>
      <span>{text}</span>
    </div>
  )
}
