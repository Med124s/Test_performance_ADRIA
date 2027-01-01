package com.loadpilot.backend.service.execution.capacity.observation;

import com.fasterxml.jackson.databind.JsonNode;
import com.loadpilot.backend.dto.response.ErrorObservationResponse;
import com.loadpilot.backend.dto.response.InjectionFidelityResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.dto.response.SustainableCapacityResponse;
import com.loadpilot.backend.service.execution.FailureKind;
import com.loadpilot.backend.service.execution.capacity.StressWindowStore;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Status;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Observation de la capacite maximale soutenable (CAP-OBS), calculee a chaque lecture sur l'historique des fenetres (P2),
 * jamais enregistree. Reprend les statuts de P3-ERR, de P4-QI et de la saturation (SAT-OBS), calcules sur le meme
 * historique (P4-QI une seule fois, pour la saturation et la capacite), et y ajoute la latence severe et les refus avec les
 * seuils de la V1 recalcules sur P2. Lecture seule ; les verdicts V1 ne sont jamais lus.
 */
@Service
@RequiredArgsConstructor
public class SustainableCapacityService {

    public static final String LABEL = "Observation expérimentale V2 — capacité maximale soutenable (opérations lancées par "
            + "seconde avant le premier point confirmé), sans effet sur le statut de l'exécution";

    static final String NOTE_PROVISIONAL = "Seuils provisoires (version " + SustainableCapacitySettings.VERSION + "), à reprendre "
            + "avec les détecteurs complets de P3b.";
    static final String NOTE_MEANING = "Valeur = opérations lancées par seconde de la dernière fenêtre stable avant le début de "
            + "la première anomalie confirmée (erreurs techniques, latence sévère, refus ou saturation). Une fenêtre stable a tous "
            + "ses critères faux, sans donnée manquante, et une injection normale (P4-QI).";
    static final String NOTE_SATURATION = "Saturation : le début de l'anomalie est le genou (première fenêtre après la rupture "
            + "de pente). Une saturation non applicable (avant la fenêtre 13, bloc limité par LoadPilot, charge qui varie trop peu) "
            + "ne rend pas la fenêtre instable ; des données manquantes, si.";
    static final String NOTE_SATURATION_FALLBACK = "Saturation confirmée sans genou calculable (trop peu de fenêtres utilisables) : "
            + "son début est pris à la première fenêtre vraie de la série.";
    static final String NOTE_LOWER_BOUND = "Aucun point confirmé : la valeur est une borne basse (la cible a tenu au moins ce "
            + "niveau), pas une capacité.";
    static final String NOTE_NOT_CONCLUDED = "Non conclu : une anomalie était en cours de confirmation à l'arrêt du test. La valeur "
            + "est le dernier niveau stable, ni une capacité ni une borne basse.";
    static final String NOTE_ATTEMPTS = "La fenêtre du début est limitée par LoadPilot : l'encadrement est donné en tentatives "
            + "vers la cible (requêtes auxiliaires comprises), la charge métier lancée y étant inférieure à la charge prévue.";
    static final String NOTE_MISSING = "Non pris en compte dans cette version : dégradation fine de la latence, référence "
            + "enrichie, effondrement du débit (prévus en P3b).";
    static final String NOTE_MEASURES_V1 = "Mesures de version 1 : comptes suffisants pour cette observation.";

    private final StressWindowStore stressWindowStore;

    /** Observation d'une execution ; 404 si elle n'existe pas. */
    public SustainableCapacityResponse observe(UUID executionId) {
        return observe(stressWindowStore.history(executionId));
    }

