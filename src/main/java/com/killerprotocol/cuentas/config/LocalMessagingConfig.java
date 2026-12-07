package com.killerprotocol.cuentas.config;

import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.killerprotocol.cuentas.application.event.JugadorRegistradoEvent;
import com.killerprotocol.cuentas.application.port.out.EventPublisher;

/**
 * Modo "sin broker"
 */
@Configuration
@ConditionalOnProperty(prefix = "cuentas.messaging", name = "enabled", havingValue = "false")
public class LocalMessagingConfig {

    private static final Logger log = LoggerFactory.getLogger(LocalMessagingConfig.class);

    @Bean
    public EventPublisher loggingEventPublisher(ObjectMapper json) {
        log.warn("Mensajería RabbitMQ deshabilitada (cuentas.messaging.enabled=false): "
                + "no se publican eventos ni se consumen sanciones.");
        return new LoggingEventPublisher(json);
    }

    @Bean
    public HealthIndicator rabbitHealthIndicator() {
        return () -> Health.up()
                .withDetail("reason", "cuentas.messaging.enabled=false (broker no requerido)")
                .build();
    }

    static final class LoggingEventPublisher implements EventPublisher {

        private final ObjectMapper json;

        LoggingEventPublisher(ObjectMapper json) {
            this.json = Objects.requireNonNull(json, "json");
        }

        @Override
        public void publicar(JugadorRegistradoEvent evento) {
            Objects.requireNonNull(evento, "evento");
            String cuerpo;
            try {
                cuerpo = json.writeValueAsString(evento);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("no se pudo serializar jugador.registrado", e);
            }
            log.info("evento jugador.registrado (sin broker, no enviado): {}", cuerpo);
        }
    }
}
