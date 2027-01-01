package com.loadpilot.backend.service.execution.capacity.observation;

import com.fasterxml.jackson.databind.JsonNode;
import com.loadpilot.backend.dto.response.InjectionFidelityResponse;
import com.loadpilot.backend.dto.response.SaturationObservationResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.service.execution.capacity.StressWindowStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Observation du critere de saturation (SAT-OBS), calculee a chaque lecture sur l'historique des fenetres (P2), jamais
 * enregistree. Reprend les fenetres limitees par LoadPilot de P4-QI, calculees sur le meme historique. Lecture seule ; ni
 * l'execution ni ses verdicts V1 ne sont lus ou modifies.
 */
@Service
@RequiredArgsConstructor
public class SaturationObservationService {

    public static final String LABEL = "Observation expérimentale V2 — saturation (le débit traité cesse de suivre la charge "
            + "présentée), sans effet sur le statut de l'exécution";

    static final String NOTE_PROVISIONAL = "Seuils provisoires (version " + SaturationSettings.VERSION + "), à recalibrer sur des "
            + "cibles réelles.";
    static final String NOTE_MEANING = "Débit traité = réponses sans erreur technique par seconde ; charge présentée alignée = "
            + "opérations lancées par seconde, décalées du temps de réponse moyen de la fenêtre. Verdict vrai si, sur les 6 fenêtres "
            + "du bloc, la pente du traité sur la charge est < 0,5 et si l'efficacité de la fenêtre est < 0,9.";
    static final String NOTE_VARIATION = "Variation de charge exigée sur le bloc : 10 req/s au moins, sans le terme de 20 % de la "
            + "moyenne prévu par la conception, qui rendait la saturation non jugeable au-delà d'environ 125 fois la vitesse de montée.";
    static final String NOTE_LIMITED = "Un bloc qui contient une fenêtre limitée par LoadPilot (P4-QI) n'est pas jugé : le "
            + "déficit y vient de LoadPilot, pas de la cible.";
    static final String NOTE_KNEE = "Genou = première fenêtre après la rupture de pente (ajustement en deux segments) : c'est le "
            + "début de l'anomalie. Plateau = médiane du débit traité entre le genou et la confirmation.";
    static final String NOTE_IN_CONFIRMATION = "Saturation en cours de confirmation à l'arrêt du test : genou et plateau observés, "
            + "jamais un point.";
    static final String NOTE_HINTS = "Indices sans effet sur le verdict : file qui se remplit (le rapport requêtes en vol / charge "
            + "présentée, c'est-à-dire le temps passé dans le système, augmente nettement sur le bloc), et part des requêtes "
            + "auxiliaires à confirmer si elle dépasse 5 % et varie de plus de 20 %.";
    static final String NOTE_MEASURES_V1 = "Mesures de version 1 : comptes et détail par seconde suffisants pour ce critère.";

    private final StressWindowStore stressWindowStore;

    /** Observation d'une execution ; 404 si elle n'existe pas. */
    public SaturationObservationResponse observe(UUID executionId) {
        return observe(stressWindowStore.history(executionId));
    }

    static SaturationObservationResponse observe(StressWindowHistoryResponse history) {
        UUID id = history.executionId();
        if (!history.available()) {
            return empty(id, null, "Aucun historique des fenêtres : mode manuel ou exécution antérieure à P2.");
        }
        Map<Integer, SaturationWindow> windows = new HashMap<>();
        Map<Long, Long> launchedBySecond = new HashMap<>();
        boolean measuresVersion1 = false;
        int lastIndex = -1;
        for (StressWindowResponse w : history.windows()) {
            windows.put(w.windowIndex(), window(w));
            launchedBySecond.putAll(launchedBySecond(w.perSecond()));
            measuresVersion1 |= w.measuresVersion() == 1;
            lastIndex = Math.max(lastIndex, w.windowIndex());
        }
        if (lastIndex < SaturationSettings.FIRST_JUDGED_WINDOW) {
            return empty(id, history.status(), "Test terminé avant la première fenêtre jugeable de la saturation (65 s).");
        }
        Map<Integer, InjectionFidelity.Status> injection = new HashMap<>();
        for (InjectionFidelityResponse.Window w : InjectionFidelityService.observe(history).windows()) {
            injection.put(w.index(), InjectionFidelity.Status.valueOf(w.status()));
        }

        SaturationCriterion.Result result = SaturationCriterion.analyze(windows, launchedBySecond, injection, lastIndex);
        List<SaturationObservationResponse.Window> rows = new ArrayList<>();
        for (SaturationCriterion.WindowResult r : result.windows()) rows.add(row(r, windows.get(r.index()), injection.get(r.index())));

        String state;
        String reason;
        if (!history.complete()) {
            state = "INCOMPLETE_HISTORY";
            reason = "Historique incomplet (" + history.status() + ", fenêtres manquantes : " + history.missingWindowIndexes() + ").";
        } else if (result.kind() == SaturationCriterion.Kind.IN_CONFIRMATION) {
            state = "TRUNCATED_BY_V1_STOP";
            reason = "Test arrêté pendant une série de saturation en cours (" + result.series().unfinishedTrueWindows()
                    + " fenêtre(s) vraie(s) sur 3) : la suite n'est pas observable.";
        } else {
            state = "COMPLETE";
            reason = null;
        }
        List<String> notes = new ArrayList<>(List.of(NOTE_PROVISIONAL, NOTE_MEANING, NOTE_VARIATION, NOTE_LIMITED, NOTE_KNEE));
        if (result.kind() == SaturationCriterion.Kind.IN_CONFIRMATION) notes.add(NOTE_IN_CONFIRMATION);
        notes.add(NOTE_HINTS);
        if (measuresVersion1) notes.add(NOTE_MEASURES_V1);
        return new SaturationObservationResponse(id, false, LABEL, state, reason, history.status(), settings(),
                result(result, windows, launchedBySecond), result.judgedWindows(), measuresVersion1, rows, notes);
    }

