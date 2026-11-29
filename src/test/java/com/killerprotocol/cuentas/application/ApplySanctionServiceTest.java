package com.killerprotocol.cuentas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;
import com.killerprotocol.cuentas.application.event.SancionType;
import com.killerprotocol.cuentas.application.service.ApplySanctionService;
import com.killerprotocol.cuentas.application.service.RefreshSessionService;
import com.killerprotocol.cuentas.domain.exception.CuentaNoEncontradaException;
import com.killerprotocol.cuentas.domain.exception.RefrescoInvalidoException;
import com.killerprotocol.cuentas.domain.model.Account;
import com.killerprotocol.cuentas.domain.model.AccountStatus;
import com.killerprotocol.cuentas.domain.model.RefreshToken;
import com.killerprotocol.cuentas.domain.model.Role;
import com.killerprotocol.cuentas.fakes.FakeTokenIssuer;
import com.killerprotocol.cuentas.fakes.InMemoryAccountRepository;
import com.killerprotocol.cuentas.fakes.InMemoryRefreshTokenRepository;

class ApplySanctionServiceTest {

    private static final Instant AHORA = Instant.parse("2026-11-25T20:31:00Z");
    private static final Clock CLOCK = Clock.fixed(AHORA, ZoneOffset.UTC);

    private final InMemoryAccountRepository cuentas = new InMemoryAccountRepository();
    private final InMemoryRefreshTokenRepository tokens = new InMemoryRefreshTokenRepository();
    private final FakeTokenIssuer issuer = new FakeTokenIssuer(CLOCK);
    private final ApplySanctionService servicio = new ApplySanctionService(cuentas, tokens, CLOCK);

    private record JugadorConTokens(Account cuenta, List<RefreshToken> tokens, List<String> opacos) {
    }

    private JugadorConTokens sembrarConTokens(int numeroTokens) {
        Account cuenta = new Account(UUID.randomUUID(), "jugador@kp.test", "jugador",
                Set.of(Role.PLAYER), AccountStatus.ACTIVE, null,
                "dev:jugador@kp.test", AHORA, AHORA);
        cuentas.sembrar(cuenta);
        UUID familia = UUID.randomUUID();
        List<RefreshToken> tokens = new ArrayList<>();
        List<String> opacos = new ArrayList<>();
        for (int i = 0; i < numeroTokens; i++) {
            FakeTokenIssuer.RefreshEmitido e = issuer.nuevoRefresh(cuenta, familia, Duration.ofDays(7));
            this.tokens.guardar(e.token());
            tokens.add(e.token());
            opacos.add(e.valorOpaco());
        }
        return new JugadorConTokens(cuenta, tokens, opacos);
    }

    private RefreshSessionService nuevoRefreshService() {
        return new RefreshSessionService(tokens, cuentas, issuer,
                new ReglasAuth(null, 300, 3, 600, 900, 7), CLOCK);
    }

    @Nested
    class Suspension {

        @Test
        void suspensionPasaLaCuentaASuspendidaConElUntilDelEventoYRevocaTodosLosTokens() {
            JugadorConTokens jugador = sembrarConTokens(2);
            Instant until = Instant.parse("2026-11-26T20:30:00Z");

            servicio.aplicar(sancion(jugador.cuenta().id().toString(),
                    SancionType.SUSPENSION, until));

            assertThat(jugador.cuenta().status()).isEqualTo(AccountStatus.SUSPENDED);
            assertThat(jugador.cuenta().suspendedUntil()).isEqualTo(until);
            assertThat(jugador.cuenta().estaSuspendidaHasta(AHORA)).isTrue();
            jugador.tokens().forEach(t -> assertThat(t.esRevocado()).isTrue());
        }

        @Test
        void suspensionTrasLaSancionElRefreshPosteriorDa401() {
            JugadorConTokens jugador = sembrarConTokens(1);

            servicio.aplicar(sancion(jugador.cuenta().id().toString(),
                    SancionType.SUSPENSION, Instant.parse("2026-11-26T20:30:00Z")));

            RefreshSessionService refresh = nuevoRefreshService();
            assertThatThrownBy(() -> refresh.refresh(jugador.opacos().get(0)))
                    .isInstanceOf(RefrescoInvalidoException.class);
        }
    }

    @Nested
    class Ban {

        @Test
        void banPasaLaCuentaABaneadaYRevocaTodosLosRefreshTokens() {
            JugadorConTokens jugador = sembrarConTokens(3);

            servicio.aplicar(sancion(jugador.cuenta().id().toString(), SancionType.BAN, null));

            assertThat(jugador.cuenta().status()).isEqualTo(AccountStatus.BANNED);
            assertThat(jugador.cuenta().esBaneada()).isTrue();
            assertThat(jugador.cuenta().suspendedUntil()).isNull();
            jugador.tokens().forEach(t -> assertThat(t.esRevocado()).isTrue());
        }

        @Test
        void banDejaALaCuentaBloqueadaYElRefreshPosteriorDa401() {
            JugadorConTokens jugador = sembrarConTokens(1);

            servicio.aplicar(sancion(jugador.cuenta().id().toString(), SancionType.BAN, null));

            assertThat(jugador.cuenta().status()).isEqualTo(AccountStatus.BANNED);
            RefreshSessionService refresh = nuevoRefreshService();
            assertThatThrownBy(() -> refresh.refresh(jugador.opacos().get(0)))
                    .isInstanceOf(RefrescoInvalidoException.class);
        }
    }

    @Nested
    class Warning {

        @Test
        void warningNoCambiaElEstadoNiRevocaTokens() {
            JugadorConTokens jugador = sembrarConTokens(2);

            servicio.aplicar(sancion(jugador.cuenta().id().toString(), SancionType.WARNING, null));

            assertThat(jugador.cuenta().status()).isEqualTo(AccountStatus.ACTIVE);
            assertThat(jugador.cuenta().suspendedUntil()).isNull();
            jugador.tokens().forEach(t -> assertThat(t.esRevocado()).isFalse());
        }
    }

    @Nested
    class JugadorInexistente {

        @Test
        void jugadorInexistenteLanzaYCuentaNoSeModifica() {

            assertThatThrownBy(() -> servicio.aplicar(
                    sancion(UUID.randomUUID().toString(), SancionType.BAN, null)))
                    .isInstanceOf(CuentaNoEncontradaException.class);
        }
    }

    private static SancionAplicadaEvent sancion(String playerId, SancionType tipo, Instant until) {
        return new SancionAplicadaEvent(UUID.randomUUID().toString(),
                Instant.parse("2026-11-25T20:30:00Z"), 1, "s-" + UUID.randomUUID(),
                playerId, tipo, until, "razón de prueba", "r-1");
    }
}
