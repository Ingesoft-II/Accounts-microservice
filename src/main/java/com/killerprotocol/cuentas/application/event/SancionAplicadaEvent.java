package com.killerprotocol.cuentas.application.event;

import java.time.Instant;
import java.util.Objects;

public record SancionAplicadaEvent(String eventId, Instant occurredAt, int version,
                                   String sanctionId, String playerId, SancionType type,
                                   Instant until, String reason, String reportId) {

    public SancionAplicadaEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(sanctionId, "sanctionId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(type, "type");
        if (version < 1) {
            throw new IllegalArgumentException("version debe ser >= 1");
        }
    }
}