    static SustainableCapacityResponse observe(StressWindowHistoryResponse history) {
        ErrorObservationResponse errors = ErrorObservationService.observe(history);
        UUID id = history.executionId();
        if (errors.reference() == null || "BASELINE_UNUSABLE".equals(errors.state())) {
            return new SustainableCapacityResponse(id, false, LABEL, errors.state(), errors.stateReason(), errors.historyStatus(), settings(),
                    null, List.of(), List.of(), List.of(), null, false, List.of(), List.of(NOTE_PROVISIONAL));
        }
        InjectionFidelityResponse injection = InjectionFidelityService.observe(history);

        Map<Integer, CapacityWindow> windows = new TreeMap<>();
        boolean measuresVersion1 = false;
        int lastIndex = -1;
        for (StressWindowResponse w : history.windows()) {
            windows.put(w.windowIndex(), window(w));
            measuresVersion1 |= w.measuresVersion() == 1;
            lastIndex = Math.max(lastIndex, w.windowIndex());
        }
        Map<Integer, Status> degradation = new HashMap<>();
        Map<Integer, Status> failure = new HashMap<>();
        for (ErrorObservationResponse.Window w : errors.windows()) {
            degradation.put(w.index(), Status.valueOf(w.degradation()));
            failure.put(w.index(), Status.valueOf(w.failure()));
        }
        Map<Integer, InjectionFidelity.Status> fidelity = new HashMap<>();
        for (InjectionFidelityResponse.Window w : injection.windows()) fidelity.put(w.index(), InjectionFidelity.Status.valueOf(w.status()));
        Long referenceP95 = referenceP95(windows);
        SaturationCriterion.Result saturation = saturation(history, fidelity, lastIndex);
        Map<Integer, SaturationCriterion.Status> saturationStatus = new HashMap<>();
        for (SaturationCriterion.WindowResult w : saturation.windows()) saturationStatus.put(w.index(), w.status());
        SustainableCapacity.SaturationSeries saturationSeries = SustainableCapacity.SaturationSeries.of(saturation);

        SustainableCapacity.Result result = SustainableCapacity.analyze(windows, degradation, failure, saturationStatus, saturationSeries,
                fidelity, referenceP95, SustainableCapacitySettings.FIRST_JUDGED_WINDOW, lastIndex);

        List<SustainableCapacityResponse.Criterion> criteria = new ArrayList<>();
        for (SustainableCapacity.CriterionSeries s : result.criteria()) {
            criteria.add(new SustainableCapacityResponse.Criterion(s.criterion().name(), s.confirmed(), s.onsetWindow(), s.confirmedWindow(),
                    s.unfinishedTrueWindows(), s.onsetFromFirstTrueWindow()));
        }
        List<SustainableCapacityResponse.Window> rows = new ArrayList<>();
        for (SustainableCapacity.WindowResult r : result.windows()) rows.add(row(r, windows.get(r.index())));

        String state;
        String reason;
        if (!history.complete()) {
            state = "INCOMPLETE_HISTORY";
            reason = "Historique incomplet (" + history.status() + ", fenêtres manquantes : " + history.missingWindowIndexes() + ").";
        } else if (result.truncated()) {
            state = "TRUNCATED_BY_V1_STOP";
            reason = "Aucun point confirmé et test arrêté pendant une série en cours : la suite n'est pas observable.";
        } else {
            state = "COMPLETE";
            reason = null;
        }
        List<String> notes = new ArrayList<>(List.of(NOTE_PROVISIONAL, NOTE_MEANING, NOTE_SATURATION));
        if (saturationSeries.onsetFromFirstTrueWindow()) notes.add(NOTE_SATURATION_FALLBACK);
        if (result.kind() == SustainableCapacity.Kind.LOWER_BOUND) notes.add(NOTE_LOWER_BOUND);
        if (result.kind() == SustainableCapacity.Kind.NOT_CONCLUDED) notes.add(NOTE_NOT_CONCLUDED);
        if (result.onsetLimitedByLoadPilot() && result.kind() == SustainableCapacity.Kind.SUSTAINABLE_CAPACITY) notes.add(NOTE_ATTEMPTS);
        notes.add(NOTE_MISSING);
        if (measuresVersion1) notes.add(NOTE_MEASURES_V1);
        return new SustainableCapacityResponse(id, false, LABEL, state, reason, history.status(), settings(), result(result, windows), criteria,
                result.stableWindows(), result.excludedByInjection(), referenceP95, measuresVersion1, rows, notes);
    }

    /** Saturation (SAT-OBS) sur le meme historique, avec les statuts P4-QI deja calcules. */
    static SaturationCriterion.Result saturation(StressWindowHistoryResponse history, Map<Integer, InjectionFidelity.Status> fidelity,
            int lastIndex) {
        Map<Integer, SaturationWindow> windows = new HashMap<>();
        Map<Long, Long> launchedBySecond = new HashMap<>();
        for (StressWindowResponse w : history.windows()) {
            windows.put(w.windowIndex(), SaturationObservationService.window(w));
            launchedBySecond.putAll(SaturationObservationService.launchedBySecond(w.perSecond()));
        }
        return SaturationCriterion.analyze(windows, launchedBySecond, fidelity, lastIndex);
    }

