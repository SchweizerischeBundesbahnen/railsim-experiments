package org.matsim.project.sampling;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.project.sampling.strategy.DepartureSamplingStrategy;
import org.matsim.project.sampling.strategy.PeriodOccupancy;
import org.matsim.project.trainrun.TrainRunCalculator;
import org.matsim.project.scenario.plan.OperatingMode;
import org.matsim.project.scenario.plan.Product;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.vehicles.*;

import java.util.*;

@RequiredArgsConstructor
@Log4j2
public class StatefulScheduleSampler {

    private final Random random;
    private final Scenario scenario;
    private final OperatingMode operatingMode;
    private final int samplingPeriod;
    private final int trainsPerPeriod;
    private final int simulationTime;
    private final boolean isBidirectional;
    private final HeadwayModel headwayModel;

    private final Map<Id<TransitRoute>, Id<VehicleType>> routeVehicleType = new HashMap<>();

    public StatefulScheduleSampler(long seed, Scenario scenario, OperatingMode operatingMode, int samplingPeriod,
                                   int trainsPerPeriod, int simulationTime, boolean isBidirectional,
                                   HeadwayModel headwayModel) {
        this.random = new Random(seed);
        this.scenario = scenario;
        this.operatingMode = operatingMode;
        this.samplingPeriod = samplingPeriod;
        this.trainsPerPeriod = trainsPerPeriod;
        this.simulationTime = simulationTime;
        this.isBidirectional = isBidirectional;
        this.headwayModel = headwayModel;

        // initialize route-to-vehicle-type mapping from template
        cacheRouteVehicleTypes();
    }

    /**
     * Generates a new transit schedule with sampled departures.
     */
    public Sample sample(DepartureSamplingStrategy samplingStrategy) {
        final TransitSchedule templateSchedule = this.scenario.getTransitSchedule();

        // occupation-aware strategies share these trackers so products block each other per direction
        PeriodOccupancy forwardOccupancy = new PeriodOccupancy(this.samplingPeriod);
        PeriodOccupancy reverseOccupancy = new PeriodOccupancy(this.samplingPeriod);

        // no need to deep copy, since no changes are made on stop facilities
        TransitSchedule newSchedule = scenario.getTransitSchedule().getFactory().createTransitSchedule();
        templateSchedule.getFacilities().values().forEach(newSchedule::addStopFacility);

        // no need to deep copy, since transit vehicles types stay the same
        Vehicles newVehicles = VehicleUtils.createVehiclesContainer();
        this.scenario.getTransitVehicles().getVehicleTypes().values().forEach(newVehicles::addVehicleType);

        // distribute total volume across products and flows
        TrainVolumeDiscretizer distributor = new TrainVolumeDiscretizer(this.random);
        List<TrainVolumeDiscretizer.TrainVolume> distributedVolumes =
                distributor.discretize(this.trainsPerPeriod, this.operatingMode);

        // convert volumes into planned routes
        List<PlannedRoute> plannedRoutes = new ArrayList<>();
        for (TrainVolumeDiscretizer.TrainVolume volume : distributedVolumes) {
            String fwdId = volume.routeMapping().getForwardRouteId();
            String revId = volume.routeMapping().getReverseRouteId();
            boolean hasReverse = revId != null && !revId.isBlank();
            int minHeadway = volume.product().getMinHeadway();

            // unidirectional case: sample forward route with amount
            if (!isBidirectional) {
                if (hasReverse) {
                    throw new IllegalArgumentException(String.format(
                            "Product %s: Global mode is unidirectional, but a reverse route '%s' was provided.",
                            volume.product().getId(), revId));
                }

                Match forwardMatch = findMatchingRoute(volume.product(), fwdId);
                plannedRoutes.add(new PlannedRoute(forwardMatch, "", volume.amount(), minHeadway, forwardOccupancy,
                        volume.product()));
            }

            // bidirectional case: sample both forward and reverse routes with amount each
            else {
                if (!hasReverse) {
                    throw new IllegalStateException(String.format(
                            "Product %s: Bidirectional mode enabled but no reverse route defined for forward route '%s'.",
                            volume.product().getId(), fwdId));
                }

                // one-way route (special case): sample forward with double amount
                if (fwdId.equals(revId)) {
                    Match match = findMatchingRoute(volume.product(), fwdId);
                    plannedRoutes.add(new PlannedRoute(match, "one-way", volume.amount() * 2, minHeadway,
                            forwardOccupancy, volume.product()));

                } else {  // bidirectional route (standard): sample both directions
                    Match forwardMatch = findMatchingRoute(volume.product(), fwdId);
                    plannedRoutes.add(new PlannedRoute(forwardMatch, "forward", volume.amount(), minHeadway,
                            forwardOccupancy, volume.product()));

                    Match reverseMatch = findMatchingRoute(volume.product(), revId);
                    plannedRoutes.add(new PlannedRoute(reverseMatch, "reverse", volume.amount(), minHeadway,
                            reverseOccupancy, volume.product()));
                }
            }
        }

        // sample all routes in one batch, so occupation-aware strategies can place the individual
        // trains of all products in a globally shuffled order
        List<DepartureSamplingStrategy.SamplingRequest> requests = plannedRoutes.stream()
                .map(r -> new DepartureSamplingStrategy.SamplingRequest(r.amount(), r.occupation(),
                        r.periodOccupancy(), getEntryApproachTime(r.match().transitRoute()), r.product()))
                .toList();
        List<List<Double>> departureTimes =
                samplingStrategy.sampleDepartureBatch(requests, this.samplingPeriod, this.simulationTime, random);

        for (int i = 0; i < plannedRoutes.size(); i++) {
            addTransitRoute(newSchedule, newVehicles, plannedRoutes.get(i), departureTimes.get(i));
        }

        List<ScheduleAnnotation> annotations =
                annotate(plannedRoutes, requests, departureTimes, forwardOccupancy);

        return new Sample(newSchedule, newVehicles, annotations);
    }

