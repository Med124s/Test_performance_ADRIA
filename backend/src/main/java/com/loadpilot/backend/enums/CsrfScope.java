package com.loadpilot.backend.enums;

/** Portee du jeton CSRF : celle de la session a laquelle il est lie. */
public enum CsrfScope {
    /** Un jeton par utilisateur virtuel et par iteration, lie a ses propres cookies (defaut). */
    VIRTUAL_USER,
    /** Un jeton pour toute l'execution, lie a la session partagee de la Connexion auto. */
    SHARED
}
