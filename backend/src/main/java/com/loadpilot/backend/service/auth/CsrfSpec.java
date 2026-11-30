package com.loadpilot.backend.service.auth;

import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.HttpMethod;

/** Protection CSRF a appliquer aux requetes, copiee au lancement (voir ApplicationCsrfSupport). */
public record CsrfSpec(String fetchPath, CsrfTokenSource tokenSource, String tokenLocation, String headerName, CsrfMethods methods,
        CsrfScope scope) {

    /** Methode qui porte le jeton : toutes, ou les ecritures (tout sauf GET). */
    public boolean concerns(HttpMethod method) {
        return methods == CsrfMethods.ALL || method != HttpMethod.GET;
    }
}
