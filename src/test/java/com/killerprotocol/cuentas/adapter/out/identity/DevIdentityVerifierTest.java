package com.killerprotocol.cuentas.adapter.out.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.killerprotocol.cuentas.application.port.out.GoogleIdentityVerifier;
import com.killerprotocol.cuentas.domain.exception.IdTokenInvalidoException;

class DevIdentityVerifierTest {

    private final DevIdentityVerifier verifier = new DevIdentityVerifier();

    @Test
    void formatoValidoExtraeElEmailYSuSubject() {
        GoogleIdentityVerifier.Identidad identidad = verifier.verify("dev:ana.kp@gmail.com");

        assertThat(identidad.email()).isEqualTo("ana.kp@gmail.com");
        assertThat(identidad.subject()).isEqualTo("dev:ana.kp@gmail.com");
    }

    @Test
    void elSubjectEsEstableParaElMismoEmail() {
        GoogleIdentityVerifier.Identidad primera = verifier.verify("dev:ana.kp@gmail.com");
        GoogleIdentityVerifier.Identidad segunda = verifier.verify("dev:ana.kp@gmail.com");

        assertThat(primera.subject()).isEqualTo(segunda.subject());
        assertThat(primera.email()).isEqualTo(segunda.email());
    }

    @Test
    void rechazaOtroPrefijo() {
        assertThatThrownBy(() -> verifier.verify("prod:ana.kp@gmail.com"))
                .isInstanceOf(IdTokenInvalidoException.class);
        assertThatThrownBy(() -> verifier.verify("google:ana.kp@gmail.com"))
                .isInstanceOf(IdTokenInvalidoException.class);
    }

    @Test
    void rechazaNullYVacio() {
        assertThatThrownBy(() -> verifier.verify(null))
                .isInstanceOf(IdTokenInvalidoException.class);
        assertThatThrownBy(() -> verifier.verify(""))
                .isInstanceOf(IdTokenInvalidoException.class);
    }

    @Test
    void rechazaEmailInvalido() {
        assertThatThrownBy(() -> verifier.verify("dev:"))
                .isInstanceOf(IdTokenInvalidoException.class);
        assertThatThrownBy(() -> verifier.verify("dev:sin-arroba"))
                .isInstanceOf(IdTokenInvalidoException.class);
    }
}
