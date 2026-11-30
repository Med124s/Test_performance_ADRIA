package com.loadpilot.backend.service.auth;

import com.loadpilot.backend.enums.ApplicationAuthType;

/** Authentification a appliquer aux requetes, copiee au lancement ; csrf : protection CSRF, null = desactivee. */
public record ApplicationAuthSpec(ApplicationAuthType type, ApplicationAuthConfig config, CsrfSpec csrf) {

    public ApplicationAuthSpec(ApplicationAuthType type, ApplicationAuthConfig config) {
        this(type, config, null);
    }

    public static ApplicationAuthSpec none() {
        return new ApplicationAuthSpec(ApplicationAuthType.NONE, ApplicationAuthConfig.empty());
    }

    /** Meme authentification avec la protection CSRF de l'application (independante du type). */
    public ApplicationAuthSpec withCsrf(CsrfSpec csrf) {
        return new ApplicationAuthSpec(type, config, csrf);
    }

    public boolean isNone() {
        return type == null || type == ApplicationAuthType.NONE;
    }
}
