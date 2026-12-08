import {
  BackendApplicationAuthType, BackendCsrfMethods, BackendCsrfRequest, BackendCsrfResponse, BackendCsrfScope, BackendCsrfTokenSource,
} from '../../types/backendContracts'
import { htmlCaptureProblem } from '../../utils/htmlCapture'
import { AuthForm } from '../application-auth/ApplicationAuthFields'

// Protection CSRF d'une application : formulaire, requête et validation (mêmes règles et messages que ApplicationCsrfSupport).

export interface CsrfForm {
  enabled: boolean
  /** Endpoint GET qui fournit le jeton, chemin fixe de l'application. */
  fetchPath: string
  tokenSource: BackendCsrfTokenSource
  /** Nom d'en-tête, nom de cookie, chemin JSON ou sélecteur CSS selon la source. */
  tokenLocation: string
  headerName: string
  methods: BackendCsrfMethods
  scope: BackendCsrfScope
  /** Mode Session : jeton aussi récupéré avant la connexion de chaque utilisateur virtuel et envoyé avec elle. */
  login: boolean
}

export const DEFAULT_CSRF_HEADER = 'X-CSRF-Token'

/** Emplacement proposé quand on choisit une source (vide pour le HTML : sélecteur propre à chaque page). */
export const DEFAULT_LOCATION: Record<BackendCsrfTokenSource, string> = {
  HEADER: 'X-CSRF-Token',
  COOKIE: 'XSRF-TOKEN',
  JSON: '$.token',
  HTML: '',
}

export const EMPTY_CSRF_FORM: CsrfForm = {
  enabled: false, fetchPath: '', tokenSource: 'HEADER', tokenLocation: DEFAULT_LOCATION.HEADER, headerName: DEFAULT_CSRF_HEADER,
  methods: 'WRITES', scope: 'VIRTUAL_USER', login: false,
}

export const CSRF_SOURCE_LABELS: Record<BackendCsrfTokenSource, string> = {
  HEADER: 'En-tête de réponse',
  COOKIE: 'Cookie',
  JSON: 'Corps JSON',
  HTML: 'Page HTML',
}

export const CSRF_METHODS_LABELS: Record<BackendCsrfMethods, string> = {
  WRITES: 'Écritures (POST, PUT, PATCH, DELETE)',
  ALL: 'Toutes les requêtes',
}

export const CSRF_SCOPE_LABELS: Record<BackendCsrfScope, string> = {
  VIRTUAL_USER: 'Par utilisateur virtuel',
  SHARED: 'Partagée',
}

export function csrfFormFromResponse(c: BackendCsrfResponse | undefined | null): CsrfForm {
  if (!c?.enabled) return EMPTY_CSRF_FORM
  const source = c.tokenSource ?? 'HEADER'
  return {
    enabled: true,
    fetchPath: c.fetchPath ?? '',
    tokenSource: source,
    tokenLocation: c.tokenLocation ?? DEFAULT_LOCATION[source],
    headerName: c.headerName ?? DEFAULT_CSRF_HEADER,
    methods: c.methods ?? 'WRITES',
    scope: c.scope ?? 'VIRTUAL_USER',
    login: !!c.login,
  }
}

/** Authentifications à jeton partagé : seules à proposer la portée partagée du jeton CSRF, qui suit ce jeton. */
export const SHARED_SCOPE_AUTH_TYPES: BackendApplicationAuthType[] = ['LOGIN_TOKEN', 'OAUTH2_CLIENT_CREDENTIALS']

/**
 * Portée retenue : la portée partagée suit le jeton de la Connexion auto ou d'OAuth2, seuls modes où elle est proposée ;
 * dans les autres modes, toujours par utilisateur virtuel (le choix saisi est gardé pour un retour à l'un de ces modes).
 */
export function csrfScopeOf(f: Pick<CsrfForm, 'scope'>, authType?: BackendApplicationAuthType): BackendCsrfScope {
  return authType && SHARED_SCOPE_AUTH_TYPES.includes(authType) ? f.scope : 'VIRTUAL_USER'
}

/** Requête ; la connexion protégée n'est envoyée qu'en mode Session (case masquée dans les autres modes). */
export function csrfFormToRequest(f: CsrfForm, authType?: BackendApplicationAuthType): BackendCsrfRequest {
  if (!f.enabled) return { enabled: false }
  return {
    enabled: true,
    fetchPath: f.fetchPath.trim() || null,
    tokenSource: f.tokenSource,
    tokenLocation: f.tokenLocation.trim() || null,
    headerName: f.headerName.trim() || null,
    methods: f.methods,
    scope: csrfScopeOf(f, authType),
    login: f.login && authType === 'SESSION_LOGIN',
  }
}

/** « l'en-tête X-CSRF-Token », « le cookie XSRF-TOKEN », « $.token », « meta[name=_csrf]::attr(content) ». */
export function csrfLocationLabel(source: BackendCsrfTokenSource, location: string | null | undefined): string {
  const where = location?.trim() || '…'
  switch (source) {
    case 'HEADER': return `l’en-tête ${where}`
    case 'COOKIE': return `le cookie ${where}`
    case 'JSON': return `le JSON ${where}`
    case 'HTML': return `la page HTML ${where}`
  }
}

export type CsrfErrors = Partial<Record<'fetchPath' | 'tokenLocation' | 'headerName' | 'scope', string>>

