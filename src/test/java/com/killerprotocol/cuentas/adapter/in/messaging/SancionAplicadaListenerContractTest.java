package com.killerprotocol.cuentas.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;
import com.killerprotocol.cuentas.application.event.SancionType;
import com.killerprotocol.cuentas.application.port.in.ApplySanctionUseCase;
import com.killerprotocol.cuentas.application.service.ApplySanctionService;
import com.killerprotocol.cuentas.domain.exception.CuentaNoEncontradaException;
import com.killerprotocol.cuentas.domain.model.Account;
import com.killerprotocol.cuentas.domain.model.AccountStatus;
import com.killerprotocol.cuentas.domain.model.RefreshToken;
import com.killerprotocol.cuentas.domain.model.Role;
import com.killerprotocol.cuentas.fakes.FakeTokenIssuer;
import com.killerprotocol.cuentas.fakes.InMemoryAccountRepository;
import com.killerprotocol.cuentas.fakes.InMemoryProcessedEventStore;
import com.killerprotocol.cuentas.fakes.InMemoryRefreshTokenRepository;
import com.killerprotocol.cuentas.fixtures.EventFixtureLoader;

class SancionAplicadaListenerContractTest {

    private static final Instant AHORA = Instant.parse("2026-11-25T20:31:00Z");
    private static final Clock CLOCK = Clock.fixed(AHORA, ZoneOffset.UTC);

    private final ObjectMapper json = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void laFixtureSePuedeDeserializarConTodosSusCampos() throws Exception {
        SancionAplicadaEvent evento = json.readValue(
                EventFixtureLoader.cargar("sancion.aplicada"), SancionAplicadaEvent.class);

        assertThat(evento.eventId()).isEqualTo("e-6");
        assertThat(evento.occurredAt()).isEqualTo(Instant.parse("2026-11-25T20:30:00Z"));
        assertThat(evento.version()).isEqualTo(1);
        assertThat(evento.sanctionId()).isEqualTo("s-3");
        assertThat(evento.playerId()).isEqualTo("p-6");
        assertThat(evento.type()).isEqualTo(SancionType.SUSPENSION);
        assertThat(evento.until()).isEqualTo(Instant.parse("2026-11-26T20:30:00Z"));
        assertThat(evento.reason()).isEqualTo("Uso de aimbot confirmado");
        assertThat(evento.reportId()).isEqualTo("r-12");
    }

    @Test
    void fixtureDeserializadaYAplicadaDejaLaCuentaSuspendidaConLosTokensRevocados() throws Exception {
        SancionAplicadaEvent fixture = json.readValue(
                EventFixtureLoader.cargar("sancion.aplicada"), SancionAplicadaEvent.class);

        UUID playerId = UUID.randomUUID();
        SancionAplicadaEvent evento = new SancionAplicadaEvent(fixture.eventId(),
                fixture.occurredAt(), fixture.version(), fixture.sanctionId(),
                playerId.toString(), fixture.type(), fixture.until(), fixture.reason(),
                fixture.reportId());

        InMemoryAccountRepository cuentas = new InMemoryAccountRepository();
        Account cuenta = cuenta(playerId);
        cuentas.sembrar(cuenta);
        InMemoryRefreshTokenRepository tokens = new InMemoryRefreshTokenRepository();
        FakeTokenIssuer issuer = new FakeTokenIssuer(CLOCK);
        UUID familia = UUID.randomUUID();
        RefreshToken t1 = issuer.nuevoRefresh(cuenta, familia, Duration.ofDays(7)).token();
        RefreshToken t2 = issuer.nuevoRefresh(cuenta, familia, Duration.ofDays(7)).token();
        tokens.guardar(t1);
        tokens.guardar(t2);

        InMemoryProcessedEventStore store = new InMemoryProcessedEventStore();
        SancionAplicadaListener listener = new SancionAplicadaListener(json, store,
                new ApplySanctionService(cuentas, tokens, CLOCK));

        listener.onSancionAplicada(mensaje(evento));

        assertThat(cuenta.status()).isEqualTo(AccountStatus.SUSPENDED);
        assertThat(cuenta.suspendedUntil()).isEqualTo(fixture.until());
        assertThat(cuenta.estaSuspendidaHasta(AHORA)).isTrue();
        assertThat(t1.esRevocado()).isTrue();
        assertThat(t2.esRevocado()).isTrue();
        assertThat(store.existe(fixture.eventId())).isTrue();
    }

