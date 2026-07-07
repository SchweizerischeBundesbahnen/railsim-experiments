package org.matsim.project.sampling.strategy;

import lombok.extern.log4j.Log4j2;
import org.matsim.project.analysis.flexibility.SequenceEnumerator;
import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.sampling.InfeasibleScheduleException;
import org.matsim.project.scenario.plan.Product;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * A sampling strategy that stratifies by the cyclic <em>entry ordering</em> of products (the
 * "bucket") and samples exactly uniformly within the chosen ordering's feasible region.
 * <p>
 * Like {@link HeadwayReservationDepartureSampling}, the sampled instants are block entry times and
 * the feasible region for a fixed cyclic order is a simplex reachable by the spacing construction
 * (iid uniforms in the slack, sorted, plus the cumulative reserved headways, plus one shared
 * rotation). Two things differ:
 * <ol>
 * <li><b>Pairwise headways.</b> The reservation between consecutive trains is
 * {@code headwayModel.headway(leader, follower)} instead of a per-train scalar, so the train order
 * changes the total reserved time and hence the slack. Orders now have different feasibility and
 * robustness — which is the property being studied.</li>
 * <li><b>Explicit order selection.</b> Instead of an implicit uniform shuffle, the cyclic order is
 * drawn uniformly from the <em>feasible</em> orderings enumerated by {@link SequenceEnumerator}
 * (anchored to remove rotational symmetry). Every bucket that admits a conflict-free timetable is
 * therefore sampled with equal probability, at any density up to zero slack — no rejection, no
 * retries, and dense setups no longer collapse onto a single repeatedly-found timetable.</li>
 * </ol>
 * The feasibility check is exact when the orderings can be enumerated within the cap: a thrown
 * {@link InfeasibleScheduleException} then means no ordering fits, so {@link #mayFailSpuriously()}
 * is {@code false}. Beyond the cap the enumerator samples orderings uniformly instead; failure is
 * then still overwhelmingly likely to be fundamental.
 * <p>
 * Requests sharing one {@link PeriodOccupancy} tracker (by identity) form one reservation group per
 * direction, exactly like the other occupation-aware strategies. Every request in a group must
 * carry its {@link Product}. Returned departure times are the placed entry times shifted earlier by
 * each route's approach time (cyclically), the pattern repeats every period, and all times are
 * rounded to whole seconds.
 */
@Log4j2
public class SequenceStratifiedDepartureSampling implements DepartureSamplingStrategy {

    private final HeadwayModel headwayModel;
    private final int enumerationCap;

    public SequenceStratifiedDepartureSampling(HeadwayModel headwayModel) {
        this(headwayModel, SequenceEnumerator.DEFAULT_CAP);
    }

    public SequenceStratifiedDepartureSampling(HeadwayModel headwayModel, int enumerationCap) {
        if (headwayModel == null) {
            throw new IllegalArgumentException("A headway model is required for sequence-stratified sampling.");
        }
        this.headwayModel = headwayModel;
        this.enumerationCap = enumerationCap;
    }

    /**
     * Single-route convenience without product information degenerates to plain uniform sampling
     * (zero occupation), mirroring the contract of the other occupation-aware strategies.
     */
    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random) {
        return new HeadwayReservationDepartureSampling().sampleDepartures(n, period, time, random);
    }

    /**
     * Within the enumeration cap the feasibility verdict is exact — no ordering fits — so retrying
     * with fresh randomness cannot help.
     */
    @Override
    public boolean mayFailSpuriously() {
        return false;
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
            if (request.approachTime() < 0) {
                throw new IllegalArgumentException(
                        "Approach time must not be negative, got: " + request.approachTime());
            }
            if (request.product() == null) {
                throw new IllegalArgumentException(
                        "Sequence-stratified sampling requires the product on every sampling request.");
            }
        }

        // group requests sharing the same tracker instance (by identity), in first-appearance order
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

        return offsetsPerRequest.stream().map(offsets -> tile(offsets, period, time)).toList();
    }

    private void placeGroup(List<SamplingRequest> requests, List<Integer> group, int period, Random random,
                            List<List<Double>> offsetsPerRequest) {
        // trains per product, and which requests (routes) provide them
        Map<Product, Integer> counts = new HashMap<>();
        Map<Product, List<Integer>> requestIndicesPerProduct = new HashMap<>();
        for (int requestIndex : group) {
            SamplingRequest request = requests.get(requestIndex);
            counts.merge(request.product(), request.n(), Integer::sum);
            List<Integer> indices =
                    requestIndicesPerProduct.computeIfAbsent(request.product(), p -> new ArrayList<>());
            for (int t = 0; t < request.n(); t++) {
                indices.add(requestIndex);
            }
        }

        // enumerate the feasible cyclic orderings (buckets) and draw one uniformly
        SequenceEnumerator.Result enumeration =
                SequenceEnumerator.enumerate(counts, headwayModel, period, enumerationCap, true);
        if (enumeration.feasibleList() == null || enumeration.feasibleList().isEmpty()) {
            throw new InfeasibleScheduleException(String.format(
                    "No feasible entry ordering for %d trains in a period of %d s (best slack: %.0f s).",
                    enumeration.trains(), period, enumeration.bestSlack()));
        }
        int choice = random.nextInt(enumeration.feasibleList().size());
        List<Product> sequence = enumeration.decode(enumeration.feasibleList().get(choice));
        double slack = enumeration.feasibleSlacks().get(choice);

        // spacing construction within the chosen ordering: iid uniforms in the slack, sorted, plus
        // the cumulative pairwise reservations, plus one shared rotation for cyclic symmetry
        double[] sortedDraws = new double[sequence.size()];
        for (int i = 0; i < sortedDraws.length; i++) {
            sortedDraws[i] = random.nextDouble() * slack;
        }
        Arrays.sort(sortedDraws);
        double rotation = random.nextDouble() * period;

        // trains of the same product are interchangeable at entry; shuffle which request (route)
        // fills each of the product's positions so no route is systematically favored
        Map<Product, Deque<Integer>> assignment = new HashMap<>();
        requestIndicesPerProduct.forEach((product, indices) -> {
            Collections.shuffle(indices, random);
            assignment.put(product, new ArrayDeque<>(indices));
        });

        PeriodOccupancy periodOccupancy = requests.get(group.getFirst()).periodOccupancy();
        double cumulativeReserved = 0;
        for (int i = 0; i < sequence.size(); i++) {
            Product product = sequence.get(i);
            Product next = sequence.get((i + 1) % sequence.size());
            double reservation = headwayModel.headway(product, next);

            double entryOffset = (sortedDraws[i] + cumulativeReserved + rotation) % period;
            periodOccupancy.add(entryOffset, reservation);

            int requestIndex = assignment.get(product).removeFirst();
            double approachTime = requests.get(requestIndex).approachTime();
            double departureOffset = ((entryOffset - approachTime) % period + period) % period;
            offsetsPerRequest.get(requestIndex).add(departureOffset);

            cumulativeReserved += reservation;
        }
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
