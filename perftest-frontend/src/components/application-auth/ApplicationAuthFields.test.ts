import { describe, expect, it } from 'vitest'
import { BackendApplicationAuthResponse } from '../../types/backendContracts'
import {
  AuthForm, EMPTY_AUTH_FORM, FORM_BODY_MESSAGE, LOGIN_PAGE_MESSAGE, SCOPE_MESSAGE, SECRET_FOR_NEW_SERVER_MESSAGE, TOKEN_URL_MESSAGE,
  authFormFromResponse, authFormToRequest, tokenUrlProblem, validateAuthForm,
} from './ApplicationAuthFields'

// Messages identiques à ceux de ApplicationAuthSupport (backend).

const form = (patch: Partial<AuthForm>): AuthForm => ({ ...EMPTY_AUTH_FORM, ...patch })

const stored = (patch: Partial<BackendApplicationAuthResponse>): BackendApplicationAuthResponse => ({
  type: 'NONE', apiKeyName: null, apiKeyLocation: null, username: null, loginPath: null, tokenJsonPath: null,
  tokenHeaderName: null, tokenPrefix: null, verificationPath: null, tokenConfigured: false, apiKeyValueConfigured: false,
  passwordConfigured: false, loginBodyConfigured: false, ...patch,
})

describe('validateAuthForm — parité avec le backend', () => {
  it('NONE ne demande rien', () => {
    expect(validateAuthForm(form({ type: 'NONE' }))).toEqual({})
  })

  it('BEARER : jeton obligatoire, sans retour à la ligne', () => {
    expect(validateAuthForm(form({ type: 'BEARER_TOKEN', token: ' ', verificationPath: '/me' })).token).toBe('Le jeton est obligatoire.')
    expect(validateAuthForm(form({ type: 'BEARER_TOKEN', token: 'a\r\nX: 1' })).token).toBe('Le jeton ne doit pas contenir de retour à la ligne.')
  })

  it('API_KEY : nom d’en-tête ou de paramètre valide', () => {
    expect(validateAuthForm(form({ type: 'API_KEY', apiKeyName: 'X API', apiKeyValue: 'k' })).apiKeyName)
      .toBe("Nom d'en-tête invalide (lettres, chiffres et - uniquement).")
    expect(validateAuthForm(form({ type: 'API_KEY', apiKeyLocation: 'QUERY', apiKeyName: 'api key', apiKeyValue: 'k' })).apiKeyName)
      .toBe("Nom de paramètre invalide (pas d'espace ni de & = ? #).")
    expect(validateAuthForm(form({ type: 'API_KEY', apiKeyLocation: 'QUERY', apiKeyName: 'api_key', apiKeyValue: 'k', verificationPath: '/me' }))).toEqual({})
  })

  it('BASIC : pas de « : » dans l’utilisateur', () => {
    expect(validateAuthForm(form({ type: 'BASIC', username: 'a:b', password: 'p' })).username)
      .toBe("Le nom d'utilisateur ne doit pas contenir « : ».")
  })

  it('LOGIN_TOKEN : corps JSON, chemin de jeton supporté', () => {
    const base = { type: 'LOGIN_TOKEN' as const, loginPath: '/api/auth/login', loginBody: '{"u":"a"}', tokenJsonPath: '$.data.accessToken' }
    expect(validateAuthForm(form(base))).toEqual({})
    expect(validateAuthForm(form({ ...base, loginBody: '{u: a}' })).loginBody).toBe('Le corps doit être un JSON valide.')
    // Index de tableau acceptés (même sous-ensemble que JsonPathExtractor) ; index négatif ou non entier refusé.
    expect(validateAuthForm(form({ ...base, tokenJsonPath: '$.items[0].token' }))).toEqual({})
    expect(validateAuthForm(form({ ...base, tokenJsonPath: '$[0].data[1][2].token' }))).toEqual({})
    expect(validateAuthForm(form({ ...base, tokenJsonPath: '$.items[-1].token' })).tokenJsonPath)
      .toBe('Chemin invalide (ex : $.token ou $.data.accessToken).')
    expect(validateAuthForm(form({ ...base, tokenJsonPath: '$.items[a].token' })).tokenJsonPath)
      .toBe('Chemin invalide (ex : $.token ou $.data.accessToken).')
    // Jeton lu dans un en-tête de réponse : nom d'en-tête (ou Set-Cookie:NOM), messages identiques au serveur.
    const header = { ...base, tokenSource: 'HEADER' as const }
    expect(validateAuthForm(form({ ...header, tokenJsonPath: 'X-Auth-Token' }))).toEqual({})
    expect(validateAuthForm(form({ ...header, tokenJsonPath: 'Set-Cookie:ACCESS' }))).toEqual({})
    expect(validateAuthForm(form({ ...header, tokenJsonPath: '' })).tokenJsonPath).toBe("Indiquez l'en-tête qui contient le jeton (ex : X-Auth-Token).")
    expect(validateAuthForm(form({ ...header, tokenJsonPath: 'X Auth Token' })).tokenJsonPath)
      .toBe("Jeton : nom d'en-tête invalide (pas d'espace ni de caractère spécial, ex. X-CSRF-Token).")
    expect(authFormToRequest(form({ ...header, tokenJsonPath: 'X-Auth-Token' }))).toMatchObject({ tokenSource: 'HEADER', tokenJsonPath: 'X-Auth-Token' })
    expect('tokenSource' in authFormToRequest(form(base))).toBe(false)
    expect(validateAuthForm(form({ ...base, loginPath: '/api auth' })).loginPath).toBe("Le chemin ne doit pas contenir d'espace.")
    expect(validateAuthForm(form({ ...base, loginPath: 'https://sso.example.com/token' }))).toEqual({})
  })

  it('longueurs max = @Size du DTO', () => {
    expect(validateAuthForm(form({ type: 'BEARER_TOKEN', token: 'x'.repeat(4001) })).token)
      .toBe('Le jeton ne doit pas depasser 4000 caracteres.')
  })

  it('modification : secret vide accepté s’il est déjà enregistré pour le même type', () => {
    const existing = stored({ type: 'BEARER_TOKEN', tokenConfigured: true, verificationPath: '/me' })
    expect(validateAuthForm(form({ type: 'BEARER_TOKEN', token: '', verificationPath: '/me' }), existing)).toEqual({})
    // Changement de type : les anciens secrets ne comptent plus.
    expect(validateAuthForm(form({ type: 'BASIC', username: 'u', password: '' }), existing).password)
      .toBe('Le mot de passe est obligatoire.')
  })

  it('n’envoie que les champs du type choisi, secret vide = null (conservé)', () => {
    expect(authFormToRequest(form({ type: 'BEARER_TOKEN', token: '', username: 'ignored', verificationPath: ' /me ' })))
      .toEqual({ type: 'BEARER_TOKEN', token: null, verificationPath: '/me' })
  })

  it('Bearer / clé API / Basic : endpoint de vérification obligatoire, sans espace', () => {
    for (const patch of [
      { type: 'BEARER_TOKEN' as const, token: 't' },
      { type: 'API_KEY' as const, apiKeyName: 'X-API-Key', apiKeyValue: 'k' },
      { type: 'BASIC' as const, username: 'u', password: 'p' },
    ]) {
      expect(validateAuthForm(form({ ...patch, verificationPath: ' ' })).verificationPath)
        .toBe("Indiquez l'endpoint de vérification (ex : /api/account/balance).")
    }
    expect(validateAuthForm(form({ type: 'BASIC', username: 'u', password: 'p', verificationPath: '/api/account balance' })).verificationPath)
      .toBe("L'endpoint de vérification ne doit pas contenir d'espace.")
    expect(validateAuthForm(form({ type: 'BASIC', username: 'u', password: 'p', verificationPath: 'https://api.example.com/me' }))).toEqual({})
  })

  it('Aucune et Connexion auto : pas d’endpoint de vérification demandé', () => {
    expect(validateAuthForm(form({ type: 'NONE' })).verificationPath).toBeUndefined()
    const login = form({ type: 'LOGIN_TOKEN', loginBody: '{"u":"a"}' })
    expect(validateAuthForm(login)).toEqual({})
    expect(authFormToRequest(login)).not.toHaveProperty('verificationPath')
  })
})

