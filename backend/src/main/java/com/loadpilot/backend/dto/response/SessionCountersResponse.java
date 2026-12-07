package com.loadpilot.backend.dto.response;

/**
 * Mode Session pendant une execution, requetes ajoutees par LoadPilot hors resultats : requetes de connexion (connexion
 * d'essai comprise), connexions echouees, reconnexions apres une expiration de session.
 */
public record SessionCountersResponse(long logins, long failures, long renewals) {
}