    /**
     * Describes each direction's sampled entry pattern analytically (bucket sequence, slack, margins,
     * surrogate delay), independent of the strategy that produced it. Entry offsets are reconstructed
     * from the first-period departures plus each route's approach time.
     */
    private List<ScheduleAnnotation> annotate(List<PlannedRoute> plannedRoutes,
                                              List<DepartureSamplingStrategy.SamplingRequest> requests,
                                              List<List<Double>> departureTimes, PeriodOccupancy forwardOccupancy) {
        if (this.simulationTime < this.samplingPeriod) {
            log.warn("Simulation time {} s is shorter than the sampling period {} s — skipping schedule annotation.",
                    this.simulationTime, this.samplingPeriod);
            return List.of();
        }

        Map<PeriodOccupancy, List<ScheduleAnnotation.EntryOffset>> entriesPerTracker = new IdentityHashMap<>();
        List<PeriodOccupancy> trackerOrder = new ArrayList<>();
        for (int i = 0; i < plannedRoutes.size(); i++) {
            PlannedRoute route = plannedRoutes.get(i);
            double approachTime = requests.get(i).approachTime();
            List<ScheduleAnnotation.EntryOffset> entries =
                    entriesPerTracker.computeIfAbsent(route.periodOccupancy(), tracker -> {
                        trackerOrder.add(tracker);
                        return new ArrayList<>();
                    });
            departureTimes.get(i)
                    .stream()
                    .filter(departure -> departure < this.samplingPeriod)
                    .forEach(departure -> entries.add(new ScheduleAnnotation.EntryOffset(route.product(),
                            (departure + approachTime) % this.samplingPeriod)));
        }

        int horizonPeriods = (this.simulationTime + this.samplingPeriod - 1) / this.samplingPeriod;
        return trackerOrder.stream()
                .map(tracker -> ScheduleAnnotation.annotate(tracker == forwardOccupancy ? "forward" : "reverse",
                        entriesPerTracker.get(tracker), this.samplingPeriod, horizonPeriods, this.headwayModel))
                .toList();
    }

