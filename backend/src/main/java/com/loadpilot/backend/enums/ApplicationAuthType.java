package com.loadpilot.backend.enums;

/** Authentification appliquee a toutes les requetes envoyees vers une application testee. */
public enum ApplicationAuthType {
    NONE,
    BEARER_TOKEN,
    API_KEY,
    BASIC,
    LOGIN_TOKEN,
    /** Session en cookies : chaque utilisateur virtuel se connecte avec son propre pot de cookies (voir SessionLogin). */
    SESSION_LOGIN
}
