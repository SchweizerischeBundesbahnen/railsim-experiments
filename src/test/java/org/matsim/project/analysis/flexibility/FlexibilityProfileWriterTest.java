package org.matsim.project.analysis.flexibility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.project.scenario.BuildingBlock;
import org.matsim.project.scenario.plan.OperationalPlan;
import org.matsim.project.scenario.plan.OperationalPlanReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class FlexibilityProfileWriterTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("UC0 profile reproduces the hand-computed slack geometry per volume")
    void testUc0Profile() throws IOException {
        OperationalPlan plan;
        try (InputStream stream = getClass().getResourceAsStream(
                "/scenarios/use_case_0/uc0_operational_plan.json")) {
            assertNotNull(stream, "UC0 operational plan resource must exist.");
            plan = new OperationalPlanReader().read(stream);
        }

        new FlexibilityProfileWriter(BuildingBlock.UC0_BB1, plan).write(tempDir);

        List<String> lines = Files.readAllLines(tempDir.resolve(FlexibilityProfileWriter.FILE_NAME));
        assertFalse(lines.isEmpty());

        List<String> header = Arrays.asList(lines.getFirst().split(","));
        int volumeColumn = header.indexOf("train_volume");
        int slackColumn = header.indexOf("best_slack_s");
        int epsilonColumn = header.indexOf("epsilon_star_s");
        int feasibleColumn = header.indexOf("feasible_sequences");
        int totalColumn = header.indexOf("total_sequences");
        assertTrue(volumeColumn >= 0 && slackColumn >= 0 && epsilonColumn >= 0 && feasibleColumn >= 0);

        Map<Integer, String[]> rowsByVolume = lines.stream()
                .skip(1)
                .map(line -> line.split(","))
                .collect(Collectors.toMap(row -> Integer.parseInt(row[volumeColumn]), row -> row));

        // UC0: period 1800 s, FV headway 120 s, volumes 11..16
        assertEquals(6, rowsByVolume.size());

        // 12 trains: slack 360 s, radius 15 s
        assertEquals(360.0, Double.parseDouble(rowsByVolume.get(12)[slackColumn]), 1e-6);
        assertEquals(15.0, Double.parseDouble(rowsByVolume.get(12)[epsilonColumn]), 1e-6);
        assertEquals(1, Integer.parseInt(rowsByVolume.get(12)[feasibleColumn]));
        assertEquals(1, Integer.parseInt(rowsByVolume.get(12)[totalColumn]));

        // 15 trains: feasible but rigid (slack and radius exactly zero)
        assertEquals(0.0, Double.parseDouble(rowsByVolume.get(15)[slackColumn]), 1e-6);
        assertEquals(0.0, Double.parseDouble(rowsByVolume.get(15)[epsilonColumn]), 1e-6);
        assertEquals(1, Integer.parseInt(rowsByVolume.get(15)[feasibleColumn]));

        // 16 trains: nothing fits
        assertEquals(-120.0, Double.parseDouble(rowsByVolume.get(16)[slackColumn]), 1e-6);
        assertEquals(0, Integer.parseInt(rowsByVolume.get(16)[feasibleColumn]));
    }

    @Test
    @DisplayName("UC1 profile enumerates mixed-product sequence spaces")
    void testUc1ProfileEnumeratesMixedTraffic() throws IOException {
        OperationalPlan plan;
        try (InputStream stream = getClass().getResourceAsStream(
                "/scenarios/use_case_1/uc1_operational_plan.json")) {
            assertNotNull(stream, "UC1 operational plan resource must exist.");
            plan = new OperationalPlanReader().read(stream);
        }

        new FlexibilityProfileWriter(BuildingBlock.UC1_BB1, plan).write(tempDir);

        List<String> lines = Files.readAllLines(tempDir.resolve(FlexibilityProfileWriter.FILE_NAME));
        List<String> header = Arrays.asList(lines.getFirst().split(","));
        int modeColumn = header.indexOf("operating_mode");
        int totalColumn = header.indexOf("total_sequences");

        // the MAINLINE mix (FV/RV/GV) must produce more than one ordering at higher volumes
        boolean mixedTrafficHasManyOrders = lines.stream()
                .skip(1)
                .map(line -> line.split(","))
                .anyMatch(row -> row[modeColumn].startsWith("mainline")
                        && Long.parseLong(row[totalColumn]) > 100);
        assertTrue(mixedTrafficHasManyOrders, "Mixed traffic must span a non-trivial sequence space.");
    }
}
