package com.loadpilot.backend.enums;

/** Authentification du client OAuth2 aupres du point de jeton. */
public enum OAuthClientAuthMethod {
    /** client_id et client_secret dans l'en-tete Authorization: Basic (defaut, RFC 6749). */
    CLIENT_SECRET_BASIC,
    /** client_id et client_secret dans le corps du formulaire. */
    CLIENT_SECRET_POST
}
