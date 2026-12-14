import {
  BackendApiKeyLocation,
  BackendApplicationAuthRequest,
  BackendApplicationAuthResponse,
  BackendApplicationAuthType,
  BackendCaptureSource,
  BackendLoginBodyFormat,
  BackendOAuthClientAuthMethod,
} from '../../types/backendContracts'
import { headerCaptureProblem, isSetCookie, joinHeaderCapture, splitHeaderCapture } from '../../utils/headerCapture'
import InfoTip from '../InfoTip'
import RequiredMark, { Optional } from '../RequiredMark'
import './applicationAuth.css'

// Authentification de l'application testée : formulaire, validation et conversion en requête.

export interface AuthForm {
  type: BackendApplicationAuthType
  token: string
  apiKeyName: string
  apiKeyValue: string
  apiKeyLocation: BackendApiKeyLocation
  username: string
  password: string
  loginPath: string
  loginBody: string
  tokenJsonPath: string
  /** Où lire le jeton : corps JSON (tokenJsonPath = chemin) ou en-tête de réponse (tokenJsonPath = nom de l'en-tête). */
  tokenSource: BackendCaptureSource
  tokenHeaderName: string
  tokenPrefix: string
  verificationPath: string
  /** Mode Session : corps JSON ou formulaire, cookie de session attendu, page de connexion (vide = endpoint de connexion). */
  loginBodyFormat: BackendLoginBodyFormat
  sessionCookieName: string
  loginPagePath: string
  reloginEachIteration: boolean
  /** OAuth2 Client Credentials : point de jeton (URL absolue ou chemin de l'application), client, secret, portée. */
  tokenUrl: string
  clientId: string
  clientSecret: string
  clientAuthMethod: BackendOAuthClientAuthMethod
  scope: string
}

/** Champs texte du formulaire (longueurs et champs envoyés). */
type AuthTextField = Exclude<keyof AuthForm, 'reloginEachIteration' | 'clientAuthMethod'>

export const EMPTY_AUTH_FORM: AuthForm = {
  type: 'NONE',
  token: '',
  apiKeyName: 'X-API-Key',
  apiKeyValue: '',
  apiKeyLocation: 'HEADER',
  username: '',
  password: '',
  loginPath: '/api/auth/login',
  loginBody: '{\n  "username": "",\n  "password": ""\n}',
  tokenJsonPath: '$.token',
  tokenSource: 'JSON',
  tokenHeaderName: 'Authorization',
  tokenPrefix: 'Bearer ',
  verificationPath: '',
  loginBodyFormat: 'JSON',
  sessionCookieName: '',
  loginPagePath: '',
  reloginEachIteration: false,
  tokenUrl: '',
  clientId: '',
  clientSecret: '',
  clientAuthMethod: 'CLIENT_SECRET_BASIC',
  scope: '',
}

/** Formulaire pré-rempli depuis la vue backend (sans secret). */
export function authFormFromResponse(auth: BackendApplicationAuthResponse | null | undefined): AuthForm {
  if (!auth || auth.type === 'NONE') return { ...EMPTY_AUTH_FORM }
  return {
    ...EMPTY_AUTH_FORM,
    type: auth.type,
    apiKeyName: auth.apiKeyName ?? EMPTY_AUTH_FORM.apiKeyName,
    apiKeyLocation: auth.apiKeyLocation ?? 'HEADER',
    username: auth.username ?? '',
    loginPath: auth.loginPath ?? EMPTY_AUTH_FORM.loginPath,
    loginBody: '',
    tokenJsonPath: auth.tokenJsonPath ?? EMPTY_AUTH_FORM.tokenJsonPath,
    tokenSource: auth.tokenSource === 'HEADER' ? 'HEADER' : 'JSON',
    tokenHeaderName: auth.tokenHeaderName ?? EMPTY_AUTH_FORM.tokenHeaderName,
    tokenPrefix: auth.tokenPrefix ?? EMPTY_AUTH_FORM.tokenPrefix,
    verificationPath: auth.verificationPath ?? '',
    loginBodyFormat: auth.loginBodyFormat === 'FORM' ? 'FORM' : 'JSON',
    sessionCookieName: auth.sessionCookieName ?? '',
    loginPagePath: auth.loginPagePath ?? '',
    reloginEachIteration: !!auth.reloginEachIteration,
    tokenUrl: auth.tokenUrl ?? '',
    clientId: auth.clientId ?? '',
    clientAuthMethod: auth.clientAuthMethod === 'CLIENT_SECRET_POST' ? 'CLIENT_SECRET_POST' : 'CLIENT_SECRET_BASIC',
    scope: auth.scope ?? '',
  }
}

