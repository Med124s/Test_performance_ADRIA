package com.loadpilot.backend.service.execution.capacity.observation;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Calculs statistiques du critere d'erreurs observe (P3-ERR), deterministes : StrictMath partout (Math.log et Math.exp
 * peuvent differer d'un ulp selon la JVM), sommes dans un ordre fixe, comparaisons de seuils en entiers ou en
 * rationnels exacts pres du seuil (POINT_DE_RUPTURE_V2.md, P3.8).
 */
final class StatMath {

    /** Ecart relatif a un seuil en dessous duquel la queue binomiale est recalculee exactement, en rationnels. */
    static final double EXACT_RECHECK_RELATIVE = 1e-9;

    private StatMath() {
    }

    /**
     * Quantile de la loi normale centree reduite, Phi^-1(p) pour 0 < p < 1 : algorithme AS241 de Wichura (1988), PPND16,
     * erreur relative de l'ordre de 1e-16.
     */
    static double normalQuantile(double p) {
        if (!(p > 0 && p < 1)) throw new IllegalArgumentException("p hors de ]0, 1[ : " + p);
        double q = p - 0.5;
        if (StrictMath.abs(q) <= 0.425) {
            double r = 0.180625 - q * q;
            double num = (((((((2.5090809287301226727e3 * r + 3.3430575583588128105e4) * r + 6.7265770927008700853e4) * r
                    + 4.5921953931549871457e4) * r + 1.3731693765509461125e4) * r + 1.9715909503065514427e3) * r
                    + 1.3314166789178437745e2) * r + 3.3871328727963666080e0);
            double den = (((((((5.2264952788528545610e3 * r + 2.8729085735721942674e4) * r + 3.9307895800092710610e4) * r
                    + 2.1213794301586595867e4) * r + 5.3941960214247511077e3) * r + 6.8718700749205790830e2) * r
                    + 4.2313330701600911252e1) * r + 1.0);
            return q * num / den;
        }
        double r = StrictMath.sqrt(-StrictMath.log(q < 0 ? p : 1 - p));
        double value;
        if (r <= 5) {
            r -= 1.6;
            double num = (((((((7.74545014278341407640e-4 * r + 2.27238449892691845833e-2) * r + 2.41780725177450611770e-1) * r
                    + 1.27045825245236838258e0) * r + 3.64784832476320460504e0) * r + 5.76949722146069140550e0) * r
                    + 4.63033784615654529590e0) * r + 1.42343711074968357734e0);
            double den = (((((((1.05075007164441684324e-9 * r + 5.47593808499534494600e-4) * r + 1.51986665636164571966e-2) * r
                    + 1.48103976427480074590e-1) * r + 6.89767334985100004550e-1) * r + 1.67638483018380384940e0) * r
                    + 2.05319162663775882187e0) * r + 1.0);
            value = num / den;
        } else {
            r -= 5;
            double num = (((((((2.01033439929228813265e-7 * r + 2.71155556874348757815e-5) * r + 1.24266094738807843860e-3) * r
                    + 2.65321895265761230930e-2) * r + 2.96560571828504891230e-1) * r + 1.78482653991729133580e0) * r
                    + 5.46378491116411436990e0) * r + 6.65790464350110377720e0);
            double den = (((((((2.04426310338993978564e-15 * r + 1.42151175831644588870e-7) * r + 1.84631831751005468180e-5) * r
                    + 7.86869131145613259100e-4) * r + 1.48753612908506148525e-2) * r + 1.36929880922735805310e-1) * r
                    + 5.99832206555887937690e-1) * r + 1.0);
            value = num / den;
        }
        return q < 0 ? -value : value;
    }

    /** Seuil z tel que P(Z >= z) = upperTail : Phi^-1(1 - upperTail), calcule sur la queue pour garder la precision. */
    static double normalUpperQuantile(double upperTail) {
        return -normalQuantile(upperTail);
    }

