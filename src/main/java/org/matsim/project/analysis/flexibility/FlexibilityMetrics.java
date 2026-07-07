package org.matsim.project.analysis.flexibility;

/**
 * Closed-form flexibility and robustness measures on the feasible-timetable simplex of one cyclic
 * ordering with slack {@code S} and {@code n} trains in the period.
 * <p>
 * These replace sampler-dependent pass-rate statistics: they are properties of the infrastructure
 * (via the headways) and the demanded train mix, independent of how timetables are drawn.
 */
public final class FlexibilityMetrics {

    private FlexibilityMetrics() {
    }

    /**
     * The robustness radius: the largest {@code epsilon} such that <em>every</em> train of the
     * best-spread timetable of this ordering can shift by up to {@code ±epsilon} independently and
     * the timetable stays conflict-free at entry. Two adjacent trains shifting toward each other
     * consume twice the shift, hence the factor 2. Negative values mean the ordering is infeasible
     * by {@code -2n*epsilon} seconds in total.
     */
    public static double epsilonStar(double slack, int n) {
        if (n <= 0) {
            throw new IllegalArgumentException("Number of trains must be positive, got: " + n);
        }
        return slack / (2.0 * n);
    }

    /**
     * Probability that a timetable drawn uniformly from the feasible simplex of this ordering keeps
     * a slack margin of at least {@code delta} seconds on <em>every</em> cyclic gap:
     * {@code P(min margin >= delta) = (1 - n*delta/S)^(n-1)}. This is the exact, closed-form
     * replacement for "share of sampled timetables with at least delta buffer".
     */
    public static double minMarginSurvival(double slack, int n, double delta) {
        if (n <= 0) {
            throw new IllegalArgumentException("Number of trains must be positive, got: " + n);
        }
        if (delta < 0) {
            throw new IllegalArgumentException("Margin delta must not be negative, got: " + delta);
        }
        if (slack < 0) {
            return 0.0;
        }
        if (delta == 0.0) {
            return 1.0;
        }
        if (slack == 0.0) {
            return 0.0;
        }
        double base = 1.0 - n * delta / slack;
        return base <= 0.0 ? 0.0 : Math.pow(base, n - 1.0);
    }
}
