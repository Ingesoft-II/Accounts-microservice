package com.killerprotocol.cuentas.fixtures;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class EventFixtureLoader {

    private static final Map<String, String> COPIAS_INCORPORADAS = Map.of(
            "jugador.registrado",
            "{ \"eventId\": \"e-1\", \"occurredAt\": \"2026-11-25T19:10:00Z\", \"version\": 1,\n"
            + "  \"playerId\": \"7b1f…\", \"displayName\": \"Kouzou\" }",
            "sancion.aplicada",
            "{ \"eventId\": \"e-6\", \"occurredAt\": \"2026-11-25T20:30:00Z\", \"version\": 1,\n"
            + "  \"sanctionId\": \"s-3\", \"playerId\": \"p-6\", \"type\": \"SUSPENSION\",\n"
            + "  \"until\": \"2026-11-26T20:30:00Z\", \"reason\": \"Uso de aimbot confirmado\", \"reportId\": \"r-12\" }");

    private EventFixtureLoader() {
    }

    public static String cargar(String routingKey) {
        Path local = Path.of(".env", "events", routingKey + ".example.json");
        if (Files.exists(local)) {
            try {
                return Files.readString(local);
            } catch (IOException e) {
                throw new UncheckedIOException("no se pudo leer la fixture " + local, e);
            }
        }
        String incrustada = COPIAS_INCORPORADAS.get(routingKey);
        if (incrustada == null) {
            throw new IllegalStateException("fixture desconocida: " + routingKey
                    + " (ni en .env/events/ ni incorporada)");
        }
        return incrustada;
    }
}
