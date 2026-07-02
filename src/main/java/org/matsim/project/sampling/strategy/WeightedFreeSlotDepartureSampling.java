package org.matsim.project.sampling.strategy;

import org.matsim.project.sampling.InfeasibleScheduleException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * A sampling strategy that generates a repeating pattern of departure times using weighted free-slot placement.
 * <p>
 * The sampled instants are <em>block entry times</em>: each train occupies the block entry for a fixed
 * duration (typically the product's minimum headway) from the moment it first enters the entry link.
 * Entry times are placed one at a time within the initial period: the free slots between already-placed
 * occupations are computed cyclically (the stretch after the last occupation wraps across the period
 * boundary and joins the stretch before the first one, since the sampled pattern repeats every period),
 * a slot is chosen with probability proportional to its slack (slot length minus the new occupation),
 * and the entry time is sampled uniformly within the feasible range of the chosen slot. When only
 * exact fits remain (zero total slack), one of them is chosen at random. The returned schedule
 * departure times are the placed entry times shifted earlier by each route's unconstrained approach
 * time to the entry link (cyclically within the period), so the headway constraint holds where it is
 * measured — at the block entry — regardless of how fast each product reaches it.
 * <p>
 * When several routes are sampled together via {@link #sampleDepartureBatch}, the individual trains of
 * all requests are placed in a globally shuffled order, so no product is systematically placed into an
 * emptier period than another.
 * <p>
 * Unlike {@link RandomDepartureSampling}, which draws each departure uniformly over the whole period and
 * therefore allows arbitrary clustering, this strategy guarantees the occupation time between consecutive
 * departures and prefers slots with more slack, spreading departures more evenly across the period. With
 * zero occupation the slack weighting degenerates to uniform sampling over the period.
 * <p>
 * If the remaining free slots cannot fit all requested departures, an {@link InfeasibleScheduleException}
 * is thrown — the caller may retry with fresh randomness, since a failure can be caused by unlucky
 * fragmentation rather than a fundamentally overfull period.
 * <p>
 * The resulting pattern of offsets is generated once and repeated for all subsequent periods throughout
 * the simulation's duration. All final departure times are rounded to the nearest whole second.
 */
public class WeightedFreeSlotDepartureSampling implements DepartureSamplingStrategy {

    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random) {
        return sampleDepartures(n, period, time, random, 0.0, new PeriodOccupancy(period));
    }

    /**
     * Convenience overload for a single route; see {@link #sampleDepartureBatch}.
     */
    public List<Double> sampleDepartures(int n, int period, int time, Random random, double occupation,
                                         PeriodOccupancy periodOccupancy) {
        return sampleDepartureBatch(List.of(new SamplingRequest(n, occupation, periodOccupancy)), period, time,
                random).getFirst();
    }

    @Override
    public List<List<Double>> sampleDepartureBatch(List<SamplingRequest> requests, int period, int time,
                                                   Random random) {
        for (SamplingRequest request : requests) {
            if (request.n() <= 0 || time <= 0 || period <= 0) {
                throw new IllegalArgumentException(
                        String.format("Invalid sampling parameters: n=%d, period=%d, time=%d — all must be positive.",
                                request.n(), period, time));
            }
            if (request.occupation() < 0) {
                throw new IllegalArgumentException("Occupation must not be negative, got: " + request.occupation());
            }
            if (request.approachTime() < 0) {
                throw new IllegalArgumentException(
                        "Approach time must not be negative, got: " + request.approachTime());
            }
        }

        // one entry per train, globally shuffled so no request is systematically placed into an
        // emptier period than another
        List<Integer> placementOrder = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            for (int t = 0; t < requests.get(i).n(); t++) {
                placementOrder.add(i);
            }
        }
        if (requests.size() > 1) {
            Collections.shuffle(placementOrder, random);
        }

        // place one train at a time against its request's (possibly shared) occupancy
        List<List<Double>> offsetsPerRequest = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            offsetsPerRequest.add(new ArrayList<>());
        }
        for (int requestIndex : placementOrder) {
            SamplingRequest request = requests.get(requestIndex);
            double entryOffset = placeOne(period, request.occupation(), request.periodOccupancy(), random);

            // the placed offset is the block entry time; the schedule departure is earlier by the
            // route's approach time, wrapped cyclically within the period
            double departureOffset = ((entryOffset - request.approachTime()) % period + period) % period;
            offsetsPerRequest.get(requestIndex).add(departureOffset);
        }

        // sort each request's offsets and repeat the pattern across the simulation duration
        return offsetsPerRequest.stream().map(offsets -> tile(offsets, period, time)).toList();
    }

    private double placeOne(int period, double occupation, PeriodOccupancy periodOccupancy, Random random) {
        List<PeriodOccupancy.FreeSlot> slots = periodOccupancy.freeSlots(occupation);
        if (slots.isEmpty()) {
            throw new InfeasibleScheduleException(
                    String.format("No free slot for a departure with occupation %.0f s in period of %d s.", occupation,
                            period));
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
        periodOccupancy.add(offset, occupation);
        return offset;
    }

    private List<Double> tile(List<Double> offsets, int period, int time) {
        int periodsToGenerate = (time + period - 1) / period;
        List<Double> sortedOffsets = offsets.stream().sorted().toList();

        return IntStream.range(0, periodsToGenerate)
                .boxed()
                .flatMap(p -> sortedOffsets.stream().map(d -> d + (double) p * period))
                .filter(departureTime -> departureTime < time)
                .map(d -> (double) Math.round(d))
                .toList();
    }
}
