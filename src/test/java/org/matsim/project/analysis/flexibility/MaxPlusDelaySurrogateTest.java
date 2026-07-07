package org.matsim.project.analysis.flexibility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.scenario.plan.Product;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MaxPlusDelaySurrogateTest {

    private static final Product FV = Product.builder().id("FV").description("Fernverkehr").minHeadway(120).build();
    private static final Product RV = Product.builder().id("RV").description("Regionalverkehr").minHeadway(90).build();

    private static final HeadwayModel SCALARS = HeadwayModel.fromLeaderScalars();

    @Test
    @DisplayName("Spacing at or above the headway propagates no delay")
    void testNoConflictNoDelay() {
        List<MaxPlusDelaySurrogate.ScheduledEntry> entries = List.of(
                new MaxPlusDelaySurrogate.ScheduledEntry("a", FV, 0),
                new MaxPlusDelaySurrogate.ScheduledEntry("b", FV, 120),
                new MaxPlusDelaySurrogate.ScheduledEntry("c", FV, 300));

        MaxPlusDelaySurrogate.propagate(entries, SCALARS)
                .forEach(p -> assertEquals(0.0, p.delay(), 1e-9, p.trainId()));
    }

    @Test
    @DisplayName("Bunched entries queue FIFO and delays cascade")
    void testBunchedEntriesCascade() {
        // three FV trains scheduled simultaneously: the queue spaces them by the 120 s headway
        List<MaxPlusDelaySurrogate.ScheduledEntry> entries = List.of(
                new MaxPlusDelaySurrogate.ScheduledEntry("a", FV, 0),
                new MaxPlusDelaySurrogate.ScheduledEntry("b", FV, 0),
                new MaxPlusDelaySurrogate.ScheduledEntry("c", FV, 0));

        List<MaxPlusDelaySurrogate.PredictedEntry> predicted = MaxPlusDelaySurrogate.propagate(entries, SCALARS);
        assertEquals(0.0, predicted.get(0).delay(), 1e-9);
        assertEquals(120.0, predicted.get(1).delay(), 1e-9);
        assertEquals(240.0, predicted.get(2).delay(), 1e-9);
    }

    @Test
    @DisplayName("Pairwise headways are applied per leader/follower pair")
    void testPairwiseHeadways() {
        HeadwayModel model = HeadwayModel.fromMatrix(Map.of(
                "FV", Map.of("RV", 200),
                "RV", Map.of("FV", 50)), SCALARS);

        List<MaxPlusDelaySurrogate.PredictedEntry> predicted = MaxPlusDelaySurrogate.propagate(List.of(
                new MaxPlusDelaySurrogate.ScheduledEntry("fv", FV, 0),
                new MaxPlusDelaySurrogate.ScheduledEntry("rv", RV, 100)), model);

        // the RV needs 200 s behind the FV but is scheduled 100 s behind: 100 s delay
        assertEquals(100.0, predicted.get(1).delay(), 1e-9);
    }

    @Test
    @DisplayName("Horizon tiling: a feasible cyclic pattern stays delay-free across periods")
    void testHorizonFeasiblePattern() {
        List<MaxPlusDelaySurrogate.ScheduledEntry> pattern = List.of(
                new MaxPlusDelaySurrogate.ScheduledEntry("a", FV, 100),
                new MaxPlusDelaySurrogate.ScheduledEntry("b", FV, 400));

        // gaps 300 and 700+100-400=... cyclic gaps: 300 within, 1000-400+100=700 across the wrap
        assertEquals(0.0, MaxPlusDelaySurrogate.maxDelayOverHorizon(pattern, 1000, 6, SCALARS), 1e-9);
    }

    @Test
    @DisplayName("Horizon tiling: an infeasible cyclic pattern accumulates delay period over period")
    void testHorizonInfeasiblePatternAccumulates() {
        // two trains 50 s apart in a 200 s period with 120 s headway: 240 s demand per 200 s period
        List<MaxPlusDelaySurrogate.ScheduledEntry> pattern = List.of(
                new MaxPlusDelaySurrogate.ScheduledEntry("a", FV, 0),
                new MaxPlusDelaySurrogate.ScheduledEntry("b", FV, 50));

        double twoPeriodMax = MaxPlusDelaySurrogate.maxDelayOverHorizon(pattern, 200, 2, SCALARS);
        double sixPeriodMax = MaxPlusDelaySurrogate.maxDelayOverHorizon(pattern, 200, 6, SCALARS);
        assertTrue(twoPeriodMax > 0);
        assertTrue(sixPeriodMax > twoPeriodMax, "Overload must accumulate over the horizon.");
    }
}
