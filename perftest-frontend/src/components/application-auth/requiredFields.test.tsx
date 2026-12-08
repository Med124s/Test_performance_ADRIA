import { cleanup, render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import ApplicationAuthFields, { AuthForm, EMPTY_AUTH_FORM } from './ApplicationAuthFields'
import { BackendApplicationAuthType } from '../../types/backendContracts'
import { allInfoTipTexts, infoTipText } from '../infoTipTestUtils'

// Champs obligatoires de l'authentification : libellé relié au champ, astérisque rouge, champ annoncé obligatoire.

const renderType = (type: BackendApplicationAuthType, patch: Partial<AuthForm> = {}) =>
  render(<ApplicationAuthFields value={{ ...EMPTY_AUTH_FORM, type, ...patch }} onChange={() => {}} errors={{}} showErrors={false} />)

const REQUIRED: [BackendApplicationAuthType, RegExp[]][] = [
  ['BEARER_TOKEN', [/^Jeton/, /^Endpoint de vérification/]],
  ['API_KEY', [/^Nom/, /^Valeur de la clé/, /^Endpoint de vérification/]],
  ['BASIC', [/^Utilisateur/, /^Mot de passe/, /^Endpoint de vérification/]],
  ['LOGIN_TOKEN', [/^Endpoint de connexion/, /^Identifiants envoyés/, /^Chemin du token/]],
  ['SESSION_LOGIN', [/^Endpoint de connexion/, /^Identifiants envoyés/]],
  ['OAUTH2_CLIENT_CREDENTIALS', [/^Point de jeton/, /^Identifiant du client/, /^Secret du client/]],
]

describe('Authentification : champs obligatoires', () => {
  it.each(REQUIRED)('%s : libellé relié au champ, astérisque rouge, aria-required', (type, labels) => {
    renderType(type)
    for (const label of labels) {
      const field = screen.getByLabelText(label)
      expect(field).toHaveAttribute('aria-required', 'true')
      const mark = document.querySelector(`label[for="${field.id}"] .pt-required`)
      expect(mark?.textContent).toBe('*')
      expect(mark).toHaveAttribute('aria-hidden', 'true')
    }
    cleanup()
  })

  it('facultatifs sans astérisque ; chaque libellé de champ est relié à son champ', () => {
    renderType('LOGIN_TOKEN')
    for (const label of [/^En-tête\s*optionnel$/, /^Préfixe\s*optionnel$/]) {
      const field = screen.getByLabelText(label)
      expect(field).not.toHaveAttribute('aria-required')
      expect(document.querySelector(`label[for="${field.id}"] .pt-required`)).toBeNull()
      expect(document.querySelector(`label[for="${field.id}"] .pt-optional`)?.textContent).toBe('optionnel')
    }
    for (const type of REQUIRED.map(([t]) => t)) {
      cleanup()
      renderType(type)
      document.querySelectorAll('label.aa-label').forEach((label) => {
        expect(label.getAttribute('for'), label.textContent ?? '').toBeTruthy()
      })
    }
  })

  it('secret déjà enregistré : toujours marqué, plus annoncé obligatoire (laisser vide le conserve)', () => {
    render(<ApplicationAuthFields value={{ ...EMPTY_AUTH_FORM, type: 'BEARER_TOKEN' }} onChange={() => {}} errors={{}} showErrors={false}
      existing={{ type: 'BEARER_TOKEN', apiKeyName: null, apiKeyLocation: null, username: null, loginPath: null, tokenJsonPath: null,
        tokenHeaderName: null, tokenPrefix: null, verificationPath: '/me', tokenConfigured: true, apiKeyValueConfigured: false,
        passwordConfigured: false, loginBodyConfigured: false }} />)
    expect(screen.getByLabelText(/^Jeton/)).toHaveAttribute('aria-required', 'false')
    // Badge à côté du libellé ; le champ vide dit quoi faire.
    expect(screen.getByText('Enregistré')).toBeInTheDocument()
    expect(screen.getByLabelText(/^Jeton/)).toHaveAttribute('placeholder', 'Laisser vide pour conserver')
  })

  it('explications dans des info-bulles, pas en texte permanent', () => {
    renderType('OAUTH2_CLIENT_CREDENTIALS')
    for (const text of [/Comment LoadPilot s’identifie/, /Client Credentials : LoadPilot demande un jeton/, /Jeton demandé une fois au lancement/]) {
      expect(screen.queryByText(text)).toBeNull()
      expect(allInfoTipTexts().some((tip) => text.test(tip))).toBe(true)
    }
    // Une ligne par type de la famille.
    expect(infoTipText(screen.getByRole('group', { name: 'Identifiants fixes' })).split('\n')).toHaveLength(3)
  })

  it('types groupés par famille, dans un seul groupe de choix', () => {
    renderType('NONE')
    const types = screen.getByRole('radiogroup', { name: 'Type d’authentification' })
    expect(types.querySelectorAll('[role="radio"]')).toHaveLength(7)
    for (const [family, count] of [['Sans authentification', 1], ['Identifiants fixes', 3], ['Connexion par LoadPilot', 3]] as const) {
      expect(screen.getByRole('group', { name: family }).querySelectorAll('[role="radio"]')).toHaveLength(count)
    }
  })
})
