package org.matsim.project.analysis.flexibility;

import lombok.extern.log4j.Log4j2;
import org.matsim.project.sampling.HeadwayModel;
import org.matsim.project.scenario.plan.Product;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Enumerates the distinct cyclic orderings ("sequences") in which a multiset of trains can enter a
 * block, and computes each ordering's slack under a pairwise {@link HeadwayModel}.
 * <p>
 * A cyclic timetable for {@code n} trains within a period {@code T} is feasible at entry iff the
 * cyclic entry gaps satisfy {@code gap_i >= h(product_i, product_{i+1})}. For a fixed ordering the
 * feasible gap vectors form a simplex whose size is fully described by the slack
 * {@code S = T - sum(h(product_i, product_{i+1}))}: the ordering admits a conflict-free timetable
 * iff {@code S >= 0}, and the larger {@code S}, the more timetable freedom the ordering leaves.
 * <p>
 * Rotational symmetry is removed by anchoring: one train of a fixed reference product (the smallest
 * product id present) is pinned to position 0 and all arrangements of the remaining trains are
 * enumerated. Each enumerated arrangement is therefore "a timetable ordering as seen from a fixed
 * reference train", which is the natural sample space for per-sample statistics.
 * <p>
 * Orderings that share the same transition-count matrix (how often product p is followed by product
 * q) have identical slack; they are grouped into <em>transition classes</em> for reporting.
 * <p>
 * If the number of arrangements exceeds the cap, the enumerator falls back to uniform random
 * sampling of {@code cap} arrangements (seeded deterministically from the inputs): counts become
 * estimates and {@link Result#exact()} is {@code false}.
 */
@Log4j2
public final class SequenceEnumerator {

    public static final int DEFAULT_CAP = 500_000;

    private SequenceEnumerator() {
    }

    /**
     * Enumeration outcome. {@code feasibleSequences}/{@code totalSequences} are exact counts when
     * {@code exact} is true, otherwise estimates from uniform sampling. {@code bestSequence} is a
     * maximal-slack ordering (product per position, position 0 = anchor). When {@code collectFeasible}
     * was requested, {@code feasibleList} holds every found feasible ordering encoded as product
     * indices into {@code products}, with {@code feasibleSlacks} aligned by index.
     */
    public record Result(List<Product> products, int trains, long totalSequences, long feasibleSequences,
                         int transitionClassesTotal, int transitionClassesFeasible, double bestSlack,
                         List<Product> bestSequence, List<byte[]> feasibleList, List<Double> feasibleSlacks,
                         boolean exact) {

        public double feasibleShare() {
            return totalSequences == 0 ? 0.0 : (double) feasibleSequences / totalSequences;
        }

        public List<Product> decode(byte[] encoded) {
            List<Product> sequence = new ArrayList<>(encoded.length);
            for (byte index : encoded) {
                sequence.add(products.get(index));
            }
            return sequence;
        }
    }

    public static Result enumerate(Map<Product, Integer> counts, HeadwayModel model, int period) {
        return enumerate(counts, model, period, DEFAULT_CAP, false);
    }

    public static Result enumerate(Map<Product, Integer> counts, HeadwayModel model, int period, int cap,
                                   boolean collectFeasible) {
        List<Product> products = counts.entrySet()
                .stream()
                .filter(e -> e.getValue() != null && e.getValue() > 0)
                .map(Map.Entry::getKey)
                .sorted(Comparator.comparing(Product::getId))
                .toList();

        if (products.isEmpty()) {
            return new Result(products, 0, 0, 0, 0, 0, period, List.of(), collectFeasible ? List.of() : null,
                    collectFeasible ? List.of() : null, true);
        }
        if (products.size() > Byte.MAX_VALUE) {
            throw new IllegalArgumentException("Too many distinct products: " + products.size());
        }

        int n = products.stream().mapToInt(p -> counts.get(p)).sum();
        double[][] headways = pairwiseHeadways(products, model);
        long total = anchoredArrangementCount(products, counts);

        Accumulator accumulator = new Accumulator(products, n, period, headways, collectFeasible);
        if (total <= cap) {
            enumerateExactly(products, counts, accumulator);
            return accumulator.toResult(total, accumulator.feasible, true);
        }

        log.warn("{} anchored orderings exceed the cap of {} — falling back to uniform sampling; "
                + "sequence counts become estimates.", total, cap);
        sampleUniformly(products, counts, accumulator, cap);
        long feasibleEstimate = Math.round(total * ((double) accumulator.feasible / cap));
        return accumulator.toResult(total, feasibleEstimate, false);
    }

    /**
     * Number of anchored arrangements: one anchor train pinned at position 0, multiset permutations
     * of the remaining {@code n-1} trains.
     */
    static long anchoredArrangementCount(List<Product> products, Map<Product, Integer> counts) {
        int n = products.stream().mapToInt(counts::get).sum();
        long result = 1;
        int remaining = n - 1;
        for (int i = 0; i < products.size(); i++) {
            int c = counts.get(products.get(i)) - (i == 0 ? 1 : 0);
            result = multiplyBinomial(result, remaining, c);
            remaining -= c;
        }
        return result;
    }

    private static long multiplyBinomial(long base, int n, int k) {
        long result = base;
        for (int i = 1; i <= k; i++) {
            result = Math.multiplyExact(result, n - k + i) / i;
        }
        return result;
    }

    private static double[][] pairwiseHeadways(List<Product> products, HeadwayModel model) {
        double[][] headways = new double[products.size()][products.size()];
        for (int i = 0; i < products.size(); i++) {
            for (int j = 0; j < products.size(); j++) {
                headways[i][j] = model.headway(products.get(i), products.get(j));
            }
        }
        return headways;
    }

    private static void enumerateExactly(List<Product> products, Map<Product, Integer> counts,
                                         Accumulator accumulator) {
        int[] remaining = new int[products.size()];
        for (int i = 0; i < products.size(); i++) {
            remaining[i] = counts.get(products.get(i));
        }

        byte[] sequence = new byte[accumulator.n];
        sequence[0] = 0; // anchor: one train of the smallest product id
        remaining[0]--;
        recurse(sequence, 1, remaining, 0.0, accumulator);
    }

    private static void recurse(byte[] sequence, int position, int[] remaining, double headwaySum,
                                Accumulator accumulator) {
        if (position == sequence.length) {
            double wrap = accumulator.headways[sequence[sequence.length - 1]][sequence[0]];
            accumulator.accept(sequence, headwaySum + wrap);
            return;
        }
        for (int p = 0; p < remaining.length; p++) {
            if (remaining[p] == 0) {
                continue;
            }
            remaining[p]--;
            sequence[position] = (byte) p;
            recurse(sequence, position + 1, remaining,
                    headwaySum + accumulator.headways[sequence[position - 1]][p], accumulator);
            remaining[p]++;
        }
    }

    private static void sampleUniformly(List<Product> products, Map<Product, Integer> counts,
                                        Accumulator accumulator, int samples) {
        byte[] pool = new byte[accumulator.n - 1];
        int cursor = 0;
        for (int i = 0; i < products.size(); i++) {
            int c = counts.get(products.get(i)) - (i == 0 ? 1 : 0);
            for (int t = 0; t < c; t++) {
                pool[cursor++] = (byte) i;
            }
        }

        // deterministic seed so repeated runs on the same setup report the same estimates
        Random random = new Random(31L * accumulator.n + products.hashCode());
        byte[] sequence = new byte[accumulator.n];
        sequence[0] = 0;
        for (int s = 0; s < samples; s++) {
            shuffle(pool, random);
            System.arraycopy(pool, 0, sequence, 1, pool.length);
            double headwaySum = 0.0;
            for (int i = 0; i < sequence.length; i++) {
                headwaySum += accumulator.headways[sequence[i]][sequence[(i + 1) % sequence.length]];
            }
            accumulator.accept(sequence, headwaySum);
        }
    }

    private static void shuffle(byte[] array, Random random) {
        for (int i = array.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            byte tmp = array[i];
            array[i] = array[j];
            array[j] = tmp;
        }
    }

    /**
     * Collects statistics (and optionally the feasible orderings themselves) during enumeration.
     */
    private static final class Accumulator {
        private final List<Product> products;
        private final int n;
        private final int period;
        private final double[][] headways;
        private final boolean collectFeasible;

        private final Set<String> classesTotal = new HashSet<>();
        private final Set<String> classesFeasible = new HashSet<>();
        private final List<byte[]> feasibleList;
        private final List<Double> feasibleSlacks;

        private long feasible = 0;
        private double bestSlack = Double.NEGATIVE_INFINITY;
        private byte[] bestSequence = null;

        private Accumulator(List<Product> products, int n, int period, double[][] headways,
                            boolean collectFeasible) {
            this.products = products;
            this.n = n;
            this.period = period;
            this.headways = headways;
            this.collectFeasible = collectFeasible;
            this.feasibleList = collectFeasible ? new ArrayList<>() : null;
            this.feasibleSlacks = collectFeasible ? new ArrayList<>() : null;
        }

        private void accept(byte[] sequence, double headwaySum) {
            double slack = period - headwaySum;
            String transitionClass = transitionClassKey(sequence);
            classesTotal.add(transitionClass);

            if (slack > bestSlack) {
                bestSlack = slack;
                bestSequence = sequence.clone();
            }
            if (slack >= 0) {
                feasible++;
                classesFeasible.add(transitionClass);
                if (collectFeasible) {
                    feasibleList.add(sequence.clone());
                    feasibleSlacks.add(slack);
                }
            }
        }

        private String transitionClassKey(byte[] sequence) {
            int size = products.size();
            int[] transitions = new int[size * size];
            for (int i = 0; i < sequence.length; i++) {
                transitions[sequence[i] * size + sequence[(i + 1) % sequence.length]]++;
            }
            StringJoiner key = new StringJoiner(",");
            for (int count : transitions) {
                key.add(Integer.toString(count));
            }
            return key.toString();
        }

        private Result toResult(long total, long feasibleCount, boolean exact) {
            List<Product> best = bestSequence == null ? List.of() : decode(bestSequence);
            return new Result(products, n, total, feasibleCount, classesTotal.size(), classesFeasible.size(),
                    bestSlack == Double.NEGATIVE_INFINITY ? period : bestSlack, best, feasibleList, feasibleSlacks,
                    exact);
        }

        private List<Product> decode(byte[] encoded) {
            List<Product> sequence = new ArrayList<>(encoded.length);
            for (byte index : encoded) {
                sequence.add(products.get(index));
            }
            return sequence;
        }
    }
}
