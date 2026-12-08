import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { AuthTokenNotice, authTokenNoticeText } from './AuthTokenNotice'
import reportSource from '../ExecutionReport.tsx?raw'
import detailSource from '../ExecutionDetail.tsx?raw'

describe('Jeton de l’application : mention dans le détail et le rapport', () => {
  it('demandes, échecs et renouvellements, même texte que le PDF', () => {
    expect(authTokenNoticeText({ requests: 7, failures: 1, earlyRenewals: 4, renewals: 1 }, false))
      .toBe("Jeton de l'application : 7 demandes de jeton, dont 1 échouée ; 4 jetons renouvelés avant expiration ; "
        + '1 jeton renouvelé après un refus 401. Ces requêtes ne comptent pas dans les résultats.')
    expect(authTokenNoticeText({ requests: 1, failures: 0, earlyRenewals: 0, renewals: 0 }, true))
      .toBe("Jeton de l'application : 1 demande de jeton. Ces requêtes ne comptent pas dans les résultats.")
    expect(authTokenNoticeText({ requests: 3, failures: 0, earlyRenewals: 2, renewals: 0 }, true))
      .toContain('Pendant la montée, elles se sont ajoutées au débit offert à la cible.')
  })

  it('rien sans jeton à obtenir', () => {
    expect(authTokenNoticeText(null, false)).toBeNull()
    const { container } = render(<AuthTokenNotice token={undefined} stress={false} />)
    expect(container).toBeEmptyDOMElement()
  })

  it('alerte quand une demande a échoué', () => {
    render(<AuthTokenNotice token={{ requests: 2, failures: 1, earlyRenewals: 0, renewals: 0 }} stress={false} />)
    expect(screen.getByTestId('auth-token-notice')).toHaveClass('warning')
  })

  it('affichée dans le détail et le rapport d’exécution', () => {
    expect(detailSource).toContain("<AuthTokenNotice token={execution.authToken} stress={execution.loadMode === 'STRESS'} />")
    expect(reportSource).toContain('<AuthTokenNotice token={report.authToken} stress={!!report.stress} />')
  })
})
