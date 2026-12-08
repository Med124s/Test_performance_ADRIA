import { cleanup, render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import ApplicationAuthFields, { AuthForm, EMPTY_AUTH_FORM } from './ApplicationAuthFields'
import { BackendApplicationAuthType } from '../../types/backendContracts'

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
    for (const label of [/^En-tête$/, /^Préfixe$/]) {
      const field = screen.getByLabelText(label)
      expect(field).not.toHaveAttribute('aria-required')
      expect(document.querySelector(`label[for="${field.id}"] .pt-required`)).toBeNull()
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
  })
})
