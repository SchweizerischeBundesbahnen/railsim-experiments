package org.matsim.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonPOJOBuilder;
import lombok.Builder;
import lombok.Getter;
import org.matsim.project.sampling.strategy.DepartureSamplingStrategy;
import org.matsim.project.sampling.strategy.HeadwayDepartureSampling;
import org.matsim.project.sampling.strategy.HeadwayReservationDepartureSampling;
import org.matsim.project.sampling.strategy.RandomDepartureSampling;
import org.matsim.project.sampling.strategy.WeightedFreeSlotDepartureSampling;
import org.matsim.project.scenario.BuildingBlock;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Getter
@Builder(toBuilder = true)
@JsonDeserialize(builder = ProjectConfig.ProjectConfigBuilder.class)
public class ProjectConfig {

    @Builder.Default
    private final String outputDirectory = "results"; // ignored by git

    @Builder.Default
    private final boolean overwriteOutput = false;

    @Builder.Default
    private final long seed = 123L;

    @Builder.Default
    private final int samplesPerSubvariant = 100;

    @Builder.Default
    private final int simulationTime = 3 * 3600;

    @Builder.Default
    private final int analysisStartTime = 3600;

    @Builder.Default
    private final int analysisDuration = 3600;

    @Builder.Default
    private final int workerThreads = -1; // -1 means use all available cores

    @Builder.Default
    private final DepartureSampling departureSampling = DepartureSampling.RANDOM;

    @Builder.Default
    private final List<BuildingBlock> buildingBlocks = List.of(BuildingBlock.values());

    @Builder.Default
    private final boolean cleanupRuns = false;

    @Builder.Default
    private final Set<String> reconstructRuns = Set.of();

    private ProjectConfig(String outputDirectory, boolean overwriteOutput, long seed, int samplesPerSubvariant,
                          int simulationTime, int analysisStartTime, int analysisDuration, int workerThreads,
                          DepartureSampling departureSampling, List<BuildingBlock> buildingBlocks, boolean cleanupRuns,
                          Set<String> reconstructRuns) {

        if (outputDirectory == null || outputDirectory.isBlank()) {
            throw new IllegalArgumentException("Output directory must be specified.");
        }

        this.outputDirectory = outputDirectory;
        this.seed = seed;
        this.samplesPerSubvariant = samplesPerSubvariant;
        this.simulationTime = simulationTime;
        this.analysisStartTime = analysisStartTime;
        this.analysisDuration = analysisDuration;
        this.workerThreads = workerThreads;
        this.departureSampling = departureSampling;
        this.buildingBlocks = buildingBlocks;
        this.overwriteOutput = overwriteOutput;
        this.cleanupRuns = cleanupRuns;
        this.reconstructRuns = reconstructRuns != null ? reconstructRuns : Set.of();

        validateNoDuplicateBuildingBlocks();
    }

    @JsonIgnore
    public DepartureSamplingStrategy getDepartureSamplingStrategy() {
        return departureSampling.create();
    }

    @JsonIgnore
    public int getAnalysisEndTime() {
        return analysisStartTime + analysisDuration;
    }

    @JsonIgnore
    public boolean isReconstructionMode() {
        return !reconstructRuns.isEmpty();
    }

    private void validateNoDuplicateBuildingBlocks() {
        if (this.buildingBlocks == null || this.buildingBlocks.isEmpty()) {
            return;
        }

        Set<BuildingBlock> uniqueBuildingBlocks = new HashSet<>(this.buildingBlocks);
        if (uniqueBuildingBlocks.size() < this.buildingBlocks.size()) {
            throw new IllegalArgumentException("Configuration error: Duplicate building blocks found.");
        }
    }

    public enum DepartureSampling {
        RANDOM, HEADWAY, WEIGHTED_FREE_SLOT, HEADWAY_RESERVATION;

        public DepartureSamplingStrategy create() {
            return switch (this) {
                case RANDOM -> new RandomDepartureSampling();
                case HEADWAY -> new HeadwayDepartureSampling();
                case WEIGHTED_FREE_SLOT -> new WeightedFreeSlotDepartureSampling();
                case HEADWAY_RESERVATION -> new HeadwayReservationDepartureSampling();
            };
        }
    }

    @JsonPOJOBuilder(withPrefix = "")
    public static class ProjectConfigBuilder {
    }
}