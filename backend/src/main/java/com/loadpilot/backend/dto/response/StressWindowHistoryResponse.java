package com.loadpilot.backend.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Historique des fenetres d'un test de stress (P2). available = false : pas d'historique (mode manuel, execution
 * anterieure a P2), liste vide. status : RECORDING (test en cours), COMPLETE, INCOMPLETE, ou INTERRUPTED (enregistrement
 * jamais termine : redemarrage du serveur pendant le test). complete : COMPLETE, aucune perte, aucune fenetre manquante
 * dans la suite 0..n-1, et autant de fenetres lues que d'ecrites.
 */
public record StressWindowHistoryResponse(
        UUID executionId,
        boolean available,
        String status,
        boolean complete,
        Long windowsWritten,
        Long windowsLost,
        List<Integer> missingWindowIndexes,
        List<StressWindowResponse> windows
) {
}
