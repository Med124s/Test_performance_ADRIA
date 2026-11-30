package com.loadpilot.backend.enums;

/** Ou lire le jeton CSRF d'une application (voir service.auth.ApplicationCsrfSupport). */
public enum CsrfTokenSource {
    /** En-tete de la reponse de l'endpoint de recuperation (ex. X-CSRF-Token). */
    HEADER,
    /** Cookie de l'utilisateur virtuel (ex. XSRF-TOKEN, double-submit) ; endpoint appele s'il n'est pas encore pose. */
    COOKIE,
    /** Chemin dans le corps JSON (ex. $.token). */
    JSON,
    /** Selecteur CSS dans la page HTML (ex. meta[name=_csrf]::attr(content)). */
    HTML
}
