import type { BackendAuthTokenCounters } from '../../types/backendContracts'

// Jeton de l'application d'une exécution (Connexion auto, OAuth2) : demandes de jeton, hors résultats.

const count = (n: number, one: string, many: string): string => `${n.toLocaleString('fr-FR')} ${n > 1 ? many : one}`

/** Texte de la mention (même texte que le PDF) ; null sans jeton à obtenir. */
export function authTokenNoticeText(token: BackendAuthTokenCounters | null | undefined, stress: boolean): string | null {
  if (!token || token.requests === 0) return null
  let text = `Jeton de l'application : ${count(token.requests, 'demande de jeton', 'demandes de jeton')}`
  if (token.failures > 0) text += `, dont ${count(token.failures, 'échouée', 'échouées')}`
  if (token.earlyRenewals > 0) text += ` ; ${count(token.earlyRenewals, 'jeton renouvelé', 'jetons renouvelés')} avant expiration`
  if (token.renewals > 0) text += ` ; ${count(token.renewals, 'jeton renouvelé', 'jetons renouvelés')} après un refus 401`
  text += '. Ces requêtes ne comptent pas dans les résultats.'
  // Mode stress : les renouvellements ne sont pas pilotés par la montée.
  if (stress && token.requests > 1) text += ' Pendant la montée, elles se sont ajoutées au débit offert à la cible.'
  return text
}

export function AuthTokenNotice({ token, stress }: { token?: BackendAuthTokenCounters | null; stress: boolean }) {
  const text = authTokenNoticeText(token, stress)
  if (!text) return null
  return (
    <div className={`pt-alert-banner ${token && token.failures > 0 ? 'warning' : 'info'} mb-3`} role="note" data-testid="auth-token-notice">
      <i className="bi bi-key" aria-hidden="true"></i>
      <span>{text}</span>
    </div>
  )
}
