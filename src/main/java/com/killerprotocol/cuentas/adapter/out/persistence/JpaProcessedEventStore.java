package com.killerprotocol.cuentas.adapter.out.persistence;

import java.time.Clock;
import java.util.Objects;

import com.killerprotocol.cuentas.adapter.out.persistence.repository.ProcessedEventRepository;
import com.killerprotocol.cuentas.application.port.out.ProcessedEventStore;

public class JpaProcessedEventStore implements ProcessedEventStore {

    private final ProcessedEventRepository repo;
    private final Clock clock;

    public JpaProcessedEventStore(ProcessedEventRepository repo, Clock clock) {
        this.repo = Objects.requireNonNull(repo, "repo");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean existe(String eventId) {
        return repo.existsById(eventId);
    }

    @Override
    public void registrar(String eventId) {
        repo.insertIgnore(eventId, clock.instant());
    }
}
