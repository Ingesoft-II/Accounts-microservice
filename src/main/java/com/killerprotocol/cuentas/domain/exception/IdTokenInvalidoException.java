package com.killerprotocol.cuentas.domain.exception;

public class IdTokenInvalidoException extends RuntimeException {

    public IdTokenInvalidoException(String mensaje) {
        super(mensaje);
    }
}
