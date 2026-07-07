package org.matsim.project.sampling.strategy;

import org.matsim.project.scenario.plan.Product;

import java.util.List;
import java.util.Random;

/**
 * Defines a strategy for sampling departure times.
 */
@FunctionalInterface
public interface DepartureSamplingStrategy {

    /**
     * Generates a list of departure times.
     *
     * @param n      The number of departures to sample per period.
     * @param period The time period in seconds over which 'n' departures are distributed.
     *               This pattern is repeated for the entire simulation duration.
     * @param time   The total duration of the simulation in seconds.
     * @param random A random number generator for reproducibility.
     * @return A list of absolute departure times in seconds from the start of the simulation.
     */
    List<Double> sampleDepartures(int n, int period, int time, Random random);

    /**
     * Generates departure times for a batch of routes sharing the same period.
     * <p>
     * Occupation-aware strategies override this method to place the individual trains of all requests
     * in a globally shuffled order, registering each placement in the request's {@link PeriodOccupancy}
     * so no train can be placed on top of already-occupied time. The default implementation ignores the
     * occupation information and samples each request independently via
     * {@link #sampleDepartures(int, int, int, Random)}.
     *
     * @param requests One sampling request per route.
     * @return One departure-time list per request, aligned by index with {@code requests}.
     * @throws org.matsim.project.sampling.InfeasibleScheduleException if the period is too full to
     *         place all requested departures (occupation-aware strategies only).
     */
    default List<List<Double>> sampleDepartureBatch(List<SamplingRequest> requests, int period, int time,
                                                    Random random) {
        return requests.stream().map(request -> sampleDepartures(request.n(), period, time, random)).toList();
    }

    /**
     * Whether an {@link org.matsim.project.sampling.InfeasibleScheduleException} thrown by this strategy
     * may be spurious — caused by unlucky randomness rather than a fundamentally overfull period — so that
     * retrying with fresh randomness can succeed. Strategies with an exact, deterministic feasibility
     * check return {@code false}: a failed sample will fail again, so callers should not retry.
     */
    default boolean mayFailSpuriously() {
        return true;
    }

    /**
     * A request to sample {@code n} departures for one route, each occupying {@code occupation} seconds
     * (typically the product's minimum headway) registered in the shared {@code periodOccupancy}.
     * <p>
     * {@code approachTime} is the route's unconstrained travel time from the scheduled departure until
     * the train enters the block entry link. Occupation-aware strategies sample and block the
     * <em>entry</em> times, then shift the returned departure times earlier by this amount (cyclically
     * within the period), so the occupation constraint holds where headways are measured. Strategies
     * using the default batch implementation ignore it.
     * <p>
     * {@code product} identifies the route's train product for strategies that use pairwise
     * (leader/follower-dependent) headways instead of the scalar {@code occupation}; strategies that
     * only need the scalar ignore it, and it may be {@code null} for those.
     */
    record SamplingRequest(int n, double occupation, PeriodOccupancy periodOccupancy, double approachTime,
                           Product product) {

        public SamplingRequest(int n, double occupation, PeriodOccupancy periodOccupancy) {
            this(n, occupation, periodOccupancy, 0.0, null);
        }

        public SamplingRequest(int n, double occupation, PeriodOccupancy periodOccupancy, double approachTime) {
            this(n, occupation, periodOccupancy, approachTime, null);
        }
    }
}