    @Test
    void eventoDuplicadoSeProcesaUnaVez() {

        SancionAplicadaEvent evento = eventoBase();
        ApplySanctionUseCase service = mock(ApplySanctionUseCase.class);
        InMemoryProcessedEventStore store = new InMemoryProcessedEventStore();
        SancionAplicadaListener listener = new SancionAplicadaListener(json, store, service);

        listener.onSancionAplicada(mensaje(evento));
        assertThat(store.existe(evento.eventId())).isTrue();
        listener.onSancionAplicada(mensaje(evento));

        verify(service, times(1)).aplicar(any(SancionAplicadaEvent.class));
    }

    @Test
    void duplicadoConElServicioRealNoRepiteElEfecto() {
        UUID playerId = UUID.randomUUID();
        CuentasContador cuentas = new CuentasContador();
        Account cuenta = cuenta(playerId);
        cuentas.sembrar(cuenta);
        int guardadosPrevios = cuentas.guardados.get();

        InMemoryProcessedEventStore store = new InMemoryProcessedEventStore();
        SancionAplicadaListener listener = new SancionAplicadaListener(json, store,
                new ApplySanctionService(cuentas, new InMemoryRefreshTokenRepository(), CLOCK));
        SancionAplicadaEvent evento = new SancionAplicadaEvent("e-6",
                Instant.parse("2026-11-25T20:30:00Z"), 1, "s-3", playerId.toString(),
                SancionType.SUSPENSION, Instant.parse("2026-11-26T20:30:00Z"),
                "Uso de aimbot confirmado", "r-12");

        listener.onSancionAplicada(mensaje(evento));
        listener.onSancionAplicada(mensaje(evento));

        assertThat(cuenta.status()).isEqualTo(AccountStatus.SUSPENDED);

        assertThat(cuentas.guardados.get() - guardadosPrevios).isEqualTo(1);
        assertThat(store.existe(evento.eventId())).isTrue();
    }

    @Test
    void mensajeCorruptoSeRechazaSinReintentarYNoTocaElCasoDeUso() {
        ApplySanctionUseCase service = mock(ApplySanctionUseCase.class);
        InMemoryProcessedEventStore store = new InMemoryProcessedEventStore();
        SancionAplicadaListener listener = new SancionAplicadaListener(json, store, service);

        assertThatThrownBy(() -> listener.onSancionAplicada(
                new Message("esto no es json {{{".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);

        verifyNoInteractions(service);
        assertThat(store.existe("cualquiera")).isFalse();
    }

    @Test
    void jugadorInexistentePropagaYNoQuedaMarcadoComoProcesado() throws Exception {

        InMemoryProcessedEventStore store = new InMemoryProcessedEventStore();
        SancionAplicadaListener listener = new SancionAplicadaListener(json, store,
                new ApplySanctionService(new InMemoryAccountRepository(),
                        new InMemoryRefreshTokenRepository(), CLOCK));
        SancionAplicadaEvent evento = new SancionAplicadaEvent("e-404",
                Instant.parse("2026-11-25T20:30:00Z"), 1, "s-9",
                UUID.randomUUID().toString(), SancionType.BAN, null, null, null);

        assertThatThrownBy(() -> listener.onSancionAplicada(mensaje(evento)))
                .isInstanceOf(CuentaNoEncontradaException.class);

        assertThat(store.existe("e-404")).isFalse();
    }

    // --- helpers ---

    private static Account cuenta(UUID id) {
        return new Account(id, "jugador@kp.test", "jugador", Set.of(Role.PLAYER),
                AccountStatus.ACTIVE, null, "dev:jugador@kp.test", null, AHORA);
    }

    private static SancionAplicadaEvent eventoBase() {
        return new SancionAplicadaEvent("e-6", Instant.parse("2026-11-25T20:30:00Z"), 1,
                "s-3", UUID.randomUUID().toString(), SancionType.SUSPENSION,
                Instant.parse("2026-11-26T20:30:00Z"), "Uso de aimbot confirmado", "r-12");
    }

    private Message mensaje(SancionAplicadaEvent evento) {
        try {
            MessageProperties props = new MessageProperties();
            props.setContentType("application/json");
            props.setContentEncoding("UTF-8");
            return new Message(json.writeValueAsBytes(evento), props);
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo serializar el evento de prueba", e);
        }
    }

    private static final class CuentasContador extends InMemoryAccountRepository {
        final AtomicInteger guardados = new AtomicInteger();

        @Override
        public void guardar(Account cuenta) {
            guardados.incrementAndGet();
            super.guardar(cuenta);
        }
    }
}
