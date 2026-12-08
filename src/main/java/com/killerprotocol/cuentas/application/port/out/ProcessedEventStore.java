package com.killerprotocol.cuentas.application.port.out;

public interface ProcessedEventStore {

    boolean existe(String eventId);

    void registrar(String eventId);
}
