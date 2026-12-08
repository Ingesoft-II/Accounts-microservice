package com.killerprotocol.cuentas.adapter.in.messaging;

import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;
import com.killerprotocol.cuentas.application.port.in.ApplySanctionUseCase;
import com.killerprotocol.cuentas.application.port.out.ProcessedEventStore;

public class SancionAplicadaListener {

    private static final Logger log = LoggerFactory.getLogger(SancionAplicadaListener.class);

    private final ObjectMapper json;
    private final ProcessedEventStore eventosProcesados;
    private final ApplySanctionUseCase aplicarSancion;

    public SancionAplicadaListener(ObjectMapper json,
                                   ProcessedEventStore eventosProcesados,
                                   ApplySanctionUseCase aplicarSancion) {
        this.json = Objects.requireNonNull(json, "json");
        this.eventosProcesados = Objects.requireNonNull(eventosProcesados, "eventosProcesados");
        this.aplicarSancion = Objects.requireNonNull(aplicarSancion, "aplicarSancion");
    }

    @RabbitListener(queues = "cuentas.sancion.aplicada")
    public void onSancionAplicada(Message message) {
        SancionAplicadaEvent evento;
        try {
            evento = json.readValue(message.getBody(), SancionAplicadaEvent.class);
        } catch (java.io.IOException | RuntimeException e) {

            log.error("mensaje sancion.aplicada no deserializable; se rechaza sin reintentar "
                    + "(caerá a la DLQ): {}", e.getMessage());
            throw new AmqpRejectAndDontRequeueException("sancion.aplicada no deserializable", e);
        }

        if (eventosProcesados.existe(evento.eventId())) {
            log.info("sancion.aplicada con eventId={} ya procesado; se descarta (idempotencia)",
                    evento.eventId());
            return;
        }

        aplicarSancion.aplicar(evento);

        eventosProcesados.registrar(evento.eventId());
        log.info("sancion.aplicada aplicado: playerId={}, type={} (eventId={})",
                evento.playerId(), evento.type(), evento.eventId());
    }
}
