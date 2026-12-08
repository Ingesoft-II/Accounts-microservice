package com.killerprotocol.cuentas.fakes;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.killerprotocol.cuentas.application.port.out.ProcessedEventStore;

public class InMemoryProcessedEventStore implements ProcessedEventStore {

    private final Set<String> eventIds = ConcurrentHashMap.newKeySet();

    @Override
    public boolean existe(String eventId) {
        return eventIds.contains(eventId);
    }

    @Override
    public void registrar(String eventId) {
        eventIds.add(eventId);
    }
}
