package org.matsim.project.analysis.flexibility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.scenario.plan.Product;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SequenceEnumeratorTest {

    private static final Product FV = Product.builder().id("FV").description("Fernverkehr").minHeadway(120).build();
    private static final Product RV = Product.builder().id("RV").description("Regionalverkehr").minHeadway(90).build();
    private static final Product GV = Product.builder().id("GV").description("Güterverkehr").minHeadway(180).build();

    @Test
    @DisplayName("UC0 hand-check: single product has exactly one ordering with slack T - n*h")
    void testSingleProductUc0Values() {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();

        // 12 FV trains, 30 min period, 120 s headway: S = 1800 - 12*120 = 360 s
        SequenceEnumerator.Result at12 = SequenceEnumerator.enumerate(Map.of(FV, 12), model, 1800);
        assertEquals(1, at12.totalSequences());
        assertEquals(1, at12.feasibleSequences());
        assertEquals(1, at12.transitionClassesTotal());
        assertEquals(360.0, at12.bestSlack(), 1e-9);
        assertTrue(at12.exact());

        // 15 trains fill the period exactly: feasible but rigid
        SequenceEnumerator.Result at15 = SequenceEnumerator.enumerate(Map.of(FV, 15), model, 1800);
        assertEquals(0.0, at15.bestSlack(), 1e-9);
        assertEquals(1, at15.feasibleSequences());

        // 16 trains cannot fit
        SequenceEnumerator.Result at16 = SequenceEnumerator.enumerate(Map.of(FV, 16), model, 1800);
        assertEquals(-120.0, at16.bestSlack(), 1e-9);
        assertEquals(0, at16.feasibleSequences());
    }

    @Test
    @DisplayName("Anchored arrangement count matches the multiset permutation formula")
    void testArrangementCounts() {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();

        // {FV x2, RV x2}: anchored = 3!/(1!*2!) = 3
        SequenceEnumerator.Result result =
                SequenceEnumerator.enumerate(Map.of(FV, 2, RV, 2), model, 100_000);
        assertEquals(3, result.totalSequences());

        // {FV x2, RV x2, GV x2}: anchored = 5!/(1!*2!*2!) = 30
        SequenceEnumerator.Result threeProducts =
                SequenceEnumerator.enumerate(Map.of(FV, 2, RV, 2, GV, 2), model, 100_000);
        assertEquals(30, threeProducts.totalSequences());
    }

    @Test
    @DisplayName("With scalar (leader-only) headways all orderings share one slack value")
    void testScalarHeadwaysMakeOrderIrrelevant() {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();
        int period = 2 * 120 + 2 * 90 + 100; // total occupation + 100 s slack

        SequenceEnumerator.Result result =
                SequenceEnumerator.enumerate(Map.of(FV, 2, RV, 2), model, period, SequenceEnumerator.DEFAULT_CAP,
                        true);

        assertEquals(3, result.feasibleSequences(), "Order cannot matter with leader-only headways.");
        for (double slack : result.feasibleSlacks()) {
            assertEquals(100.0, slack, 1e-9);
        }
    }

    @Test
    @DisplayName("Pairwise headways separate feasible from infeasible orderings")
    void testPairwiseHeadwaysMakeOrderMatter() {
        // alternating is cheap (100 s per transition), same-product succession is expensive (900 s)
        HeadwayModel model = HeadwayModel.fromMatrix(Map.of(
                "FV", Map.of("FV", 900, "RV", 100),
                "RV", Map.of("RV", 900, "FV", 100)), HeadwayModel.fromLeaderScalars());

        SequenceEnumerator.Result result =
                SequenceEnumerator.enumerate(Map.of(FV, 2, RV, 2), model, 1000, SequenceEnumerator.DEFAULT_CAP, true);

        // orders: FV-FV-RV-RV (2000 s), FV-RV-FV-RV (400 s), FV-RV-RV-FV (2000 s)
        assertEquals(3, result.totalSequences());
        assertEquals(1, result.feasibleSequences());
        assertEquals(600.0, result.bestSlack(), 1e-9);
        assertEquals("FV", result.bestSequence().get(0).getId());
        assertEquals("RV", result.bestSequence().get(1).getId());
        assertEquals(2, result.transitionClassesTotal(), "Both infeasible orders share one transition class.");
        assertEquals(1, result.transitionClassesFeasible());
    }

    @Test
    @DisplayName("Falling back to sampling beyond the cap still finds feasible orderings")
    void testCapFallbackSamples() {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();

        // {FV x4, RV x4}: anchored = 7!/(3!*4!) = 35 > cap of 10 -> sampled estimates
        SequenceEnumerator.Result result =
                SequenceEnumerator.enumerate(Map.of(FV, 4, RV, 4), model, 10_000, 10, true);

        assertFalse(result.exact());
        assertEquals(35, result.totalSequences(), "The total count stays exact (closed form).");
        assertEquals(10, result.feasibleList().size(), "One feasible ordering per sample at ample slack.");
    }

    @Test
    @DisplayName("Single train: the cyclic wrap applies the self-headway")
    void testSingleTrain() {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();
        SequenceEnumerator.Result result = SequenceEnumerator.enumerate(Map.of(FV, 1), model, 1800);
        assertEquals(1, result.totalSequences());
        assertEquals(1800 - 120, result.bestSlack(), 1e-9);
    }
}