// Mêmes motifs que ApplicationAuthSupport (backend).
const HEADER_NAME = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/
const QUERY_NAME = /^[^\s&=?#]+$/
const JSON_PATH = /^(\$\.?)?(?:[A-Za-z0-9_-]+|\[\d{1,9}])(?:\[\d{1,9}])*(\.[A-Za-z0-9_-]+(?:\[\d{1,9}])*)*$/
const LINE_BREAK = /[\r\n\u0000]/
export const FORM_BODY_MESSAGE = 'Pour un formulaire, indiquez un objet JSON aux valeurs simples (ex : {"username": "…"}).'
export const LOGIN_PAGE_MESSAGE = "La page de connexion est un chemin de l'application, commençant par / (ex : /login)."
/** Portée OAuth2 (RFC 6749, 3.3) : valeurs séparées par une espace, sans guillemet ni barre oblique inverse. */
const SCOPE = /^[\x21\x23-\x5B\x5D-\x7E]+( [\x21\x23-\x5B\x5D-\x7E]+)*$/
export const SCOPE_MESSAGE = 'Portée invalide : valeurs séparées par des espaces, sans guillemet ni barre oblique inverse (ex : read write).'
export const TOKEN_URL_MESSAGE = "Le point de jeton est une URL complète (https://…) ou un chemin de l'application commençant par / (ex : /oauth/token)."
export const SECRET_FOR_NEW_SERVER_MESSAGE = 'Le point de jeton a changé de serveur : saisissez de nouveau le secret du client.'

/** Point de jeton OAuth2 : URL http(s) complète sans identifiants, ou chemin de l'application ; message, ou null s'il est valide. */
export function tokenUrlProblem(raw: string): string | null {
  const tokenUrl = raw.trim()
  if (!tokenUrl) return 'Indiquez le point de jeton (ex : https://auth.exemple.fr/oauth/token ou /oauth/token).'
  if (/\s/.test(tokenUrl)) return "Le point de jeton ne doit pas contenir d'espace."
  if (tokenUrl.includes('${')) return "Le point de jeton est une adresse fixe : les variables ${…} n'y sont pas acceptées."
  if (tokenUrl.startsWith('/') && !tokenUrl.startsWith('//')) return null
  let url: URL
  try {
    url = new URL(tokenUrl)
  } catch {
    return TOKEN_URL_MESSAGE
  }
  if ((url.protocol !== 'http:' && url.protocol !== 'https:') || !url.hostname) return TOKEN_URL_MESSAGE
  if (url.username || url.password) return "N'indiquez pas d'identifiants dans l'URL du point de jeton : utilisez l'identifiant et le secret du client."
  return null
}

/** Serveur d'un point de jeton (« https://hote:port ») ; chaîne vide pour un chemin de l'application. */
function tokenOrigin(tokenUrl: string | null | undefined): string {
  const value = (tokenUrl ?? '').trim()
  if (!value || value.startsWith('/')) return ''
  try {
    const url = new URL(value)
    return `${url.protocol}//${url.hostname.toLowerCase()}:${url.port || (url.protocol === 'https:' ? '443' : '80')}`
  } catch {
    return value
  }
}

// Longueurs maximales de ApplicationAuthRequest.
const MAX_LENGTH: Partial<Record<AuthTextField, [number, string]>> = {
  token: [4000, 'Le jeton ne doit pas depasser 4000 caracteres.'],
  apiKeyName: [255, 'Le nom de la cle API ne doit pas depasser 255 caracteres.'],
  apiKeyValue: [4000, 'La cle API ne doit pas depasser 4000 caracteres.'],
  username: [255, "L'utilisateur ne doit pas depasser 255 caracteres."],
  password: [1000, 'Le mot de passe ne doit pas depasser 1000 caracteres.'],
  loginPath: [1000, 'Le chemin de connexion ne doit pas depasser 1000 caracteres.'],
  loginBody: [4000, 'Le corps de connexion ne doit pas depasser 4000 caracteres.'],
  tokenJsonPath: [500, 'Le chemin du jeton ne doit pas depasser 500 caracteres.'],
  tokenHeaderName: [255, "Le nom d'en-tete ne doit pas depasser 255 caracteres."],
  tokenPrefix: [50, 'Le prefixe du jeton ne doit pas depasser 50 caracteres.'],
  verificationPath: [1000, "L'endpoint de verification ne doit pas depasser 1000 caracteres."],
  sessionCookieName: [255, 'Le nom du cookie de session ne doit pas depasser 255 caracteres.'],
  loginPagePath: [1000, 'La page de connexion ne doit pas depasser 1000 caracteres.'],
  tokenUrl: [2000, 'Le point de jeton ne doit pas depasser 2000 caracteres.'],
  clientId: [255, "L'identifiant du client ne doit pas depasser 255 caracteres."],
  clientSecret: [4000, 'Le secret du client ne doit pas depasser 4000 caracteres.'],
  scope: [1000, 'La portee ne doit pas depasser 1000 caracteres.'],
}

/** Types dont le test de connectivité vérifie les identifiants sur un endpoint protégé. */
export const CREDENTIAL_CHECK_TYPES: BackendApplicationAuthType[] = ['BEARER_TOKEN', 'API_KEY', 'BASIC']

/** Champs réellement envoyés pour chaque type (voir authFormToRequest). */
const FIELDS_BY_TYPE: Record<BackendApplicationAuthType, AuthTextField[]> = {
  NONE: [],
  BEARER_TOKEN: ['token', 'verificationPath'],
  API_KEY: ['apiKeyName', 'apiKeyValue', 'verificationPath'],
  BASIC: ['username', 'password', 'verificationPath'],
  LOGIN_TOKEN: ['loginPath', 'loginBody', 'tokenJsonPath', 'tokenHeaderName', 'tokenPrefix'],
  SESSION_LOGIN: ['loginPath', 'loginBody', 'sessionCookieName', 'loginPagePath', 'verificationPath'],
  OAUTH2_CLIENT_CREDENTIALS: ['tokenUrl', 'clientId', 'clientSecret', 'scope', 'verificationPath'],
}

/** Objet JSON dont aucune valeur n'est un objet ou un tableau (champs d'un formulaire). */
function isFlatObject(text: string): boolean {
  try {
    const value: unknown = JSON.parse(text)
    if (!value || typeof value !== 'object' || Array.isArray(value)) return false
    return Object.values(value).every((v) => v === null || typeof v !== 'object')
  } catch {
    return false
  }
}

type SecretField = 'token' | 'apiKeyValue' | 'password' | 'loginBody' | 'clientSecret'

/**
 * Secret déjà enregistré pour ce type (champ vide = conservé) ; le secret du client OAuth2 n'est conservé que vers le
 * même serveur de jeton.
 */
function storedSecret(existing: BackendApplicationAuthResponse | null | undefined, form: AuthForm, field: SecretField): boolean {
  if (!existing || existing.type !== form.type) return false
  return {
    token: existing.tokenConfigured,
    apiKeyValue: existing.apiKeyValueConfigured,
    password: existing.passwordConfigured,
    loginBody: existing.loginBodyConfigured,
    clientSecret: !!existing.clientSecretConfigured && tokenOrigin(existing.tokenUrl) === tokenOrigin(form.tokenUrl),
  }[field]
}

/** Validation du formulaire : mêmes règles et messages que ApplicationAuthSupport (backend). */
export function validateAuthForm(form: AuthForm, existing?: BackendApplicationAuthResponse | null): Partial<Record<keyof AuthForm, string>> {
  const errors: Partial<Record<keyof AuthForm, string>> = {}
  const missing = (field: SecretField) =>
    !form[field].trim() && !storedSecret(existing, form, field)
  const set = (field: keyof AuthForm, message: string) => {
    if (!errors[field]) errors[field] = message
  }

  for (const field of FIELDS_BY_TYPE[form.type]) {
    const limit = MAX_LENGTH[field]
    if (limit && form[field].length > limit[0]) set(field, limit[1])
  }

  switch (form.type) {
    case 'BEARER_TOKEN':
      if (missing('token')) set('token', 'Le jeton est obligatoire.')
      else if (LINE_BREAK.test(form.token)) set('token', 'Le jeton ne doit pas contenir de retour à la ligne.')
      break
    case 'API_KEY': {
      const name = form.apiKeyName.trim()
      if (!name) set('apiKeyName', 'Indiquez le nom de la clé (ex : X-API-Key).')
      else if (form.apiKeyLocation === 'HEADER' && !HEADER_NAME.test(name)) set('apiKeyName', "Nom d'en-tête invalide (lettres, chiffres et - uniquement).")
      else if (form.apiKeyLocation === 'QUERY' && !QUERY_NAME.test(name)) set('apiKeyName', "Nom de paramètre invalide (pas d'espace ni de & = ? #).")
      if (missing('apiKeyValue')) set('apiKeyValue', 'La valeur de la clé est obligatoire.')
      else if (LINE_BREAK.test(form.apiKeyValue)) set('apiKeyValue', 'La clé ne doit pas contenir de retour à la ligne.')
      break
    }
    case 'BASIC': {
      const username = form.username.trim()
      if (!username) set('username', "Le nom d'utilisateur est obligatoire.")
      else if (username.includes(':')) set('username', "Le nom d'utilisateur ne doit pas contenir « : ».")
      else if (LINE_BREAK.test(username)) set('username', "Le nom d'utilisateur ne doit pas contenir de retour à la ligne.")
      if (missing('password')) set('password', 'Le mot de passe est obligatoire.')
      break
    }
    case 'LOGIN_TOKEN': {
      const loginPath = form.loginPath.trim()
      if (!loginPath) set('loginPath', "Indiquez l'endpoint de connexion (ex : /api/auth/login).")
      else if (/\s/.test(loginPath)) set('loginPath', "Le chemin ne doit pas contenir d'espace.")
      if (form.loginBody.trim()) {
        try { JSON.parse(form.loginBody) } catch { set('loginBody', 'Le corps doit être un JSON valide.') }
      } else if (missing('loginBody')) {
        set('loginBody', 'Indiquez les identifiants envoyés (JSON).')
      }
      const tokenJsonPath = form.tokenJsonPath.trim()
      if (form.tokenSource === 'HEADER') {
        // tokenJsonPath = nom de l'en-tête de réponse qui contient le jeton (ou « Set-Cookie:NOM »).
        const problem = tokenJsonPath ? headerCaptureProblem(tokenJsonPath) : null
        if (!tokenJsonPath) set('tokenJsonPath', "Indiquez l'en-tête qui contient le jeton (ex : X-Auth-Token).")
        else if (problem) set('tokenJsonPath', `Jeton : ${problem}.`)
      } else if (!tokenJsonPath) set('tokenJsonPath', 'Indiquez où lire le jeton (ex : $.token).')
      else if (!JSON_PATH.test(tokenJsonPath)) set('tokenJsonPath', 'Chemin invalide (ex : $.token ou $.data.accessToken).')
      const headerName = form.tokenHeaderName.trim()
      if (headerName && !HEADER_NAME.test(headerName)) set('tokenHeaderName', "Nom d'en-tête invalide (lettres, chiffres et - uniquement).")
      if (LINE_BREAK.test(form.tokenPrefix)) set('tokenPrefix', 'Le préfixe ne doit pas contenir de retour à la ligne.')
      break
    }
    case 'SESSION_LOGIN': {
      const loginPath = form.loginPath.trim()
      if (!loginPath) set('loginPath', "Indiquez l'endpoint de connexion (ex : /api/auth/login).")
      else if (/\s/.test(loginPath)) set('loginPath', "Le chemin ne doit pas contenir d'espace.")
      if (form.loginBody.trim()) {
        try { JSON.parse(form.loginBody) } catch { set('loginBody', 'Le corps doit être un JSON valide.') }
        if (form.loginBodyFormat === 'FORM' && !isFlatObject(form.loginBody)) set('loginBody', FORM_BODY_MESSAGE)
      } else if (missing('loginBody')) {
        set('loginBody', 'Indiquez les identifiants envoyés (JSON).')
      }
      const cookieName = form.sessionCookieName.trim()
      if (cookieName && !HEADER_NAME.test(cookieName)) set('sessionCookieName', 'Nom de cookie invalide (ex : JSESSIONID).')
      const loginPagePath = form.loginPagePath.trim()
      if (loginPagePath && (!loginPagePath.startsWith('/') || /\s/.test(loginPagePath) || loginPagePath.includes('${'))) {
        set('loginPagePath', LOGIN_PAGE_MESSAGE)
      }
      if (/\s/.test(form.verificationPath.trim())) set('verificationPath', "L'endpoint de vérification ne doit pas contenir d'espace.")
      break
    }
    case 'OAUTH2_CLIENT_CREDENTIALS': {
      const tokenUrl = tokenUrlProblem(form.tokenUrl)
      if (tokenUrl) set('tokenUrl', tokenUrl)
      const clientId = form.clientId.trim()
      if (!clientId) set('clientId', "Indiquez l'identifiant du client (client_id).")
      else if (LINE_BREAK.test(clientId)) set('clientId', "L'identifiant du client ne doit pas contenir de retour à la ligne.")
      if (missing('clientSecret')) {
        set('clientSecret', existing?.type === form.type && existing.clientSecretConfigured
          ? SECRET_FOR_NEW_SERVER_MESSAGE : 'Le secret du client est obligatoire.')
      } else if (LINE_BREAK.test(form.clientSecret)) set('clientSecret', 'Le secret du client ne doit pas contenir de retour à la ligne.')
      const scope = form.scope.trim().replace(/\s+/g, ' ')
      if (scope && !SCOPE.test(scope)) set('scope', SCOPE_MESSAGE)
      if (/\s/.test(form.verificationPath.trim())) set('verificationPath', "L'endpoint de vérification ne doit pas contenir d'espace.")
      break
    }
  }
  if (CREDENTIAL_CHECK_TYPES.includes(form.type)) {
    const verificationPath = form.verificationPath.trim()
    if (!verificationPath) set('verificationPath', "Indiquez l'endpoint de vérification (ex : /api/account/balance).")
    else if (/\s/.test(verificationPath)) set('verificationPath', "L'endpoint de vérification ne doit pas contenir d'espace.")
  }
  return errors
}

export function authFormToRequest(form: AuthForm): BackendApplicationAuthRequest {
  const opt = (v: string) => (v.trim() ? v.trim() : null)
  switch (form.type) {
    case 'BEARER_TOKEN':
      return { type: form.type, token: opt(form.token), verificationPath: opt(form.verificationPath) }
    case 'API_KEY':
      return { type: form.type, apiKeyName: opt(form.apiKeyName), apiKeyValue: opt(form.apiKeyValue), apiKeyLocation: form.apiKeyLocation, verificationPath: opt(form.verificationPath) }
    case 'BASIC':
      return { type: form.type, username: opt(form.username), password: form.password ? form.password : null, verificationPath: opt(form.verificationPath) }
    case 'LOGIN_TOKEN':
      return {
        type: form.type,
        loginPath: opt(form.loginPath),
        loginBody: form.loginBody.trim() ? form.loginBody : null,
        tokenJsonPath: opt(form.tokenJsonPath),
        ...(form.tokenSource === 'HEADER' ? { tokenSource: 'HEADER' as const } : {}),
        tokenHeaderName: opt(form.tokenHeaderName),
        // Préfixe envoyé tel quel (y compris vide = jeton brut).
        tokenPrefix: form.tokenPrefix,
      }
    case 'SESSION_LOGIN':
      return {
        type: form.type,
        loginPath: opt(form.loginPath),
        loginBody: form.loginBody.trim() ? form.loginBody : null,
        loginBodyFormat: form.loginBodyFormat,
        sessionCookieName: opt(form.sessionCookieName),
        loginPagePath: opt(form.loginPagePath),
        verificationPath: opt(form.verificationPath),
        reloginEachIteration: form.reloginEachIteration,
      }
    case 'OAUTH2_CLIENT_CREDENTIALS':
      return {
        type: form.type,
        tokenUrl: opt(form.tokenUrl),
        clientId: opt(form.clientId),
        clientSecret: opt(form.clientSecret),
        clientAuthMethod: form.clientAuthMethod,
        scope: opt(form.scope.replace(/\s+/g, ' ')),
        verificationPath: opt(form.verificationPath),
      }
    default:
      return { type: 'NONE' }
  }
}

export const AUTH_TYPES: { type: BackendApplicationAuthType; label: string; icon: string; hint: string }[] = [
  { type: 'NONE', label: 'Aucune', icon: 'bi-unlock', hint: 'Application publique, aucune authentification.' },
  { type: 'LOGIN_TOKEN', label: 'Connexion auto', icon: 'bi-box-arrow-in-right', hint: 'LoadPilot se connecte, récupère le jeton et l’envoie à chaque requête.' },
  { type: 'SESSION_LOGIN', label: 'Session', icon: 'bi-cookie', hint: 'Chaque utilisateur virtuel se connecte et garde ses cookies de session (formulaire de connexion, Spring Security…).' },
  { type: 'OAUTH2_CLIENT_CREDENTIALS', label: 'OAuth2', icon: 'bi-shield-check', hint: 'Client Credentials : LoadPilot demande un jeton au serveur d’autorisation, le partage entre les utilisateurs virtuels et le renouvelle avant expiration.' },
  { type: 'BEARER_TOKEN', label: 'Jeton Bearer', icon: 'bi-key', hint: 'Un jeton fixe envoyé dans « Authorization: Bearer … ».' },
  { type: 'API_KEY', label: 'Clé API', icon: 'bi-shield-lock', hint: 'Une clé envoyée dans un en-tête ou un paramètre d’URL.' },
  { type: 'BASIC', label: 'Basic', icon: 'bi-person-lock', hint: 'Utilisateur et mot de passe (Authorization: Basic …).' },
]

/** Familles de types, dans l'ordre affiché : sans authentification, identifiants fixes, connexion faite par LoadPilot. */
const AUTH_TYPE_GROUPS: { label: string; types: BackendApplicationAuthType[] }[] = [
  { label: 'Sans authentification', types: ['NONE'] },
  { label: 'Identifiants fixes', types: ['BEARER_TOKEN', 'API_KEY', 'BASIC'] },
  { label: 'Connexion par LoadPilot', types: ['LOGIN_TOKEN', 'SESSION_LOGIN', 'OAUTH2_CLIENT_CREDENTIALS'] },
]

export function authTypeLabel(type: BackendApplicationAuthType | undefined): string {
  return AUTH_TYPES.find((t) => t.type === type)?.label ?? 'Aucune'
}

interface ApplicationAuthFieldsProps {
  value: AuthForm
  onChange: (next: AuthForm) => void
  errors: Partial<Record<keyof AuthForm, string>>
  showErrors: boolean
  /** Configuration enregistrée (modification) : secrets conservés si vides. */
  existing?: BackendApplicationAuthResponse | null
  /** URL de l'application, pour montrer l'appel de login réellement envoyé. */
  baseUrl?: string
}

/** URL absolue gardée telle quelle, sinon ajoutée à l'URL de l'application. */
function resolveLoginUrl(baseUrl: string, path: string): string {
  if (/^https?:\/\//i.test(path)) return path
  return baseUrl.replace(/\/+$/, '') + (path.startsWith('/') ? path : `/${path}`)
}

function ApplicationAuthFields({ value, onChange, errors, showErrors, existing, baseUrl }: ApplicationAuthFieldsProps) {
  const set = (patch: Partial<AuthForm>) => onChange({ ...value, ...patch })
  const err = (field: keyof AuthForm) => (showErrors ? errors[field] : undefined)
  const saved = (field: SecretField) => storedSecret(existing, value, field)
  const keptPlaceholder = (field: SecretField, fallback: string) => (saved(field) ? 'Laisser vide pour conserver' : fallback)
  const savedBadge = (field: SecretField) => saved(field) && (
    <span className="aa-saved"><i className="bi bi-check-circle-fill" aria-hidden="true"></i>Enregistré</span>
  )
  /** Erreur du champ. */
  const fieldMessage = (field: keyof AuthForm) => err(field) && <div className="aa-error">{err(field)}</div>
  const typeOf = (type: BackendApplicationAuthType) => AUTH_TYPES.find((t) => t.type === type) ?? AUTH_TYPES[0]

  const preview = (() => {
    switch (value.type) {
      case 'BEARER_TOKEN': return 'Authorization: Bearer ••••••'
      case 'API_KEY': return value.apiKeyLocation === 'QUERY'
        ? `?${value.apiKeyName.trim() || 'api_key'}=••••••`
        : `${value.apiKeyName.trim() || 'X-API-Key'}: ••••••`
      case 'BASIC': return 'Authorization: Basic base64(utilisateur:mot de passe)'
      case 'LOGIN_TOKEN': return `${value.tokenHeaderName.trim() || 'Authorization'}: ${value.tokenPrefix}<jeton lu dans ${value.tokenSource === 'HEADER'
        ? `l’en-tête ${value.tokenJsonPath.trim() || '…'}` : value.tokenJsonPath.trim() || '$.token'}>`
      case 'SESSION_LOGIN': return `Cookie: <cookies de session de chaque utilisateur virtuel${value.sessionCookieName.trim() ? `, dont ${value.sessionCookieName.trim()}` : ''}>`
      case 'OAUTH2_CLIENT_CREDENTIALS': return 'Authorization: Bearer <jeton du point de jeton, partagé, renouvelé avant expiration>'
      default: return null
    }
  })()

  return (
    <section className="aa-section" aria-labelledby="aa-auth-title">
      <div className="aa-section-head">
        <div>
          <h6 className="aa-section-title" id="aa-auth-title">
            <i className="bi bi-shield-lock" aria-hidden="true"></i>Authentification
            <InfoTip text="Comment LoadPilot s’identifie auprès de l’application, pour chaque requête du test." />
          </h6>
        </div>
      </div>
      <div className="aa-section-body aa-root">
        <div className="aa-type-groups" role="radiogroup" aria-label="Type d’authentification">
          {AUTH_TYPE_GROUPS.map((group) => (
            <div key={group.label} className="aa-type-group" role="group" aria-label={group.label}>
              <span className="aa-type-group-label">
                {group.label}
                <InfoTip text={group.types.map(typeOf).map((t) => `${t.label} : ${t.hint}`).join('\n')} />
              </span>
              <div className="aa-type-group-options">
                {group.types.map(typeOf).map((t) => (
                  <button
                    key={t.type}
                    type="button"
                    role="radio"
                    aria-checked={value.type === t.type}
                    className={`aa-type ${value.type === t.type ? 'active' : ''}`}
                    onClick={() => set({ type: t.type })}
                  >
                    <i className={`bi ${t.icon}`} aria-hidden="true"></i>
                    <span>{t.label}</span>
                  </button>
                ))}
              </div>
            </div>
          ))}
        </div>

        {value.type === 'BEARER_TOKEN' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Identifiants</div>
            <label className="aa-label" htmlFor="aa-bearer-token">Jeton<RequiredMark />{savedBadge('token')}</label>
            <input id="aa-bearer-token" className={`pt-form-control aa-mono ${err('token') ? 'is-invalid' : ''}`} type="password" autoComplete="off"
              aria-required={!storedSecret(existing, value, 'token')}
              placeholder={keptPlaceholder('token', 'ex : eyJhbGciOi… ou TEST-TOKEN-123')} value={value.token} onChange={(e) => set({ token: e.target.value })} />
            {fieldMessage('token')}
          </div>
        )}

        {value.type === 'API_KEY' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Identifiants</div>
            <div className="aa-row">
              <div>
                <span className="aa-label" id="aa-apikey-location-label">Envoyer la clé dans</span>
                <div className="aa-segmented" role="group" aria-labelledby="aa-apikey-location-label">
                  {(['HEADER', 'QUERY'] as BackendApiKeyLocation[]).map((loc) => (
                    <button key={loc} type="button" className={value.apiKeyLocation === loc ? 'active' : ''} onClick={() => set({ apiKeyLocation: loc, apiKeyName: loc === 'QUERY' && value.apiKeyName === 'X-API-Key' ? 'api_key' : loc === 'HEADER' && value.apiKeyName === 'api_key' ? 'X-API-Key' : value.apiKeyName })}>
                      {loc === 'HEADER' ? 'En-tête' : 'Paramètre d’URL'}
                    </button>
                  ))}
                </div>
              </div>
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-apikey-name">Nom<RequiredMark /></label>
                <input id="aa-apikey-name" aria-required className={`pt-form-control aa-mono ${err('apiKeyName') ? 'is-invalid' : ''}`} value={value.apiKeyName} onChange={(e) => set({ apiKeyName: e.target.value })} />
                {err('apiKeyName') && <div className="aa-error">{err('apiKeyName')}</div>}
              </div>
            </div>
            <label className="aa-label" htmlFor="aa-apikey-value">Valeur de la clé<RequiredMark />{savedBadge('apiKeyValue')}</label>
            <input id="aa-apikey-value" className={`pt-form-control aa-mono ${err('apiKeyValue') ? 'is-invalid' : ''}`} type="password" autoComplete="off"
              aria-required={!storedSecret(existing, value, 'apiKeyValue')}
              placeholder={keptPlaceholder('apiKeyValue', 'ex : DEMO-API-KEY-2026')} value={value.apiKeyValue} onChange={(e) => set({ apiKeyValue: e.target.value })} />
            {fieldMessage('apiKeyValue')}
          </div>
        )}

        {value.type === 'BASIC' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Identifiants</div>
            <div className="aa-row">
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-basic-username">Utilisateur<RequiredMark /></label>
                <input id="aa-basic-username" aria-required className={`pt-form-control ${err('username') ? 'is-invalid' : ''}`} autoComplete="off" value={value.username} onChange={(e) => set({ username: e.target.value })} placeholder="ex : agent001" />
                {err('username') && <div className="aa-error">{err('username')}</div>}
              </div>
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-basic-password">Mot de passe<RequiredMark />{savedBadge('password')}</label>
                <input id="aa-basic-password" className={`pt-form-control ${err('password') ? 'is-invalid' : ''}`} type="password" autoComplete="new-password"
                  aria-required={!storedSecret(existing, value, 'password')}
                  placeholder={keptPlaceholder('password', '••••••')} value={value.password} onChange={(e) => set({ password: e.target.value })} />
                {fieldMessage('password')}
              </div>
            </div>
          </div>
        )}

        {value.type === 'LOGIN_TOKEN' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Connexion</div>
            <label className="aa-label" htmlFor="aa-login-path">Endpoint de connexion (POST)<RequiredMark /></label>
            <div className="aa-inline">
              <span className="aa-method">POST</span>
              <input id="aa-login-path" aria-required className={`pt-form-control aa-mono ${err('loginPath') ? 'is-invalid' : ''}`} value={value.loginPath} onChange={(e) => set({ loginPath: e.target.value })} placeholder="/api/auth/login" />
            </div>
            {err('loginPath') ? (
              <div className="aa-error">{err('loginPath')}</div>
            ) : baseUrl?.trim() && value.loginPath.trim() ? (
              <div className="aa-help">Appel réel : <code>POST {resolveLoginUrl(baseUrl.trim(), value.loginPath.trim())}</code></div>
            ) : null}

            <label className="aa-label" htmlFor="aa-login-body">Identifiants envoyés (JSON)<RequiredMark />{savedBadge('loginBody')}</label>
            <textarea id="aa-login-body" className={`pt-form-control aa-mono ${err('loginBody') ? 'is-invalid' : ''}`} rows={4} spellCheck={false}
              aria-required={!storedSecret(existing, value, 'loginBody')}
              placeholder={keptPlaceholder('loginBody', '{"username": "…", "password": "…"}')} value={value.loginBody} onChange={(e) => set({ loginBody: e.target.value })} />
            {fieldMessage('loginBody')}

            <div className="aa-subtitle">Jeton</div>
            <span className="aa-label" id="aa-login-source-label">
              Lire le jeton dans
              <InfoTip text="Le jeton est aussi disponible dans vos étapes via ${authToken}." />
            </span>
            <div className="aa-segmented mb-2" role="group" aria-labelledby="aa-login-source-label">
              {(['JSON', 'HEADER'] as BackendCaptureSource[]).map((source) => (
                <button key={source} type="button" className={value.tokenSource === source ? 'active' : ''}
                  onClick={() => set({ tokenSource: source, tokenJsonPath: source === value.tokenSource ? value.tokenJsonPath : source === 'JSON' ? '$.token' : '' })}>
                  {source === 'JSON' ? 'Corps JSON' : 'En-tête de réponse'}
                </button>
              ))}
            </div>
            <div className="aa-row">
              {value.tokenSource === 'HEADER' ? (
                <div className="aa-grow">
                  <label className="aa-label" htmlFor="aa-login-token-header">En-tête de réponse<RequiredMark /></label>
                  <input id="aa-login-token-header" aria-required className={`pt-form-control aa-mono ${err('tokenJsonPath') ? 'is-invalid' : ''}`} value={splitHeaderCapture(value.tokenJsonPath).header}
                    onChange={(e) => set({ tokenJsonPath: joinHeaderCapture(e.target.value, splitHeaderCapture(value.tokenJsonPath).cookie) })}
                    placeholder="X-Auth-Token" aria-label="En-tête de réponse qui contient le jeton" />
                  {isSetCookie(splitHeaderCapture(value.tokenJsonPath).header) && (
                    <input className="pt-form-control aa-mono mt-1" value={splitHeaderCapture(value.tokenJsonPath).cookie}
                      onChange={(e) => set({ tokenJsonPath: joinHeaderCapture(splitHeaderCapture(value.tokenJsonPath).header, e.target.value) })}
                      placeholder="Nom du cookie (ex : SESSIONID)" aria-label="Nom du cookie qui contient le jeton" />
                  )}
                  {err('tokenJsonPath') && <div className="aa-error">{err('tokenJsonPath')}</div>}
                </div>
              ) : (
                <div className="aa-grow">
                  <label className="aa-label" htmlFor="aa-login-token-path">Chemin du token<RequiredMark /></label>
                  <input id="aa-login-token-path" aria-required className={`pt-form-control aa-mono ${err('tokenJsonPath') ? 'is-invalid' : ''}`} value={value.tokenJsonPath} onChange={(e) => set({ tokenJsonPath: e.target.value })} placeholder="$.token" />
                  {err('tokenJsonPath') && <div className="aa-error">{err('tokenJsonPath')}</div>}
                </div>
              )}
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-login-header-name">En-tête<Optional /></label>
                <input id="aa-login-header-name" className={`pt-form-control aa-mono ${err('tokenHeaderName') ? 'is-invalid' : ''}`} value={value.tokenHeaderName} onChange={(e) => set({ tokenHeaderName: e.target.value })} placeholder="Authorization" />
                {err('tokenHeaderName') && <div className="aa-error">{err('tokenHeaderName')}</div>}
              </div>
              <div style={{ width: '110px' }}>
                <label className="aa-label" htmlFor="aa-login-prefix">Préfixe<Optional /></label>
                <input id="aa-login-prefix" className={`pt-form-control aa-mono ${err('tokenPrefix') ? 'is-invalid' : ''}`} value={value.tokenPrefix} onChange={(e) => set({ tokenPrefix: e.target.value })} placeholder="(aucun)" />
                {err('tokenPrefix') && <div className="aa-error">{err('tokenPrefix')}</div>}
              </div>
            </div>
          </div>
        )}

        {value.type === 'SESSION_LOGIN' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Connexion</div>
            <label className="aa-label" htmlFor="aa-session-login-path">Endpoint de connexion (POST)<RequiredMark /></label>
            <div className="aa-inline">
              <span className="aa-method">POST</span>
              <input id="aa-session-login-path" aria-required className={`pt-form-control aa-mono ${err('loginPath') ? 'is-invalid' : ''}`} value={value.loginPath}
                onChange={(e) => set({ loginPath: e.target.value })} placeholder="/login" spellCheck={false} />
            </div>
            {err('loginPath') ? (
              <div className="aa-error">{err('loginPath')}</div>
            ) : baseUrl?.trim() && value.loginPath.trim() ? (
              <div className="aa-help">Appel réel : <code>POST {resolveLoginUrl(baseUrl.trim(), value.loginPath.trim())}</code></div>
            ) : null}

            <span className="aa-label" id="aa-session-format-label">Envoyer les identifiants en</span>
            <div className="aa-segmented mb-1" role="radiogroup" aria-labelledby="aa-session-format-label">
              {(['JSON', 'FORM'] as BackendLoginBodyFormat[]).map((format) => (
                <button key={format} type="button" role="radio" aria-checked={value.loginBodyFormat === format}
                  className={value.loginBodyFormat === format ? 'active' : ''} onClick={() => set({ loginBodyFormat: format })}>
                  {format === 'JSON' ? 'Corps JSON' : 'Formulaire'}
                </button>
              ))}
            </div>

            <label className="aa-label" htmlFor="aa-session-body">
              {value.loginBodyFormat === 'FORM' ? 'Champs du formulaire (JSON)' : 'Identifiants envoyés (JSON)'}<RequiredMark />{savedBadge('loginBody')}
              <InfoTip text={'Variables ${…} du CSV ou du scénario acceptées : chaque utilisateur virtuel se connecte avec les siennes (ex : une ligne du CSV par utilisateur virtuel).'
              + (value.loginBodyFormat === 'FORM' ? '\nFormulaire : chaque champ du JSON est envoyé en application/x-www-form-urlencoded (username=…&password=…).' : '')} />
            </label>
            <textarea id="aa-session-body" aria-required={!storedSecret(existing, value, 'loginBody')} className={`pt-form-control aa-mono ${err('loginBody') ? 'is-invalid' : ''}`} rows={4} spellCheck={false}
              placeholder={keptPlaceholder('loginBody', '{"username": "${username}", "password": "${password}"}')} value={value.loginBody}
              onChange={(e) => set({ loginBody: e.target.value })} />
            {fieldMessage('loginBody')}

            <div className="aa-subtitle">Détection de la session</div>
            <div className="aa-row">
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-session-cookie">
                  Cookie de session<Optional />
                  <InfoTip text="S’il est indiqué, une connexion qui ne pose pas ce cookie est un échec." />
                </label>
                <input id="aa-session-cookie" className={`pt-form-control aa-mono ${err('sessionCookieName') ? 'is-invalid' : ''}`} value={value.sessionCookieName}
                  onChange={(e) => set({ sessionCookieName: e.target.value })} placeholder="ex : JSESSIONID" spellCheck={false} />
                {err('sessionCookieName') && <div className="aa-error">{err('sessionCookieName')}</div>}
              </div>
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-session-page">
                  Page de connexion<Optional />
                  <InfoTip text="Une redirection vers cette page signale une session expirée : l’utilisateur virtuel se reconnecte. Par défaut : l’endpoint de connexion." />
                </label>
                <input id="aa-session-page" className={`pt-form-control aa-mono ${err('loginPagePath') ? 'is-invalid' : ''}`} value={value.loginPagePath}
                  onChange={(e) => set({ loginPagePath: e.target.value })} placeholder={value.loginPath.trim() || '/login'} spellCheck={false} />
                {err('loginPagePath') && <div className="aa-error">{err('loginPagePath')}</div>}
              </div>
            </div>

            <div className="aa-subtitle">Vérification et options</div>
            <label className="aa-label" htmlFor="aa-session-verification">
              Endpoint de vérification<Optional />
              <InfoTip text="Le test de connexion l’appelle avec les cookies de la session : il doit répondre 2xx." />
            </label>
            <div className="aa-inline">
              <span className="aa-method">GET</span>
              <input id="aa-session-verification" className={`pt-form-control aa-mono ${err('verificationPath') ? 'is-invalid' : ''}`}
                value={value.verificationPath} onChange={(e) => set({ verificationPath: e.target.value })} placeholder="ex : /api/account/balance" spellCheck={false} />
            </div>
            {err('verificationPath') ? (
              <div className="aa-error">{err('verificationPath')}</div>
            ) : baseUrl?.trim() && value.verificationPath.trim() ? (
              <div className="aa-help">Appel réel : <code>GET {resolveLoginUrl(baseUrl.trim(), value.verificationPath.trim())}</code></div>
            ) : null}

            <div className="form-check mt-2">
              <input className="form-check-input" type="checkbox" id="aa-session-relogin" checked={value.reloginEachIteration}
                onChange={(e) => set({ reloginEachIteration: e.target.checked })} />
              <label className="form-check-label" htmlFor="aa-session-relogin">
                Se reconnecter à chaque itération
              </label>
              <InfoTip text="Par défaut, chaque utilisateur virtuel garde sa session d’une itération à l’autre et ne se reconnecte qu’après une expiration." />
            </div>
          </div>
        )}

        {value.type === 'OAUTH2_CLIENT_CREDENTIALS' && (
          <div className="aa-fields">
            <div className="aa-subtitle">Point de jeton</div>
            <label className="aa-label" htmlFor="aa-oauth-token-url">
              Point de jeton (POST)<RequiredMark />
              <InfoTip text={'URL complète du serveur d’autorisation (ex : https://auth.exemple.fr/realms/demo/protocol/openid-connect/token), ou chemin de l’application.'
                + '\nJeton demandé une fois au lancement et partagé par tous les utilisateurs virtuels ; renouvelé avant son expiration (expires_in) et après un refus 401. Disponible dans vos étapes via ${authToken}.'} />
            </label>
            <div className="aa-inline">
              <span className="aa-method">POST</span>
              <input id="aa-oauth-token-url" aria-required className={`pt-form-control aa-mono ${err('tokenUrl') ? 'is-invalid' : ''}`} value={value.tokenUrl}
                onChange={(e) => set({ tokenUrl: e.target.value })} placeholder="https://auth.exemple.fr/oauth/token ou /oauth/token" spellCheck={false} />
            </div>
            {err('tokenUrl') ? (
              <div className="aa-error">{err('tokenUrl')}</div>
            ) : value.tokenUrl.trim() && (/^https?:\/\//i.test(value.tokenUrl.trim()) || baseUrl?.trim()) ? (
              <div className="aa-help">Appel réel : <code>POST {resolveLoginUrl(baseUrl?.trim() ?? '', value.tokenUrl.trim())}</code></div>
            ) : null}

            <div className="aa-subtitle">Client</div>
            <div className="aa-row">
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-oauth-client-id">Identifiant du client<RequiredMark /></label>
                <input id="aa-oauth-client-id" aria-required className={`pt-form-control aa-mono ${err('clientId') ? 'is-invalid' : ''}`} autoComplete="off"
                  value={value.clientId} onChange={(e) => set({ clientId: e.target.value })} placeholder="client_id" spellCheck={false} />
                {err('clientId') && <div className="aa-error">{err('clientId')}</div>}
              </div>
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-oauth-client-secret">Secret du client<RequiredMark />{savedBadge('clientSecret')}</label>
                <input id="aa-oauth-client-secret" aria-required={!storedSecret(existing, value, 'clientSecret')} className={`pt-form-control aa-mono ${err('clientSecret') ? 'is-invalid' : ''}`} type="password"
                  autoComplete="new-password" placeholder={keptPlaceholder('clientSecret', 'client_secret')} value={value.clientSecret}
                  onChange={(e) => set({ clientSecret: e.target.value })} />
                {fieldMessage('clientSecret')}
              </div>
            </div>

            <span className="aa-label" id="aa-oauth-method-label">
              Authentification du client
              <InfoTip text="En-tête Basic : méthode par défaut d’OAuth2 (client_secret_basic). Dans le corps : client_id et client_secret ajoutés au formulaire (client_secret_post), si le serveur l’exige." />
            </span>
            <div className="aa-segmented mb-1" role="radiogroup" aria-labelledby="aa-oauth-method-label">
              {(['CLIENT_SECRET_BASIC', 'CLIENT_SECRET_POST'] as BackendOAuthClientAuthMethod[]).map((method) => (
                <button key={method} type="button" role="radio" aria-checked={value.clientAuthMethod === method}
                  className={value.clientAuthMethod === method ? 'active' : ''} onClick={() => set({ clientAuthMethod: method })}>
                  {method === 'CLIENT_SECRET_BASIC' ? 'En-tête Basic' : 'Dans le corps'}
                </button>
              ))}
            </div>

            <div className="aa-subtitle">Options</div>
            <div className="aa-row">
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-oauth-scope">
                  Portée<Optional />
                  <InfoTip text="Valeurs séparées par des espaces (ex : read write). Vide : portée par défaut du client." />
                </label>
                <input id="aa-oauth-scope" className={`pt-form-control aa-mono ${err('scope') ? 'is-invalid' : ''}`} value={value.scope}
                  onChange={(e) => set({ scope: e.target.value })} placeholder="ex : read write" spellCheck={false} />
                {err('scope') && <div className="aa-error">{err('scope')}</div>}
              </div>
              <div className="aa-grow">
                <label className="aa-label" htmlFor="aa-oauth-verification">
                  Endpoint de vérification<Optional />
                  <InfoTip text="Le test de connexion l’appelle sans jeton (401 ou 403 attendu) puis avec le jeton obtenu (2xx attendu)." />
                </label>
                <div className="aa-inline">
                  <span className="aa-method">GET</span>
                  <input id="aa-oauth-verification" className={`pt-form-control aa-mono ${err('verificationPath') ? 'is-invalid' : ''}`}
                    value={value.verificationPath} onChange={(e) => set({ verificationPath: e.target.value })} placeholder="ex : /api/auth/verify" spellCheck={false} />
                </div>
                {err('verificationPath') ? (
                  <div className="aa-error">{err('verificationPath')}</div>
                ) : baseUrl?.trim() && value.verificationPath.trim() ? (
                  <div className="aa-help">Appel réel : <code>GET {resolveLoginUrl(baseUrl.trim(), value.verificationPath.trim())}</code></div>
                ) : null}
              </div>
            </div>
          </div>
        )}

        {CREDENTIAL_CHECK_TYPES.includes(value.type) && (
          <div className="aa-fields">
            <div className="aa-subtitle">Vérification</div>
            <label className="aa-label" htmlFor="aa-verification-path">
              Endpoint de vérification<RequiredMark />
              <InfoTip text="Chemin protégé de l’application : il doit répondre 401 ou 403 sans identifiants. Le test l’appelle sans puis avec vos identifiants." />
            </label>
            <div className="aa-inline">
              <span className="aa-method">GET</span>
              <input
                id="aa-verification-path"
                aria-required
                className={`pt-form-control aa-mono ${err('verificationPath') ? 'is-invalid' : ''}`}
                value={value.verificationPath}
                onChange={(e) => set({ verificationPath: e.target.value })}
                placeholder="/api/auth/verify"
                spellCheck={false}
              />
            </div>
            {err('verificationPath') ? (
              <div className="aa-error">{err('verificationPath')}</div>
            ) : baseUrl?.trim() && value.verificationPath.trim() ? (
              <div className="aa-help">Appel réel : <code>GET {resolveLoginUrl(baseUrl.trim(), value.verificationPath.trim())}</code></div>
            ) : null}
          </div>
        )}

      </div>
      {preview && (
        <div className="aa-section-foot">
          <div className="aa-preview">
            <i className="bi bi-arrow-return-right" aria-hidden="true"></i>
            <span>Ajouté à chaque requête : <code>{preview}</code></span>
          </div>
        </div>
      )}
    </section>
  )
}

export default ApplicationAuthFields
