package com.killerprotocol.cuentas.fakes;

import com.killerprotocol.cuentas.application.port.out.GoogleIdentityVerifier;
import com.killerprotocol.cuentas.domain.exception.IdTokenInvalidoException;

public class DevIdentityVerifier implements GoogleIdentityVerifier {

    @Override
    public Identidad verify(String idToken) {
        if (idToken == null || !idToken.startsWith("dev:")) {
            throw new IdTokenInvalidoException("el idToken no tiene el formato dev:<email>");
        }
        String email = idToken.substring("dev:".length());
        if (email.isBlank() || !email.contains("@")) {
            throw new IdTokenInvalidoException("el idToken no contiene un email válido");
        }
        return new Identidad("dev:" + email, email, null);
    }
}
