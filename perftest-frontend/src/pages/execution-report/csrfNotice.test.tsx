import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { CsrfNotice, csrfNoticeText } from './CsrfNotice'
import reportSource from '../ExecutionReport.tsx?raw'
import detailSource from '../ExecutionDetail.tsx?raw'

describe('Protection CSRF : mention dans le détail et le rapport', () => {
  it('requêtes ajoutées par LoadPilot, sans jeton, renouvelées après un 403', () => {
    expect(csrfNoticeText({ fetches: 15, failures: 0, renewals: 0 }, false))
      .toBe('Protection CSRF : 15 requêtes de récupération du jeton. Ces requêtes ne comptent pas dans les résultats.')
    expect(csrfNoticeText({ fetches: 1, failures: 1, renewals: 1 }, false))
      .toBe('Protection CSRF : 1 requête de récupération du jeton, dont 1 sans jeton ; 1 jeton renouvelé après un refus 403. '
        + 'Ces requêtes ne comptent pas dans les résultats.')
    expect(csrfNoticeText({ fetches: 4, failures: 0, renewals: 2 }, false)).toContain('2 jetons renouvelés après un refus 403')
  })

  it('test de stress : signalées comme ajoutées au débit offert', () => {
    expect(csrfNoticeText({ fetches: 1200, failures: 0, renewals: 0 }, true))
      .toMatch(/requêtes de récupération du jeton\. .*Pendant la montée, elles se sont ajoutées au débit offert à la cible\.$/)
  })

  it('rien sans protection, ni si elle n’a rien envoyé', () => {
    expect(csrfNoticeText(null, false)).toBeNull()
    expect(csrfNoticeText({ fetches: 0, failures: 0, renewals: 0 }, true)).toBeNull()
    const { container } = render(<CsrfNotice csrf={undefined} stress={false} />)
    expect(container).toBeEmptyDOMElement()
  })

  it('alerte quand des récupérations ont échoué', () => {
    render(<CsrfNotice csrf={{ fetches: 3, failures: 2, renewals: 0 }} stress={false} />)
    expect(screen.getByTestId('csrf-notice')).toHaveClass('warning')
  })

  it('affichée dans le détail et le rapport d’exécution', () => {
    expect(detailSource).toContain("<CsrfNotice csrf={execution.csrf} stress={execution.loadMode === 'STRESS'} />")
    expect(reportSource).toContain('<CsrfNotice csrf={report.csrf} stress={!!report.stress} />')
  })
})
