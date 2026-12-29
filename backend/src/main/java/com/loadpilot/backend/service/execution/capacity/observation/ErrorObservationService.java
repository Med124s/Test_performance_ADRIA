package com.loadpilot.backend.service.execution.capacity.observation;

import com.fasterxml.jackson.databind.JsonNode;
import com.loadpilot.backend.dto.response.ErrorObservationResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.service.execution.FailureKind;
import com.loadpilot.backend.service.execution.capacity.StressWindowStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Observation du critere d'erreurs techniques (P3-ERR), calculee a chaque lecture sur l'historique des fenetres (P2),
 * jamais enregistree : memes fenetres et meme version de reglages, meme resultat. Lecture seule ; rien n'est ecrit, et
 * ni l'execution ni ses verdicts V1 ne sont lus ou modifies.
 */
@Service
@RequiredArgsConstructor
public class ErrorObservationService {

    public static final String LABEL =
            "Observation expérimentale V2 — critère d'erreurs techniques, sans effet sur le statut de l'exécution";

    static final String NOTE_REFERENCE = "Référence non enrichie : fenêtres 2 à 7 seulement (10 à 40 s, 2 req/s). Un écart de "
            + "niveau naturel entre la mesure de référence et la montée peut donc ressembler à une hausse des erreurs.";
    static final String NOTE_PROVISIONAL = "Réglages provisoires, fixés avant la campagne de mesures M0 à M13 et à recalibrer "
            + "sur une cible réelle.";
    static final String NOTE_MEASURES_V1 = "Mesures de version 1 : comptes des fenêtres enregistrés avant les mesures V2 "
            + "complètes (N1, N2, journal de la montée), suffisants pour ce critère.";
    static final String NOTE_GUARANTEE = "Plus de " + ErrorCriterionSettings.MAX_JUDGED_WINDOWS + " fenêtres jugées : la borne "
            + "de la garantie (alpha / T par fenêtre) ne s'applique plus.";

    private final StressWindowStore stressWindowStore;

    /** Observation d'une execution ; 404 si elle n'existe pas (comme l'historique). */
    public ErrorObservationResponse observe(UUID executionId) {
        return observe(stressWindowStore.history(executionId));
    }

    /** Observation calculee sur un historique deja lu. */
    static ErrorObservationResponse observe(StressWindowHistoryResponse history) {
        UUID id = history.executionId();
        if (!history.available()) {
            return empty(id, null, "NOT_AVAILABLE", "Aucun historique des fenêtres : mode manuel ou exécution antérieure à P2.");
        }
        Map<Integer, ErrorWindow> windows = new TreeMap<>();
        boolean measuresVersion1 = false;
        int lastIndex = -1;
        for (StressWindowResponse w : history.windows()) {
            windows.put(w.windowIndex(), window(w));
            measuresVersion1 |= w.measuresVersion() == 1;
            lastIndex = Math.max(lastIndex, w.windowIndex());
        }
        String status = history.status();
        if (lastIndex < ErrorCriterionSettings.LAST_REFERENCE_WINDOW) {
            return empty(id, status, "NOT_AVAILABLE", "Test terminé avant la fin de la mesure de référence (40 s).");
        }

        long errors = 0;
        long operations = 0;
        long responses = 0;
        long successes = 0;
        for (int k = ErrorCriterionSettings.FIRST_REFERENCE_WINDOW; k <= ErrorCriterionSettings.LAST_REFERENCE_WINDOW; k++) {
            ErrorWindow w = windows.get(k);
            if (w == null || w.partial()) {
                return empty(id, status, "INCOMPLETE_HISTORY", "Fenêtre " + k + " de la référence absente ou partielle.");
            }
            errors += w.technicalErrors();
            operations += w.operations();
            responses += w.responses();
            successes += w.successes();
        }
        ErrorObservationResponse.Reference reference = new ErrorObservationResponse.Reference(
                ErrorCriterionSettings.FIRST_REFERENCE_WINDOW, ErrorCriterionSettings.LAST_REFERENCE_WINDOW, errors, operations,
                responses, successes, (errors + 1) / (double) (operations + 2), false);
        if (responses < ErrorCriterionSettings.REFERENCE_MIN_RESPONSES
                || 100 * successes < (long) ErrorCriterionSettings.REFERENCE_MIN_SUCCESS_PERCENT * operations) {
            return new ErrorObservationResponse(id, false, LABEL, "BASELINE_UNUSABLE", "Référence inexploitable : " + responses
                    + " réponse(s) et " + successes + " réussite(s) sur " + operations + " opération(s) (au moins "
                    + ErrorCriterionSettings.REFERENCE_MIN_RESPONSES + " réponses et "
                    + ErrorCriterionSettings.REFERENCE_MIN_SUCCESS_PERCENT + " % de réussites attendus).", status, settings(),
                    reference, List.of(), null, null, 0, true, measuresVersion1, notes(measuresVersion1, true));
        }

        TechnicalErrorCriterion.Result result = TechnicalErrorCriterion.analyze(new TechnicalErrorCriterion.Reference(errors, operations),
                windows, ErrorCriterionSettings.FIRST_JUDGED_WINDOW, lastIndex);
        List<ErrorObservationResponse.Window> rows = new ArrayList<>();
        for (TechnicalErrorCriterion.WindowVerdict v : result.windows()) rows.add(row(v, windows.get(v.index())));
        boolean guarantee = result.judgedWindows() <= ErrorCriterionSettings.MAX_JUDGED_WINDOWS;

        String state;
        String reason;
        if (!history.complete()) {
            state = "INCOMPLETE_HISTORY";
            reason = "Historique incomplet (" + status + ", fenêtres manquantes : " + history.missingWindowIndexes() + ").";
        } else if (unfinished(result.degradation()) || unfinished(result.failure())) {
            state = "TRUNCATED_BY_V1_STOP";
            reason = "Test arrêté pendant une série en cours : la suite n'est pas observable.";
        } else {
            state = "COMPLETE";
            reason = null;
        }
        return new ErrorObservationResponse(id, false, LABEL, state, reason, status, settings(), reference, rows,
                point(result.degradation(), windows), point(result.failure(), windows), result.judgedWindows(), guarantee,
                measuresVersion1, notes(measuresVersion1, guarantee));
    }

