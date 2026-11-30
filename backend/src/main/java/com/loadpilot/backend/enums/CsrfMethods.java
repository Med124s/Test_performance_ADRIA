package com.loadpilot.backend.enums;

/** Requetes qui portent le jeton CSRF. */
public enum CsrfMethods {
    /** Ecritures seulement : POST, PUT, PATCH, DELETE (defaut). */
    WRITES,
    /** Toutes les requetes vers l'application. */
    ALL
}
