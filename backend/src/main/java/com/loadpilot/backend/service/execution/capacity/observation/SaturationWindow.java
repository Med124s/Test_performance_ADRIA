package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Comptes d'une fenetre de 5 s de l'historique P2 utilises par le critere de saturation. Aucun champ de la V1.
 *
 * @param operations        resultats hors NOT_SENT et INTERRUPTED
 * @param technicalErrors   resultats en erreur technique (FailureKind.technical)
 * @param launched          operations metier lancees (creneau pris)
 * @param auxiliaryLaunched requetes auxiliaires lancees
 * @param avgResponseMs     temps de reponse moyen exact des reponses de la fenetre (decalage de l'alignement) ; null sans reponse
 * @param inFlightLast      requetes en vol a la fin de la fenetre ; null si indisponible
 */
public record SaturationWindow(int index, long startSecond, long durationMs, boolean partial, long operations, long technicalErrors,
        long launched, long auxiliaryLaunched, Long avgResponseMs, Long inFlightLast) {

    /** Debit traite : reponses sans erreur technique par seconde. */
    double treatedPerSecond() {
        return durationMs <= 0 ? 0 : (operations - technicalErrors) * 1000.0 / durationMs;
    }

    double launchedPerSecond() {
        return durationMs <= 0 ? 0 : launched * 1000.0 / durationMs;
    }

    /** Part des requetes auxiliaires dans les tentatives lancees ; null sans tentative. */
    Double auxiliaryShare() {
        long attempts = launched + auxiliaryLaunched;
        return attempts == 0 ? null : auxiliaryLaunched / (double) attempts;
    }
}
