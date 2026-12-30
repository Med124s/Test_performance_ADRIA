package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Comptes d'une fenetre de 5 s de l'historique P2, seuls utilises par l'indicateur de fidelite d'injection. Aucun champ
 * de la V1 (POINT_DE_RUPTURE_V2.md, P3.1). Les valeurs nulles sont des mesures indisponibles.
 *
 * @param launched          operations metier lancees (creneau pris), hors rejeux apres un 429 et nouveaux essais
 * @param offeredRpsMean    debit offert moyen (consigne) sur les secondes ou il a ete note
 * @param loadLevelsNoted   secondes de la fenetre ou la consigne a ete notee
 * @param notSent           operations lancees mais arretees avant l'envoi (connexion, jeton CSRF, variable manquante)
 * @param auxiliaryLaunched requetes auxiliaires lancees (connexions, jetons), non pilotees par la cadence en mode stress
 * @param latencyP95Ms      P95 des reponses de la fenetre (sert au seuil du retard de reveil pour la reference)
 */
public record InjectionWindow(int index, long startSecond, long durationMs, boolean partial, long launched, Double offeredRpsMean,
        int loadLevelsNoted, long notSent, long auxiliaryLaunched, Boolean poolBehind, Integer activeVirtualUsersLast,
        long lateTakes, Long wakeLagP95Us, Double injectorCpuMaxPct, Double gcPctMax, Long latencyP95Ms, int measuresVersion) {
}