    /** Comptes d'une fenetre P2 : operations et erreurs techniques comme P3-ERR ; requetes en vol et auxiliaires. */
    static SaturationWindow window(StressWindowResponse w) {
        ErrorWindow counts = ErrorObservationService.window(w);
        return new SaturationWindow(w.windowIndex(), w.startSecond(), w.durationMs(), w.partial(), counts.operations(),
                counts.technicalErrors(), w.operations().launchedCount(), w.auxiliary() == null ? 0 : w.auxiliary().launchedCount(),
                w.latency() == null ? null : w.latency().avgResponseMs(), w.load() == null ? null : w.load().inFlightLast());
    }

    /** Operations lancees par seconde de test, lues dans le detail par seconde (second, launched_count). */
    static Map<Long, Long> launchedBySecond(JsonNode perSecond) {
        Map<Long, Long> launched = new HashMap<>();
        if (perSecond == null || !perSecond.isArray()) return launched;
        for (JsonNode s : perSecond) {
            JsonNode second = s.get("second");
            JsonNode count = s.get("launched_count");
            if (second != null && !second.isNull() && count != null && !count.isNull()) launched.put(second.asLong(), count.asLong());
        }
        return launched;
    }

    private static SaturationObservationResponse.Result result(SaturationCriterion.Result r, Map<Integer, SaturationWindow> windows,
            Map<Long, Long> launchedBySecond) {
        SaturationCriterion.Knee k = r.knee();
        SaturationWindow kw = k == null ? null : windows.get(k.kneeWindow());
        return new SaturationObservationResponse.Result(r.kind().name(), r.series().confirmed() ? r.series().onsetWindow() : null,
                r.series().confirmedWindow(), r.series().unfinishedTrueWindows(), k == null ? null : k.hingeWindow(),
                k == null ? null : k.kneeWindow(), kw == null ? null : kw.startSecond(),
                kw == null ? null : SaturationCriterion.alignedPresentedRps(kw, launchedBySecond), kw == null ? null : kw.launchedPerSecond(),
                k == null ? null : k.slopeBefore(), k == null ? null : k.slopeAfter(), k == null ? null : k.plateauTreatedRps(),
                k == null ? null : k.plateauTo(), k == null ? null : k.points());
    }

    private static SaturationObservationResponse.Window row(SaturationCriterion.WindowResult r, SaturationWindow w,
            InjectionFidelity.Status injection) {
        return new SaturationObservationResponse.Window(r.index(), w == null ? null : w.startSecond(), w != null, w != null && w.partial(),
                w == null ? null : w.operations(), w == null ? null : w.technicalErrors(), w == null ? null : w.launchedPerSecond(),
                r.alignedPresentedRps(), r.treatedRps(), r.efficiency(), w == null ? null : w.avgResponseMs(), r.slope(), r.slopeStdError(),
                r.loadVariationRps(), r.status().name(), r.reason() == null ? null : r.reason().name(),
                injection == null ? null : injection.name(), w == null ? null : w.inFlightLast(), r.occupancySlope(), r.queueGrowing(),
                r.auxiliaryShare(), r.auxiliaryToConfirm());
    }

    private static SaturationObservationResponse empty(UUID id, String historyStatus, String reason) {
        return new SaturationObservationResponse(id, false, LABEL, "NOT_AVAILABLE", reason, historyStatus, settings(), null, 0, false,
                List.of(), List.of(NOTE_PROVISIONAL));
    }

    static SaturationObservationResponse.Settings settings() {
        return new SaturationObservationResponse.Settings(SaturationSettings.VERSION, true, SaturationSettings.FIRST_JUDGED_WINDOW,
                SaturationSettings.BLOCK_WINDOWS, SaturationSettings.MAX_SLOPE, SaturationSettings.MAX_EFFICIENCY,
                SaturationSettings.MIN_RESULTS, SaturationSettings.MIN_LOAD_VARIATION_RPS, SaturationSettings.QUEUE_STD_ERRORS,
                SaturationSettings.AUXILIARY_SHARE_FLOOR, SaturationSettings.AUXILIARY_VARIATION_RATIO, InjectionFidelitySettings.VERSION);
    }
}
