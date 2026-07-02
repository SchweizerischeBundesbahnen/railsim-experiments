package org.matsim.project.sampling;

/**
 * Thrown when a schedule sample cannot fit the requested number of departures into the period
 * because the remaining free slots are too small for the required occupation (minimum headway).
 * Callers may retry with fresh randomness — a failed attempt can be caused by unlucky fragmentation
 * rather than a fundamentally overfull period.
 */
public class InfeasibleScheduleException extends RuntimeException {

    public InfeasibleScheduleException(String message) {
        super(message);
    }
}
