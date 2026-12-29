package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import org.junit.jupiter.api.Test;

/** Quantiles de la loi normale et queues binomiales du critere d'erreurs observe (P3-ERR). */
class StatMathTest {

    /** Queue exacte P(X >= e), X ~ Bin(n, a/b), en rationnels convertis a 40 chiffres (reference independante). */
    private static BigDecimal exactTail(long e, long n, long a, long b) {
        BigInteger numerator = BigInteger.ZERO;
        for (long x = Math.max(0, e); x <= n; x++) {
            BigInteger choose = BigInteger.ONE;
            for (long i = 1; i <= x; i++) choose = choose.multiply(BigInteger.valueOf(n - x + i)).divide(BigInteger.valueOf(i));
            numerator = numerator.add(choose.multiply(BigInteger.valueOf(a).pow((int) x)).multiply(BigInteger.valueOf(b - a).pow((int) (n - x))));
        }
        return new BigDecimal(numerator).divide(new BigDecimal(BigInteger.valueOf(b).pow((int) n)), new MathContext(40));
    }

    @Test
    void zStar_matchesTheDesignValues_computedIndependentlyAt80Digits() {
        // Valeurs de reference : bissection sur Phi calcule en Decimal a 80 chiffres (hors Java).
        assertThat(StatMath.normalUpperQuantile(0.01 / 25)).isCloseTo(3.35279478050482, within(1e-12));
        assertThat(StatMath.normalUpperQuantile(0.01 / 300)).isCloseTo(3.98787893660691, within(1e-12));
        assertThat(StatMath.normalUpperQuantile(0.01 / 712)).isCloseTo(4.18842357180354, within(1e-12));
        assertThat(StatMath.normalUpperQuantile(0.01 / 1500)).isCloseTo(4.35456184823994, within(1e-12));
        assertThat(ErrorCriterionSettings.Z_STAR).isCloseTo(4.18842357180354, within(1e-12));
    }

    @Test
    void normalQuantile_knownValues_symmetry_andDomain() {
        assertThat(StatMath.normalQuantile(0.5)).isZero();
        assertThat(StatMath.normalQuantile(0.975)).isCloseTo(1.959963984540054, within(1e-14));
        assertThat(StatMath.normalQuantile(0.1)).isCloseTo(-StatMath.normalQuantile(0.9), within(1e-15));
        assertThat(StatMath.normalQuantile(1e-300)).isLessThan(-37);
        assertThatThrownBy(() -> StatMath.normalQuantile(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StatMath.normalQuantile(1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a2Threshold_isPhiOfMinus3_asADecimalConstant() {
        assertThat(ErrorCriterionSettings.A2_THRESHOLD.toPlainString()).startsWith("0.0013498980316300945266518");
        // Coherent avec le quantile : Phi^-1(Phi(-3)) = -3.
        assertThat(StatMath.normalQuantile(ErrorCriterionSettings.A2_THRESHOLD.doubleValue())).isCloseTo(-3.0, within(1e-12));
    }

    @Test
    void binomialUpperTail_matchesTheExactRationalTail() {
        long[][] cases = {{30, 1, 50}, {25, 1, 62}, {60, 7, 10}, {200, 3, 1000}, {100, 1, 2}};
        for (long[] c : cases) {
            long n = c[0];
            for (long e = 0; e <= n; e++) {
                double tail = StatMath.binomialUpperTail(e, n, c[1], c[2]);
                double exact = exactTail(e, n, c[1], c[2]).doubleValue();
                if (exact > 1e-290) {
                    assertThat(tail).as("n=%d e=%d p=%d/%d", n, e, c[1], c[2]).isCloseTo(exact, within(Math.max(1e-300, 1e-11 * exact)));
                }
            }
        }
        assertThat(StatMath.binomialUpperTail(0, 10, 1, 3)).isEqualTo(1.0);
        assertThat(StatMath.binomialUpperTail(11, 10, 1, 3)).isZero();
        assertThatThrownBy(() -> StatMath.binomialUpperTail(1, 10, 3, 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exactComparison_decidesAtTheExactTail_andTheDoublePathAgreesAwayFromIt() {
        BigDecimal exact = exactTail(9, 40, 1, 20);
        assertThat(StatMath.binomialUpperTailAtMostExact(9, 40, 1, 20, exact)).isTrue();
        assertThat(StatMath.binomialUpperTailAtMostExact(9, 40, 1, 20, exact.multiply(new BigDecimal("0.999999999999")))).isFalse();
        // Seuil a moins de 1e-9 du flottant : le calcul passe par les rationnels et suit la valeur exacte.
        assertThat(StatMath.binomialUpperTailAtMost(9, 40, 1, 20, exact)).isTrue();
        assertThat(StatMath.binomialUpperTailAtMost(9, 40, 1, 20, exact.multiply(new BigDecimal("0.9999999999999")))).isFalse();

        BigDecimal threshold = ErrorCriterionSettings.A2_THRESHOLD;
        for (long n = 20; n <= 60; n += 5) {
            for (long e = 0; e <= n; e++) {
                assertThat(StatMath.binomialUpperTailAtMost(e, n, 1, 62, threshold))
                        .as("n=%d e=%d", n, e).isEqualTo(StatMath.binomialUpperTailAtMostExact(e, n, 1, 62, threshold));
            }
        }
    }
}