    /** Comptes d'une fenetre P2 : operations hors NOT_SENT et INTERRUPTED ; refus 429, 502 a 504, delais et connexions refusees. */
    static CapacityWindow window(StressWindowResponse w) {
        JsonNode byKind = w.failuresByKind();
        long operations = w.operations().resultsCount() - count(byKind, FailureKind.NOT_SENT) - count(byKind, FailureKind.INTERRUPTED);
        long refusals = count(byKind, FailureKind.RATE_LIMITED) + count(byKind, FailureKind.UNAVAILABLE) + count(byKind, FailureKind.TIMEOUT)
                + count(byKind, FailureKind.CONNECTION_REFUSED);
        StressWindowResponse.Latency latency = w.latency();
        return new CapacityWindow(w.windowIndex(), w.startSecond(), w.durationMs(), w.partial(), w.operations().launchedCount(),
                w.auxiliary() == null ? 0 : w.auxiliary().launchedCount(), w.load() == null ? null : w.load().offeredRpsMean(), operations,
                refusals, latency == null ? null : latency.p95Ms(), latency == null ? 0 : latency.latencySamples());
    }

    /** Plus haut P95 des fenetres 2 a 7, null s'il n'y en a aucun. */
    static Long referenceP95(Map<Integer, CapacityWindow> windows) {
        Long reference = null;
        for (int k = SustainableCapacitySettings.FIRST_REFERENCE_WINDOW; k <= SustainableCapacitySettings.LAST_REFERENCE_WINDOW; k++) {
            CapacityWindow w = windows.get(k);
            if (w != null && w.latencyP95Ms() != null) reference = reference == null ? w.latencyP95Ms() : Math.max(reference, w.latencyP95Ms());
        }
        return reference;
    }

    private static long count(JsonNode byKind, FailureKind kind) {
        JsonNode value = byKind == null ? null : byKind.get(kind.name() + "_count");
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    private static SustainableCapacityResponse.Result result(SustainableCapacity.Result r, Map<Integer, CapacityWindow> windows) {
        CapacityWindow w = r.window() == null ? null : windows.get(r.window());
        CapacityWindow onset = r.onsetWindow() == null ? null : windows.get(r.onsetWindow());
        return new SustainableCapacityResponse.Result(r.kind().name(), r.window(), w == null ? null : w.startSecond(), r.capacity(),
                w == null ? null : w.offeredRpsMean(), w == null ? null : w.attemptsPerSecond(), r.onsetWindow(),
                onset == null ? null : onset.startSecond(), onset == null ? null : onset.offeredRpsMean(),
                r.onsetCriteria().stream().map(Enum::name).toList(), r.onsetLimitedByLoadPilot(), r.lowerBound(), r.upperBound(),
                r.boundUnit() == null ? null : r.boundUnit().name());
    }

    private static SustainableCapacityResponse.Window row(SustainableCapacity.WindowResult r, CapacityWindow w) {
        return new SustainableCapacityResponse.Window(r.index(), w == null ? null : w.startSecond(), w != null,
                w == null ? null : w.offeredRpsMean(), w == null ? null : w.launched(), w == null ? null : w.launchedPerSecond(),
                w == null ? null : w.attemptsPerSecond(), w == null ? null : w.operations(), w == null ? null : w.refusals(),
                w == null ? null : w.latencyP95Ms(), w == null ? null : w.latencySamples(), r.errorsDegradation().name(),
                r.errorsFailure().name(), r.severeLatency().name(), r.refusals().name(), r.saturation().name(),
                r.injection() == null ? null : r.injection().name(), r.stable());
    }

    static SustainableCapacityResponse.Settings settings() {
        return new SustainableCapacityResponse.Settings(SustainableCapacitySettings.VERSION, true, SustainableCapacitySettings.LATENCY_FACTOR,
                SustainableCapacitySettings.LATENCY_MARGIN_MS, SustainableCapacitySettings.MIN_LATENCY_SAMPLES,
                SustainableCapacitySettings.REFUSAL_DIVISOR, SustainableCapacitySettings.MIN_OPERATIONS, ErrorCriterionSettings.VERSION,
                InjectionFidelitySettings.VERSION, SaturationSettings.VERSION);
    }
}
