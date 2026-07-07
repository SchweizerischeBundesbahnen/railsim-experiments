package org.matsim.project.analysis.flexibility;

import org.matsim.project.scenario.plan.OperatingMode;
import org.matsim.project.scenario.plan.Product;
import org.matsim.project.scenario.plan.RouteMapping;
import org.matsim.project.scenario.plan.TrafficFlow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic counterpart of {@code TrainVolumeDiscretizer} for pre-simulation analytics: converts
 * a total train volume into integer per-direction product counts using largest-remainder rounding
 * (ties broken by product id, then flow id) instead of the discretizer's seeded remainder lottery.
 * <p>
 * Individual samples may deviate by ±1 train on remainder products; this canonical rounding is the
 * center of that distribution and keeps the flexibility profile reproducible without a seed.
 */
final class DeterministicTrainCounts {

    private DeterministicTrainCounts() {
    }

    /**
     * Per-direction product counts, aggregated with the same direction rules as the schedule
     * sampler: unidirectional plans put everything in forward; bidirectional plans count each
     * two-way route once per direction and one-way routes (same forward and reverse route id)
     * twice in forward.
     */
    record DirectionCounts(Map<Product, Integer> forward, Map<Product, Integer> reverse) {
    }

    static DirectionCounts compute(int totalTrains, OperatingMode mode, boolean bidirectional) {
        List<Allocation> allocations = allocate(totalTrains, mode);

        Map<Product, Integer> forward = new TreeMap<>(Comparator.comparing(Product::getId));
        Map<Product, Integer> reverse = new TreeMap<>(Comparator.comparing(Product::getId));

        for (Allocation allocation : allocations) {
            if (allocation.amount == 0) {
                continue;
            }
            RouteMapping routes = allocation.routeMapping;
            String reverseId = routes.getReverseRouteId();
            boolean isOneWay = routes.getForwardRouteId().equals(reverseId);

            if (!bidirectional) {
                forward.merge(allocation.product, allocation.amount, Integer::sum);
            } else if (isOneWay) {
                forward.merge(allocation.product, allocation.amount * 2, Integer::sum);
            } else {
                forward.merge(allocation.product, allocation.amount, Integer::sum);
                reverse.merge(allocation.product, allocation.amount, Integer::sum);
            }
        }
        return new DirectionCounts(forward, reverse);
    }

    private static List<Allocation> allocate(int totalTrains, OperatingMode mode) {
        Map<Product, Double> mixShares = mode.getProductMix().getShares();
        Map<Product, Map<TrafficFlow, Double>> patternShares = mode.getFlowPattern().getShares();

        // stable ordering: product id, then flow id — this is also the tie-break order
        List<Allocation> allocations = new ArrayList<>();
        mixShares.keySet().stream().sorted(Comparator.comparing(Product::getId)).forEach(product -> {
            Map<TrafficFlow, Double> flows = patternShares.get(product);
            if (flows == null || flows.isEmpty()) {
                throw new IllegalStateException(
                        String.format("Product '%s' is in mix '%s' but has no flows in pattern '%s'.", product.getId(),
                                mode.getProductMix().getId(), mode.getFlowPattern().getId()));
            }
            flows.entrySet().stream().sorted(Comparator.comparing(e -> e.getKey().getId())).forEach(entry -> {
                double target = totalTrains * mixShares.get(product) * entry.getValue();
                RouteMapping routeMapping = entry.getKey().getRoutes().get(product);
                if (routeMapping == null) {
                    throw new IllegalStateException(
                            String.format("Flow '%s' has no route mapping for product '%s'.", entry.getKey().getId(),
                                    product.getId()));
                }
                allocations.add(new Allocation(product, entry.getKey(), routeMapping, target));
            });
        });

        // largest-remainder rounding to make the amounts sum exactly to the requested total
        int assigned = 0;
        for (Allocation allocation : allocations) {
            allocation.amount = (int) Math.floor(allocation.target);
            assigned += allocation.amount;
        }
        int leftover = totalTrains - assigned;
        List<Allocation> byRemainder = new ArrayList<>(allocations);
        byRemainder.sort(Comparator.comparingDouble((Allocation a) -> a.target - Math.floor(a.target)).reversed());
        for (int i = 0; i < leftover; i++) {
            byRemainder.get(i % byRemainder.size()).amount++;
        }
        return allocations;
    }

    private static final class Allocation {
        private final Product product;
        @SuppressWarnings("unused") // kept for tie-break ordering and debuggability
        private final TrafficFlow flow;
        private final RouteMapping routeMapping;
        private final double target;
        private int amount;

        private Allocation(Product product, TrafficFlow flow, RouteMapping routeMapping, double target) {
            this.product = product;
            this.flow = flow;
            this.routeMapping = routeMapping;
            this.target = target;
        }
    }
}