    private void addTransitRoute(TransitSchedule schedule, Vehicles vehicles, PlannedRoute plannedRoute,
                                 List<Double> departureTimes) {

        Match match = plannedRoute.match();
        TransitScheduleFactory sf = schedule.getFactory();
        VehiclesFactory vf = vehicles.getFactory();

        // get or create new transit line
        TransitLine newLine = schedule.getTransitLines().get(match.transitLine.getId());
        if (newLine == null) {
            newLine = sf.createTransitLine(match.transitLine.getId());
            schedule.addTransitLine(newLine);
        }

        // ensure a route is never added twice
        if (newLine.getRoutes().containsKey(match.transitRoute.getId())) {
            throw new RuntimeException("Duplicate route id " + match.transitRoute.getId());
        }

        // create route with the sampled departures
        String directionSuffix = plannedRoute.directionSuffix();
        String suffix = (directionSuffix == null || directionSuffix.isBlank()) ? "" : "_" + directionSuffix;
        Id<TransitRoute> scopedRouteId = Id.create(match.transitRoute.getId().toString() + suffix, TransitRoute.class);
        TransitRoute newRoute =
                sf.createTransitRoute(scopedRouteId, match.transitRoute.getRoute(), match.transitRoute.getStops(),
                        match.transitRoute.getTransportMode());

        for (int i = 0; i < departureTimes.size(); i++) {
            double time = departureTimes.get(i);

            // create unique vehicle
            Id<Vehicle> vehicleId = Id.create("veh_" + scopedRouteId + "_" + i, Vehicle.class);
            Vehicle vehicle = vf.createVehicle(vehicleId, match.vehicleType);
            vehicles.addVehicle(vehicle);

            // create departure
            Id<Departure> depId = Id.create("dep_" + scopedRouteId + "_" + i, Departure.class);
            Departure departure = sf.createDeparture(depId, time);
            departure.setVehicleId(vehicleId);
            newRoute.addDeparture(departure);
        }

        newLine.addRoute(newRoute);
    }

    private double getEntryApproachTime(TransitRoute route) {
        Object attribute = route.getAttributes().getAttribute(TrainRunCalculator.ENTRY_APPROACH_TIME_ATTRIBUTE);
        if (attribute instanceof Number approachTime) {
            return approachTime.doubleValue();
        }
        log.warn("Route {} has no '{}' attribute — sampling on departure times instead of block entry times.",
                route.getId(), TrainRunCalculator.ENTRY_APPROACH_TIME_ATTRIBUTE);
        return 0.0;
    }

    private Match findMatchingRoute(Product product, String routeIdStr) {
        Id<TransitLine> lineId = Id.create(product.getId(), TransitLine.class);
        TransitLine line = scenario.getTransitSchedule().getTransitLines().get(lineId);

        if (line == null) {
            throw new IllegalStateException("Template schedule missing TransitLine: " + lineId);
        }

        Id<TransitRoute> routeId = Id.create(routeIdStr, TransitRoute.class);
        TransitRoute route = line.getRoutes().get(routeId);

        if (route == null) {
            throw new IllegalStateException(String.format("Template line '%s' missing route '%s'", lineId, routeId));
        }

        Id<VehicleType> vtId = routeVehicleType.get(route.getId());
        VehicleType vType = scenario.getTransitVehicles().getVehicleTypes().get(vtId);

        return new Match(line, route, vType);
    }

    private void cacheRouteVehicleTypes() {
        for (TransitLine line : scenario.getTransitSchedule().getTransitLines().values()) {
            for (TransitRoute route : line.getRoutes().values()) {
                Set<Id<VehicleType>> vTypes = new HashSet<>();
                route.getDepartures().values().forEach(dep -> {
                    Vehicle v = scenario.getTransitVehicles().getVehicles().get(dep.getVehicleId());
                    vTypes.add(v.getType().getId());
                });

                if (vTypes.size() != 1) {
                    throw new IllegalStateException("Route " + route.getId() + " must have exactly one vehicle type.");
                }
                routeVehicleType.put(route.getId(), vTypes.iterator().next());
            }
        }
    }

    private record Match(TransitLine transitLine, TransitRoute transitRoute, VehicleType vehicleType) {
    }

    private record PlannedRoute(Match match, String directionSuffix, int amount, int occupation,
                                PeriodOccupancy periodOccupancy, Product product) {
    }

    public record Sample(TransitSchedule schedule, Vehicles vehicles, List<ScheduleAnnotation> annotations) {
    }
}