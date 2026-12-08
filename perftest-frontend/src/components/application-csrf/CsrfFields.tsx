import { BackendApplicationAuthType, BackendCsrfMethods, BackendCsrfScope, BackendCsrfTokenSource } from '../../types/backendContracts'
import InfoTip from '../InfoTip'
import RequiredMark, { Optional } from '../RequiredMark'
import { joinHtmlCapture, splitHtmlCapture } from '../../utils/htmlCapture'
import {
  CSRF_SCOPE_LABELS, CSRF_SOURCE_LABELS, CsrfErrors, CsrfForm, DEFAULT_CSRF_HEADER, DEFAULT_LOCATION, SHARED_SCOPE_AUTH_TYPES, csrfLocationLabel, csrfScopeOf,
} from './csrfModel'
import '../application-auth/applicationAuth.css'

// Section « Protection CSRF » du formulaire d'application : jeton récupéré par GET, lu dans la réponse, renvoyé dans un en-tête.

const SOURCES: BackendCsrfTokenSource[] = ['HEADER', 'COOKIE', 'JSON', 'HTML']

const SCOPE_HINTS: Record<BackendCsrfScope, string> = {
  VIRTUAL_USER: 'Chaque utilisateur virtuel récupère son propre jeton, lié à ses cookies, au début de chaque itération.',
  SHARED: 'Un seul jeton pour tout le test, lié au jeton de l’application (Connexion auto ou OAuth2) partagé par tous les utilisateurs virtuels '
    + '(et non à leurs cookies), récupéré de nouveau après une reconnexion.',
}

interface Props {
  value: CsrfForm
  onChange: (value: CsrfForm) => void
  errors: CsrfErrors
  showErrors: boolean
  /** Authentification saisie : la portée partagée, qui suit le jeton de la Connexion auto ou d'OAuth2, n'est proposée qu'avec eux. */
  authType: BackendApplicationAuthType
  /** URL de l'application, pour montrer l'appel réellement envoyé. */
  baseUrl?: string
}

