package com.loadpilot.backend.service.execution.capacity.observation;

import com.fasterxml.jackson.databind.JsonNode;
import com.loadpilot.backend.dto.response.InjectionFidelityResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.service.execution.FailureKind;
import com.loadpilot.backend.service.execution.capacity.StressWindowStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Observation de la fidelite d'injection (P4-QI), calculee a chaque lecture sur l'historique des fenetres (P2), jamais
 * enregistree. Lecture seule ; ni l'execution ni ses verdicts V1 ne sont lus ou modifies.
 */
@Service
@RequiredArgsConstructor
public class InjectionFidelityService {

    public static final String LABEL = "Observation expérimentale V2 — fidélité d'injection de LoadPilot (opérations lancées / "
            + "débit offert planifié), sans effet sur le statut de l'exécution";

    static final String NOTE_PROVISIONAL = "Seuils provisoires (version " + InjectionFidelitySettings.VERSION + "), à recalibrer.";
    static final String NOTE_MEANING = "Une fenêtre « limitée par LoadPilot » dit que LoadPilot n'a pas lancé la charge prévue : "
            + "le déficit vient de lui (utilisateurs virtuels occupés, retards de départ, requêtes auxiliaires), pas de la cible.";
    static final String NOTE_LAUNCHED = "Qi compte les opérations lancées (créneau pris) : un lancement n'est pas un envoi réseau "
            + "prouvé ; les opérations arrêtées avant l'envoi (NOT_SENT) sont données à côté. Les requêtes auxiliaires ne sont pas "
            + "pilotées par la cadence et n'entrent pas dans Qi.";
    static final String NOTE_TRANSITION = "Fenêtre 8 : transition entre la référence et la montée ; des créneaux y sont encore "
            + "réservés à l'espacement de la référence, d'où un Qi parfois un peu bas.";
    static final String NOTE_MEASURES_V1 = "Mesures de version 1 : comptes suffisants pour cet indicateur.";

    private final StressWindowStore stressWindowStore;

    /** Observation d'une execution ; 404 si elle n'existe pas. */
    public InjectionFidelityResponse observe(UUID executionId) {
        return observe(stressWindowStore.history(executionId));
    }

    static InjectionFidelityResponse observe(StressWindowHistoryResponse history) {
        if (!history.available()) {
            return new InjectionFidelityResponse(history.executionId(), false, LABEL, "NOT_AVAILABLE",
                    "Aucun historique des fenêtres : mode manuel ou exécution antérieure à P2.", null, settings(), null, null,
                    InjectionFidelity.wakeLagThresholdUs(null), false, List.of(), List.of(NOTE_PROVISIONAL));
        }
        List<InjectionWindow> windows = new ArrayList<>();
        boolean measuresVersion1 = false;
        for (StressWindowResponse w : history.windows()) {
            windows.add(window(w));
            measuresVersion1 |= w.measuresVersion() == 1;
        }
        windows.sort(Comparator.comparingInt(InjectionWindow::index));
        InjectionFidelity.Result result = InjectionFidelity.analyze(windows);

        List<InjectionFidelityResponse.Window> rows = new ArrayList<>();
        for (int i = 0; i < windows.size(); i++) rows.add(row(windows.get(i), result.windows().get(i)));
        InjectionFidelity.Summary s = result.summary();
        InjectionFidelityResponse.Summary summary = new InjectionFidelityResponse.Summary(s.judgedWindows(), s.overallQi(), s.minQi(),
                s.minQiWindow(), s.limitedWindows(), s.firstLimitedWindow(), s.catchUpWindows());

        boolean complete = history.complete();
        List<String> notes = new ArrayList<>(List.of(NOTE_PROVISIONAL, NOTE_MEANING, NOTE_LAUNCHED, NOTE_TRANSITION));
        if (measuresVersion1) notes.add(NOTE_MEASURES_V1);
        return new InjectionFidelityResponse(history.executionId(), false, LABEL, complete ? "COMPLETE" : "INCOMPLETE_HISTORY",
                complete ? null : "Historique incomplet (" + history.status() + ", fenêtres manquantes : " + history.missingWindowIndexes() + ").",
                history.status(), settings(), summary, result.referenceP95Ms(), result.wakeLagThresholdUs(), measuresVersion1, rows, notes);
    }

    /** Comptes d'une fenetre P2 ; mesures annexes absentes = indisponibles. */
    static InjectionWindow window(StressWindowResponse w) {
        StressWindowResponse.Load load = w.load();
        StressWindowResponse.Pace pace = w.pace();
        StressWindowResponse.Injector injector = w.injector();
        return new InjectionWindow(w.windowIndex(), w.startSecond(), w.durationMs(), w.partial(), w.operations().launchedCount(),
                load == null ? null : load.offeredRpsMean(), load == null ? 0 : load.loadLevelsNoted(), notSent(w.failuresByKind()),
                w.auxiliary() == null ? 0 : w.auxiliary().launchedCount(), load == null ? null : load.poolBehind(),
                load == null ? null : load.activeVirtualUsersLast(), pace == null ? 0 : pace.lateTakesCount(),
                pace == null ? null : pace.wakeLagP95Us(), injector == null ? null : injector.cpuMaxPct(),
                injector == null ? null : injector.gcPctMax(), w.latency() == null ? null : w.latency().p95Ms(), w.measuresVersion());
    }

    private static long notSent(JsonNode byKind) {
        JsonNode value = byKind == null ? null : byKind.get(FailureKind.NOT_SENT.name() + "_count");
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    private static InjectionFidelityResponse.Window row(InjectionWindow w, InjectionFidelity.WindowResult r) {
        InjectionFidelity.Hints h = r.hints();
        return new InjectionFidelityResponse.Window(w.index(), w.startSecond(), w.partial(), w.offeredRpsMean(), w.loadLevelsNoted(),
                r.expected(), r.launched(), r.qi(), r.status().name(), r.notJudged() == null ? null : r.notJudged().name(), r.transition(),
                h.poolBehind(), h.lateTakes(), h.wakeLagP95Us(), h.wakeLagHigh(), h.injectorCpuMaxPct(), h.injectorCpuHigh(), h.gcPctMax(),
                h.gcHigh(), h.auxiliaryLaunched(), h.notSent(), h.activeVirtualUsersLast());
    }

    static InjectionFidelityResponse.Settings settings() {
        return new InjectionFidelityResponse.Settings(InjectionFidelitySettings.VERSION, true, InjectionFidelitySettings.LIMITED_RATIO,
                InjectionFidelitySettings.CATCH_UP_RATIO, InjectionFidelitySettings.TOLERANCE_OPERATIONS,
                InjectionFidelitySettings.MIN_EXPECTED_OPERATIONS, InjectionFidelitySettings.TRANSITION_WINDOW,
                InjectionFidelitySettings.WAKE_LAG_FLOOR_MS, InjectionFidelitySettings.WAKE_LAG_REFERENCE_PERCENT,
                InjectionFidelitySettings.INJECTOR_CPU_PERCENT, InjectionFidelitySettings.GC_PERCENT);
    }
}
