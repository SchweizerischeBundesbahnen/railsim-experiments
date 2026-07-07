package org.matsim.project.analysis.flexibility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FlexibilityMetricsTest {

    @Test
    @DisplayName("UC0 hand-check: 12 trains with 360 s slack tolerate ±15 s per train")
    void testEpsilonStarUc0() {
        assertEquals(15.0, FlexibilityMetrics.epsilonStar(360, 12), 1e-9);
        assertEquals(0.0, FlexibilityMetrics.epsilonStar(0, 15), 1e-9);
        // infeasible orderings report how far past the limit they are
        assertTrue(FlexibilityMetrics.epsilonStar(-120, 16) < 0);
    }

    @Test
    @DisplayName("Margin survival closed form matches brute-force uniform simplex sampling")
    void testMinMarginSurvivalMatchesMonteCarlo() {
        int n = 4;
        double slack = 200;
        double delta = 20;
        int trials = 200_000;
        Random random = new Random(42);

        // sample gap margins uniformly on the simplex via circular spacings of iid uniforms
        int survived = 0;
        double[] draws = new double[n];
        for (int t = 0; t < trials; t++) {
            for (int i = 0; i < n; i++) {
                draws[i] = random.nextDouble() * slack;
            }
            Arrays.sort(draws);
            double minMargin = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n - 1; i++) {
                minMargin = Math.min(minMargin, draws[i + 1] - draws[i]);
            }
            minMargin = Math.min(minMargin, slack - draws[n - 1] + draws[0]);
            if (minMargin >= delta) {
                survived++;
            }
        }

        double expected = FlexibilityMetrics.minMarginSurvival(slack, n, delta);
        assertEquals(expected, (double) survived / trials, 0.005,
                "Closed form (1 - n*delta/S)^(n-1) must match the empirical share.");
    }

    @Test
    @DisplayName("Survival edge cases: zero delta, zero slack, infeasible, delta beyond slack")
    void testSurvivalEdges() {
        assertEquals(1.0, FlexibilityMetrics.minMarginSurvival(100, 5, 0), 1e-9);
        assertEquals(0.0, FlexibilityMetrics.minMarginSurvival(0, 5, 1), 1e-9);
        assertEquals(0.0, FlexibilityMetrics.minMarginSurvival(-10, 5, 1), 1e-9);
        assertEquals(0.0, FlexibilityMetrics.minMarginSurvival(100, 5, 21), 1e-9); // n*delta > S
        // single train survives any delta up to the full slack
        assertEquals(1.0, FlexibilityMetrics.minMarginSurvival(100, 1, 50), 1e-9);
    }
}
