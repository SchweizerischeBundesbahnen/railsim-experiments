package org.matsim.project.trainrun;

import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.TransitDriverStartsEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.vehicles.Vehicle;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainRunEventHandlerTest {

    private static final Id<Link> ENTRY_LINK = Id.createLinkId("entry");

    private TransitDriverStartsEvent driverStarts(Id<Vehicle> vehicle, Id<Departure> departure) {
        return new TransitDriverStartsEvent(0.0, Id.createPersonId("driver_" + vehicle), vehicle,
                Id.create("line", TransitLine.class), Id.create("route", TransitRoute.class), departure);
    }

    @Test
    void testCapturesFirstEntryLinkPassageOnly() {
        TrainRunEventHandler handler = new TrainRunEventHandler(Set.of(ENTRY_LINK));
        Id<Vehicle> vehicle = Id.create("veh1", Vehicle.class);
        Id<Departure> departure = Id.create("routeAdep_0", Departure.class);

        handler.handleEvent(driverStarts(vehicle, departure));
        handler.handleEvent(new LinkEnterEvent(50.0, vehicle, Id.createLinkId("approach")));
        handler.handleEvent(new LinkEnterEvent(120.0, vehicle, ENTRY_LINK));
        handler.handleEvent(new LinkEnterEvent(500.0, vehicle, ENTRY_LINK));

        assertEquals(Map.of(departure, 120.0), handler.getEntryLinkEnterTimesPerDeparture());
    }

    @Test
    void testIgnoresVehiclesWithoutDeparture() {
        TrainRunEventHandler handler = new TrainRunEventHandler(Set.of(ENTRY_LINK));

        handler.handleEvent(new LinkEnterEvent(120.0, Id.create("unknown", Vehicle.class), ENTRY_LINK));

        assertTrue(handler.getEntryLinkEnterTimesPerDeparture().isEmpty());
    }
}
