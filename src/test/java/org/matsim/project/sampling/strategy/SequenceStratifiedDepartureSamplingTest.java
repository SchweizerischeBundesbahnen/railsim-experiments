package org.matsim.project.sampling.strategy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.sampling.InfeasibleScheduleException;
import org.matsim.project.scenario.plan.Product;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SequenceStratifiedDepartureSamplingTest {

    private static final int SEED = 42;
    private static final Product A = Product.builder().id("A").description("a").minHeadway(200).build();
    private static final Product B = Product.builder().id("B").description("b").minHeadway(300).build();

    /**
     * Alternating is cheap (100 s), same-product succession is expensive (900 s): with two trains
     * of each product in a 1000 s period only the alternating order A-B-A-B is feasible.
     */
    private static final HeadwayModel ALTERNATING_ONLY = HeadwayModel.fromMatrix(Map.of(
            "A", Map.of("A", 900, "B", 100),
            "B", Map.of("B", 900, "A", 100)), HeadwayModel.fromLeaderScalars());

    private SequenceStratifiedDepartureSampling strategy;

    @BeforeEach
    void setUp() {
        strategy = new SequenceStratifiedDepartureSampling(HeadwayModel.fromLeaderScalars());
    }

    private record TimedEntry(double time, Product product) {
    }

    /**
     * Merges each request's first-period entries (departure + approach time) and asserts every cyclic
     * consecutive pair respects the pairwise headway (-1 s rounding tolerance).
     */
    private void assertPairwiseHeadwaysRespected(List<SamplingRequestSpec> specs, List<List<Double>> results,
                                                 int period, HeadwayModel model) {
        List<TimedEntry> entries = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++) {
            SamplingRequestSpec spec = specs.get(i);
            results.get(i)
                    .stream()
                    .filter(d -> d < period)
                    .forEach(d -> entries.add(new TimedEntry((d + spec.approachTime()) % period, spec.product())));
        }
        entries.sort(Comparator.comparingDouble(TimedEntry::time));

        for (int i = 0; i < entries.size(); i++) {
            TimedEntry current = entries.get(i);
            TimedEntry next = entries.get((i + 1) % entries.size());
            double gap = (i == entries.size() - 1) ? next.time() + period - current.time() :
                    next.time() - current.time();
            double required = model.headway(current.product(), next.product());
            assertTrue(gap >= required - 1,
                    String.format("Gap %.0f s between %s and %s is below the required %.0f s.", gap,
                            current.product().getId(), next.product().getId(), required));
        }
    }

    private record SamplingRequestSpec(Product product, double approachTime) {
    }

    @Nested
    class InvalidParametersTests {

        @Test
        void testMissingProductThrows() {
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 100, new PeriodOccupancy(1000)));
            Exception e = assertThrows(IllegalArgumentException.class,
                    () -> strategy.sampleDepartureBatch(requests, 1000, 2000, new Random(SEED)));
            assertTrue(e.getMessage().contains("product"));
        }

        @Test
        void testNonPositiveParametersThrow() {
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(0, 0, new PeriodOccupancy(1000), 0.0, A));
            assertThrows(IllegalArgumentException.class,
                    () -> strategy.sampleDepartureBatch(requests, 1000, 2000, new Random(SEED)));
        }

        @Test
        void testMissingHeadwayModelThrows() {
            assertThrows(IllegalArgumentException.class, () -> new SequenceStratifiedDepartureSampling(null));
        }
    }

    @Nested
    class BucketSelectionTests {

        @Test
        @DisplayName("Only the feasible ordering is ever sampled when the others do not fit")
        void testOnlyFeasibleOrderSampled() {
            SequenceStratifiedDepartureSampling alternating =
                    new SequenceStratifiedDepartureSampling(ALTERNATING_ONLY);

            for (int seed = 0; seed < 50; seed++) {
                PeriodOccupancy occupancy = new PeriodOccupancy(1000);
                List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                        new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, A),
                        new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, B));
                List<List<Double>> results =
                        alternating.sampleDepartureBatch(requests, 1000, 1000, new Random(seed));

                assertPairwiseHeadwaysRespected(
                        List.of(new SamplingRequestSpec(A, 0), new SamplingRequestSpec(B, 0)), results, 1000,
                        ALTERNATING_ONLY);

                // reconstruct the cyclic product order: it must alternate
                List<TimedEntry> entries = new ArrayList<>();
                results.get(0).forEach(d -> entries.add(new TimedEntry(d, A)));
                results.get(1).forEach(d -> entries.add(new TimedEntry(d, B)));
                entries.sort(Comparator.comparingDouble(TimedEntry::time));
                for (int i = 0; i < entries.size(); i++) {
                    assertNotEquals(entries.get(i).product(), entries.get((i + 1) % entries.size()).product(),
                            "Seed " + seed + ": consecutive same-product entries in the only-alternating setup.");
                }
            }
        }

        @Test
        @DisplayName("All feasible buckets appear across seeds (no degenerate collapse)")
        void testAllBucketsCovered() {
            // three distinct products, ample slack: both anchored cyclic orders are feasible.
            // one shared Random across draws — fresh sequential seeds share their first coin flip
            // (Java LCG top-bit pathology) and would fake a bucket collapse
            Product c = Product.builder().id("C").description("c").minHeadway(100).build();
            Set<String> observedOrders = new HashSet<>();
            Random random = new Random(SEED);

            for (int draw = 0; draw < 100; draw++) {
                PeriodOccupancy occupancy = new PeriodOccupancy(3600);
                List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                        new DepartureSamplingStrategy.SamplingRequest(1, 0, occupancy, 0.0, A),
                        new DepartureSamplingStrategy.SamplingRequest(1, 0, occupancy, 0.0, B),
                        new DepartureSamplingStrategy.SamplingRequest(1, 0, occupancy, 0.0, c));
                List<List<Double>> results = strategy.sampleDepartureBatch(requests, 3600, 3600, random);

                record Entry(double time, String id) {
                }
                List<Entry> entries = new ArrayList<>();
                entries.add(new Entry(results.get(0).getFirst(), "A"));
                entries.add(new Entry(results.get(1).getFirst(), "B"));
                entries.add(new Entry(results.get(2).getFirst(), "C"));
                entries.sort(Comparator.comparingDouble(Entry::time));

                // normalize the cyclic order to start at A
                int aIndex = 0;
                for (int i = 0; i < 3; i++) {
                    if (entries.get(i).id().equals("A")) {
                        aIndex = i;
                    }
                }
                observedOrders.add(entries.get(aIndex).id() + entries.get((aIndex + 1) % 3).id()
                        + entries.get((aIndex + 2) % 3).id());
            }

            assertEquals(Set.of("ABC", "ACB"), observedOrders,
                    "Both cyclic orders must be found across seeds — buckets must not collapse.");
        }

        @Test
        @DisplayName("Throws deterministically when no ordering fits")
        void testThrowsWhenNoOrderFeasible() {
            SequenceStratifiedDepartureSampling alternating =
                    new SequenceStratifiedDepartureSampling(ALTERNATING_ONLY);
            // even the best order (alternating) needs 400 s but the period has only 350 s
            PeriodOccupancy occupancy = new PeriodOccupancy(350);
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, B));
            assertThrows(InfeasibleScheduleException.class,
                    () -> alternating.sampleDepartureBatch(requests, 350, 700, new Random(SEED)));
            assertFalse(alternating.mayFailSpuriously());
        }

        @Test
        @DisplayName("Exact fit (zero slack) places trains back to back in the only feasible order")
        void testExactFit() {
            HeadwayModel model = HeadwayModel.fromMatrix(Map.of(
                    "A", Map.of("A", 900)), HeadwayModel.fromLeaderScalars());
            SequenceStratifiedDepartureSampling exact = new SequenceStratifiedDepartureSampling(model);

            PeriodOccupancy occupancy = new PeriodOccupancy(1800);
            List<List<Double>> results = exact.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, A)), 1800, 1800,
                    new Random(SEED));

            List<Double> departures = results.getFirst();
            assertEquals(2, departures.size());
            double gap = departures.get(1) - departures.get(0);
            assertEquals(900.0, Math.min(gap, 1800 - gap), 1.0);
        }
    }

    @Nested
    class CoreBehaviorTests {

        @Test
        @DisplayName("Pairwise headways hold at the entry despite different approach times")
        void testApproachTimesRespected() {
            SequenceStratifiedDepartureSampling alternating =
                    new SequenceStratifiedDepartureSampling(ALTERNATING_ONLY);
            PeriodOccupancy occupancy = new PeriodOccupancy(1000);
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 700.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 150.0, B));
            List<List<Double>> results = alternating.sampleDepartureBatch(requests, 1000, 1000, new Random(SEED));

            assertPairwiseHeadwaysRespected(
                    List.of(new SamplingRequestSpec(A, 700), new SamplingRequestSpec(B, 150)), results, 1000,
                    ALTERNATING_ONLY);
        }

        @Test
        @DisplayName("Same seed reproduces the same batch")
        void testDeterminism() {
            List<List<Double>> first = sampleTwoProducts(new Random(SEED));
            List<List<Double>> second = sampleTwoProducts(new Random(SEED));
            assertEquals(first, second);
        }

        private List<List<Double>> sampleTwoProducts(Random random) {
            PeriodOccupancy occupancy = new PeriodOccupancy(1800);
            return strategy.sampleDepartureBatch(List.of(
                    new DepartureSamplingStrategy.SamplingRequest(3, 0, occupancy, 0.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, B)), 1800, 3600, random);
        }

        @Test
        @DisplayName("The pattern repeats every period and all times are whole seconds")
        void testTilingAndRounding() {
            PeriodOccupancy occupancy = new PeriodOccupancy(1000);
            List<List<Double>> results = strategy.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, A)), 1000, 2500,
                    new Random(SEED));

            List<Double> departures = results.getFirst();
            assertFalse(departures.isEmpty());
            for (double departure : departures) {
                assertEquals(0.0, departure - Math.floor(departure), "Departures must be whole seconds.");
                assertTrue(departure < 2500);
            }
            List<Double> firstPeriod = departures.stream().filter(d -> d < 1000).toList();
            List<Double> secondPeriod =
                    departures.stream().filter(d -> d >= 1000 && d < 2000).map(d -> d - 1000).toList();
            assertEquals(firstPeriod, secondPeriod, "The relative offsets must repeat each period.");
        }

        @Test
        @DisplayName("Trains per request are preserved")
        void testRequestAmountsPreserved() {
            PeriodOccupancy occupancy = new PeriodOccupancy(1800);
            List<List<Double>> results = strategy.sampleDepartureBatch(List.of(
                    new DepartureSamplingStrategy.SamplingRequest(3, 0, occupancy, 0.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, B)), 1800, 1800,
                    new Random(SEED));

            assertEquals(3, results.get(0).size());
            assertEquals(2, results.get(1).size());
        }

        @Test
        @DisplayName("Rotation spreads entries over the whole period (no bias toward 0)")
        void testRotationRemovesBias() {
            double sum = 0;
            int seeds = 200;
            for (int seed = 0; seed < seeds; seed++) {
                PeriodOccupancy occupancy = new PeriodOccupancy(3600);
                List<List<Double>> results = strategy.sampleDepartureBatch(
                        List.of(new DepartureSamplingStrategy.SamplingRequest(1, 0, occupancy, 0.0, A)), 3600, 3600,
                        new Random(seed));
                sum += results.getFirst().getFirst();
            }
            double mean = sum / seeds;
            assertTrue(mean > 3600 * 0.25 && mean < 3600 * 0.75,
                    "Mean entry across seeds should sit in a central band, but was " + mean);
        }
    }

    @Nested
    class IndependentTrackerTests {

        @Test
        @DisplayName("Distinct trackers (directions) are placed independently")
        void testIndependentTrackers() {
            // each direction alone fits, the combined occupation would not
            HeadwayModel model = HeadwayModel.fromMatrix(Map.of(
                    "A", Map.of("A", 1700)), HeadwayModel.fromLeaderScalars());
            SequenceStratifiedDepartureSampling tight = new SequenceStratifiedDepartureSampling(model);

            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, new PeriodOccupancy(3600), 0.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, new PeriodOccupancy(3600), 0.0, A));

            List<List<Double>> results = tight.sampleDepartureBatch(requests, 3600, 3600, new Random(SEED));
            for (List<Double> departures : results) {
                assertEquals(2, departures.size());
                double gap = departures.get(1) - departures.get(0);
                assertTrue(Math.min(gap, 3600 - gap) >= 1700 - 1,
                        "Spacing must hold within each independent tracker group.");
            }
        }
    }

    @Test
    @DisplayName("Feasible sequences observed across seeds match the enumerator's buckets exactly")
    void testObservedOrdersMatchEnumeration() {
        // 2xA + 1xB with symmetric small headways: anchored orders A-A-B and A-B-A are both feasible
        Set<String> observed = new HashSet<>();
        for (int seed = 0; seed < 100; seed++) {
            PeriodOccupancy occupancy = new PeriodOccupancy(1800);
            List<List<Double>> results = strategy.sampleDepartureBatch(List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 0, occupancy, 0.0, A),
                    new DepartureSamplingStrategy.SamplingRequest(1, 0, occupancy, 0.0, B)), 1800, 1800,
                    new Random(seed));

            List<TimedEntry> entries = new ArrayList<>();
            results.get(0).forEach(d -> entries.add(new TimedEntry(d, A)));
            results.get(1).forEach(d -> entries.add(new TimedEntry(d, B)));
            entries.sort(Comparator.comparingDouble(TimedEntry::time));
            observed.add(entries.stream().map(e -> e.product().getId()).collect(Collectors.joining("")));
        }

        // linear reads of the cyclic orders: {AAB, ABA, BAA} all encode the same necklace A-A-B;
        // with ample slack every rotation can occur, and there is only one distinct necklace
        assertEquals(Set.of("AAB", "ABA", "BAA"), observed);
    }
}
