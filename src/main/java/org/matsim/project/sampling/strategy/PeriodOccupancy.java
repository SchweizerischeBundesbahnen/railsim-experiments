package org.matsim.project.sampling.strategy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Tracks the time occupied by already-placed departures within one cyclic period.
 * <p>
 * Each placed departure occupies {@code [start, start + occupation)}, wrapping across the period
 * boundary since the sampled pattern repeats every period. A single tracker can be shared by several
 * sampling calls (e.g. one per product) so that later calls cannot place departures on top of the
 * occupation left by earlier ones.
 */
public class PeriodOccupancy {

    private final int period;
    private final List<PlacedInterval> placed = new ArrayList<>();

    public PeriodOccupancy(int period) {
        if (period <= 0) {
            throw new IllegalArgumentException("Period must be positive, got: " + period);
        }
        this.period = period;
    }

    /**
     * A feasible placement range for a new departure: any departure time in
     * {@code [start, start + slack]} fits without overlapping existing occupation.
     * Times may exceed the period when the slot wraps around the boundary.
     */
    public record FreeSlot(double start, double slack) {
    }

    /**
     * Registers a departure occupying {@code [start, start + occupation)}.
     */
    public void add(double start, double occupation) {
        placed.add(new PlacedInterval(start % period, occupation));
    }

    /**
     * Computes all cyclic free slots that can fit a new departure occupying {@code occupation} seconds.
     * The gap after the last placed occupation wraps around the period boundary and joins the gap
     * before the first one. Returns an empty list if the period is too full — the schedule is infeasible.
     */
    public List<FreeSlot> freeSlots(double occupation) {
        if (placed.isEmpty()) {
            // the whole period is one free gap; the occupation itself must not exceed the period
            return occupation <= period ? List.of(new FreeSlot(0, period)) : List.of();
        }

        List<PlacedInterval> sorted = placed.stream().sorted(Comparator.comparingDouble(PlacedInterval::start))
                .toList();

        List<FreeSlot> slots = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            double gapStart = sorted.get(i).start() + sorted.get(i).occupation();
            double gapEnd = (i < sorted.size() - 1) ? sorted.get(i + 1).start() : sorted.get(0).start() + period;
            double slack = gapEnd - gapStart - occupation;
            if (slack >= 0) {
                slots.add(new FreeSlot(gapStart, slack));
            }
        }
        return slots;
    }

    private record PlacedInterval(double start, double occupation) {
    }
}