// Mêmes motifs que ApplicationAuthSupport (backend).
const HEADER_NAME = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/
const JSON_PATH = /^(\$\.?)?(?:[A-Za-z0-9_-]+|\[\d{1,9}])(?:\[\d{1,9}])*(\.[A-Za-z0-9_-]+(?:\[\d{1,9}])*)*$/
/** En-têtes gérés par le client HTTP, l'authentification ou les cookies (ApplicationCsrfSupport.RESERVED_HEADERS). */
const RESERVED_HEADERS = ['authorization', 'proxy-authorization', 'cookie', 'set-cookie', 'host', 'content-length', 'content-type',
  'transfer-encoding', 'connection']

/** En-tête qui porte l'authentification saisie (null : aucune, ou clé API en paramètre d'URL). */
export function authHeaderOf(auth: Pick<AuthForm, 'type' | 'apiKeyLocation' | 'apiKeyName' | 'tokenHeaderName'>): string | null {
  switch (auth.type) {
    case 'BEARER_TOKEN':
    case 'BASIC': return 'Authorization'
    case 'API_KEY': return auth.apiKeyLocation === 'QUERY' ? null : auth.apiKeyName.trim() || null
    case 'LOGIN_TOKEN': return auth.tokenHeaderName.trim() || 'Authorization'
    case 'OAUTH2_CLIENT_CREDENTIALS': return 'Authorization'
    default: return null
  }
}

/** Mêmes règles et messages que ApplicationCsrfSupport ; dépend de l'authentification saisie (portée partagée, en-tête). */
export function validateCsrfForm(f: CsrfForm, auth: Pick<AuthForm, 'type' | 'apiKeyLocation' | 'apiKeyName' | 'tokenHeaderName'>): CsrfErrors {
  const errors: CsrfErrors = {}
  if (!f.enabled) return errors

  const path = f.fetchPath.trim()
  if (f.fetchPath.length > 1000) errors.fetchPath = "L'endpoint du jeton CSRF ne doit pas dépasser 1000 caractères."
  else if (!path) errors.fetchPath = "Indiquez l'endpoint qui fournit le jeton CSRF (ex : /api/csrf)."
  else if (/\s/.test(path)) errors.fetchPath = "L'endpoint du jeton CSRF ne doit pas contenir d'espace."
  else if (!path.startsWith('/') || path.startsWith('//')) {
    errors.fetchPath = "L'endpoint du jeton CSRF est un chemin de l'application, commençant par / (ex : /api/csrf)."
  } else if (path.includes('${')) errors.fetchPath = "L'endpoint du jeton CSRF est un chemin fixe : les variables ${…} n'y sont pas acceptées."

  const location = f.tokenLocation.trim()
  if (f.tokenLocation.length > 500) errors.tokenLocation = "L'emplacement du jeton CSRF ne doit pas dépasser 500 caractères."
  else {
    switch (f.tokenSource) {
      case 'HEADER':
        if (!location) errors.tokenLocation = "Indiquez l'en-tête de réponse qui contient le jeton CSRF (ex : X-CSRF-Token)."
        else if (/^set-cookie(:|$)/i.test(location)) errors.tokenLocation = 'Pour un jeton posé en cookie, choisissez la source « Cookie ».'
        else if (!HEADER_NAME.test(location)) errors.tokenLocation = 'En-tête de réponse invalide (lettres, chiffres et - uniquement, ex : X-CSRF-Token).'
        break
      case 'COOKIE':
        if (!location) errors.tokenLocation = 'Indiquez le cookie qui contient le jeton CSRF (ex : XSRF-TOKEN).'
        else if (!HEADER_NAME.test(location)) errors.tokenLocation = 'Nom de cookie invalide (ex : XSRF-TOKEN).'
        break
      case 'JSON':
        if (!location) errors.tokenLocation = 'Indiquez où lire le jeton CSRF dans le JSON (ex : $.token).'
        else if (!JSON_PATH.test(location)) errors.tokenLocation = 'Chemin invalide (ex : $.token ou $.data.csrfToken).'
        break
      case 'HTML': {
        if (!location) errors.tokenLocation = 'Indiquez le sélecteur CSS du jeton CSRF (ex : meta[name=_csrf]::attr(content)).'
        else {
          const problem = htmlCaptureProblem(location)
          if (problem) errors.tokenLocation = `Jeton CSRF : ${problem}.`
        }
        break
      }
    }
  }

  const header = f.headerName.trim() || DEFAULT_CSRF_HEADER
  const authHeader = authHeaderOf(auth)
  if (f.headerName.length > 255) errors.headerName = "Le nom de l'en-tête CSRF ne doit pas dépasser 255 caractères."
  else if (!HEADER_NAME.test(header)) errors.headerName = "Nom d'en-tête invalide (lettres, chiffres et - uniquement)."
  else if (RESERVED_HEADERS.includes(header.toLowerCase())) {
    errors.headerName = `L'en-tête « ${header} » ne peut pas porter le jeton CSRF : choisissez un en-tête dédié (ex : X-CSRF-Token).`
  } else if (authHeader && authHeader.toLowerCase() === header.toLowerCase()) {
    errors.headerName = `L'en-tête « ${header} » porte déjà l'authentification de l'application : choisissez un autre en-tête pour le jeton CSRF.`
  }

  // Hors Connexion auto et OAuth2, la portée est toujours par utilisateur virtuel : seul le jeton en cookie reste à refuser.
  if (csrfScopeOf(f, auth.type) === 'SHARED' && f.tokenSource === 'COOKIE') {
    errors.scope = 'Un jeton CSRF lu dans un cookie suit les cookies de chaque utilisateur virtuel : '
      + 'choisissez la portée « par utilisateur virtuel ».'
  }
  return errors
}
