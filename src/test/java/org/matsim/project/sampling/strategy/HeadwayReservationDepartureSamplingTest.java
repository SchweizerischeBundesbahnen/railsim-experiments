package org.matsim.project.sampling.strategy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.matsim.project.sampling.InfeasibleScheduleException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class HeadwayReservationDepartureSamplingTest {

    public static final int SEED = 42;
    private HeadwayReservationDepartureSampling strategy;

    @BeforeEach
    void setUp() {
        strategy = new HeadwayReservationDepartureSampling();
    }

    private double minCyclicGap(List<Double> departures, int period) {
        double minGap = period - departures.getLast() + departures.getFirst();
        for (int i = 0; i < departures.size() - 1; i++) {
            minGap = Math.min(minGap, departures.get(i + 1) - departures.get(i));
        }
        return minGap;
    }

    @Nested
    class InvalidParametersTests {

        @Test
        void testNonPositiveParametersThrow() {
            assertThrows(IllegalArgumentException.class, () -> strategy.sampleDepartures(0, 3600, 7200, new Random()));
            assertThrows(IllegalArgumentException.class, () -> strategy.sampleDepartures(1, 0, 7200, new Random()));
            assertThrows(IllegalArgumentException.class, () -> strategy.sampleDepartures(1, 3600, 0, new Random()));
            assertThrows(IllegalArgumentException.class, () -> strategy.sampleDepartures(-1, 3600, 7200, new Random()));
        }

        @Test
        void testNegativeOccupationThrows() {
            assertThrows(IllegalArgumentException.class,
                    () -> strategy.sampleDepartures(1, 3600, 7200, new Random(), -1.0, new PeriodOccupancy(3600)));
        }

        @Test
        void testNegativeApproachTimeThrows() {
            assertThrows(IllegalArgumentException.class, () -> strategy.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(1, 0, new PeriodOccupancy(3600), -1.0)),
                    3600, 7200, new Random()));
        }
    }

    @Nested
    class CoreFunctionalityTests {

        @Test
        void testAllDeparturesAreSortedAndWithinTime() {
            int time = 7200;
            List<Double> departures = strategy.sampleDepartures(10, 1800, time, new Random(SEED));
            assertFalse(departures.isEmpty());
            for (int i = 0; i < departures.size() - 1; i++) {
                assertTrue(departures.get(i) <= departures.get(i + 1), "Departures should be sorted.");
            }
            assertTrue(departures.getLast() < time, "All departures must be before the end time.");
        }

        @Test
        void testAllDeparturesAreWholeSeconds() {
            List<Double> departures = strategy.sampleDepartures(7, 1800, 5000, new Random(SEED));
            assertFalse(departures.isEmpty());
            for (double dep : departures) {
                assertEquals(0.0, dep - Math.floor(dep), "Departure time should be a whole number.");
            }
        }

        @Test
        void testRepeatingPatternBehavior() {
            int n = 3;
            int period = 1000;
            int time = 2500; // 2.5 periods

            // This test is the core behavioral contract of this strategy.
            List<Double> departures = strategy.sampleDepartures(n, period, time, new Random(SEED));

            // Get the rounded offsets from the first full period
            List<Double> firstPeriodOffsets = departures.stream().filter(d -> d < period).toList();

            // Get the rounded offsets from the second full period
            List<Double> secondPeriodOffsets = departures.stream()
                    .filter(d -> d >= period && d < 2 * period)
                    .map(d -> d - period)
                    .toList();

            assertEquals(n, firstPeriodOffsets.size());
            assertEquals(n, secondPeriodOffsets.size());

            // The key assertion: the pattern of relative times must be identical.
            for (int i = 0; i < n; i++) {
                assertEquals(firstPeriodOffsets.get(i), secondPeriodOffsets.get(i),
                        "The relative offsets in each full period must be identical.");
            }
        }

        @Test
        void testRotationRemovesBiasTowardPeriodStart() {
            int period = 3600;
            int occupation = 3000;
            int seeds = 200;

            // With one train and a large occupation, the slack is only 600 s. Without the shared
            // random rotation the entry time would be confined to [0, 600) with a mean near 300;
            // the rotation makes it uniform over the whole period, so the mean across many seeds
            // must land in a broad central band instead of clustering near the start.
            double sum = 0;
            for (int seed = 0; seed < seeds; seed++) {
                List<Double> departures = strategy.sampleDepartures(1, period, period, new Random(seed), occupation,
                        new PeriodOccupancy(period));
                assertEquals(1, departures.size());
                sum += departures.getFirst();
            }
            double mean = sum / seeds;
            assertTrue(mean > period * 0.25 && mean < period * 0.75,
                    "Mean smallest entry time across seeds should sit in a central band, but was " + mean + ".");
        }
    }

    @Nested
    class OccupationAwareTests {

        @Test
        void testMinimumSpacingRespectsOccupationUnlikeUniformSampling() {
            int n = 5;
            int period = 3600;
            int occupation = 400;
            int trials = 100;

            // Every headway-reservation draw must keep at least the occupation time between consecutive
            // departures (cyclically, -1 s rounding tolerance). Uniform random placement has no such
            // guarantee and violates it in most draws — that is the behavioral difference.
            RandomDepartureSampling uniformBaseline = new RandomDepartureSampling();
            int uniformViolations = 0;
            for (int seed = 0; seed < trials; seed++) {
                List<Double> departures = strategy.sampleDepartures(n, period, period, new Random(seed), occupation,
                        new PeriodOccupancy(period));
                assertEquals(n, departures.size());
                assertTrue(minCyclicGap(departures, period) >= occupation - 1,
                        "Consecutive departures must be at least the occupation time apart (seed " + seed + ").");

                if (minCyclicGap(uniformBaseline.sampleDepartures(n, period, period, new Random(seed)),
                        period) < occupation - 1) {
                    uniformViolations++;
                }
            }
            assertTrue(uniformViolations > trials / 2,
                    "Uniform sampling should violate the minimum spacing in most draws, but violated only "
                            + uniformViolations + "/" + trials + ".");
        }

        @Test
        void testBatchPlacesAllProductsWithSharedOccupancy() {
            int period = 3600;
            PeriodOccupancy sharedOccupancy = new PeriodOccupancy(period);
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(3, 500, sharedOccupancy),
                    new DepartureSamplingStrategy.SamplingRequest(3, 300, sharedOccupancy));

            List<List<Double>> results = strategy.sampleDepartureBatch(requests, period, period, new Random(SEED));

            assertEquals(2, results.size());
            assertEquals(3, results.get(0).size());
            assertEquals(3, results.get(1).size());
            assertOccupationsRespected(results.get(0), 500, results.get(1), 300, period);

            // same seed must reproduce the exact same batch (fresh tracker, fresh Random)
            PeriodOccupancy freshOccupancy = new PeriodOccupancy(period);
            List<List<Double>> reproduced = strategy.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(3, 500, freshOccupancy),
                            new DepartureSamplingStrategy.SamplingRequest(3, 300, freshOccupancy)),
                    period, period, new Random(SEED));
            assertEquals(results, reproduced);
        }

        @Test
        void testSharedOccupancySpacingHoldsAcrossManySeeds() {
            int period = 3600;
            for (int seed = 0; seed < 100; seed++) {
                PeriodOccupancy sharedOccupancy = new PeriodOccupancy(period);
                List<List<Double>> results = strategy.sampleDepartureBatch(
                        List.of(new DepartureSamplingStrategy.SamplingRequest(3, 500, sharedOccupancy),
                                new DepartureSamplingStrategy.SamplingRequest(3, 300, sharedOccupancy)),
                        period, period, new Random(seed));
                assertOccupationsRespected(results.get(0), 500, results.get(1), 300, period);
            }
        }

        @Test
        void testIndependentTrackersFormSeparateGroups() {
            int period = 3600;
            // 2 x 1700 s per tracker fits its own period, although the combined 6800 s would not:
            // requests with distinct trackers must be reserved independently, never against each other
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(2, 1700, new PeriodOccupancy(period)),
                    new DepartureSamplingStrategy.SamplingRequest(2, 1700, new PeriodOccupancy(period)));

            List<List<Double>> results = strategy.sampleDepartureBatch(requests, period, period, new Random(SEED));

            assertEquals(2, results.size());
            for (List<Double> departures : results) {
                assertEquals(2, departures.size());
                assertTrue(minCyclicGap(departures, period) >= 1700 - 1,
                        "Spacing must hold within each independent tracker group.");
            }
        }

        @Test
        void testApproachTimeShiftsDepartureEarlier() {
            int period = 3600;
            List<Double> unshifted = strategy.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(1, 0, new PeriodOccupancy(period))), period,
                    period, new Random(SEED)).getFirst();
            List<Double> shifted = strategy.sampleDepartureBatch(
                    List.of(new DepartureSamplingStrategy.SamplingRequest(1, 0, new PeriodOccupancy(period), 100)),
                    period, period, new Random(SEED)).getFirst();

            // same seed places the same entry time; the departure moves earlier by the approach time
            assertEquals((unshifted.getFirst() - 100 + period) % period, shifted.getFirst());
        }

        @Test
        void testEntrySpacingRespectedDespiteDifferentApproachTimes() {
            int period = 3600;
            int approachA = 700;
            int approachB = 150;
            PeriodOccupancy sharedOccupancy = new PeriodOccupancy(period);
            List<DepartureSamplingStrategy.SamplingRequest> requests = List.of(
                    new DepartureSamplingStrategy.SamplingRequest(3, 500, sharedOccupancy, approachA),
                    new DepartureSamplingStrategy.SamplingRequest(3, 300, sharedOccupancy, approachB));

            List<List<Double>> results = strategy.sampleDepartureBatch(requests, period, period, new Random(SEED));

            // the guarantee holds at the block entry, not at the origin: reconstruct entry times
            // from the returned departures and check the occupations there
            List<Double> entriesA = results.get(0).stream().map(d -> (d + approachA) % period).toList();
            List<Double> entriesB = results.get(1).stream().map(d -> (d + approachB) % period).toList();
            assertOccupationsRespected(entriesA, 500, entriesB, 300, period);
        }

        // each departure must keep its own occupation clear until the next one (cyclically)
        private void assertOccupationsRespected(List<Double> productA, int occupationA, List<Double> productB,
                                                int occupationB, int period) {
            record TimedDeparture(double time, int occupation) {
            }
            List<TimedDeparture> all = new ArrayList<>();
            productA.forEach(d -> all.add(new TimedDeparture(d, occupationA)));
            productB.forEach(d -> all.add(new TimedDeparture(d, occupationB)));
            all.sort(Comparator.comparingDouble(TimedDeparture::time));

            for (int i = 0; i < all.size(); i++) {
                TimedDeparture current = all.get(i);
                double next = (i < all.size() - 1) ? all.get(i + 1).time() : all.get(0).time() + period;
                assertTrue(next - current.time() >= current.occupation() - 1,
                        String.format("Departure at %.0f (occ %d) is followed too closely at %.0f.", current.time(),
                                current.occupation(), next));
            }
        }

        @Test
        void testThrowsWhenPeriodCannotFitAllDepartures() {
            // 10 x 400 s = 4000 s of occupation cannot fit into a 3600 s period
            assertThrows(InfeasibleScheduleException.class,
                    () -> strategy.sampleDepartures(10, 3600, 3600, new Random(SEED), 400,
                            new PeriodOccupancy(3600)));
        }

        @Test
        void testExactFitPlacesDeparturesBackToBack() {
            int period = 3600;
            // two departures occupying 1800 s each fill the period exactly: zero slack forces them
            // to land exactly opposite each other (only the shared rotation is random)
            List<Double> departures = strategy.sampleDepartures(2, period, period, new Random(SEED), 1800,
                    new PeriodOccupancy(period));

            assertEquals(2, departures.size());
            assertEquals(1800, minCyclicGap(departures, period));
        }

        @Test
        void testDeclaresDeterministicFeasibility() {
            // callers use this flag to skip retries: a failed sample can never succeed on retry
            assertFalse(strategy.mayFailSpuriously());
            assertTrue(new WeightedFreeSlotDepartureSampling().mayFailSpuriously(),
                    "The greedy strategy must keep the retry-friendly default.");
        }

        @Test
        void testNeverThrowsUnderHighUtilization() {
            int n = 6;
            int period = 3600;
            int occupation = 590; // 6 x 590 = 3540 s reserved, only 60 s of slack
            int seeds = 500;

            // The feasibility check is deterministic: total occupation <= period is the only
            // requirement, so a feasible instance can never fail, whatever the randomness. This is
            // the key advantage over the greedy weighted free-slot strategy, whose slot-by-slot
            // placement can fragment a nearly-full period on an unlucky draw and throw
            // InfeasibleScheduleException even though a valid configuration exists — forcing callers
            // to retry. Here zero failures across many seeds are guaranteed by construction.
            for (int seed = 0; seed < seeds; seed++) {
                final int currentSeed = seed;
                List<Double> departures = assertDoesNotThrow(
                        () -> strategy.sampleDepartures(n, period, period, new Random(currentSeed), occupation,
                                new PeriodOccupancy(period)),
                        "Feasible high-utilization instance must never throw.");
                assertEquals(n, departures.size());
                assertTrue(minCyclicGap(departures, period) >= occupation - 1,
                        "Minimum spacing must hold even at high utilization (seed " + seed + ").");
            }
        }
    }

    @Nested
    class EdgeCaseTests {

        @Test
        void testTimeIsShorterThanPeriod() {
            int n = 5;
            int period = 3600;
            int time = 1000;

            List<Double> departures = strategy.sampleDepartures(n, period, time, new Random(SEED));

            // We don't assert the exact number, but we check the properties.
            assertAll("Properties for short simulation time", () -> assertTrue(departures.size() <= n),
                    () -> assertTrue(departures.stream().allMatch(d -> d < time)));
        }

        @Test
        void testTimeIsNotMultipleOfPeriod() {
            int n = 3;
            int period = 1000;
            int time = 2500; // 2.5 periods

            List<Double> departures = strategy.sampleDepartures(n, period, time, new Random(SEED));

            long fullPeriods = time / period;
            long expectedInFullPeriods = n * fullPeriods;
            long departuresInPartialPeriod = departures.stream().filter(d -> d >= fullPeriods * period).count();

            assertAll("Properties for non-multiple time", () -> assertTrue(departures.size() >= expectedInFullPeriods),
                    () -> assertTrue(departures.size() <= expectedInFullPeriods + n),
                    () -> assertTrue(departuresInPartialPeriod <= n),
                    () -> assertTrue(departures.stream().allMatch(d -> d < time)));
        }

        @Test
        void testSingleDeparturePerPeriod() {
            int period = 1000;
            List<Double> departures = strategy.sampleDepartures(1, period, 3000, new Random(SEED));

            assertEquals(3, departures.size());
            assertEquals(departures.get(0) + period, departures.get(1));
            assertEquals(departures.get(1) + period, departures.get(2));
        }

        @Test
        void testNoDeparturesGeneratedWhenTimeIsTooShort() {
            // With a given seed, the earliest placed departure might be late in the period.
            // If time is shorter than that first departure, the list should be empty.
            // This is probabilistic, but with a fixed seed it's a valid test.
            List<Double> departures = strategy.sampleDepartures(5, 3600, 80, new Random(SEED));
            assertTrue(departures.isEmpty());
        }
    }
}
