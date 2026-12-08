package com.loadpilot.backend.enums;

/** Authentification appliquee a toutes les requetes envoyees vers une application testee. */
public enum ApplicationAuthType {
    NONE,
    BEARER_TOKEN,
    API_KEY,
    BASIC,
    LOGIN_TOKEN,
    /** Session en cookies : chaque utilisateur virtuel se connecte avec son propre pot de cookies (voir SessionLogin). */
    SESSION_LOGIN,
    /** OAuth2 Client Credentials : jeton demande au point de jeton, partage, renouvele avant expiration et apres un 401. */
    OAUTH2_CLIENT_CREDENTIALS
}
