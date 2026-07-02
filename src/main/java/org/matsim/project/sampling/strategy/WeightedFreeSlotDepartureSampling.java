package org.matsim.project.sampling.strategy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * A sampling strategy that generates a repeating pattern of departure times using weighted free-slot placement.
 * <p>
 * Departures are placed one at a time within the initial period. For each new departure, the free gaps
 * between already-placed departures are computed cyclically: since the same offset pattern repeats every
 * period, the stretch after the last placed departure wraps around the period boundary and joins the
 * stretch before the first one, forming a single wrap-around gap. Each gap is then weighted by the square
 * of its length, a gap is chosen with probability proportional to that weight, and the departure time is
 * sampled uniformly within the chosen gap.
 * <p>
 * Unlike {@link RandomDepartureSampling}, which draws each departure uniformly over the whole period and
 * therefore allows random clustering, this strategy prefers larger gaps disproportionately and thus spreads
 * departures more evenly across the period. The super-linear (squared) gap weighting is essential: weighting
 * gaps linearly by their length and sampling uniformly within them would be mathematically identical to
 * uniform sampling over the whole period.
 * <p>
 * The resulting pattern of offsets is generated once and repeated for all subsequent periods throughout
 * the simulation's duration. All final departure times are rounded to the nearest whole second.
 */
public class WeightedFreeSlotDepartureSampling implements DepartureSamplingStrategy {

    @Override
    public List<Double> sampleDepartures(int n, int period, int time, Random random) {
        if (n <= 0 || time <= 0 || period <= 0) {
            throw new IllegalArgumentException(
                    String.format("Invalid sampling parameters: n=%d, period=%d, time=%d — all must be positive.", n,
                            period, time));
        }

        // determine number of periods to cover the entire simulation time
        int periodsToGenerate = (time + period - 1) / period;

        // place n departure offsets ONCE within [0, period) using weighted free-slot placement
        List<Double> departureOffsets = placeOffsets(n, period, random);

        // repeat the pattern for all needed periods, cutoff at simulation time
        return IntStream.range(0, periodsToGenerate)
                .boxed()
                .flatMap(p -> departureOffsets.stream().map(d -> d + (double) p * period))
                .filter(departureTime -> departureTime < time)
                .map(d -> (double) Math.round(d))
                .toList();
    }

    private List<Double> placeOffsets(int n, int period, Random random) {
        List<Double> placed = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (placed.isEmpty()) {
                // no departures yet: the whole period is one free gap
                placed.add(random.nextDouble() * period);
                continue;
            }

            placed.sort(Double::compareTo);

            // cyclic gaps: one gap after each placed departure, the last one wrapping around the period boundary
            double[] gapStarts = new double[placed.size()];
            double[] gapLengths = new double[placed.size()];
            double totalWeight = 0.0;
            for (int k = 0; k < placed.size(); k++) {
                double gapStart = placed.get(k);
                double gapEnd = (k < placed.size() - 1) ? placed.get(k + 1) : placed.get(0) + period;
                gapStarts[k] = gapStart;
                gapLengths[k] = gapEnd - gapStart;
                totalWeight += gapLengths[k] * gapLengths[k];
            }

            // choose a gap with probability proportional to its squared length
            double r = random.nextDouble() * totalWeight;
            int chosen = gapLengths.length - 1;
            for (int k = 0; k < gapLengths.length; k++) {
                r -= gapLengths[k] * gapLengths[k];
                if (r < 0) {
                    chosen = k;
                    break;
                }
            }

            // sample uniformly within the chosen gap, wrapping back into [0, period)
            double offset = gapStarts[chosen] + random.nextDouble() * gapLengths[chosen];
            placed.add(offset % period);
        }
        placed.sort(Double::compareTo);
        return placed;
    }
}
