package com.loadpilot.backend.dto.response;

/**
 * Protection CSRF pendant une execution, requetes ajoutees par LoadPilot hors resultats : requetes de recuperation du
 * jeton, recuperations sans jeton, renouvellements apres un refus 403.
 */
public record CsrfCountersResponse(long fetches, long failures, long renewals) {
}
