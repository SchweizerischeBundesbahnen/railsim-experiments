package org.matsim.project.analysis.flexibility;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.project.scenario.plan.OperatingMode;
import org.matsim.project.scenario.plan.OperationalPlan;
import org.matsim.project.scenario.plan.OperationalPlanReader;
import org.matsim.project.scenario.plan.Product;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class DeterministicTrainCountsTest {

    private static OperationalPlan uc1Plan;

    @BeforeAll
    static void loadPlan() throws IOException {
        try (InputStream stream = DeterministicTrainCountsTest.class.getResourceAsStream(
                "/scenarios/use_case_1/uc1_operational_plan.json")) {
            assertNotNull(stream);
            uc1Plan = new OperationalPlanReader().read(stream);
        }
    }

    private OperatingMode mode(String id) {
        return uc1Plan.getOperatingModes()
                .stream()
                .filter(m -> m.getId().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private Map<String, Integer> byId(Map<Product, Integer> counts) {
        return counts.entrySet().stream().collect(Collectors.toMap(e -> e.getKey().getId(), Map.Entry::getValue));
    }

    @Test
    @DisplayName("Largest-remainder rounding: MAINLINE 0.4/0.4/0.2 at volume 12 gives 5/5/2")
    void testMainlineVolume12() {
        DeterministicTrainCounts.DirectionCounts counts =
                DeterministicTrainCounts.compute(12, mode("mainline_fv_pass"), false);

        assertEquals(Map.of("FV", 5, "RV", 5, "GV", 2), byId(counts.forward()));
        assertTrue(counts.reverse().isEmpty());
        assertEquals(12, counts.forward().values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    @DisplayName("Exact shares need no remainder distribution")
    void testMainlineVolume10() {
        DeterministicTrainCounts.DirectionCounts counts =
                DeterministicTrainCounts.compute(10, mode("mainline_fv_pass"), false);
        assertEquals(Map.of("FV", 4, "RV", 4, "GV", 2), byId(counts.forward()));
    }

    @Test
    @DisplayName("Totals always match the requested volume across the UC1 sweep")
    void testTotalsAlwaysMatch() {
        for (OperatingMode mode : uc1Plan.getOperatingModes()) {
            for (int volume = 4; volume <= 14; volume++) {
                DeterministicTrainCounts.DirectionCounts counts =
                        DeterministicTrainCounts.compute(volume, mode, false);
                int total = counts.forward().values().stream().mapToInt(Integer::intValue).sum();
                assertEquals(volume, total, mode.getId() + " at volume " + volume);
            }
        }
    }
}
