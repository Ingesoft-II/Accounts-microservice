package com.killerprotocol.cuentas.adapter.out.identity;

import com.killerprotocol.cuentas.application.port.out.GoogleIdentityVerifier;
import com.killerprotocol.cuentas.domain.exception.IdTokenInvalidoException;

public class DevIdentityVerifier implements GoogleIdentityVerifier {

    static final String PREFIJO = "dev:";

    @Override
    public Identidad verify(String idToken) {
        if (idToken == null || !idToken.startsWith(PREFIJO)) {
            throw new IdTokenInvalidoException("el idToken no tiene el formato dev:<email>");
        }
        String email = idToken.substring(PREFIJO.length());
        if (email.isBlank() || !email.contains("@")) {
            throw new IdTokenInvalidoException("el idToken no contiene un email válido");
        }
        return new Identidad(PREFIJO + email, email, null);
    }
}
