package com.loadpilot.backend.service.execution;

import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;

/**
 * Session d'un utilisateur virtuel en mode Session : connexion a sa premiere requete (et a chaque iteration avec l'option
 * de reconnexion), reconnexion apres une expiration ; apres un echec, au plus une connexion toutes les 5 s. Utilisee par
 * le seul thread de l'utilisateur virtuel.
 */
final class VirtualUserLogin {

    private final SessionLogin session;
    private final VirtualUserClients clients;
    private final LongSupplier nanoClock;
    private boolean open;
    /** Iteration de la connexion en cours (option de reconnexion a chaque iteration). */
    private int openedIteration;
    private boolean failed;
    private long failedAtNanos;
    /** Derniere reponse renvoyee vers la page de connexion (voir executeStep). */
    private boolean expiredSignal;

    VirtualUserLogin(SessionLogin session, VirtualUserClients clients) {
        this(session, clients, System::nanoTime);
    }

    VirtualUserLogin(SessionLogin session, VirtualUserClients clients, LongSupplier nanoClock) {
        this.session = session;
        this.clients = clients;
        this.nanoClock = nanoClock;
    }

    SessionLogin session() {
        return session;
    }

    /**
     * Session ouverte pour l'iteration "iteration", avec une connexion au besoin ; message d'echec, ou null. Apres un
     * echec, attend d'abord la fin de la pause avec "sleeper" (millisecondes ; false si l'execution s'arrete).
     */
    String ensure(int iteration, Function<String, String> lookup, LongPredicate sleeper) {
        if (open && session.reloginEachIteration() && iteration != openedIteration) open = false;
        if (open) return null;
        long waitNanos = cooldownLeftNanos();
        if (waitNanos > 0 && !sleeper.test(TimeUnit.NANOSECONDS.toMillis(waitNanos) + 1)) {
            return "Connexion de l'utilisateur virtuel interrompue.";
        }
        String error = connect(iteration, lookup, false);
        return error == null ? null : "Connexion de l'utilisateur virtuel impossible : " + error;
    }

    /** Session expiree : nouvelle connexion, sauf pendant la pause qui suit un echec ; message d'echec, ou null. */
    String renew(int iteration, Function<String, String> lookup) {
        open = false;
        long waitNanos = cooldownLeftNanos();
        if (waitNanos > 0) {
            return "session expirée, reconnexion en pause après un échec (nouvel essai dans "
                    + Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos)) + " s)";
        }
        String error = connect(iteration, lookup, true);
        return error == null ? null : "session expirée, reconnexion impossible : " + error;
    }

    /** La derniere reponse ramenait a la page de connexion. */
    void expired() {
        expiredSignal = true;
    }

    /** Signal d'expiration de la derniere reponse, remis a zero. */
    boolean takeExpired() {
        boolean expired = expiredSignal;
        expiredSignal = false;
        return expired;
    }

    private long cooldownLeftNanos() {
        return failed ? session.retryCooldownNanos() - (nanoClock.getAsLong() - failedAtNanos) : 0;
    }

    /** Connexion ; raison de l'echec, ou null si la session est ouverte. */
    private String connect(int iteration, Function<String, String> lookup, boolean renewal) {
        SessionLogin.Attempt attempt = session.login(clients.notFollowing(), clients.following(), clients.cookies(), lookup);
        if (!attempt.ok()) {
            failed = true;
            failedAtNanos = nanoClock.getAsLong();
            return attempt.error();
        }
        failed = false;
        open = true;
        openedIteration = iteration;
        if (renewal) session.renewed();
        return null;
    }
}
