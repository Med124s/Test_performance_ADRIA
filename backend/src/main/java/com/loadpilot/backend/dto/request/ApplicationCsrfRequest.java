package com.loadpilot.backend.dto.request;

import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import jakarta.validation.constraints.Size;

/**
 * Protection CSRF d'une application : enabled false = desactivee ; sinon jeton recupere par GET sur fetchPath, lu
 * selon tokenSource a tokenLocation, envoye dans l'en-tete headerName. Valeurs absentes : HEADER, X-CSRF-Token,
 * ecritures seulement, par utilisateur virtuel.
 */
public record ApplicationCsrfRequest(
        boolean enabled,

        @Size(max = 1000, message = "L'endpoint du jeton CSRF ne doit pas dépasser 1000 caractères.")
        String fetchPath,

        CsrfTokenSource tokenSource,

        @Size(max = 500, message = "L'emplacement du jeton CSRF ne doit pas dépasser 500 caractères.")
        String tokenLocation,

        @Size(max = 255, message = "Le nom de l'en-tête CSRF ne doit pas dépasser 255 caractères.")
        String headerName,

        CsrfMethods methods,

        CsrfScope scope,

        /** Mode Session : jeton aussi recupere avant la connexion et envoye avec elle (absent = non). */
        Boolean login
) {
    public ApplicationCsrfRequest(boolean enabled, String fetchPath, CsrfTokenSource tokenSource, String tokenLocation, String headerName,
            CsrfMethods methods, CsrfScope scope) {
        this(enabled, fetchPath, tokenSource, tokenLocation, headerName, methods, scope, null);
    }
}
