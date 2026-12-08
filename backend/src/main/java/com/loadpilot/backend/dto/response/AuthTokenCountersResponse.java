package com.loadpilot.backend.dto.response;

/**
 * Jeton de l'application (Connexion auto, OAuth2 Client Credentials) pendant une execution, requetes ajoutees par LoadPilot
 * hors resultats : demandes de jeton (la premiere comprise), demandes echouees, renouvellements avant expiration et apres
 * un refus 401.
 */
public record AuthTokenCountersResponse(long requests, long failures, long earlyRenewals, long renewals) {
}
