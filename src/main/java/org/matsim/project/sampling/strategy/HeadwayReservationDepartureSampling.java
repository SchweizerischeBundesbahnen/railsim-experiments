package org.matsim.project.sampling.strategy;

import org.matsim.project.sampling.InfeasibleScheduleException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * A sampling strategy that generates a repeating pattern of departure times using exact, closed-form
 * headway reservation.
 * <p>
 * Like {@link WeightedFreeSlotDepartureSampling}, the sampled instants are <em>block entry times</em>
 * and each train keeps its occupation (typically the product's minimum headway) clear until the next
 * entry, cyclically within the period. Unlike that strategy, placements are not chosen greedily one
 * slot at a time: the whole configuration is drawn in one shot, exactly uniformly over the set of all
 * valid configurations, via the classic spacing (order-statistics) construction for cyclically spaced
 * points on a circle:
 * <ol>
 * <li>All trains sharing one {@link PeriodOccupancy} tracker are flattened into one list and shuffled,
 * fixing the cyclic order in which they appear (occupations can differ between trains, so the order
 * determines how much time each one reserves before the next).</li>
 * <li>Every train reserves its own occupation before the next one, cyclically — including the wrap
 * from the last train back to the first — so the remaining slack is
 * {@code period - sum(occupations)}. If the slack is negative the period is fundamentally overfull
 * and an {@link InfeasibleScheduleException} is thrown. This upfront check is deterministic and
 * exact: it is the <em>only</em> way this strategy can fail, so callers never need retry logic.
 * {@link WeightedFreeSlotDepartureSampling}, by contrast, can fail spuriously under high utilization
 * when an unlucky sequence of greedy placements fragments the period, and relies on retries.</li>
 * <li>One iid uniform value in {@code [0, slack)} is drawn per train and the values are sorted; adding
 * back the cumulative reserved occupation along the shuffled order turns them into entry times. This
 * reduction — subtract the reserved headways, sample uniformly in the shrunk interval, sort, add the
 * headways back — is a bijection between the feasible region and a plain hypercube, which is what
 * makes the draw an exact, unbiased uniform sample rather than a heuristic.</li>
 * <li>One shared random rotation in {@code [0, period)} is added to the whole group. Without it the
 * smallest entry time would be statistically biased toward 0, breaking the cyclic symmetry the
 * repeating pattern relies on.</li>
 * </ol>
 * When several routes are sampled together via {@link #sampleDepartureBatch}, requests sharing the same
 * {@link PeriodOccupancy} instance (by identity) form one reservation group and are placed together as
 * above; distinct trackers are placed independently. Each placement is registered in its tracker to
 * honor the tracker's bookkeeping contract, although the placement math itself never consults it.
 * <p>
 * <b>Known limitation:</b> this strategy assumes every {@link PeriodOccupancy} tracker it receives is
 * empty — the reservation math accounts only for the trains placed in the current call. This matches
 * how it is invoked today (trackers are constructed fresh immediately before sampling); occupation
 * added by earlier, separate calls would not be respected.
 * <p>
 * The returned schedule departure times are the placed entry times shifted earlier by each route's
 * unconstrained approach time to the entry link (cyclically within the period), so the headway
 * constraint holds where it is measured — at the block entry. The resulting pattern of offsets is
 * generated once and repeated for all subsequent periods throughout the simulation's duration. All
 * final departure times are rounded to the nearest whole second.
 */
public class HeadwayReservationDepartureSampling implements DepartureSamplingStrategy {

    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random) {
        return sampleDepartures(n, period, time, random, 0.0, new PeriodOccupancy(period));
    }

    /**
     * The feasibility check is deterministic and exact: a sample only fails when the total occupation
     * exceeds the period, which no fresh randomness can change — retrying is pointless.
     */
    @Override
    public boolean mayFailSpuriously() {
        return false;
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

        // group requests sharing the same tracker instance (by identity); the reservation math runs
        // per group, in first-appearance order so results are reproducible for a given seed
        Map<PeriodOccupancy, List<Integer>> groupsByTracker = new IdentityHashMap<>();
        List<List<Integer>> orderedGroups = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            List<Integer> group = groupsByTracker.get(requests.get(i).periodOccupancy());
            if (group == null) {
                group = new ArrayList<>();
                groupsByTracker.put(requests.get(i).periodOccupancy(), group);
                orderedGroups.add(group);
            }
            group.add(i);
        }

        List<List<Double>> offsetsPerRequest = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            offsetsPerRequest.add(new ArrayList<>());
        }
        for (List<Integer> group : orderedGroups) {
            placeGroup(requests, group, period, random, offsetsPerRequest);
        }

        // sort each request's offsets and repeat the pattern across the simulation duration
        return offsetsPerRequest.stream().map(offsets -> tile(offsets, period, time)).toList();
    }

    private void placeGroup(List<SamplingRequest> requests, List<Integer> group, int period, Random random,
                            List<List<Double>> offsetsPerRequest) {
        // one entry per individual train; the shuffle fixes the cyclic order in which the trains
        // appear, which matters because occupations can differ between requests in the group
        List<TrainPlacement> trains = new ArrayList<>();
        for (int requestIndex : group) {
            SamplingRequest request = requests.get(requestIndex);
            for (int t = 0; t < request.n(); t++) {
                trains.add(new TrainPlacement(requestIndex, request.occupation(), request.approachTime()));
            }
        }
        Collections.shuffle(trains, random);

        double totalReserved = trains.stream().mapToDouble(TrainPlacement::occupation).sum();
        double slack = period - totalReserved;
        if (slack < 0) {
            throw new InfeasibleScheduleException(
                    String.format("Total occupation %.0f s of %d departures exceeds the period of %d s.",
                            totalReserved, trains.size(), period));
        }

        // spacing construction: iid uniform draws in the slack, sorted, plus the cumulative reserved
        // occupation along the shuffled order — an exact uniform sample over the feasible region
        double[] sortedDraws = new double[trains.size()];
        for (int i = 0; i < sortedDraws.length; i++) {
            sortedDraws[i] = random.nextDouble() * slack;
        }
        Arrays.sort(sortedDraws);

        // one shared rotation restores cyclic symmetry: without it the smallest entry time would be
        // biased toward 0
        double rotation = random.nextDouble() * period;

        double cumulativeReserved = 0;
        PeriodOccupancy periodOccupancy = requests.get(group.getFirst()).periodOccupancy();
        for (int i = 0; i < trains.size(); i++) {
            TrainPlacement train = trains.get(i);
            double entryOffset = (sortedDraws[i] + cumulativeReserved + rotation) % period;
            periodOccupancy.add(entryOffset, train.occupation());

            // the placed offset is the block entry time; the schedule departure is earlier by the
            // route's approach time, wrapped cyclically within the period
            double departureOffset = ((entryOffset - train.approachTime()) % period + period) % period;
            offsetsPerRequest.get(train.requestIndex()).add(departureOffset);

            cumulativeReserved += train.occupation();
        }
    }

    private record TrainPlacement(int requestIndex, double occupation, double approachTime) {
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
