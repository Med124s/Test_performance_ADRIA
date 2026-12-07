package com.loadpilot.backend.dto.response;

import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;

/** Protection CSRF d'une application ; aucun secret (chemins et noms seulement). Champs null si desactivee. */
public record ApplicationCsrfResponse(
        boolean enabled,
        String fetchPath,
        CsrfTokenSource tokenSource,
        String tokenLocation,
        String headerName,
        CsrfMethods methods,
        CsrfScope scope,
        /** Mode Session : jeton aussi envoye a la connexion. */
        boolean login
) {
}
