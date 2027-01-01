package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Comptes d'une fenetre de 5 s de l'historique P2 utilises par la capacite soutenable observee. Aucun champ de la V1.
 *
 * @param launched          operations metier lancees (creneau pris)
 * @param auxiliaryLaunched requetes auxiliaires lancees (connexions, jetons) : comptees dans les tentatives vers la cible
 * @param operations        resultats hors NOT_SENT et INTERRUPTED
 * @param refusals          resultats RATE_LIMITED, UNAVAILABLE, TIMEOUT ou CONNECTION_REFUSED
 * @param latencyP95Ms      P95 des reponses de la fenetre (mesure P1, a 5 % pres) ; null sans reponse
 * @param latencySamples    reponses sur lesquelles repose ce P95
 */
public record CapacityWindow(int index, long startSecond, long durationMs, boolean partial, long launched, long auxiliaryLaunched,
        Double offeredRpsMean, long operations, long refusals, Long latencyP95Ms, long latencySamples) {

    /** Operations lancees par seconde (charge presentee), sur la duree reelle de la fenetre. */
    double launchedPerSecond() {
        return durationMs <= 0 ? 0 : launched * 1000.0 / durationMs;
    }

    /** Tentatives vers la cible par seconde, au plus : operations lancees et requetes auxiliaires. */
    double attemptsPerSecond() {
        return durationMs <= 0 ? 0 : (launched + auxiliaryLaunched) * 1000.0 / durationMs;
    }
}
