package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.service.execution.BreakpointDetector.Criterion;

/**
 * Photographie passive d'une fenetre jugee par la V1 (historique des fenetres, P2), prise par BreakpointWatcher au moment
 * du jugement, juste apres BreakpointDetector.onWindow : verdict de chaque critere (rendu par judge(), seule source),
 * serie apres cette fenetre, raison d'un critere non juge, entrees exactes de la decision et phase de la montee.
 * Immuable ; aucune decision n'en depend, et elle n'est jamais recalculee.
 */
public record V1WindowSnapshot(long startSecond, long endSecond, long judgedAtSecond, Verdict responseTime, Verdict refusals,
        Verdict throughput, int responseTimeStreak, int refusalsStreak, int throughputStreak, NotJudged responseTimeReason,
        NotJudged refusalsReason, NotJudged throughputReason, Long p95Ms, long completed, double throughputRps,
        double refusalPercent, double offeredRps, boolean rising, boolean poolAtLimit, boolean poolBehind, Long baselineP95Ms,
        Phase phase, StressRamp.Limit limit) {

    /** Verdict d'un critere : jamais un booleen faux par defaut. */
    public enum Verdict {
        TRUE, FALSE, NOT_JUDGED;

        static Verdict of(Boolean anomalous) {
            return anomalous == null ? NOT_JUDGED : anomalous ? TRUE : FALSE;
        }
    }

    /** Raison d'un critere non juge, dans l'ordre des conditions de BreakpointDetector.judge(). */
    public enum NotJudged {
        /** Moins de MIN_WINDOW_REQUESTS requetes terminees. */
        TOO_FEW_RESPONSES,
        /** Aucune reponse HTTP : pas de P95. */
        NO_P95,
        /** Baseline sans P95. */
        NO_BASELINE_P95,
        /** Montee arretee (limite atteinte ou en maintien). */
        RAMP_NOT_RISING,
        /** Reservoir de VUs a la limite. */
        POOL_AT_LIMIT,
        /** Reservoir en retard sur le besoin pendant la fenetre. */
        POOL_BEHIND,
        /** Debit offert trop faible pour juger le debit. */
        OFFER_TOO_LOW
    }

    /** Phase de la montee : par la seconde avant la fin de la baseline, par l'etat de StressRamp ensuite. */
    public enum Phase {
        WARMUP, BASELINE, RAMP, HOLD, LIMIT_REACHED;

        /** Phase d'une fenetre qui commence avant la fin de la baseline (calendrier fixe de la V1). */
        public static Phase beforeRamp(long startSecond) {
            return startSecond < StressSettings.WARMUP_SECONDS ? WARMUP : BASELINE;
        }
    }

    public Verdict verdict(Criterion criterion) {
        return switch (criterion) {
            case RESPONSE_TIME -> responseTime;
            case REFUSALS -> refusals;
            case THROUGHPUT -> throughput;
        };
    }

    /** Photographie de "view", que "detector" vient de juger (onWindow), avec l'etat de "ramp" a cet instant. */
    static V1WindowSnapshot of(BreakpointDetector detector, BreakpointDetector.WindowView view, StressRamp ramp, long judgedAtSecond) {
        BreakpointDetector.Baseline baseline = detector.baseline();
        Phase phase = Phase.RAMP;
        StressRamp.Limit limit = null;
        if (!view.rising()) {
            StressRamp.Limit reached = ramp.limitReached();
            phase = reached != null ? Phase.LIMIT_REACHED : Phase.HOLD;
            limit = reached != null ? reached : ramp.holding();
        }
        Verdict rt = Verdict.of(detector.judge(Criterion.RESPONSE_TIME, view));
        Verdict rf = Verdict.of(detector.judge(Criterion.REFUSALS, view));
        Verdict tp = Verdict.of(detector.judge(Criterion.THROUGHPUT, view));
        return new V1WindowSnapshot(view.startSecond(), view.endSecond(), judgedAtSecond, rt, rf, tp,
                detector.streak(Criterion.RESPONSE_TIME), detector.streak(Criterion.REFUSALS), detector.streak(Criterion.THROUGHPUT),
                rt == Verdict.NOT_JUDGED ? notJudgedReason(Criterion.RESPONSE_TIME, view, baseline) : null,
                rf == Verdict.NOT_JUDGED ? notJudgedReason(Criterion.REFUSALS, view, baseline) : null,
                tp == Verdict.NOT_JUDGED ? notJudgedReason(Criterion.THROUGHPUT, view, baseline) : null,
                view.stats().p95Ms(), view.completed(), view.stats().throughputRps(), view.refusalPercent(), view.offeredRps(),
                view.rising(), view.poolAtLimit(), view.poolBehind(), baseline.p95Ms(), phase, limit);
    }

    /**
     * Pourquoi judge() ne jugerait pas ce critere sur cette fenetre ; null s'il le juge. Explication deduite des entrees,
     * dans l'ordre des conditions de judge() ; non nulle si et seulement si judge() rend null (verifie par les tests).
     */
    static NotJudged notJudgedReason(Criterion criterion, BreakpointDetector.WindowView view, BreakpointDetector.Baseline baseline) {
        return switch (criterion) {
            case RESPONSE_TIME -> view.completed() < StressSettings.MIN_WINDOW_REQUESTS ? NotJudged.TOO_FEW_RESPONSES
                    : view.stats().p95Ms() == null ? NotJudged.NO_P95
                    : baseline.p95Ms() == null ? NotJudged.NO_BASELINE_P95 : null;
            case REFUSALS -> view.completed() < StressSettings.MIN_WINDOW_REQUESTS ? NotJudged.TOO_FEW_RESPONSES : null;
            case THROUGHPUT -> !view.rising() ? NotJudged.RAMP_NOT_RISING
                    : view.poolAtLimit() ? NotJudged.POOL_AT_LIMIT
                    : view.poolBehind() ? NotJudged.POOL_BEHIND
                    : view.offeredRps() * view.stats().seconds() < StressSettings.MIN_WINDOW_REQUESTS ? NotJudged.OFFER_TOO_LOW : null;
        };
    }
}