export default function CsrfFields({ value, onChange, errors, showErrors, authType, baseUrl }: Props) {
  const set = (patch: Partial<CsrfForm>) => onChange({ ...value, ...patch })
  const err = (k: keyof CsrfErrors) => (showErrors ? errors[k] : undefined)
  const html = splitHtmlCapture(value.tokenLocation)
  const header = value.headerName.trim() || DEFAULT_CSRF_HEADER
  const fetchPath = value.fetchPath.trim()
  // Portée partagée proposée avec la Connexion auto et OAuth2 seulement (elle suit leur jeton).
  const sharedOffered = SHARED_SCOPE_AUTH_TYPES.includes(authType)
  const scope = csrfScopeOf(value, authType)
  const scopes: BackendCsrfScope[] = sharedOffered ? ['VIRTUAL_USER', 'SHARED'] : ['VIRTUAL_USER']

  return (
    <section className={`aa-section ${value.enabled ? '' : 'collapsed'}`} aria-labelledby="csrf-title" data-testid="csrf-fields">
      <div className="aa-section-head">
        <div>
          <h6 className="aa-section-title" id="csrf-title">
            <i className="bi bi-shield-check" aria-hidden="true"></i>Protection CSRF
            <InfoTip text={'Jeton anti-CSRF obtenu auprès de l’application et ajouté à ses requêtes.'
              + '\nPour une application qui exige un jeton lié à la session (en-tête X-CSRF-Token, cookie XSRF-TOKEN…). Un jeton à usage unique, différent à chaque formulaire, reste une capture d’étape du scénario.'} />
          </h6>
        </div>
        <div className="form-check form-switch aa-section-switch">
          <input className="form-check-input" type="checkbox" role="switch" id="csrf-enabled" checked={value.enabled}
            aria-label="Protection CSRF : ajouter un jeton aux requêtes" onChange={(e) => set({ enabled: e.target.checked })} />
          <label className="form-check-label" htmlFor="csrf-enabled" aria-hidden="true">{value.enabled ? 'Activée' : 'Désactivée'}</label>
        </div>
      </div>

      {value.enabled && (
        <>
          <div className="aa-section-body aa-root">
            <div className="aa-fields">
              <div className="aa-subtitle">Récupération du jeton</div>
              <label className="aa-label" htmlFor="csrf-fetch-path">Endpoint du jeton<RequiredMark /></label>
              <div className="aa-inline">
                <span className="aa-method">GET</span>
                <input id="csrf-fetch-path" aria-required className={`pt-form-control aa-mono ${err('fetchPath') ? 'is-invalid' : ''}`} spellCheck={false}
                  placeholder="/api/csrf" value={value.fetchPath} onChange={(e) => set({ fetchPath: e.target.value })} />
              </div>
              {err('fetchPath') ? (
                <div className="aa-error">{err('fetchPath')}</div>
              ) : baseUrl?.trim() && fetchPath.startsWith('/') ? (
                <div className="aa-help">Appel réel : <code>GET {baseUrl.trim().replace(/\/+$/, '')}{fetchPath}</code></div>
              ) : null}

              <span className="aa-label">Lire le jeton dans</span>
              <div className="aa-segmented mb-2" role="radiogroup" aria-label="Source du jeton CSRF">
                {SOURCES.map((source) => (
                  <button key={source} type="button" role="radio" aria-checked={value.tokenSource === source}
                    className={value.tokenSource === source ? 'active' : ''}
                    onClick={() => set({ tokenSource: source, tokenLocation: source === value.tokenSource ? value.tokenLocation : DEFAULT_LOCATION[source] })}>
                    {CSRF_SOURCE_LABELS[source]}
                  </button>
                ))}
              </div>
              {value.tokenSource === 'HTML' ? (
                <div className="aa-row">
                  <div className="aa-grow">
                    <label className="aa-label" htmlFor="csrf-location">Sélecteur CSS<RequiredMark /></label>
                    <input id="csrf-location" aria-required className={`pt-form-control aa-mono ${err('tokenLocation') ? 'is-invalid' : ''}`} spellCheck={false}
                      placeholder="meta[name=_csrf]" value={html.selector}
                      onChange={(e) => set({ tokenLocation: joinHtmlCapture(e.target.value, html.attribute) })} />
                  </div>
                  <div style={{ width: '150px' }}>
                    <label className="aa-label" htmlFor="csrf-attribute">Attribut<Optional /><InfoTip text="Vide : texte de l’élément." /></label>
                    <input id="csrf-attribute" className="pt-form-control aa-mono" spellCheck={false} placeholder="content"
                      value={html.attribute} onChange={(e) => set({ tokenLocation: joinHtmlCapture(html.selector, e.target.value) })} />
                  </div>
                </div>
              ) : (
                <>
                  <label className="aa-label" htmlFor="csrf-location">
                    {value.tokenSource === 'HEADER' ? 'En-tête de réponse' : value.tokenSource === 'COOKIE' ? 'Nom du cookie' : 'Chemin du jeton'}<RequiredMark />
                    {value.tokenSource === 'COOKIE' && (
                      <InfoTip text="Lu dans les cookies de l’utilisateur virtuel ; l’endpoint n’est appelé que si le cookie n’est pas encore posé." />
                    )}
                  </label>
                  <input id="csrf-location" aria-required className={`pt-form-control aa-mono ${err('tokenLocation') ? 'is-invalid' : ''}`} spellCheck={false}
                    placeholder={DEFAULT_LOCATION[value.tokenSource]} value={value.tokenLocation}
                    onChange={(e) => set({ tokenLocation: e.target.value })} />
                </>
              )}
              {err('tokenLocation') && <div className="aa-error">{err('tokenLocation')}</div>}

              <div className="aa-subtitle">Envoi du jeton</div>
              <div className="aa-row">
                <div className="aa-grow">
                  <label className="aa-label" htmlFor="csrf-header">Envoyer dans l’en-tête<Optional /></label>
                  <input id="csrf-header" className={`pt-form-control aa-mono ${err('headerName') ? 'is-invalid' : ''}`} spellCheck={false}
                    placeholder={DEFAULT_CSRF_HEADER} value={value.headerName} onChange={(e) => set({ headerName: e.target.value })} />
                  {err('headerName') && <div className="aa-error">{err('headerName')}</div>}
                </div>
                <div>
                  <span className="aa-label">Requêtes concernées</span>
                  <div className="aa-segmented" role="radiogroup" aria-label="Requêtes qui portent le jeton CSRF">
                    {(['WRITES', 'ALL'] as BackendCsrfMethods[]).map((m) => (
                      <button key={m} type="button" role="radio" aria-checked={value.methods === m}
                        className={value.methods === m ? 'active' : ''} onClick={() => set({ methods: m })}>
                        {m === 'WRITES' ? 'Écritures' : 'Toutes'}
                      </button>
                    ))}
                  </div>
                </div>
              </div>

              <span className="aa-label" id="csrf-scope-label">
                Portée du jeton
                <InfoTip text={SCOPE_HINTS[scope]
                  + (sharedOffered ? '' : ' La portée partagée n’est proposée qu’avec la Connexion auto ou OAuth2.')
                  + (scope === 'SHARED' && value.tokenSource === 'COOKIE' ? ' Elle ne convient pas à un jeton lu dans un cookie.' : '')
                  + '\nRequête refusée (403) avec le jeton : jeton récupéré de nouveau, requête rejouée une fois.'} />
              </span>
              <div className="aa-segmented" role="radiogroup" aria-label="Portée du jeton CSRF">
                {scopes.map((s) => (
                  <button key={s} type="button" role="radio" aria-checked={scope === s}
                    className={scope === s ? 'active' : ''} onClick={() => set({ scope: s })}>
                    {CSRF_SCOPE_LABELS[s]}
                  </button>
                ))}
              </div>
              {err('scope') && <div className="aa-error">{err('scope')}</div>}

              {authType === 'SESSION_LOGIN' && (
                <div className="form-check mt-2">
                  <input className="form-check-input" type="checkbox" id="csrf-login" checked={value.login}
                    onChange={(e) => set({ login: e.target.checked })} />
                  <label className="form-check-label" htmlFor="csrf-login" style={{ fontSize: '13px' }}>
                    Envoyer aussi le jeton à la connexion
                  </label>
                  <InfoTip text="Pour un formulaire de connexion protégé (Spring Security par défaut) : avant chaque connexion, l’utilisateur virtuel récupère un jeton avec ses cookies et l’envoie avec la connexion. L’endpoint du jeton doit répondre sans être connecté." />
                </div>
              )}
            </div>
          </div>
          <div className="aa-section-foot">
            <div className="aa-preview" data-testid="csrf-preview">
              <i className="bi bi-arrow-return-right" aria-hidden="true"></i>
              <span>
                Ajouté aux {value.methods === 'WRITES' ? 'écritures (POST, PUT, PATCH, DELETE)' : 'requêtes'} vers l’application :{' '}
                <code>{header}: &lt;jeton lu dans {csrfLocationLabel(value.tokenSource, value.tokenLocation)} de GET {fetchPath || '…'}&gt;</code>
                {authType === 'SESSION_LOGIN' && value.login && ', connexion comprise (jeton récupéré juste avant)'}
              </span>
            </div>
          </div>
        </>
      )}
    </section>
  )
}
