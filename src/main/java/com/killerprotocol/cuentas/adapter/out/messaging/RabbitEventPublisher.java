package com.killerprotocol.cuentas.adapter.out.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.killerprotocol.cuentas.application.event.JugadorRegistradoEvent;
import com.killerprotocol.cuentas.application.port.out.EventPublisher;

public class RabbitEventPublisher implements EventPublisher {

    static final String EXCHANGE = "killer.accounts";
    static final String ROUTING_KEY_JUGADOR_REGISTRADO = "jugador.registrado";

    private static final Logger log = LoggerFactory.getLogger(RabbitEventPublisher.class);

    private final RabbitTemplate rabbit;
    private final ObjectMapper json;

    public RabbitEventPublisher(RabbitTemplate rabbit, ObjectMapper json) {
        this.rabbit = Objects.requireNonNull(rabbit, "rabbit");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public void publicar(JugadorRegistradoEvent evento) {
        Objects.requireNonNull(evento, "evento");
        try {
            byte[] cuerpo = json.writeValueAsBytes(evento);
            MessageProperties props = new MessageProperties();
            props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            props.setContentEncoding(StandardCharsets.UTF_8.name());
            props.setDeliveryMode(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
            props.setCorrelationId(evento.eventId());
            Message mensaje = MessageBuilder.withBody(cuerpo)
                    .andProperties(props)
                    .build();
            rabbit.send(EXCHANGE, ROUTING_KEY_JUGADOR_REGISTRADO, mensaje);
            log.info("publicado evento {} para el jugador {} (eventId={})",
                    ROUTING_KEY_JUGADOR_REGISTRADO, evento.playerId(), evento.eventId());
        } catch (JsonProcessingException e) {

            throw new AmqpException("no se pudo serializar el evento jugador.registrado", e);
        } catch (IOException e) {
            throw new AmqpException("fallo de E/S al publicar jugador.registrado", e);
        }
    }
}
