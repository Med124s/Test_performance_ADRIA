package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.service.http.NetworkErrors;

/**
 * Nature d'une requete metier en echec, deduite de son StepOutcome (mesures du mode stress V2, sans effet sur la V1).
 * Une reponse que l'etape attendait (ex. 404 attendu) est une reussite, jamais un echec : la classification suit la
 * configuration de l'etape, via outcome.success().
 */
public enum FailureKind {
    /** 4xx inattendu, hors 429 (404, 409, 401, 403...). */
    HTTP_4XX,
    /** 5xx inattendu, hors 502, 503 et 504. */
    HTTP_5XX,
    /** 429 inattendu. */
    RATE_LIMITED,
    /** 502, 503 ou 504 inattendu. */
    UNAVAILABLE,
    /** Delai de connexion ou de reponse depasse (les deux ne sont pas distingues dans le StepOutcome). */
    TIMEOUT,
    /** Connexion refusee : connexion TCP jamais etablie. */
    CONNECTION_REFUSED,
    /** Nom d'hote non resolu (DNS) : aucune connexion tentee. */
    DNS,
    /** Erreur TLS : poignee de main refusee (certificat...), ou erreur TLS apres l'envoi ; les deux ne sont pas distingues. */
    TLS,
    /** Autre erreur reseau : connexion coupee, fermee par la cible... */
    NETWORK_OTHER,
    /** Statut 1xx-3xx en echec : statut different de l'attendu, verification du corps ou du JSON, temps maximal de l'etape, session expiree. */
    ASSERTION,
    /** Envoi interrompu cote LoadPilot (fil interrompu hors annulation) : la requete a pu partir. */
    INTERRUPTED,
    /** Echec avant que la requete soit confiee au client HTTP : variable introuvable, connexion du VU ou jeton CSRF non obtenus, URL invalide. */
    NOT_SENT;

    /**
     * Indice de reception d'une tentative, vu du client seulement (aucune mesure cote cible) : HTTP_RESPONSE, une reponse
     * HTTP est revenue, de l'application ou d'un intermediaire (proxy, repartiteur, passerelle), sans garantie que
     * l'application a recu ni traite la requete ; NOT_RECEIVED, la requete n'a pas pu atteindre l'application (nom non
     * resolu, connexion refusee) ; INDETERMINATE, elle a pu etre recue, ou non (delai depasse, connexion coupee, erreur
     * TLS, envoi interrompu) ; NOT_SENT, rien n'a ete confie au client HTTP.
     */
    public enum ReceptionEvidence { HTTP_RESPONSE, NOT_RECEIVED, INDETERMINATE, NOT_SENT }

    /** Nature de l'echec, ou null si la requete a reussi. */
    public static FailureKind of(StepOutcome outcome) {
        if (outcome.success()) return null;
        Integer status = outcome.httpStatus();
        if (status != null) {
            if (status == ThrottlePolicy.TOO_MANY_REQUESTS) return RATE_LIMITED;
            if (status == 502 || status == 503 || status == 504) return UNAVAILABLE;
            if (status >= 500) return HTTP_5XX;
            if (status >= 400) return HTTP_4XX;
            return ASSERTION;
        }
        String network = outcome.networkError();
        if (network == null) return NOT_SENT;
        return switch (network) {
            case NetworkErrors.TIMEOUT -> TIMEOUT;
            case NetworkErrors.CONNECTION_REFUSED -> CONNECTION_REFUSED;
            case NetworkErrors.DNS -> DNS;
            case NetworkErrors.TLS -> TLS;
            case NetworkErrors.INTERRUPTED -> INTERRUPTED;
            default -> NETWORK_OTHER;
        };
    }

    /** Indice de reception de la derniere tentative d'une requete enregistree ; une reussite a toujours une reponse HTTP. */
    public static ReceptionEvidence receptionEvidenceOf(StepOutcome outcome) {
        FailureKind kind = of(outcome);
        return kind == null ? ReceptionEvidence.HTTP_RESPONSE : kind.receptionEvidence();
    }

    public ReceptionEvidence receptionEvidence() {
        return switch (this) {
            case HTTP_4XX, HTTP_5XX, RATE_LIMITED, UNAVAILABLE, ASSERTION -> ReceptionEvidence.HTTP_RESPONSE;
            case CONNECTION_REFUSED, DNS -> ReceptionEvidence.NOT_RECEIVED;
            case TIMEOUT, TLS, NETWORK_OTHER, INTERRUPTED -> ReceptionEvidence.INDETERMINATE;
            case NOT_SENT -> ReceptionEvidence.NOT_SENT;
        };
    }

    /** Erreur technique (cible saturee ou injoignable) ; les autres echecs sont fonctionnels, internes a LoadPilot ou n'ont pas atteint la cible. */
    public boolean technical() {
        return switch (this) {
            case HTTP_5XX, RATE_LIMITED, UNAVAILABLE, TIMEOUT, CONNECTION_REFUSED, DNS, TLS, NETWORK_OTHER -> true;
            case HTTP_4XX, ASSERTION, INTERRUPTED, NOT_SENT -> false;
        };
    }
}
