package org.matsim.project.scenario.plan;

import lombok.Builder;
import lombok.Value;
import org.matsim.project.sampling.HeadwayModel;

import java.util.List;
import java.util.Map;

@Value
@Builder
public class OperationalPlan {
    TrainVolumes trainVolumes;
    Map<String, Product> products;
    Map<String, TrafficFlow> trafficFlows;
    Map<String, FlowPattern> flowPatterns;
    Map<String, ProductMix> productMixes;
    List<OperatingMode> operatingModes;

    /**
     * Optional pairwise minimal entry headways in seconds, keyed {@code [leaderId][followerId]}.
     * Pairs missing here fall back to the leader's scalar {@link Product#getMinHeadway()}.
     */
    Map<String, Map<String, Integer>> headwayMatrix;

    /**
     * Optional per-operating-mode overrides of {@link #headwayMatrix}, keyed by
     * {@link OperatingMode#getId()}. Needed when the same product runs a different flow (e.g. stopping
     * vs. passing) depending on the mode's pattern, which changes the measured pair headways.
     */
    Map<String, Map<String, Map<String, Integer>>> headwayMatrixOverrides;

    /**
     * The headway model for the given operating mode: mode-specific matrix entries first, then the
     * plan-wide matrix, then the leader's scalar minimum headway.
     */
    public HeadwayModel getHeadwayModel(OperatingMode mode) {
        HeadwayModel model = HeadwayModel.fromLeaderScalars();
        if (headwayMatrix != null && !headwayMatrix.isEmpty()) {
            model = HeadwayModel.fromMatrix(headwayMatrix, model);
        }
        if (mode != null && headwayMatrixOverrides != null) {
            Map<String, Map<String, Integer>> override = headwayMatrixOverrides.get(mode.getId());
            if (override != null && !override.isEmpty()) {
                model = HeadwayModel.fromMatrix(override, model);
            }
        }
        return model;
    }
}
