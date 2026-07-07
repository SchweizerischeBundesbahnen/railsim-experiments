package org.matsim.project.sampling;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.project.scenario.plan.Product;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScheduleAnnotationTest {

    private static final Product FV = Product.builder().id("FV").description("Fernverkehr").minHeadway(120).build();
    private static final Product RV = Product.builder().id("RV").description("Regionalverkehr").minHeadway(90).build();

    private static final HeadwayModel SCALARS = HeadwayModel.fromLeaderScalars();

    @Test
    @DisplayName("A conflict-free pattern is described with its sequence, slack and margins")
    void testFeasiblePattern() {
        // entries at 0 (FV), 200 (RV), 500 (FV) in a 900 s period
        // gaps: 200, 300, 400(wrap); required: h(FV,RV)=120, h(RV,FV)=90, h(FV,FV)=120
        ScheduleAnnotation annotation = ScheduleAnnotation.annotate("forward", List.of(
                new ScheduleAnnotation.EntryOffset(FV, 0),
                new ScheduleAnnotation.EntryOffset(RV, 200),
                new ScheduleAnnotation.EntryOffset(FV, 500)), 900, 4, SCALARS);

        assertEquals("forward", annotation.direction());
        assertEquals(3, annotation.trains());
        assertEquals("FV-RV-FV", annotation.sequence());
        assertEquals(900 - 120 - 90 - 120, annotation.slackSeconds(), 1e-9);
        assertEquals(80.0, annotation.minMarginSeconds(), 1e-9); // tightest: 200 - 120
        assertEquals(40.0, annotation.epsilonSeconds(), 1e-9);
        assertEquals(0.0, annotation.predictedMaxDelay(), 1e-9);
    }

    @Test
    @DisplayName("An entry conflict yields a negative margin and a positive surrogate delay")
    void testConflictingPattern() {
        ScheduleAnnotation annotation = ScheduleAnnotation.annotate("forward", List.of(
                new ScheduleAnnotation.EntryOffset(FV, 0),
                new ScheduleAnnotation.EntryOffset(FV, 60)), 1800, 4, SCALARS);

        assertEquals(-60.0, annotation.minMarginSeconds(), 1e-9); // 60 s gap vs 120 s headway
        assertTrue(annotation.epsilonSeconds() < 0);
        assertEquals(60.0, annotation.predictedMaxDelay(), 1e-9,
                "The second train enters 60 s late; ample wrap gap absorbs it across periods.");
    }

    @Test
    @DisplayName("A single train wraps onto itself")
    void testSingleTrain() {
        ScheduleAnnotation annotation = ScheduleAnnotation.annotate("forward",
                List.of(new ScheduleAnnotation.EntryOffset(FV, 700)), 1800, 2, SCALARS);

        assertEquals("FV", annotation.sequence());
        assertEquals(1800 - 120, annotation.slackSeconds(), 1e-9);
        assertEquals(1800 - 120, annotation.minMarginSeconds(), 1e-9);
    }
}