    /**
     * P(X >= e) pour X ~ Bin(n, a/b), avec 0 < a < b : somme des termes en echelle logarithmique (logarithmes StrictMath,
     * ordre fixe), ramenes au plus grand terme. 1 si e <= 0, 0 si e > n.
     */
    static double binomialUpperTail(long e, long n, long a, long b) {
        checkProportion(n, a, b);
        if (e <= 0) return 1.0;
        if (e > n) return 0.0;
        double logP = StrictMath.log(a) - StrictMath.log(b);
        double logQ = StrictMath.log(b - a) - StrictMath.log(b);
        // ln C(n, e) par somme dans un ordre fixe.
        double logChoose = 0;
        for (long i = 1; i <= e; i++) logChoose += StrictMath.log(n - e + i) - StrictMath.log(i);
        int count = (int) (n - e + 1);
        double[] logTerms = new double[count];
        double logTerm = logChoose + e * logP + (n - e) * logQ;
        double max = logTerm;
        for (int i = 0; i < count; i++) {
            logTerms[i] = logTerm;
            if (logTerm > max) max = logTerm;
            long x = e + i;
            if (x < n) logTerm += StrictMath.log(n - x) - StrictMath.log(x + 1) + logP - logQ;
        }
        double sum = 0;
        for (double t : logTerms) sum += StrictMath.exp(t - max);
        return StrictMath.min(1.0, StrictMath.exp(max) * sum);
    }

    /** Vrai si P(X >= e) <= threshold, X ~ Bin(n, a/b), calcul exact en rationnels (entiers sans limite). */
    static boolean binomialUpperTailAtMostExact(long e, long n, long a, long b, BigDecimal threshold) {
        checkProportion(n, a, b);
        if (e <= 0) return BigDecimal.ONE.compareTo(threshold) <= 0;
        if (e > n) return BigDecimal.ZERO.compareTo(threshold) <= 0;
        BigInteger bigA = BigInteger.valueOf(a);
        BigInteger bigQ = BigInteger.valueOf(b - a);
        // Somme des C(n, x) a^x (b-a)^(n-x), x de e a n ; queue = somme / b^n.
        BigInteger choose = BigInteger.ONE;
        for (long i = 1; i <= e; i++) {
            choose = choose.multiply(BigInteger.valueOf(n - e + i)).divide(BigInteger.valueOf(i));
        }
        BigInteger numerator = BigInteger.ZERO;
        BigInteger powA = bigA.pow((int) e);
        BigInteger powQ = bigQ.pow((int) (n - e));
        for (long x = e; x <= n; x++) {
            numerator = numerator.add(choose.multiply(powA).multiply(powQ));
            if (x < n) {
                choose = choose.multiply(BigInteger.valueOf(n - x)).divide(BigInteger.valueOf(x + 1));
                powA = powA.multiply(bigA);
                powQ = powQ.divide(bigQ);
            }
        }
        BigDecimal bound = threshold.multiply(new BigDecimal(BigInteger.valueOf(b).pow((int) n)));
        return new BigDecimal(numerator).compareTo(bound) <= 0;
    }

    /** P(X >= e) <= threshold, X ~ Bin(n, a/b) : calcul flottant, recalcule exactement si la queue est trop pres du seuil. */
    static boolean binomialUpperTailAtMost(long e, long n, long a, long b, BigDecimal threshold) {
        double tail = binomialUpperTail(e, n, a, b);
        double limit = threshold.doubleValue();
        if (StrictMath.abs(tail - limit) <= EXACT_RECHECK_RELATIVE * limit) return binomialUpperTailAtMostExact(e, n, a, b, threshold);
        return tail <= limit;
    }

    private static void checkProportion(long n, long a, long b) {
        if (n < 0 || a <= 0 || b <= a) throw new IllegalArgumentException("proportion invalide : n=" + n + ", a=" + a + ", b=" + b);
    }
}
