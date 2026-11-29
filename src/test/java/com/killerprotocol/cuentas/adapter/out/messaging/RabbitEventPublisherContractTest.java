package com.killerprotocol.cuentas.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.Iterator;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.killerprotocol.cuentas.application.event.JugadorRegistradoEvent;
import com.killerprotocol.cuentas.config.CuentasConfig;
import com.killerprotocol.cuentas.fixtures.EventFixtureLoader;

class RabbitEventPublisherContractTest {

    private final ObjectMapper json = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final RabbitEventPublisher publisher = new RabbitEventPublisher(rabbit, json);

    @Test
    void serializadoContieneTodosLosCamposDeLaFixture() throws Exception {
        JsonNode fixture = json.readTree(EventFixtureLoader.cargar("jugador.registrado"));

        JugadorRegistradoEvent evento = new JugadorRegistradoEvent(
                fixture.get("eventId").asText(),
                Instant.parse(fixture.get("occurredAt").asText()),
                fixture.get("version").asInt(),
                fixture.get("playerId").asText(),
                fixture.get("displayName").asText());

        JsonNode serializado = json.readTree(json.writeValueAsBytes(evento));

        Iterator<String> campos = fixture.fieldNames();
        while (campos.hasNext()) {
            String campo = campos.next();
            assertThat(serializado.has(campo))
                    .as("el campo '%s' de la fixture debe estar en el evento serializado", campo)
                    .isTrue();
        }

        assertThat(serializado).isEqualTo(fixture);
    }

    @Test
    void publicaAlExchangeDeCuentasConLaRoutingKeyDelEventoYMensajeriaPersistenteJson() throws Exception {
        JugadorRegistradoEvent evento = new JugadorRegistradoEvent("e-1",
                Instant.parse("2026-11-25T19:10:00Z"), 1, "p-1", "Kouzou");

        publisher.publicar(evento);

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq(CuentasConfig.EXCHANGE_ACCOUNTS),
                eq(CuentasConfig.ROUTING_KEY_JUGADOR_REGISTRADO), captor.capture());
        Message mensaje = captor.getValue();

        assertThat(mensaje.getMessageProperties().getDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(mensaje.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(mensaje.getMessageProperties().getContentEncoding()).isEqualTo("UTF-8");
        assertThat(mensaje.getMessageProperties().getCorrelationId()).isEqualTo(evento.eventId());

        JsonNode cuerpo = json.readTree(mensaje.getBody());
        assertThat(cuerpo.get("eventId").asText()).isEqualTo("e-1");
        assertThat(cuerpo.get("playerId").asText()).isEqualTo("p-1");
        assertThat(cuerpo.get("displayName").asText()).isEqualTo("Kouzou");
    }

    @Test
    void losNombresDeLaTopologiaCoincidenConElContrato() {

        assertThat(CuentasConfig.EXCHANGE_ACCOUNTS).isEqualTo("killer.accounts");
        assertThat(CuentasConfig.EXCHANGE_MODERACION).isEqualTo("killer.moderation");
        assertThat(CuentasConfig.ROUTING_KEY_JUGADOR_REGISTRADO).isEqualTo("jugador.registrado");
        assertThat(CuentasConfig.ROUTING_KEY_SANCION_APLICADA).isEqualTo("sancion.aplicada");
        assertThat(CuentasConfig.COLA_SANCION_APLICADA).isEqualTo("cuentas.sancion.aplicada");
        assertThat(CuentasConfig.COLA_SANCION_DLQ).isEqualTo("cuentas.sancion.aplicada.dlq");
    }
}