describe('Mode Session — parité avec le backend', () => {
  const session = (patch: Partial<AuthForm>) => form({
    type: 'SESSION_LOGIN', loginPath: '/login', loginBody: '{"username":"${username}","password":"${password}"}', ...patch,
  })

  it('endpoint et identifiants suffisent ; vérification, cookie et page facultatifs', () => {
    expect(validateAuthForm(session({}))).toEqual({})
    expect(validateAuthForm(session({ loginPath: ' ' })).loginPath).toBe("Indiquez l'endpoint de connexion (ex : /api/auth/login).")
    expect(validateAuthForm(session({ loginBody: '' })).loginBody).toBe('Indiquez les identifiants envoyés (JSON).')
    expect(validateAuthForm(session({ loginBody: '' }), stored({ type: 'SESSION_LOGIN', loginBodyConfigured: true }))).toEqual({})
    expect(validateAuthForm(session({ loginBody: 'username=a' })).loginBody).toBe('Le corps doit être un JSON valide.')
  })

  it('formulaire : objet JSON aux valeurs simples', () => {
    expect(validateAuthForm(session({ loginBodyFormat: 'FORM', loginBody: '["a"]' })).loginBody).toBe(FORM_BODY_MESSAGE)
    expect(validateAuthForm(session({ loginBodyFormat: 'FORM', loginBody: '{"user":{"name":"a"}}' })).loginBody).toBe(FORM_BODY_MESSAGE)
    expect(validateAuthForm(session({ loginBodyFormat: 'FORM', loginBody: '{"username":"a","remember":true,"pin":1234}' }))).toEqual({})
  })

  it('cookie de session, page de connexion et vérification validés comme sur le serveur', () => {
    expect(validateAuthForm(session({ sessionCookieName: 'JSESSION ID' })).sessionCookieName).toBe('Nom de cookie invalide (ex : JSESSIONID).')
    for (const page of ['login', 'http://other/login', '/${page}']) {
      expect(validateAuthForm(session({ loginPagePath: page })).loginPagePath).toBe(LOGIN_PAGE_MESSAGE)
    }
    expect(validateAuthForm(session({ verificationPath: '/api/ me' })).verificationPath)
      .toBe("L'endpoint de vérification ne doit pas contenir d'espace.")
  })

  it('requête : champs du mode Session seulement, facultatifs vides = null', () => {
    expect(authFormToRequest(session({ token: 'ignored', sessionCookieName: ' JSESSIONID ', reloginEachIteration: true }))).toEqual({
      type: 'SESSION_LOGIN', loginPath: '/login', loginBody: '{"username":"${username}","password":"${password}"}', loginBodyFormat: 'JSON',
      sessionCookieName: 'JSESSIONID', loginPagePath: null, verificationPath: null, reloginEachIteration: true,
    })
  })

  it('formulaire pré-rempli depuis la vue enregistrée, identifiants non renvoyés', () => {
    const f = authFormFromResponse(stored({
      type: 'SESSION_LOGIN', loginPath: '/signin', loginBodyConfigured: true, loginBodyFormat: 'FORM', sessionCookieName: 'SESSION',
      loginPagePath: '/signin-page', verificationPath: '/me', reloginEachIteration: true,
    }))
    expect(f).toMatchObject({ type: 'SESSION_LOGIN', loginPath: '/signin', loginBody: '', loginBodyFormat: 'FORM', sessionCookieName: 'SESSION',
      loginPagePath: '/signin-page', verificationPath: '/me', reloginEachIteration: true })
  })
})

