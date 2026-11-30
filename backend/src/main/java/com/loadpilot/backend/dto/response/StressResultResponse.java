package com.loadpilot.backend.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.loadpilot.backend.enums.StressOutcome;
import com.loadpilot.backend.service.execution.StressSynthesis;
import java.util.List;

/**
 * Resultat d'un test de stress. "outcome" null : test arrete autrement (annulation, limite memoire). Champs du point de
 * rupture (criteria a refusalPercent) renseignes pour BREAKPOINT : niveau de charge et mesures au debut de l'anomalie.
 */
public record StressResultResponse(
        StressOutcome outcome,
        /** NO_BREAKPOINT : limite de LoadPilot atteinte (TARGET_RPS, VIRTUAL_USERS, DURATION). */
        String limit,
        String message,
        Integer peakVirtualUsers,
        Double peakOfferedRps,
        /** RESPONSE_TIME, REFUSALS, THROUGHPUT. */
        List<String> criteria,
        /** Debut de l'anomalie et confirmation, en secondes depuis le debut du test. */
        Integer onsetSeconds,
        Integer detectedSeconds,
        Integer virtualUsers,
        Double offeredRps,
        Double throughputRps,
        Long p95Ms,
        Long baselineP95Ms,
        Double refusalPercent,
        /** Vitesse de montee utilisee (req/s gagnees chaque seconde) ; le debut de la rupture est connu a 5 x cette vitesse pres. */
        Integer rampRpsPerSecond,
        /** Debit offert moyen sur la fenetre du debut de l'anomalie, a comparer a throughputRps ; null avant cette mesure. */
        Double windowOfferedRps
) {

    // Lecture du resultat (StressSynthesis), calculee a chaque reponse : aussi pour les tests passes.

    @JsonProperty("summary")
    public String summary() {
        return StressSynthesis.summary(this);
    }

    @JsonProperty("precisionRps")
    public Integer precisionRps() {
        return StressSynthesis.precisionRps(this);
    }

    @JsonProperty("precisionWarning")
    public String precisionWarning() {
        return StressSynthesis.precisionWarning(this);
    }

    @JsonProperty("p95Ratio")
    public Double p95Ratio() {
        return StressSynthesis.p95Ratio(this);
    }

    @JsonProperty("throughputPercent")
    public Double throughputPercent() {
        return StressSynthesis.throughputPercent(this);
    }
}
