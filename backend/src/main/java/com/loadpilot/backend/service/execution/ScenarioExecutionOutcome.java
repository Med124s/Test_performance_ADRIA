package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.enums.ExecutionStatus;
import java.util.List;

/** Resultat du moteur : statut (SUCCESS ou FAILED), resultats restant a enregistrer, totaux et compteurs CSRF (null sans protection). */
public record ScenarioExecutionOutcome(
        List<StepOutcome> stepOutcomes,
        ExecutionStatus finalStatus,
        String errorMessage,
        ResultSummary summary,
        CsrfProtection.Counters csrf
) {
    public ScenarioExecutionOutcome(List<StepOutcome> stepOutcomes, ExecutionStatus finalStatus, String errorMessage, ResultSummary summary) {
        this(stepOutcomes, finalStatus, errorMessage, summary, null);
    }

    /** Totaux calcules sur la liste des resultats. */
    public ScenarioExecutionOutcome(List<StepOutcome> stepOutcomes, ExecutionStatus finalStatus, String errorMessage) {
        this(stepOutcomes, finalStatus, errorMessage, ResultSummary.of(stepOutcomes));
    }
}