describe('OAuth2 Client Credentials — parité avec le backend', () => {
  const oauth = (patch: Partial<AuthForm> = {}): AuthForm =>
    form({ type: 'OAUTH2_CLIENT_CREDENTIALS', tokenUrl: 'https://auth.exemple.fr/token', clientId: 'demo', clientSecret: 's3cret', ...patch })

  it('point de jeton, client et secret suffisent ; portée et vérification facultatives', () => {
    expect(validateAuthForm(oauth())).toEqual({})
    expect(validateAuthForm(oauth({ tokenUrl: '/oauth/token', scope: ' read   write ', verificationPath: '/api/me' }))).toEqual({})
  })

  it('point de jeton : URL complète sans identifiants, ou chemin fixe de l’application', () => {
    const tokenUrl = (value: string) => validateAuthForm(oauth({ tokenUrl: value })).tokenUrl
    expect(tokenUrl(' ')).toBe('Indiquez le point de jeton (ex : https://auth.exemple.fr/oauth/token ou /oauth/token).')
    expect(tokenUrl('/oauth/ token')).toBe("Le point de jeton ne doit pas contenir d'espace.")
    expect(tokenUrl('/realms/${realm}/token')).toBe("Le point de jeton est une adresse fixe : les variables ${…} n'y sont pas acceptées.")
    expect(tokenUrl('oauth/token')).toBe(TOKEN_URL_MESSAGE)
    expect(tokenUrl('//auth.exemple.fr/token')).toBe(TOKEN_URL_MESSAGE)
    expect(tokenUrl('ftp://auth.exemple.fr/token')).toBe(TOKEN_URL_MESSAGE)
    expect(tokenUrl('https://user:pass@auth.exemple.fr/token'))
      .toBe("N'indiquez pas d'identifiants dans l'URL du point de jeton : utilisez l'identifiant et le secret du client.")
    expect(tokenUrlProblem('http://localhost:8888/oauth/token')).toBeNull()
  })

  it('client, secret et portée validés comme sur le serveur', () => {
    expect(validateAuthForm(oauth({ clientId: ' ' })).clientId).toBe("Indiquez l'identifiant du client (client_id).")
    expect(validateAuthForm(oauth({ clientSecret: '' })).clientSecret).toBe('Le secret du client est obligatoire.')
    expect(validateAuthForm(oauth({ clientSecret: 's\nx' })).clientSecret).toBe('Le secret du client ne doit pas contenir de retour à la ligne.')
    expect(validateAuthForm(oauth({ scope: 'read "write"' })).scope).toBe(SCOPE_MESSAGE)
    expect(validateAuthForm(oauth({ scope: 'a\\b' })).scope).toBe(SCOPE_MESSAGE)
  })

  it('modification : secret vide conservé vers le même serveur, à ressaisir pour un autre', () => {
    const existing = stored({ type: 'OAUTH2_CLIENT_CREDENTIALS', tokenUrl: 'https://auth.exemple.fr/token', clientId: 'demo',
      clientSecretConfigured: true })
    expect(validateAuthForm(oauth({ clientSecret: '', tokenUrl: 'https://AUTH.exemple.fr:443/autre' }), existing)).toEqual({})
    expect(validateAuthForm(oauth({ clientSecret: '', tokenUrl: 'https://pirate.exemple.com/token' }), existing).clientSecret)
      .toBe(SECRET_FOR_NEW_SERVER_MESSAGE)
    expect(validateAuthForm(oauth({ clientSecret: '', tokenUrl: '/oauth/token' }), existing).clientSecret).toBe(SECRET_FOR_NEW_SERVER_MESSAGE)
  })

  it('requête : champs OAuth2 seulement, portée normalisée, facultatifs vides = null', () => {
    expect(authFormToRequest(oauth({ token: 'ignored', scope: ' read   write ', clientAuthMethod: 'CLIENT_SECRET_POST' }))).toEqual({
      type: 'OAUTH2_CLIENT_CREDENTIALS', tokenUrl: 'https://auth.exemple.fr/token', clientId: 'demo', clientSecret: 's3cret',
      clientAuthMethod: 'CLIENT_SECRET_POST', scope: 'read write', verificationPath: null,
    })
    expect(authFormToRequest(oauth({ clientSecret: '' })).clientSecret).toBeNull()
  })

  it('formulaire pré-rempli depuis la vue enregistrée, secret non renvoyé', () => {
    const f = authFormFromResponse(stored({
      type: 'OAUTH2_CLIENT_CREDENTIALS', tokenUrl: '/oauth/token', clientId: 'demo', clientSecretConfigured: true,
      clientAuthMethod: 'CLIENT_SECRET_POST', scope: 'read', verificationPath: '/me',
    }))
    expect(f).toMatchObject({ type: 'OAUTH2_CLIENT_CREDENTIALS', tokenUrl: '/oauth/token', clientId: 'demo', clientSecret: '',
      clientAuthMethod: 'CLIENT_SECRET_POST', scope: 'read', verificationPath: '/me' })
    expect(authFormFromResponse(stored({ type: 'OAUTH2_CLIENT_CREDENTIALS' })).clientAuthMethod).toBe('CLIENT_SECRET_BASIC')
  })
})
