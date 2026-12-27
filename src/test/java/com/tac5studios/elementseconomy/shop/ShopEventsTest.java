package com.tac5studios.elementseconomy.shop;

import net.neoforged.bus.api.BusBuilder;
import net.neoforged.bus.api.Event;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShopEventsTest {
    static final class Observation extends Event {}

    @Test void failedObserverDoesNotInterruptTheNextDeliveryStep() {
        var bus = BusBuilder.builder().build();
        var calls = new ArrayList<String>();
        bus.addListener(Observation.class, event -> {
            calls.add("observer");
            throw new IllegalStateException("test observer");
        });
        ShopEvents.notifyObservers(bus, new Observation());
        calls.add("receipt");
        assertEquals(List.of("observer", "receipt"), calls);
    }
}
