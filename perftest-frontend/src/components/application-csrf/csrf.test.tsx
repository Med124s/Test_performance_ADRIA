import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import CsrfFields from './CsrfFields'
import {
  CsrfForm, EMPTY_CSRF_FORM, authHeaderOf, csrfFormFromResponse, csrfFormToRequest, validateCsrfForm,
} from './csrfModel'

const enabled = (patch: Partial<CsrfForm> = {}): CsrfForm => ({ ...EMPTY_CSRF_FORM, enabled: true, fetchPath: '/api/csrf', ...patch })
const NO_AUTH = { type: 'NONE' as const, apiKeyLocation: 'HEADER' as const, apiKeyName: '', tokenHeaderName: '' }
const LOGIN = { ...NO_AUTH, type: 'LOGIN_TOKEN' as const }

describe('Protection CSRF : modèle', () => {
  it('nouvelle application : désactivée, envoyée comme telle, sans erreur', () => {
    expect(EMPTY_CSRF_FORM.enabled).toBe(false)
    expect(csrfFormFromResponse(undefined)).toEqual(EMPTY_CSRF_FORM)
    expect(csrfFormToRequest(EMPTY_CSRF_FORM)).toEqual({ enabled: false })
    expect(validateCsrfForm({ ...EMPTY_CSRF_FORM, fetchPath: 'n’importe quoi' }, NO_AUTH)).toEqual({})
  })

  it('aller-retour avec le serveur : valeurs relues, saisies nettoyées', () => {
    const saved = { enabled: true, fetchPath: '/api/csrf', tokenSource: 'COOKIE' as const, tokenLocation: 'XSRF-TOKEN', headerName: 'X-XSRF-TOKEN',
      methods: 'ALL' as const, scope: 'VIRTUAL_USER' as const }
    const form = csrfFormFromResponse(saved)
    expect(form).toEqual({ ...saved, login: false })
    expect(csrfFormToRequest({ ...form, fetchPath: ' /api/csrf ', headerName: ' ' })).toEqual({ ...saved, headerName: null, login: false })
    // Désactivée côté serveur : formulaire par défaut.
    expect(csrfFormFromResponse({ ...saved, enabled: false })).toEqual(EMPTY_CSRF_FORM)
  })

  it('endpoint : chemin fixe de l’application, mêmes messages que le serveur', () => {
    expect(validateCsrfForm(enabled(), NO_AUTH)).toEqual({})
    expect(validateCsrfForm(enabled({ fetchPath: '' }), NO_AUTH).fetchPath).toBe("Indiquez l'endpoint qui fournit le jeton CSRF (ex : /api/csrf).")
    expect(validateCsrfForm(enabled({ fetchPath: '/api/ csrf' }), NO_AUTH).fetchPath).toMatch(/ne doit pas contenir d'espace/)
    expect(validateCsrfForm(enabled({ fetchPath: 'https://ailleurs.test/csrf' }), NO_AUTH).fetchPath).toMatch(/commençant par \//)
    expect(validateCsrfForm(enabled({ fetchPath: '//ailleurs.test/csrf' }), NO_AUTH).fetchPath).toMatch(/commençant par \//)
    expect(validateCsrfForm(enabled({ fetchPath: '/comptes/${id}/csrf' }), NO_AUTH).fetchPath).toMatch(/chemin fixe/)
  })

  it('emplacement du jeton selon la source', () => {
    const location = (patch: Partial<CsrfForm>) => validateCsrfForm(enabled(patch), NO_AUTH).tokenLocation
    expect(location({ tokenSource: 'HEADER', tokenLocation: '' })).toMatch(/en-tête de réponse qui contient/)
    expect(location({ tokenSource: 'HEADER', tokenLocation: 'Set-Cookie:XSRF-TOKEN' })).toMatch(/choisissez la source « Cookie »/)
    expect(location({ tokenSource: 'COOKIE', tokenLocation: 'XSRF TOKEN' })).toBe('Nom de cookie invalide (ex : XSRF-TOKEN).')
    expect(location({ tokenSource: 'JSON', tokenLocation: 'token[' })).toMatch(/Chemin invalide/)
    expect(location({ tokenSource: 'HTML', tokenLocation: '' })).toMatch(/sélecteur CSS du jeton CSRF/)
    expect(location({ tokenSource: 'HTML', tokenLocation: 'meta[name=_csrf]::attr(content)' })).toBeUndefined()
  })

  it('en-tête d’envoi : ni réservé, ni celui de l’authentification ; portée partagée seulement avec la Connexion auto', () => {
    expect(validateCsrfForm(enabled({ headerName: 'Cookie' }), NO_AUTH).headerName).toMatch(/« Cookie » ne peut pas porter le jeton CSRF/)
    const apiKey = { ...NO_AUTH, type: 'API_KEY' as const, apiKeyName: 'X-Api-Key' }
    expect(authHeaderOf(apiKey)).toBe('X-Api-Key')
    expect(authHeaderOf({ ...apiKey, apiKeyLocation: 'QUERY' })).toBeNull()
    expect(authHeaderOf({ ...LOGIN, tokenHeaderName: '' })).toBe('Authorization')
    expect(validateCsrfForm(enabled({ headerName: 'x-api-key' }), apiKey).headerName).toMatch(/porte déjà l'authentification/)

    // Hors Connexion auto, la portée partagée n'est pas proposée : la portée par utilisateur virtuel est retenue, sans erreur.
    for (const type of ['NONE', 'BEARER_TOKEN', 'API_KEY', 'BASIC', 'SESSION_LOGIN'] as const) {
      expect(validateCsrfForm(enabled({ scope: 'SHARED' }), { ...apiKey, type })).toEqual({})
      expect(csrfFormToRequest(enabled({ scope: 'SHARED' }), type).scope).toBe('VIRTUAL_USER')
    }
    expect(validateCsrfForm(enabled({ scope: 'SHARED' }), LOGIN)).toEqual({})
    expect(csrfFormToRequest(enabled({ scope: 'SHARED' }), 'LOGIN_TOKEN').scope).toBe('SHARED')
    // Double-submit : le cookie est propre à chaque utilisateur virtuel.
    expect(validateCsrfForm(enabled({ scope: 'SHARED', tokenSource: 'COOKIE', tokenLocation: 'XSRF-TOKEN' }), LOGIN).scope)
      .toMatch(/suit les cookies de chaque utilisateur virtuel/)
  })
})

describe('Protection CSRF : formulaire', () => {
  const renderFields = (value: CsrfForm, onChange = vi.fn(), authType: 'NONE' | 'LOGIN_TOKEN' | 'SESSION_LOGIN' = 'NONE') => {
    render(<CsrfFields value={value} onChange={onChange} errors={validateCsrfForm(value, { ...NO_AUTH, type: authType })} showErrors
      authType={authType} baseUrl="http://localhost:8888/" />)
    return onChange
  }

  it('désactivée : seule la case est proposée', () => {
    const onChange = renderFields(EMPTY_CSRF_FORM)
    expect(screen.queryByLabelText(/Endpoint du jeton/)).toBeNull()
    fireEvent.click(screen.getByLabelText(/Protection CSRF/))
    expect(onChange).toHaveBeenCalledWith({ ...EMPTY_CSRF_FORM, enabled: true })
  })

  it('activée : appel réel, aperçu de l’en-tête ajouté, emplacement proposé quand la source change', () => {
    const onChange = renderFields(enabled())
    expect(screen.getByText('GET http://localhost:8888/api/csrf')).toBeInTheDocument()
    expect(screen.getByTestId('csrf-preview').textContent)
      .toBe('Ajouté aux écritures (POST, PUT, PATCH, DELETE) vers l’application : X-CSRF-Token: <jeton lu dans l’en-tête X-CSRF-Token de GET /api/csrf>')
    fireEvent.click(screen.getByRole('radio', { name: 'Cookie' }))
    expect(onChange).toHaveBeenLastCalledWith(enabled({ tokenSource: 'COOKIE', tokenLocation: 'XSRF-TOKEN' }))
    fireEvent.click(screen.getByRole('radio', { name: 'Toutes' }))
    expect(onChange).toHaveBeenLastCalledWith(enabled({ methods: 'ALL' }))
  })

  it('page HTML : sélecteur et attribut saisis séparément', () => {
    const onChange = renderFields(enabled({ tokenSource: 'HTML', tokenLocation: 'meta[name=_csrf]::attr(content)' }))
    expect(screen.getByLabelText(/Sélecteur CSS/)).toHaveValue('meta[name=_csrf]')
    expect(screen.getByLabelText(/Attribut/)).toHaveValue('content')
    fireEvent.change(screen.getByLabelText(/Attribut/), { target: { value: 'value' } })
    expect(onChange).toHaveBeenLastCalledWith(enabled({ tokenSource: 'HTML', tokenLocation: 'meta[name=_csrf]::attr(value)' }))
  })

  it('portée partagée proposée avec la Connexion auto seulement', () => {
    const onChange = renderFields(enabled(), vi.fn(), 'LOGIN_TOKEN')
    fireEvent.click(screen.getByRole('radio', { name: 'Partagée (Connexion auto)' }))
    expect(onChange).toHaveBeenLastCalledWith(enabled({ scope: 'SHARED' }))
    expect(screen.queryByText(/n’est proposée qu’avec la Connexion auto/)).toBeNull()
    cleanup()
    // Même avec « partagée » saisie avant de changer d'authentification : absente, sans message d'erreur.
    renderFields(enabled({ scope: 'SHARED' }))
    expect(screen.queryByRole('radio', { name: 'Partagée (Connexion auto)' })).toBeNull()
    expect(screen.getByRole('radio', { name: 'Par utilisateur virtuel' })).toHaveAttribute('aria-checked', 'true')
    expect(screen.getByText(/La portée partagée n’est proposée qu’avec la Connexion auto/)).toBeInTheDocument()
    expect(screen.queryByText(/choisissez/)).toBeNull()
  })

  it('mode Session : case « Envoyer aussi le jeton à la connexion », absente dans les autres modes', () => {
    renderFields(enabled())
    expect(screen.queryByLabelText(/Envoyer aussi le jeton à la connexion/)).toBeNull()
    cleanup()
    const onChange = renderFields(enabled(), vi.fn(), 'SESSION_LOGIN')
    fireEvent.click(screen.getByLabelText(/Envoyer aussi le jeton à la connexion/))
    expect(onChange).toHaveBeenLastCalledWith(enabled({ login: true }))
    cleanup()
    renderFields(enabled({ login: true }), vi.fn(), 'SESSION_LOGIN')
    expect(screen.getByTestId('csrf-preview').textContent).toContain(', connexion comprise (jeton récupéré juste avant)')
  })

  it('mode Session : portée partagée absente, sans message d’erreur', () => {
    renderFields(enabled({ scope: 'SHARED' }), vi.fn(), 'SESSION_LOGIN')
    expect(screen.queryByRole('radio', { name: 'Partagée (Connexion auto)' })).toBeNull()
    expect(screen.getByRole('radio', { name: 'Par utilisateur virtuel' })).toHaveAttribute('aria-checked', 'true')
    expect(screen.queryByText(/choisissez/)).toBeNull()
  })
})

describe('Protection CSRF : connexion protégée (mode Session)', () => {
  it('relue depuis le serveur, envoyée seulement en mode Session', () => {
    const saved = { enabled: true, fetchPath: '/csrf', tokenSource: 'HEADER' as const, tokenLocation: 'X-CSRF-TOKEN', headerName: 'X-CSRF-TOKEN',
      methods: 'WRITES' as const, scope: 'VIRTUAL_USER' as const, login: true }
    const form = csrfFormFromResponse(saved)
    expect(form.login).toBe(true)
    expect(csrfFormToRequest(form, 'SESSION_LOGIN').login).toBe(true)
    expect(csrfFormToRequest(form, 'LOGIN_TOKEN').login).toBe(false)
    expect(csrfFormToRequest(form).login).toBe(false)
  })

  it('portée en mode Session : toujours par utilisateur virtuel, choix saisi gardé pour la Connexion auto', () => {
    const shared = enabled({ scope: 'SHARED' })
    expect(validateCsrfForm(shared, { ...NO_AUTH, type: 'SESSION_LOGIN' })).toEqual({})
    expect(validateCsrfForm(enabled({ scope: 'SHARED', tokenSource: 'COOKIE', tokenLocation: 'XSRF-TOKEN' }), { ...NO_AUTH, type: 'SESSION_LOGIN' }))
      .toEqual({})
    expect(csrfFormToRequest(shared, 'SESSION_LOGIN').scope).toBe('VIRTUAL_USER')
    expect(csrfFormToRequest(shared, 'LOGIN_TOKEN').scope).toBe('SHARED')
  })
})
