package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.dto.response.StressResultResponse;
import com.loadpilot.backend.enums.StressOutcome;
import java.util.ArrayList;
import java.util.List;

/**
 * Lecture d'un resultat de stress pour le presenter : phrase de synthese, precision du point de rupture et alerte si
 * elle est faible, P95 rapporte a la baseline, debit obtenu rapporte au debit offert. Memes textes dans l'interface et
 * les PDF ; uniquement des mesures HTTP du moteur, quelle que soit l'application cible.
 */
public final class StressSynthesis {

    private StressSynthesis() {
    }

    /** Precision du debut de la rupture (± req/s) ; null sans vitesse de montee connue. */
    public static Integer precisionRps(StressResultResponse r) {
        return r.rampRpsPerSecond() == null ? null : StressSettings.precisionRps(r.rampRpsPerSecond());
    }

    /** P95 de la rupture / P95 de la baseline ; null sans l'une des deux, ou baseline a 0 ms. */
    public static Double p95Ratio(StressResultResponse r) {
        if (r.p95Ms() == null || r.baselineP95Ms() == null || r.baselineP95Ms() <= 0) return null;
        return r.p95Ms() / (double) r.baselineP95Ms();
    }

    /** Debit obtenu en % du debit offert moyen de la meme fenetre ; null pour les tests passes avant cette mesure. */
    public static Double throughputPercent(StressResultResponse r) {
        if (r.throughputRps() == null || r.windowOfferedRps() == null || r.windowOfferedRps() <= 0) return null;
        return r.throughputRps() * 100 / r.windowOfferedRps();
    }

    /**
     * Rupture situee moins finement que PRECISION_WARNING_PERCENT de sa valeur : vitesse a viser pour y arriver,
     * ou limite atteinte a la vitesse minimale. null si la precision suffit.
     */
    public static String precisionWarning(StressResultResponse r) {
        Integer precision = precisionRps(r);
        if (r.outcome() != StressOutcome.BREAKPOINT || precision == null || r.offeredRps() == null || r.offeredRps() <= 0
                || precision * 100.0 <= StressSettings.PRECISION_WARNING_PERCENT * r.offeredRps()) return null;
        String head = "Précision faible : ± " + rps(precision) + " pour une rupture vers " + rps(r.offeredRps());
        int ramp = r.rampRpsPerSecond();
        if (ramp <= StressSettings.MIN_RAMP_RPS_PER_SECOND) {
            return head + ", même à la vitesse de montée minimale (+" + ramp + " req/s par seconde) : rupture à faible charge, "
                    + "à présenter comme un ordre de grandeur.";
        }
        int target = Math.max(StressSettings.MIN_RAMP_RPS_PER_SECOND,
                (int) Math.floor(r.offeredRps() * StressSettings.PRECISION_WARNING_PERCENT / 100 / StressSettings.WINDOW_SECONDS));
        return head + " (montée de +" + ramp + " req/s par seconde). " + (target == StressSettings.MIN_RAMP_RPS_PER_SECOND
                ? "Relancez à la vitesse minimale (+" + target + " req/s par seconde) pour situer la rupture plus finement."
                : "Relancez avec une vitesse de montée de +" + target + " req/s par seconde ou moins pour la situer à ± "
                        + ExecutionVerdict.format(StressSettings.PRECISION_WARNING_PERCENT) + " % près.");
    }

    /** Phrase de synthese, a lire ou a presenter telle quelle. */
    public static String summary(StressResultResponse r) {
        if (r.outcome() == null) return "Test de stress interrompu avant une conclusion : aucune capacité ne peut en être déduite.";
        return switch (r.outcome()) {
            case BREAKPOINT -> breakpointSummary(r);
            case NO_BREAKPOINT -> "Capacité d'au moins " + rps(r.peakOfferedRps()) + virtualUsers(r.peakVirtualUsers())
                    + " : aucune rupture avant la limite de LoadPilot" + (limitLabel(r.limit()) == null ? "" : " (" + limitLabel(r.limit()) + ")")
                    + ". C'est une borne basse, pas la capacité de l'application.";
            case BASELINE_UNUSABLE -> "Aucune capacité mesurable : l'application ne tient pas la charge minimale de la mesure de référence ("
                    + StressSettings.BASELINE_RPS + " req/s).";
            case INCONCLUSIVE -> "Résultat non concluant : LoadPilot a atteint sa propre limite avant l'application ("
                    + rps(r.peakOfferedRps()) + " offertes au plus) ; ce n'est pas la capacité de l'application.";
        };
    }

    private static String breakpointSummary(StressResultResponse r) {
        Integer precision = precisionRps(r);
        List<String> after = new ArrayList<>();
        for (String criterion : r.criteria()) {
            switch (criterion) {
                case "RESPONSE_TIME" -> {
                    Double ratio = p95Ratio(r);
                    after.add(ratio != null
                            ? "les temps de réponse sont multipliés par " + ExecutionVerdict.format(ratio) + " (P95 " + ms(r.p95Ms()) + " contre "
                                    + ms(r.baselineP95Ms()) + " à la mesure de référence)"
                            : "le P95 monte à " + ms(r.p95Ms()));
                }
                case "REFUSALS" -> after.add(ExecutionVerdict.format(r.refusalPercent() == null ? 0 : r.refusalPercent())
                        + " % des requêtes sont refusées (délais dépassés, connexions refusées, 429, 502/503/504)");
                case "THROUGHPUT" -> {
                    Double percent = throughputPercent(r);
                    after.add(percent != null
                            ? "elle ne traite plus que " + rps(r.throughputRps()) + ", soit " + ExecutionVerdict.format(percent) + " % du débit offert"
                            : "le débit obtenu (" + rps(r.throughputRps()) + ") reste sous le débit offert");
                }
                default -> {
                }
            }
        }
        return "L'application tient jusqu'à environ " + rps(r.offeredRps()) + (precision == null ? "" : " (± " + rps(precision) + ")")
                + virtualUsers(r.virtualUsers()) + "." + (after.isEmpty() ? "" : " Au-delà, " + String.join(" ; ", after) + ".");
    }

    static String limitLabel(String limit) {
        if (limit == null) return null;
        return switch (limit) {
            case "TARGET_RPS" -> "débit cible maximal";
            case "VIRTUAL_USERS" -> "utilisateurs virtuels par test";
            case "DURATION" -> "durée maximale d'un test";
            default -> null;
        };
    }

    private static String virtualUsers(Integer count) {
        if (count == null) return "";
        return " avec " + count + (count > 1 ? " utilisateurs virtuels" : " utilisateur virtuel");
    }

    private static String rps(Number value) {
        return value == null ? "?" : ExecutionVerdict.format(value) + " req/s";
    }

    private static String ms(Long value) {
        return value == null ? "?" : ExecutionVerdict.format(value) + " ms";
    }
}
