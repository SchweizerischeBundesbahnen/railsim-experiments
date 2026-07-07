package org.matsim.project.sampling;

import org.matsim.project.analysis.flexibility.MaxPlusDelaySurrogate;
import org.matsim.project.scenario.plan.Product;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Strategy-independent analytic description of one sampled schedule's entry pattern in one
 * direction: the bucket (cyclic product sequence at entry), its slack geometry, and the delay the
 * max-plus surrogate predicts for an entry-dominated block.
 * <p>
 * Computed after sampling from the entry times themselves, so it is comparable across all sampling
 * strategies — including purely random ones, whose margins may be negative (entry conflicts).
 *
 * @param direction              direction label ("forward"/"reverse")
 * @param trains                 number of trains per period
 * @param sequence               product ids in cyclic entry order, anchored at the earliest entry
 * @param slackSeconds           period minus the sum of pairwise headways of this ordering
 * @param minMarginSeconds       smallest cyclic gap margin (gap minus required headway); negative
 *                               means the pattern violates a headway at entry
 * @param epsilonSeconds         per-train robustness radius of this concrete timetable
 *                               (= minMargin / 2)
 * @param predictedMaxDelay      max entry delay the FIFO max-plus surrogate predicts over the
 *                               simulated horizon (0 for conflict-free patterns)
 */
public record ScheduleAnnotation(String direction, int trains, String sequence, double slackSeconds,
                                 double minMarginSeconds, double epsilonSeconds, double predictedMaxDelay) {

    /**
     * One train's scheduled entry within the period.
     */
    public record EntryOffset(Product product, double offset) {
    }

    public static ScheduleAnnotation annotate(String direction, List<EntryOffset> entries, int period,
                                              int horizonPeriods, HeadwayModel model) {
        List<EntryOffset> sorted = entries.stream()
                .sorted(Comparator.comparingDouble(EntryOffset::offset)
                        .thenComparing(e -> e.product().getId()))
                .toList();

        String sequence = sorted.stream().map(e -> e.product().getId()).collect(Collectors.joining("-"));

        double slack = period;
        double minMargin = Double.POSITIVE_INFINITY;
        for (int i = 0; i < sorted.size(); i++) {
            EntryOffset current = sorted.get(i);
            EntryOffset next = sorted.get((i + 1) % sorted.size());
            double gap = (i == sorted.size() - 1) ? next.offset() + period - current.offset() :
                    next.offset() - current.offset();
            double headway = model.headway(current.product(), next.product());
            slack -= headway;
            minMargin = Math.min(minMargin, gap - headway);
        }
        if (sorted.isEmpty()) {
            minMargin = period;
        }

        List<MaxPlusDelaySurrogate.ScheduledEntry> pattern = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            pattern.add(new MaxPlusDelaySurrogate.ScheduledEntry("t" + i, sorted.get(i).product(),
                    sorted.get(i).offset()));
        }
        double predictedMaxDelay = sorted.isEmpty() ? 0.0 :
                MaxPlusDelaySurrogate.maxDelayOverHorizon(pattern, period, Math.max(1, horizonPeriods), model);

        return new ScheduleAnnotation(direction, sorted.size(), sequence, slack, minMargin, minMargin / 2.0,
                predictedMaxDelay);
    }
}
