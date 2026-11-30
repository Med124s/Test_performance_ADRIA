package com.loadpilot.backend.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

/** Creation (POST) et mise a jour (PUT) d'une application. */
public record ApplicationRequest(

        @NotBlank(message = "Le nom de l'application est obligatoire.")
        @Size(max = 255, message = "Le nom ne doit pas depasser 255 caracteres.")
        String name,

        @Size(max = 1000, message = "La description ne doit pas depasser 1000 caracteres.")
        String description,

        @NotBlank(message = "L'URL de l'application est obligatoire.")
        @URL(message = "L'URL de l'application n'est pas une URL valide.")
        String url,

        /** Optionnel : absent = aucune authentification a la creation,
         * authentification inchangee a la mise a jour. */
        @Valid
        ApplicationAuthRequest auth,

        /** Optionnel : absent = aucun monitoring a la creation, monitoring inchange a la mise a jour. */
        @Valid
        ApplicationMonitoringRequest monitoring,

        /** Optionnel : absent = proxy global a la creation, reseau inchange a la mise a jour. */
        @Valid
        ApplicationNetworkRequest network,

        /** Optionnel : absent = protection CSRF desactivee a la creation, inchangee a la mise a jour. */
        @Valid
        ApplicationCsrfRequest csrf
) {

    public ApplicationRequest(String name, String description, String url, ApplicationAuthRequest auth,
            ApplicationMonitoringRequest monitoring, ApplicationNetworkRequest network) {
        this(name, description, url, auth, monitoring, network, null);
    }

    public ApplicationRequest(String name, String description, String url, ApplicationAuthRequest auth,
            ApplicationMonitoringRequest monitoring) {
        this(name, description, url, auth, monitoring, null);
    }

    public ApplicationRequest(String name, String description, String url) {
        this(name, description, url, null, null);
    }

    public ApplicationRequest(String name, String description, String url, ApplicationAuthRequest auth) {
        this(name, description, url, auth, null);
    }
}
