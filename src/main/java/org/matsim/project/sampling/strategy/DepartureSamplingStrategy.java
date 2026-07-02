package org.matsim.project.sampling.strategy;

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
     * Generates a list of departure times while respecting time already occupied by previously placed
     * departures within the period.
     * <p>
     * Occupation-aware strategies override this method and must register every placed departure in
     * {@code periodOccupancy}, so that subsequent calls sharing the same tracker cannot sample on top
     * of it. The default implementation ignores the occupation information and falls back to
     * {@link #sampleDepartures(int, int, int, Random)}.
     *
     * @param occupation      The time in seconds each sampled departure occupies on the track,
     *                        typically the product's minimum headway.
     * @param periodOccupancy Shared tracker of occupied time within the period.
     * @throws org.matsim.project.sampling.InfeasibleScheduleException if the period is too full to
     *                        place all {@code n} departures (occupation-aware strategies only).
     */
    default List<Double> sampleDepartures(int n, int period, int time, Random random, double occupation,
                                          PeriodOccupancy periodOccupancy) {
        return sampleDepartures(n, period, time, random);
    }
}