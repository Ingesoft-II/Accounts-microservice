package com.killerprotocol.cuentas.adapter.out.identity;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.killerprotocol.cuentas.application.port.out.GoogleIdentityVerifier;
import com.killerprotocol.cuentas.domain.exception.IdTokenInvalidoException;

public class GoogleIdentityVerifierAdapter implements GoogleIdentityVerifier {

    private static final Logger log = LoggerFactory.getLogger(GoogleIdentityVerifierAdapter.class);

    private static final GsonFactory JSON = new GsonFactory();

    private final GoogleIdTokenVerifier verifier;

    public GoogleIdentityVerifierAdapter(String googleClientId) {
        if (googleClientId == null || googleClientId.isBlank()) {
            throw new IllegalArgumentException("GOOGLE_CLIENT_ID es obligatorio en modo real");
        }
        this.verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), JSON)
                .setAudience(List.of(googleClientId))
                .build();
    }

    @Override
    public Identidad verify(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            throw new IdTokenInvalidoException("el idToken es vacío");
        }
        GoogleIdToken token;
        try {
            token = GoogleIdToken.parse(JSON, idToken);
        } catch (Exception e) {
            throw new IdTokenInvalidoException("el idToken no se pudo leer como JWT de Google");
        }
        boolean valido;
        try {
            valido = verifier.verify(token);
        } catch (Exception e) {
            log.warn("error de red/certificados al verificar el id token de Google: {}", e.getMessage());
            throw new IdTokenInvalidoException("no se pudo verificar el idToken de Google");
        }
        if (!valido) {
            log.warn("id token de Google rechazado: firma/audience/expiración inválidas");
            throw new IdTokenInvalidoException("el idToken no pasó la verificación de Google");
        }
        String email = token.getPayload().getEmail();
        if (email == null || email.isBlank() || !Boolean.TRUE.equals(token.getPayload().getEmailVerified())) {
            log.warn("id token de Google sin email verificado");
            throw new IdTokenInvalidoException("el idToken no trae un email verificado");
        }
        Object nombre = token.getPayload().get("name");
        return new Identidad(token.getPayload().getSubject(), email,
                nombre != null ? nombre.toString() : null);
    }
}
