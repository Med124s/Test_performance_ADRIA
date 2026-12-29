package com.loadpilot.backend.service.execution.capacity.observation;

/**
 * Comptes d'une fenetre de 5 s de l'historique P2, seuls utilises par le critere d'erreurs. Aucun champ de la V1 :
 * l'analyse ne voit jamais ses verdicts (POINT_DE_RUPTURE_V2.md, P3.1).
 *
 * @param operations      resultats de la fenetre hors NOT_SENT et INTERRUPTED (une operation compte une fois, par son
 *                        resultat final ; en mode stress, aucun rejeu apres un 429)
 * @param technicalErrors resultats en erreur technique parmi ces operations (FailureKind.technical())
 * @param responses       reponses HTTP obtenues (tous codes)
 * @param successes       resultats reussis
 * @param throttleReplays rejeux lances apres un 429 respecte : toujours 0 en mode stress, sinon la fenetre n'est pas jugee
 * @param offeredRpsMean  debit offert moyen (consigne) de la fenetre, pour situer un point ; null s'il n'a pas ete note
 */
public record ErrorWindow(int index, long startSecond, boolean partial, long operations, long technicalErrors, long responses,
        long successes, long throttleReplays, int measuresVersion, Double offeredRpsMean) {
}
