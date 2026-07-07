package org.matsim.project.analysis.flexibility;

import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.scenario.plan.Product;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Analytic delay surrogate for entry-dominated building blocks: trains queue FIFO in front of the
 * block entry and each may enter no earlier than its predecessor's entry plus the pairwise minimal
 * headway. Entry delays then follow the max-plus recursion
 * {@code actual_i = max(scheduled_i, actual_(i-1) + h(p_(i-1), p_i))}.
 * <p>
 * On blocks whose only binding constraint is the entry headway (e.g. UC0 fly-through), this
 * reproduces the railsim delay outcome at a negligible fraction of the cost — a full parameter
 * sweep runs in microseconds per sample instead of a simulation each. Where the surrogate and the
 * simulation disagree, the block has internal dynamics beyond entry headways (station dwell
 * interactions, crossings); that discrepancy is the intended detector for where the analytic model
 * needs extra constraints.
 */
public final class MaxPlusDelaySurrogate {

    private MaxPlusDelaySurrogate() {
    }

    /**
     * One scheduled block entry: a train of {@code product} planned to enter at {@code entryTime}
     * (absolute seconds).
     */
    public record ScheduledEntry(String trainId, Product product, double entryTime) {
    }

    /**
     * Predicted outcome for one entry under FIFO max-plus propagation.
     */
    public record PredictedEntry(String trainId, double scheduledEntry, double actualEntry) {
        public double delay() {
            return actualEntry - scheduledEntry;
        }
    }

    /**
     * Propagates entry delays through the FIFO queue in scheduled-entry order.
     */
    public static List<PredictedEntry> propagate(List<ScheduledEntry> entries, HeadwayModel model) {
        List<ScheduledEntry> sorted = entries.stream()
                .sorted(Comparator.comparingDouble(ScheduledEntry::entryTime)
                        .thenComparing(ScheduledEntry::trainId))
                .toList();

        List<PredictedEntry> predictions = new ArrayList<>(sorted.size());
        ScheduledEntry previous = null;
        double previousActual = Double.NEGATIVE_INFINITY;
        for (ScheduledEntry entry : sorted) {
            double earliest = previous == null ? entry.entryTime() :
                    previousActual + model.headway(previous.product(), entry.product());
            double actual = Math.max(entry.entryTime(), earliest);
            predictions.add(new PredictedEntry(entry.trainId(), entry.entryTime(), actual));
            previous = entry;
            previousActual = actual;
        }
        return predictions;
    }

    /**
     * Convenience: the maximum predicted entry delay over a cyclic pattern of entry offsets tiled
     * across {@code horizonPeriods} periods. A feasible pattern returns 0.
     */
    public static double maxDelayOverHorizon(List<ScheduledEntry> patternWithinPeriod, int period,
                                             int horizonPeriods, HeadwayModel model) {
        List<ScheduledEntry> tiled = new ArrayList<>(patternWithinPeriod.size() * horizonPeriods);
        for (int p = 0; p < horizonPeriods; p++) {
            for (ScheduledEntry entry : patternWithinPeriod) {
                tiled.add(new ScheduledEntry(entry.trainId() + "_p" + p, entry.product(),
                        entry.entryTime() + (double) p * period));
            }
        }
        return propagate(tiled, model).stream().mapToDouble(PredictedEntry::delay).max().orElse(0.0);
    }
}
