package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.StressResultResponse;
import com.loadpilot.backend.enums.StressOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Lecture d'un resultat de stress : synthese, precision et alerte, P95 rapporte a la baseline, debit en % de l'offert. */
class StressSynthesisTest {

    private static StressResultResponse rupture(List<String> criteria, double offered, int ramp, Long p95, Long baseline, double throughput,
            Double windowOffered, double refusals) {
        return new StressResultResponse(StressOutcome.BREAKPOINT, null, "detail", 30, offered + 20, criteria, 120, 135, 22, offered,
                throughput, p95, baseline, refusals, ramp, windowOffered);
    }

    private static StressResultResponse other(StressOutcome outcome, String limit) {
        return new StressResultResponse(outcome, limit, "detail", 15, 500.0, List.of(), null, null, null, null, null, null, null, null, 40, null);
    }

    private static String plain(String text) {
        return text.replaceAll("[\\u00A0\\u202F]", " ");
    }

    @Test
    void breakpoint_onResponseTime_summaryWithPrecisionAndMultiplier() {
        StressResultResponse r = rupture(List.of("RESPONSE_TIME"), 63, 1, 820L, 265L, 60, 65.0, 0.4);

        assertThat(plain(r.summary())).isEqualTo("L'application tient jusqu'à environ 63 req/s (± 5 req/s) avec 22 utilisateurs virtuels. "
                + "Au-delà, les temps de réponse sont multipliés par 3,1 (P95 820 ms contre 265 ms à la mesure de référence).");
        assertThat(r.p95Ratio()).isCloseTo(3.094, org.assertj.core.data.Offset.offset(0.001));
        assertThat(r.throughputPercent()).isCloseTo(92.3, org.assertj.core.data.Offset.offset(0.1));
        assertThat(r.precisionRps()).isEqualTo(5);
        assertThat(r.precisionWarning()).isNull();
    }

    @Test
    void breakpoint_onRefusalsAndThroughput_allCriteriaInTheSummary() {
        StressResultResponse r = rupture(List.of("REFUSALS", "THROUGHPUT"), 120, 2, 300L, 250L, 52, 66.5, 7.5);

        assertThat(plain(r.summary())).endsWith("Au-delà, 7,5 % des requêtes sont refusées (délais dépassés, connexions refusées, 429, "
                + "502/503/504) ; elle ne traite plus que 52 req/s, soit 78,2 % du débit offert.");
    }

    @Test
    void previousExecutions_withoutWindowOfferedRate_noPercentage() {
        StressResultResponse r = rupture(List.of("THROUGHPUT"), 120, 1, 300L, 250L, 52, null, 0);

        assertThat(r.throughputPercent()).isNull();
        assertThat(plain(r.summary())).endsWith("Au-delà, le débit obtenu (52 req/s) reste sous le débit offert.");
    }

    @Test
    void veryFastBaseline_largeMultiplier_andZeroBaseline_noMultiplier() {
        assertThat(rupture(List.of("RESPONSE_TIME"), 63, 1, 250L, 2L, 60, 65.0, 0).p95Ratio()).isEqualTo(125.0);
        StressResultResponse zero = rupture(List.of("RESPONSE_TIME"), 63, 1, 250L, 0L, 60, 65.0, 0);
        assertThat(zero.p95Ratio()).isNull();
        assertThat(plain(zero.summary())).endsWith("Au-delà, le P95 monte à 250 ms.");
    }

    @Test
    void precisionWarning_suggestsASlowerRamp_orTheMinimum_orAnOrderOfMagnitude() {
        // ± 200 pour 482 req/s : au-dela de 20 % ; 482 x 20 % / 5 s = 19 req/s par seconde au plus.
        assertThat(plain(rupture(List.of("RESPONSE_TIME"), 482, 40, 900L, 100L, 470, 560.0, 0).precisionWarning()))
                .isEqualTo("Précision faible : ± 200 req/s pour une rupture vers 482 req/s (montée de +40 req/s par seconde). "
                        + "Relancez avec une vitesse de montée de +19 req/s par seconde ou moins pour la situer à ± 20 % près.");
        // ± 25 pour 23 req/s : la vitesse conseillee tombe a la minimale.
        assertThat(rupture(List.of("RESPONSE_TIME"), 23, 5, 900L, 100L, 20, 30.0, 0).precisionWarning())
                .endsWith("Relancez à la vitesse minimale (+1 req/s par seconde) pour situer la rupture plus finement.");
        // Deja a la vitesse minimale : ordre de grandeur.
        assertThat(rupture(List.of("RESPONSE_TIME"), 12, 1, 900L, 100L, 10, 14.0, 0).precisionWarning())
                .endsWith("même à la vitesse de montée minimale (+1 req/s par seconde) : rupture à faible charge, à présenter comme un ordre de grandeur.");
        // ± 5 pour 25 req/s : exactement 20 %, suffisant.
        assertThat(rupture(List.of("RESPONSE_TIME"), 25, 1, 900L, 100L, 20, 27.0, 0).precisionWarning()).isNull();
    }

    @Test
    void otherOutcomes_lowerBound_notMeasurable_inconclusive_interrupted() {
        assertThat(plain(other(StressOutcome.NO_BREAKPOINT, "TARGET_RPS").summary())).isEqualTo("Capacité d'au moins 500 req/s avec 15 utilisateurs "
                + "virtuels : aucune rupture avant la limite de LoadPilot (débit cible maximal). C'est une borne basse, pas la capacité de l'application.");
        assertThat(other(StressOutcome.BASELINE_UNUSABLE, null).summary())
                .isEqualTo("Aucune capacité mesurable : l'application ne tient pas la charge minimale de la mesure de référence (2 req/s).");
        assertThat(plain(other(StressOutcome.INCONCLUSIVE, null).summary())).isEqualTo("Résultat non concluant : LoadPilot a atteint sa propre "
                + "limite avant l'application (500 req/s offertes au plus) ; ce n'est pas la capacité de l'application.");
        assertThat(other(null, null).summary()).startsWith("Test de stress interrompu avant une conclusion");
        assertThat(other(StressOutcome.NO_BREAKPOINT, "TARGET_RPS").precisionWarning()).isNull();
    }

    @Test
    void json_carriesTheDerivedValues() throws Exception {
        JsonNode json = new ObjectMapper().valueToTree(rupture(List.of("RESPONSE_TIME"), 482, 40, 900L, 100L, 470, 560.0, 0));

        assertThat(json.get("summary").asText()).startsWith("L'application tient jusqu'à environ 482");
        assertThat(json.get("precisionRps").asInt()).isEqualTo(200);
        assertThat(json.get("precisionWarning").asText()).startsWith("Précision faible");
        assertThat(json.get("p95Ratio").asDouble()).isEqualTo(9.0);
        assertThat(json.get("windowOfferedRps").asDouble()).isEqualTo(560.0);
        assertThat(json.get("throughputPercent").asDouble()).isCloseTo(83.9, org.assertj.core.data.Offset.offset(0.1));
    }
}
