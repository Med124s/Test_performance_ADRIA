package com.loadpilot.backend.service.execution;

/** Requetes annexes lancees par LoadPilot vers la cible, hors resultats : comptees a part des requetes metier (D15). */
public enum AuxiliaryKind {
    /** Connexion d'un utilisateur virtuel en mode Session (premiere connexion ou reconnexion). */
    SESSION_LOGIN,
    /** Recuperation du jeton CSRF (avant une requete, avant la connexion, apres un 403). */
    CSRF_TOKEN,
    /** Demande du jeton de l'application : Connexion auto ou OAuth2 (renouvellement anticipe ou apres un 401). */
    APPLICATION_TOKEN
}
