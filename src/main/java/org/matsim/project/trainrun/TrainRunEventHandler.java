package org.matsim.project.trainrun;

import lombok.Getter;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.TransitDriverStartsEvent;
import org.matsim.api.core.v01.events.handler.LinkEnterEventHandler;
import org.matsim.api.core.v01.events.handler.TransitDriverStartsEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.api.experimental.events.VehicleArrivesAtFacilityEvent;
import org.matsim.core.api.experimental.events.handler.VehicleArrivesAtFacilityEventHandler;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.vehicles.Vehicle;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Event handler to capture train travel times between stops and the time each train first enters
 * one of the given entry links.
 */
public class TrainRunEventHandler implements TransitDriverStartsEventHandler, VehicleArrivesAtFacilityEventHandler,
        LinkEnterEventHandler {

    @Getter
    private final Map<Id<Departure>, Map<Id<TransitStopFacility>, Double>> arrivalTimesPerDeparture = new HashMap<>();
    @Getter
    private final Map<Id<Departure>, Double> entryLinkEnterTimesPerDeparture = new HashMap<>();
    private final Map<Id<Vehicle>, Id<Departure>> vehicleToDeparture = new HashMap<>();
    private final Set<Id<Link>> entryLinks;

    public TrainRunEventHandler(Set<Id<Link>> entryLinks) {
        this.entryLinks = entryLinks;
    }

    @Override
    public void handleEvent(TransitDriverStartsEvent event) {
        vehicleToDeparture.put(event.getVehicleId(), event.getDepartureId());
    }

    @Override
    public void handleEvent(VehicleArrivesAtFacilityEvent event) {
        Id<Departure> departureId = vehicleToDeparture.get(event.getVehicleId());
        if (departureId == null) {
            return;
        }

        arrivalTimesPerDeparture.computeIfAbsent(departureId, _ -> new LinkedHashMap<>())
                .put(event.getFacilityId(), event.getTime());
    }

    @Override
    public void handleEvent(LinkEnterEvent event) {
        if (!entryLinks.contains(event.getLinkId())) {
            return;
        }

        Id<Departure> departureId = vehicleToDeparture.get(event.getVehicleId());
        if (departureId == null) {
            return;
        }

        // only the first entry-link passage counts as the block entry
        entryLinkEnterTimesPerDeparture.putIfAbsent(departureId, event.getTime());
    }

    @Override
    public void reset(int iteration) {
        arrivalTimesPerDeparture.clear();
        entryLinkEnterTimesPerDeparture.clear();
        vehicleToDeparture.clear();
    }
}
