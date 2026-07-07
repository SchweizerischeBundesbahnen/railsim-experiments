package org.matsim.project.analysis.flexibility;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.matsim.project.scenario.BuildingBlock;
import org.matsim.project.scenario.plan.OperatingMode;
import org.matsim.project.scenario.plan.OperationalPlan;
import org.matsim.project.scenario.plan.Product;
import org.matsim.project.scenario.plan.TrainVolumes;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Writes the analytic flexibility profile of a building block: for every operating mode, train
 * volume and direction, the sequence-space statistics (how many entry orderings are feasible) and
 * the slack geometry of the best ordering (robustness radius, margin survival probabilities).
 * <p>
 * This is computed before any simulation, purely from the operational plan and the headway model.
 * It replaces the broken pass-rate calibration: capacity at robustness level R is the largest
 * volume whose {@code epsilon_star_s} still exceeds R.
 */
@Log4j2
@RequiredArgsConstructor
public class FlexibilityProfileWriter {

    public static final String FILE_NAME = "flexibility_profile.csv";
    private static final double[] MARGIN_DELTAS_S = {5, 15, 30, 60};

    private final BuildingBlock buildingBlock;
    private final OperationalPlan operationalPlan;

    public void write(Path outputDirectory) throws IOException {
        Files.createDirectories(outputDirectory);
        Path outputFile = outputDirectory.resolve(FILE_NAME);
        TrainVolumes volumes = operationalPlan.getTrainVolumes();

        try (BufferedWriter writer = Files.newBufferedWriter(outputFile)) {
            writer.write(header());
            writer.newLine();

            for (OperatingMode mode : operationalPlan.getOperatingModes()) {
                for (int volume = volumes.getMin(); volume <= volumes.getMax(); volume += volumes.getStep()) {
                    DeterministicTrainCounts.DirectionCounts counts =
                            DeterministicTrainCounts.compute(volume, mode, volumes.isBidirectional());
                    writeRow(writer, mode, volume, "forward", counts.forward());
                    writeRow(writer, mode, volume, "reverse", counts.reverse());
                }
            }
        }
        log.info("Flexibility profile written to {}", outputFile);
    }

    private void writeRow(BufferedWriter writer, OperatingMode mode, int volume, String direction,
                          Map<Product, Integer> counts) throws IOException {
        int trains = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (trains == 0) {
            return;
        }

        SequenceEnumerator.Result result = SequenceEnumerator.enumerate(counts,
                operationalPlan.getHeadwayModel(mode), operationalPlan.getTrainVolumes().getPeriod());

        StringBuilder row = new StringBuilder();
        row.append(buildingBlock.getUseCase().name()).append(',');
        row.append(buildingBlock.name()).append(',');
        row.append(mode.getId()).append(',');
        row.append(mode.getProductMix().getId()).append(',');
        row.append(mode.getFlowPattern().getId()).append(',');
        row.append(volume).append(',');
        row.append(direction).append(',');
        row.append(operationalPlan.getTrainVolumes().getPeriod()).append(',');
        row.append(trains).append(',');
        row.append(formatCounts(counts)).append(',');
        row.append(result.totalSequences()).append(',');
        row.append(result.feasibleSequences()).append(',');
        row.append(String.format("%.6f", result.feasibleShare())).append(',');
        row.append(result.transitionClassesTotal()).append(',');
        row.append(result.transitionClassesFeasible()).append(',');
        row.append(String.format("%.2f", result.bestSlack())).append(',');
        row.append(String.format("%.2f", result.bestSlack() / trains)).append(',');
        row.append(String.format("%.2f", FlexibilityMetrics.epsilonStar(result.bestSlack(), trains)));
        for (double delta : MARGIN_DELTAS_S) {
            row.append(',')
                    .append(String.format("%.6f",
                            FlexibilityMetrics.minMarginSurvival(result.bestSlack(), trains, delta)));
        }
        row.append(',').append(result.exact());

        writer.write(row.toString());
        writer.newLine();
    }

    private String formatCounts(Map<Product, Integer> counts) {
        return counts.entrySet()
                .stream()
                .map(e -> e.getKey().getId() + "=" + e.getValue())
                .collect(Collectors.joining(";"));
    }

    private String header() {
        StringBuilder header = new StringBuilder(
                "use_case,building_block,operating_mode,product_mix,flow_pattern,train_volume,direction,period_s,"
                        + "trains,product_counts,total_sequences,feasible_sequences,feasible_share,"
                        + "transition_classes_total,transition_classes_feasible,best_slack_s,slack_per_train_s,"
                        + "epsilon_star_s");
        for (double delta : MARGIN_DELTAS_S) {
            header.append(",p_min_margin_ge_").append((int) delta).append('s');
        }
        header.append(",exact");
        return header.toString();
    }
}
