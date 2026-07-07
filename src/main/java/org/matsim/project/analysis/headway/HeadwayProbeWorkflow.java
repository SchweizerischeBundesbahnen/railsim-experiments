package org.matsim.project.analysis.headway;

import ch.sbb.matsim.contrib.railsim.RailsimModule;
import ch.sbb.matsim.contrib.railsim.qsimengine.RailsimQSimModule;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controller;
import org.matsim.core.controler.ControllerUtils;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.MatsimEventsReader;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.io.IOUtils;
import org.matsim.project.analysis.delay.TrainDelayEventHandler;
import org.matsim.project.scenario.BuildingBlock;
import org.matsim.project.scenario.plan.OperationalPlan;
import org.matsim.project.scenario.plan.OperationalPlanReader;
import org.matsim.project.scenario.plan.Product;
import org.matsim.project.scenario.plan.RouteMapping;
import org.matsim.project.trainrun.TrainRunCalculator;
import org.matsim.project.utils.RailsimConfigHelper;
import org.matsim.project.utils.ResourceLoader;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitScheduleWriter;
import org.matsim.vehicles.MatsimVehicleWriter;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;
import org.matsim.vehicles.Vehicles;
import org.matsim.vehicles.VehiclesFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Measures the pairwise minimal entry headway {@code h(leader, follower)} of a building block by
 * probe simulations: two trains enter the block spaced {@code s} seconds apart, and a bisection on
 * {@code s} finds the smallest spacing at which the follower runs without delay.
 * <p>
 * This is the empirical oracle behind the pairwise {@link org.matsim.project.sampling.HeadwayModel}:
 * it captures whatever the microscopic simulation enforces (block reservations, braking, station
 * dwell in the leader's path) without needing a blocking-time theory. The output CSV can be
 * transcribed into the operational plan's {@code headwayMatrix} / {@code headwayMatrixOverrides}.
 * <p>
 * Cost per ordered route pair: one initial train-run calculation per building block plus
 * {@code ~log2(period)} two-train simulations.
 */
@Log4j2
@RequiredArgsConstructor
public class HeadwayProbeWorkflow {

    public static final String OUTPUT_FILE = "measured_headways.csv";

    /** Entry instant of the leader; late enough that no approach time pushes a departure below 0. */
    private static final double LEADER_ENTRY_TIME = 1800;

    private final BuildingBlock buildingBlock;
    private final Path outputDirectory;
    private final double toleranceSeconds;
    private final boolean keepProbeRuns;

    private record ProbeTarget(Product product, String routeId, String direction, TransitLine line,
                               TransitRoute route, VehicleType vehicleType, double approachTime) {
    }

    private record ProbeResult(ProbeTarget leader, ProbeTarget follower, int minHeadway, int simulationRuns) {
    }

    public void run() throws IOException {
        log.info("Starting headway probe for {}", buildingBlock.name());
        Files.createDirectories(outputDirectory);

        // one unconstrained train-run calculation provides realistic run times and approach times
        Path trainRunPath = outputDirectory.resolve("train_run_calculation");
        Files.createDirectories(trainRunPath);
        Scenario template = new TrainRunCalculator(buildingBlock, trainRunPath).run();

        OperationalPlan plan = new OperationalPlanReader().read(
                ResourceLoader.getPath(buildingBlock.getUseCase().getOperationalPlanPath()));
        int period = plan.getTrainVolumes().getPeriod();

        List<ProbeTarget> targets = collectTargets(plan, template);
        log.info("Probing {} ordered pairs from {} route targets (bisection up to {} s each).",
                targets.size() * targets.size(), targets.size(), period);

        List<ProbeResult> results = new ArrayList<>();
        for (ProbeTarget leader : targets) {
            for (ProbeTarget follower : targets) {
                if (!leader.direction().equals(follower.direction())) {
                    continue; // headways act within one direction's entry
                }
                results.add(probePair(template, leader, follower, period));
            }
        }

        writeCsv(results);
        logSuggestedMatrix(results);
        log.info("Headway probe for {} finished: {} pairs measured.", buildingBlock.name(), results.size());
    }

    /**
     * Distinct (product, route, direction) combinations of the operational plan, resolved against
     * the template schedule.
     */
    private List<ProbeTarget> collectTargets(OperationalPlan plan, Scenario template) {
        Map<String, ProbeTarget> targets = new LinkedHashMap<>();
        boolean bidirectional = plan.getTrainVolumes().isBidirectional();

        plan.getTrafficFlows().values().stream()
                .sorted(Comparator.comparing(flow -> flow.getId()))
                .forEach(flow -> flow.getRoutes().entrySet().stream()
                        .sorted(Comparator.comparing(e -> e.getKey().getId()))
                        .forEach(entry -> {
                            Product product = entry.getKey();
                            RouteMapping mapping = entry.getValue();
                            addTarget(targets, template, product, mapping.getForwardRouteId(), "forward");
                            String reverseId = mapping.getReverseRouteId();
                            if (bidirectional && reverseId != null && !reverseId.isBlank()
                                    && !reverseId.equals(mapping.getForwardRouteId())) {
                                addTarget(targets, template, product, reverseId, "reverse");
                            }
                        }));

        return List.copyOf(targets.values());
    }

    private void addTarget(Map<String, ProbeTarget> targets, Scenario template, Product product, String routeId,
                           String direction) {
        String key = product.getId() + ":" + routeId + ":" + direction;
        if (targets.containsKey(key)) {
            return;
        }

        TransitLine line = template.getTransitSchedule().getTransitLines()
                .get(Id.create(product.getId(), TransitLine.class));
        if (line == null) {
            throw new IllegalStateException("Template schedule missing TransitLine: " + product.getId());
        }
        TransitRoute route = line.getRoutes().get(Id.create(routeId, TransitRoute.class));
        if (route == null) {
            throw new IllegalStateException(
                    String.format("Template line '%s' missing route '%s'.", product.getId(), routeId));
        }

        VehicleType vehicleType = route.getDepartures().values().stream()
                .map(dep -> template.getTransitVehicles().getVehicles().get(dep.getVehicleId()).getType())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Route " + routeId + " has no departures/vehicles."));

        double approachTime = 0.0;
        Object attribute = route.getAttributes().getAttribute(TrainRunCalculator.ENTRY_APPROACH_TIME_ATTRIBUTE);
        if (attribute instanceof Number number) {
            approachTime = number.doubleValue();
        } else {
            log.warn("Route {} has no '{}' attribute — probing on departure instead of entry times.", routeId,
                    TrainRunCalculator.ENTRY_APPROACH_TIME_ATTRIBUTE);
        }

        targets.put(key, new ProbeTarget(product, routeId, direction, line, route, vehicleType, approachTime));
    }

    /**
     * Bisection on the entry spacing: smallest integer spacing at which the follower's maximum delay
     * stays within tolerance. Assumes monotonicity (more spacing never hurts), which holds for a
     * two-train interaction.
     */
    private ProbeResult probePair(Scenario template, ProbeTarget leader, ProbeTarget follower, int period)
            throws IOException {
        String pairId = (leader.product().getId() + "_" + leader.routeId() + "__" + follower.product().getId()
                + "_" + follower.routeId() + "_" + leader.direction()).toLowerCase();

        int runs = 0;
        int lo = 1;
        int hi = period;

        runs++;
        if (followerDelay(template, leader, follower, hi, pairId) > toleranceSeconds) {
            log.error("Pair {}: follower is still delayed at a spacing of one full period — no headway found.",
                    pairId);
            return new ProbeResult(leader, follower, -1, runs);
        }

        runs++;
        if (followerDelay(template, leader, follower, lo, pairId) <= toleranceSeconds) {
            return new ProbeResult(leader, follower, lo, runs);
        }

        while (hi - lo > 1) {
            int mid = (lo + hi) / 2;
            runs++;
            if (followerDelay(template, leader, follower, mid, pairId) <= toleranceSeconds) {
                hi = mid;
            } else {
                lo = mid;
            }
        }
        log.info("Pair {}: measured minimal headway {} s ({} probe runs).", pairId, hi, runs);
        return new ProbeResult(leader, follower, hi, runs);
    }

    /**
     * Runs one two-train probe (leader enters at {@link #LEADER_ENTRY_TIME}, follower {@code spacing}
     * seconds later) and returns the follower's maximum delay over all its stops.
     */
    private double followerDelay(Scenario template, ProbeTarget leader, ProbeTarget follower, int spacing,
                                 String pairId) throws IOException {
        Path probeDir = outputDirectory.resolve("probes").resolve(pairId).resolve("s_" + spacing);
        Files.createDirectories(probeDir);

        // build the two-train schedule
        TransitScheduleFactory factory = template.getTransitSchedule().getFactory();
        TransitSchedule schedule = factory.createTransitSchedule();
        template.getTransitSchedule().getFacilities().values().forEach(schedule::addStopFacility);
        Vehicles vehicles = VehicleUtils.createVehiclesContainer();
        template.getTransitVehicles().getVehicleTypes().values().forEach(vehicles::addVehicleType);

        double leaderDeparture = LEADER_ENTRY_TIME - leader.approachTime();
        double followerDeparture = LEADER_ENTRY_TIME + spacing - follower.approachTime();
        Id<Vehicle> followerVehicleId = addProbeDeparture(schedule, vehicles, follower, "follower",
                followerDeparture);
        addProbeDeparture(schedule, vehicles, leader, "leader", leaderDeparture);

        Path scheduleFile = probeDir.resolve("schedule.xml.gz");
        Path vehiclesFile = probeDir.resolve("vehicles.xml.gz");
        new TransitScheduleWriter(schedule).writeFile(scheduleFile.toString());
        new MatsimVehicleWriter(vehicles).writeFile(vehiclesFile.toString());

        // configure and run the simulation
        Config config = ConfigUtils.loadConfig(ResourceLoader.getPath(buildingBlock.getConfigFilePath()).toString());
        String runId = "probe";
        config.controller().setRunId(runId);
        config.controller().setOutputDirectory(probeDir.resolve("run").toString());
        config.network().setInputFile(ResourceLoader.getPath(buildingBlock.getNetworkFilePath()).toString());
        config.transit().setTransitScheduleFile(scheduleFile.toString());
        config.transit().setVehiclesFile(vehiclesFile.toString());
        RailsimConfigHelper.configure(config);

        Scenario scenario = ScenarioUtils.loadScenario(config);
        Controller controller = ControllerUtils.createController(scenario);
        controller.addOverridingModule(new RailsimModule());
        controller.configureQSimComponents(c -> new RailsimQSimModule().configure(c));
        controller.run();

        // extract the follower's maximum delay
        Path eventsFile = probeDir.resolve("run")
                .resolve("ITERS")
                .resolve("it.0")
                .resolve(runId + ".0.events.xml.gz");
        TrainDelayEventHandler handler =
                new TrainDelayEventHandler(scenario.getTransitSchedule(), scenario.getTransitVehicles());
        EventsManager eventsManager = EventsUtils.createEventsManager();
        eventsManager.addHandler(handler);
        new MatsimEventsReader(eventsManager).readFile(eventsFile.toString());

        double maxDelay = handler.getStopEvents().stream()
                .filter(stop -> stop.vehicleId().equals(followerVehicleId))
                .mapToDouble(stop -> Math.max(stop.arrivalDelay(), stop.departureDelay()))
                .max()
                .orElseGet(() -> {
                    log.warn("Pair {} at spacing {}: follower produced no stop events — treating as delayed.",
                            pairId, spacing);
                    return Double.MAX_VALUE;
                });

        if (!keepProbeRuns) {
            IOUtils.deleteDirectoryRecursively(probeDir);
        }
        return maxDelay;
    }

    private Id<Vehicle> addProbeDeparture(TransitSchedule schedule, Vehicles vehicles, ProbeTarget target,
                                          String role, double departureTime) {
        TransitScheduleFactory factory = schedule.getFactory();
        VehiclesFactory vehiclesFactory = vehicles.getFactory();

        TransitLine line = schedule.getTransitLines().get(target.line().getId());
        if (line == null) {
            line = factory.createTransitLine(target.line().getId());
            schedule.addTransitLine(line);
        }

        // roles get their own route copy even when leader and follower share a template route, so
        // each vehicle's planned times stay unambiguous
        Id<TransitRoute> routeId = Id.create(target.route().getId() + "_" + role, TransitRoute.class);
        TransitRoute route = factory.createTransitRoute(routeId, target.route().getRoute(),
                target.route().getStops(), target.route().getTransportMode());

        Id<Vehicle> vehicleId = Id.create("veh_probe_" + role, Vehicle.class);
        Vehicle vehicle = vehiclesFactory.createVehicle(vehicleId, target.vehicleType());
        vehicles.addVehicle(vehicle);

        Departure departure = factory.createDeparture(Id.create("dep_probe_" + role, Departure.class),
                departureTime);
        departure.setVehicleId(vehicleId);
        route.addDeparture(departure);
        line.addRoute(route);

        return vehicleId;
    }

    private void writeCsv(List<ProbeResult> results) throws IOException {
        Path outputFile = outputDirectory.resolve(OUTPUT_FILE);
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile)) {
            writer.write("use_case,building_block,direction,leader_product,leader_route,follower_product,"
                    + "follower_route,measured_min_headway_s,scalar_leader_headway_s,probe_runs");
            writer.newLine();
            for (ProbeResult result : results) {
                writer.write(String.join(",", buildingBlock.getUseCase().name(), buildingBlock.name(),
                        result.leader().direction(), result.leader().product().getId(), result.leader().routeId(),
                        result.follower().product().getId(), result.follower().routeId(),
                        String.valueOf(result.minHeadway()),
                        String.valueOf(result.leader().product().getMinHeadway()),
                        String.valueOf(result.simulationRuns())));
                writer.newLine();
            }
        }
        log.info("Measured headways written to {}", outputFile);
    }

    /**
     * Logs a conservative product-level matrix (max over route pairs) ready to paste into the
     * operational plan. Route-level differences (e.g. stopping vs. passing flows of one product)
     * belong in per-mode {@code headwayMatrixOverrides} instead.
     */
    private void logSuggestedMatrix(List<ProbeResult> results) {
        Map<String, Map<String, Integer>> matrix = new TreeMap<>();
        for (ProbeResult result : results) {
            if (result.minHeadway() < 0) {
                continue;
            }
            matrix.computeIfAbsent(result.leader().product().getId(), p -> new TreeMap<>())
                    .merge(result.follower().product().getId(), result.minHeadway(), Math::max);
        }
        log.info("Suggested plan-level headwayMatrix (conservative max over route pairs): {}", matrix);
    }
}
