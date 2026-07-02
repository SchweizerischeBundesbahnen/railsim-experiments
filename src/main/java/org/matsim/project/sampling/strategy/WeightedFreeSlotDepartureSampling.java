package org.matsim.project.sampling.strategy;

import org.matsim.project.sampling.InfeasibleScheduleException;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * A sampling strategy that generates a repeating pattern of departure times using weighted free-slot placement.
 * <p>
 * Each departure occupies the track for a fixed duration (typically the product's minimum headway).
 * Departures are placed one at a time within the initial period: the free slots between already-placed
 * occupations are computed cyclically (the stretch after the last occupation wraps across the period
 * boundary and joins the stretch before the first one, since the sampled pattern repeats every period),
 * a slot is chosen with probability proportional to its slack (slot length minus the new occupation),
 * and the departure time is sampled uniformly within the feasible range of the chosen slot. When only
 * exact fits remain (zero total slack), one of them is chosen at random.
 * <p>
 * Unlike {@link RandomDepartureSampling}, which draws each departure uniformly over the whole period and
 * therefore allows arbitrary clustering, this strategy guarantees the occupation time between consecutive
 * departures and prefers slots with more slack, spreading departures more evenly across the period. With
 * zero occupation the slack weighting degenerates to uniform sampling over the period.
 * <p>
 * A shared {@link PeriodOccupancy} allows several calls (e.g. one per product with its own occupation) to
 * block each other. If the remaining free slots cannot fit all requested departures, an
 * {@link InfeasibleScheduleException} is thrown — the caller may retry with fresh randomness, since a
 * failure can be caused by unlucky fragmentation rather than a fundamentally overfull period.
 * <p>
 * The resulting pattern of offsets is generated once and repeated for all subsequent periods throughout
 * the simulation's duration. All final departure times are rounded to the nearest whole second.
 */
public class WeightedFreeSlotDepartureSampling implements DepartureSamplingStrategy {

    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random) {
        return sampleDepartures(n, period, time, random, 0.0, new PeriodOccupancy(period));
    }

    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random, double occupation,
                                         PeriodOccupancy periodOccupancy) {
        if (n <= 0 || time <= 0 || period <= 0) {
            throw new IllegalArgumentException(
                    String.format("Invalid sampling parameters: n=%d, period=%d, time=%d — all must be positive.", n,
                            period, time));
        }
        if (occupation < 0) {
            throw new IllegalArgumentException("Occupation must not be negative, got: " + occupation);
        }

        // determine number of periods to cover the entire simulation time
        int periodsToGenerate = (time + period - 1) / period;

        // place n departure offsets ONCE within [0, period) using weighted free-slot placement
        List<Double> departureOffsets = placeOffsets(n, period, occupation, periodOccupancy, random);

        // repeat the pattern for all needed periods, cutoff at simulation time
        return IntStream.range(0, periodsToGenerate)
                .boxed()
                .flatMap(p -> departureOffsets.stream().map(d -> d + (double) p * period))
                .filter(departureTime -> departureTime < time)
                .map(d -> (double) Math.round(d))
                .toList();
    }

    private List<Double> placeOffsets(int n, int period, double occupation, PeriodOccupancy periodOccupancy,
                                      Random random) {
        List<Double> offsets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            List<PeriodOccupancy.FreeSlot> slots = periodOccupancy.freeSlots(occupation);
            if (slots.isEmpty()) {
                throw new InfeasibleScheduleException(String.format(
                        "No free slot for departure %d of %d with occupation %.0f s in period of %d s.", i + 1, n,
                        occupation, period));
            }

            double totalSlack = slots.stream().mapToDouble(PeriodOccupancy.FreeSlot::slack).sum();

            double offset;
            if (totalSlack <= 0) {
                // only exact fits remain: pick one of them at random
                offset = slots.get(random.nextInt(slots.size())).start();
            } else {
                // choose a slot with probability proportional to its slack, then sample uniformly within it
                double r = random.nextDouble() * totalSlack;
                PeriodOccupancy.FreeSlot chosen = slots.getLast();
                for (PeriodOccupancy.FreeSlot slot : slots) {
                    r -= slot.slack();
                    if (r < 0) {
                        chosen = slot;
                        break;
                    }
                }
                offset = chosen.start() + random.nextDouble() * chosen.slack();
            }

            offset = offset % period;
            offsets.add(offset);
            periodOccupancy.add(offset, occupation);
        }
        offsets.sort(Double::compareTo);
        return offsets;
    }
}
