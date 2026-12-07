import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { SessionNotice, sessionNoticeText } from './SessionNotice'
import reportSource from '../ExecutionReport.tsx?raw'
import detailSource from '../ExecutionDetail.tsx?raw'

describe('Mode Session : mention dans le détail et le rapport', () => {
  it('connexions, échecs et reconnexions, même texte que le PDF', () => {
    expect(sessionNoticeText({ logins: 26, failures: 1, renewals: 3 }, false))
      .toBe('Mode Session : 26 requêtes de connexion, dont 1 connexion échouée ; 3 reconnexions après une session expirée. '
        + 'Ces requêtes ne comptent pas dans les résultats.')
    expect(sessionNoticeText({ logins: 1, failures: 0, renewals: 0 }, true))
      .toBe('Mode Session : 1 requête de connexion. Ces requêtes ne comptent pas dans les résultats. '
        + 'Pendant la montée, elles se sont ajoutées au débit offert à la cible.')
  })

  it('rien hors mode Session', () => {
    expect(sessionNoticeText(null, false)).toBeNull()
    expect(sessionNoticeText({ logins: 0, failures: 0, renewals: 0 }, false)).toBeNull()
    const { container } = render(<SessionNotice session={undefined} stress={false} />)
    expect(container).toBeEmptyDOMElement()
  })

  it('alerte quand des connexions ont échoué', () => {
    render(<SessionNotice session={{ logins: 3, failures: 2, renewals: 0 }} stress={false} />)
    expect(screen.getByTestId('session-notice')).toHaveClass('warning')
  })

  it('affichée dans le détail et le rapport d’exécution', () => {
    expect(detailSource).toContain("<SessionNotice session={execution.session} stress={execution.loadMode === 'STRESS'} />")
    expect(reportSource).toContain('<SessionNotice session={report.session} stress={!!report.stress} />')
  })
})
