package com.loadpilot.backend.service.execution;

/**
 * Temps de reponse ranges par classes geometriques : percentile approche en memoire fixe.
 * Methodes statiques : classes de +15 % (P95 des fenetres, decisions de la V1, inchangees). FINE : classes de +5 % pour les
 * mesures V2 (P50, P95, P99), sans effet sur la V1.
 */
final class LatencyHistogram {

    /** Rapport entre deux bornes successives : percentile exact a 15 % pres. */
    static final double GROWTH = 1.15;
    /** Plus grand temps distingue (ms) ; au-dela, tout tombe dans la derniere classe. */
    static final long MAX_MS = 600_000;
    private static final Scale STANDARD = new Scale(GROWTH);
    static final int BUCKETS = STANDARD.buckets();
    /** Classes de +5 % : 274 classes, environ 330 Ko par execution avec une classe par seconde sur 301 secondes. */
    static final Scale FINE = new Scale(1.05);

    private LatencyHistogram() {
    }

    /** Classe d'un temps : 0 pour <= 1 ms, sinon la plus petite classe dont la borne haute est >= ms. */
    static int bucketOf(long ms) {
        return STANDARD.bucketOf(ms);
    }

    /** Borne haute (ms) de la classe. */
    static long upperBoundMs(int bucket) {
        return STANDARD.upperBoundMs(bucket);
    }

    /** Percentile (rang le plus proche) : borne haute de la classe qui l'atteint ; null si aucun temps. */
    static Long percentile(long[] counts, double percent) {
        return STANDARD.percentile(counts, percent);
    }

    /** Une resolution : rapport "growth" entre deux bornes successives, jusqu'a MAX_MS. */
    static final class Scale {

        private final double growth;
        private final int buckets;

        Scale(double growth) {
            this.growth = growth;
            this.buckets = bucketOf(MAX_MS) + 1;
        }

        double growth() {
            return growth;
        }

        int buckets() {
            return buckets;
        }

        int bucketOf(long ms) {
            if (ms <= 1) return 0;
            int bucket = (int) Math.ceil(Math.log(Math.min(ms, MAX_MS)) / Math.log(growth));
            // Arrondi flottant : la borne haute doit couvrir ms.
            while (upperBoundMs(bucket) < Math.min(ms, MAX_MS)) bucket++;
            return bucket;
        }

        long upperBoundMs(int bucket) {
            return (long) Math.floor(Math.pow(growth, bucket));
        }

        Long percentile(long[] counts, double percent) {
            long total = 0;
            for (long c : counts) total += c;
            if (total == 0) return null;
            long rank = Math.max(1, (long) Math.ceil(percent / 100.0 * total));
            long seen = 0;
            for (int i = 0; i < counts.length; i++) {
                seen += counts[i];
                if (seen >= rank) return upperBoundMs(i);
            }
            return upperBoundMs(counts.length - 1);
        }
    }
}