    /** Comptes d'une fenetre P2 : operations hors NOT_SENT et INTERRUPTED, erreurs techniques par FailureKind. */
    static ErrorWindow window(StressWindowResponse w) {
        JsonNode byKind = w.failuresByKind();
        long technical = 0;
        for (FailureKind kind : FailureKind.values()) {
            if (kind.technical()) technical += count(byKind, kind);
        }
        long operations = w.operations().resultsCount() - count(byKind, FailureKind.NOT_SENT) - count(byKind, FailureKind.INTERRUPTED);
        return new ErrorWindow(w.windowIndex(), w.startSecond(), w.partial(), operations, technical, w.operations().httpResponsesCount(),
                w.operations().successesCount(), w.operations().throttleReplaysCount(), w.measuresVersion(),
                w.load() == null ? null : w.load().offeredRpsMean());
    }

    private static long count(JsonNode byKind, FailureKind kind) {
        JsonNode value = byKind == null ? null : byKind.get(kind.name() + "_count");
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    private static boolean unfinished(TechnicalErrorCriterion.Series series) {
        return !series.confirmed() && series.unfinishedTrueWindows() > 0;
    }

    private static ErrorObservationResponse.Window row(TechnicalErrorCriterion.WindowVerdict v, ErrorWindow w) {
        return new ErrorObservationResponse.Window(v.index(), w == null ? null : w.startSecond(), w == null ? null : w.offeredRpsMean(),
                w == null ? null : w.operations(), w == null ? null : w.technicalErrors(), v.degradation().name(), v.failure().name(),
                v.notJudged() == null ? null : v.notJudged().name(), v.a1(), v.a2(), v.a3(), v.binomialTail(), v.delta(), v.zScore());
    }

    private static ErrorObservationResponse.Point point(TechnicalErrorCriterion.Series series, Map<Integer, ErrorWindow> windows) {
        if (!series.confirmed()) return new ErrorObservationResponse.Point(false, null, null, null, null, series.unfinishedTrueWindows());
        ErrorWindow onset = windows.get(series.onsetWindow());
        return new ErrorObservationResponse.Point(true, series.onsetWindow(), series.confirmedWindow(), onset.startSecond(),
                onset.offeredRpsMean(), 0);
    }

    private static ErrorObservationResponse empty(UUID id, String historyStatus, String state, String reason) {
        return new ErrorObservationResponse(id, false, LABEL, state, reason, historyStatus, settings(), null, List.of(), null, null, 0,
                true, false, List.of(NOTE_PROVISIONAL));
    }

    private static List<String> notes(boolean measuresVersion1, boolean guarantee) {
        List<String> notes = new ArrayList<>(List.of(NOTE_PROVISIONAL, NOTE_REFERENCE));
        if (measuresVersion1) notes.add(NOTE_MEASURES_V1);
        if (!guarantee) notes.add(NOTE_GUARANTEE);
        return notes;
    }

    static ErrorObservationResponse.Settings settings() {
        return new ErrorObservationResponse.Settings(ErrorCriterionSettings.VERSION, true, ErrorCriterionSettings.SCALE,
                ErrorCriterionSettings.VARIANCE, ErrorCriterionSettings.KAPPA, ErrorCriterionSettings.TAU, ErrorCriterionSettings.ALPHA,
                ErrorCriterionSettings.MAX_JUDGED_WINDOWS, ErrorCriterionSettings.Z_STAR, ErrorCriterionSettings.A2_TEST,
                ErrorCriterionSettings.A2_THRESHOLD.toPlainString(), ErrorCriterionSettings.MIN_OPERATIONS,
                ErrorCriterionSettings.MIN_RISE_POINTS, ErrorCriterionSettings.FAILURE_DIVISOR);
    }
}
