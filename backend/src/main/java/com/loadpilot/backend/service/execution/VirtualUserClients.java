package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.service.http.HttpClients;
import com.loadpilot.backend.service.http.NetworkProfile;
import java.net.http.HttpClient;
import java.time.Duration;

/** Clients HTTP d'un utilisateur virtuel : un qui suit les redirections, un qui ne les suit pas (cree a la demande). */
final class VirtualUserClients {

    private final VirtualUserCookieJar cookies;
    /** Reglages reseau de l'application testee. */
    private final NetworkProfile network;
    private final long connectTimeoutSeconds;
    private final HttpClient following;
    private HttpClient notFollowing;
    /** Session de cet utilisateur virtuel (mode Session), creee a sa premiere requete. */
    private VirtualUserLogin login;

    VirtualUserClients(VirtualUserCookieJar cookies, NetworkProfile network, long connectTimeoutSeconds) {
        this.network = network;
        this.cookies = cookies;
        this.connectTimeoutSeconds = connectTimeoutSeconds;
        this.following = build(HttpClient.Redirect.NORMAL);
    }

    NetworkProfile network() {
        return network;
    }

    /** Cookies de cet utilisateur virtuel (jeton CSRF pose en cookie). */
    VirtualUserCookieJar cookies() {
        return cookies;
    }

    /** Client qui suit les redirections (recuperation du jeton CSRF). */
    HttpClient following() {
        return following;
    }

    HttpClient forStep(StepExecutionSpec step) {
        if (!Boolean.FALSE.equals(step.followRedirects())) return following;
        return notFollowing();
    }

    /** Client qui ne suit pas les redirections (connexion du mode Session : la redirection est lue, pas suivie). */
    HttpClient notFollowing() {
        if (notFollowing == null) notFollowing = build(HttpClient.Redirect.NEVER);
        return notFollowing;
    }

    /** Session de cet utilisateur virtuel pour la connexion "session". */
    VirtualUserLogin login(SessionLogin session) {
        if (login == null) login = new VirtualUserLogin(session, this);
        return login;
    }

    private HttpClient build(HttpClient.Redirect redirect) {
        return network.configure(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
                .followRedirects(redirect)
                .cookieHandler(cookies))
                .build();
    }

    /** Ferme les deux clients sans attendre les echanges en cours. */
    void shutdownNow() {
        HttpClients.shutdownQuietly(following);
        HttpClients.shutdownQuietly(notFollowing);
    }
}
