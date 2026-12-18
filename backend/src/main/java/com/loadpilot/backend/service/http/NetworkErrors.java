package com.loadpilot.backend.service.http;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import javax.net.ssl.SSLException;

/** Traduit une erreur reseau en message lisible, sans reprendre le message brut de l'exception. */
public final class NetworkErrors {

    /** Categories de kind() suivies par le mode stress. */
    public static final String TIMEOUT = "TIMEOUT";
    public static final String CONNECTION_REFUSED = "CONNECTION_REFUSED";
    /** Categories de kind() distinguees par les mesures V2 (FailureKind). */
    public static final String DNS = "DNS";
    public static final String TLS = "TLS";
    /** Envoi interrompu cote LoadPilot (fil interrompu) : pas une erreur reseau, la requete a pu partir. */
    public static final String INTERRUPTED = "INTERRUPTED";

    private NetworkErrors() {
    }

    public static String describe(IOException e, long timeoutSeconds) {
        if (e instanceof HttpConnectTimeoutException) {
            return "délai de connexion dépassé (" + timeoutSeconds + " s)";
        }
        if (e instanceof HttpTimeoutException) {
            return "délai de réponse dépassé (" + timeoutSeconds + " s)";
        }
        if (hasCause(e, UnknownHostException.class) || hasCause(e, UnresolvedAddressException.class)) {
            return "hôte introuvable (DNS)";
        }
        if (hasCause(e, java.security.cert.CertPathValidatorException.class)
                || hasCause(e, java.security.cert.CertPathBuilderException.class)) {
            return "certificat du serveur non reconnu (autorité de certification inconnue) : ajoutez-la dans "
                    + "l'onglet Réseau de l'application";
        }
        if (hasCause(e, SSLException.class)) {
            return "erreur TLS/SSL lors de la connexion";
        }
        if (hasCause(e, ConnectException.class)) {
            return "connexion refusée (serveur arrêté ou port fermé)";
        }
        return "erreur réseau (" + e.getClass().getSimpleName() + ")";
    }

    /** Categorie de l'erreur : TIMEOUT, DNS, TLS, CONNECTION_REFUSED ou NETWORK. */
    public static String kind(IOException e) {
        if (e instanceof HttpTimeoutException) return TIMEOUT;
        if (hasCause(e, UnknownHostException.class) || hasCause(e, UnresolvedAddressException.class)) return DNS;
        if (hasCause(e, SSLException.class)) return TLS;
        if (hasCause(e, ConnectException.class)) return CONNECTION_REFUSED;
        return "NETWORK";
    }

    public static String redact(String url) {
        if (url == null) return null;
        String withoutQuery = url.split("[?#]", 2)[0];
        return withoutQuery.replaceFirst("//[^/@]*@", "//***@");
    }

    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }
}
