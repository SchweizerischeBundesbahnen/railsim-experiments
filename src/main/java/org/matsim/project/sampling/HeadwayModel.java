package org.matsim.project.sampling;

import org.matsim.project.scenario.plan.Product;

import java.util.Map;
import java.util.Objects;

/**
 * Minimal headway in seconds between an ordered pair of products at the block entry: the time that
 * must elapse between the leader's entry and the follower's entry so the follower runs unimpeded.
 * <p>
 * The classic scalar model uses only the leader's {@link Product#getMinHeadway()}, which makes the
 * total occupation of a period independent of the train order. A pairwise model (e.g. a stopping
 * regional train followed by a fast long-distance train needs more separation than the reverse)
 * makes the order matter — which is what gives timetable *sequences* different amounts of slack and
 * therefore different feasibility and robustness.
 */
@FunctionalInterface
public interface HeadwayModel {

    /**
     * Minimal entry-to-entry separation in seconds when {@code follower} runs behind {@code leader}.
     */
    double headway(Product leader, Product follower);

    /**
     * The legacy scalar model: the separation is the leader's minimum headway, whatever follows.
     */
    static HeadwayModel fromLeaderScalars() {
        return (leader, follower) -> leader.getMinHeadway();
    }

    /**
     * A pairwise model backed by a (possibly partial) product-id-keyed matrix; pairs missing from
     * the matrix fall back to the given model. Matrix layout: {@code matrix.get(leaderId).get(followerId)}.
     */
    static HeadwayModel fromMatrix(Map<String, Map<String, Integer>> matrix, HeadwayModel fallback) {
        Objects.requireNonNull(matrix, "Headway matrix must not be null.");
        Objects.requireNonNull(fallback, "Fallback headway model must not be null.");
        Map<String, Map<String, Integer>> copy = Map.copyOf(matrix);

        return (leader, follower) -> {
            Map<String, Integer> row = copy.get(leader.getId());
            Integer value = row != null ? row.get(follower.getId()) : null;
            return value != null ? value : fallback.headway(leader, follower);
        };
    }
}
