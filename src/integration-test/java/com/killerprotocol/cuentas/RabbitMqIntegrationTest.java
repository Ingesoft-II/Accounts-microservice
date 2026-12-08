package com.killerprotocol.cuentas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;
import com.killerprotocol.cuentas.application.event.SancionType;
import com.killerprotocol.cuentas.application.port.in.AuthenticateWithGoogleUseCase;
import com.killerprotocol.cuentas.application.port.in.ChallengeCreado;
import com.killerprotocol.cuentas.application.port.in.Sesion;
import com.killerprotocol.cuentas.application.port.in.VerifyTwoFactorUseCase;
import com.killerprotocol.cuentas.application.port.out.AccountRepository;
import com.killerprotocol.cuentas.application.port.out.EmailSender;
import com.killerprotocol.cuentas.application.port.out.ProcessedEventStore;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ProcessedEventRepository;
import com.killerprotocol.cuentas.domain.model.Account;
import com.killerprotocol.cuentas.domain.model.AccountStatus;
import com.killerprotocol.cuentas.fixtures.EventFixtureLoader;
import org.mockito.ArgumentCaptor;

@SpringBootTest
@ActiveProfiles("dev")
@Testcontainers
class RabbitMqIntegrationTest {

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer();

    @Autowired
    AuthenticateWithGoogleUseCase authenticate;
    @Autowired
    VerifyTwoFactorUseCase verifyTwoFactor;
    @Autowired
    AccountRepository cuentas;
    @Autowired
    ProcessedEventStore store;
    @Autowired
    ProcessedEventRepository processedRepo;
    @Autowired
    RabbitTemplate rabbitTemplate;
    @Autowired
    RabbitAdmin admin;
    @Autowired
    TopicExchange exchangeKillerAccounts;
    @Autowired
    ObjectMapper json;

    @MockitoBean
    EmailSender correo;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.rabbitmq.host", rabbit::getHost);
        r.add("spring.rabbitmq.port", () -> rabbit.getMappedPort(5672));
        r.add("spring.rabbitmq.username", () -> "guest");
        r.add("spring.rabbitmq.password", () -> "guest");
        r.add("spring.rabbitmq.listener.simple.retry.initial-interval", () -> 100);
    }

    @BeforeEach
    void limpiar() {
        reset(correo);
    }

    @Test
    void loginNuevoPublicaJugadorRegistradoEnRabbitReal() throws Exception {
        String cola = "test.jugador.registrado." + UUID.randomUUID();
        Queue temporal = new Queue(cola, true);
        admin.declareQueue(temporal);
        admin.declareBinding(BindingBuilder.bind(temporal)
                .to(exchangeKillerAccounts).with("jugador.registrado"));

        ChallengeCreado creado = authenticate.authenticate("dev:ana@kp.test");
        Sesion sesion = verifyTwoFactor.verify(creado.challengeId(), extraerCodigoDelCorreo());
        assertThat(sesion.accessToken()).isNotBlank();

        Message msg = rabbitTemplate.receive(cola, 15_000);
        assertThat(msg).as("el evento jugador.registrado debe viajar por RabbitMQ").isNotNull();

        assertThat(msg.getMessageProperties().getReceivedDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(msg.getMessageProperties().getContentType()).isEqualTo("application/json");

        JsonNode evento = json.readTree(msg.getBody());
        JsonNode fixture = json.readTree(EventFixtureLoader.cargar("jugador.registrado"));
        Iterator<String> campos = fixture.fieldNames();
        while (campos.hasNext()) {
            String campo = campos.next();
            assertThat(evento.has(campo))
                    .as("el campo '%s' de la fixture debe estar en el evento publicado", campo)
                    .isTrue();
        }
        assertThat(evento.get("playerId").asText()).isEqualTo(sesion.playerId().toString());
        assertThat(evento.get("displayName").asText()).isEqualTo(sesion.displayName());
    }

    @Test
    void sancionAplicadaSeAplicaDePuntaAPuntaYElDuplicadoSeProcesaUnaVez() throws Exception {
        ChallengeCreado creado = authenticate.authenticate("dev:carlos@kp.test");
        Sesion sesion = verifyTwoFactor.verify(creado.challengeId(), extraerCodigoDelCorreo());

        SancionAplicadaEvent e = new SancionAplicadaEvent("e-e2e-sancion",
                Instant.parse("2026-11-25T20:30:00Z"), 1, "s-e2e",
                sesion.playerId().toString(), SancionType.SUSPENSION,
                Instant.parse("2026-11-26T20:30:00Z"), "uso de cheat confirmado", "r-1");
        long filasPrevias = processedRepo.count();

        enviarSancion(e);
        esperarHasta(() -> store.existe("e-e2e-sancion"), 15_000);

        Account cuenta = cuentas.buscarPorId(sesion.playerId());
        assertThat(cuenta.status()).isEqualTo(AccountStatus.SUSPENDED);
        assertThat(cuenta.suspendedUntil()).isEqualTo(e.until());
        assertThat(processedRepo.count()).isEqualTo(filasPrevias + 1);

        enviarSancion(e);
        Thread.sleep(1500);
        assertThat(processedRepo.count()).as("el duplicado no debe añadir una fila más")
                .isEqualTo(filasPrevias + 1);
        assertThat(cuentas.buscarPorId(sesion.playerId()).status())
                .isEqualTo(AccountStatus.SUSPENDED);
    }

    @Test
    void mensajeQueLanzaTresVecesTerminaEnLaDlq() throws Exception {
        SancionAplicadaEvent e = new SancionAplicadaEvent("e-e2e-dlq",
                Instant.parse("2026-11-25T20:30:00Z"), 1, "s-dlq",
                UUID.randomUUID().toString(), SancionType.BAN, null, "ban a desconocido", "r-2");

        enviarSancion(e);

        Message dlq = recibirHasta("cuentas.sancion.aplicada.dlq", 20_000);
        assertThat(dlq).as("tras 3 fallos el mensaje debe terminar en la DLQ").isNotNull();
        JsonNode cuerpo = json.readTree(dlq.getBody());
        assertThat(cuerpo.get("eventId").asText()).isEqualTo("e-e2e-dlq");
        assertThat(store.existe("e-e2e-dlq"))
                .as("un mensaje que lanza NO queda marcado como procesado").isFalse();
    }

    // --- helpers ---

    private String extraerCodigoDelCorreo() {
        ArgumentCaptor<String> cuerpo = ArgumentCaptor.forClass(String.class);
        verify(correo, atLeastOnce()).enviar(anyString(), anyString(), cuerpo.capture());
        Matcher m = Pattern.compile("\\b(\\d{6})\\b").matcher(cuerpo.getValue());
        assertThat(m.find()).as("el cuerpo del correo debe contener el código de 6 dígitos")
                .isTrue();
        return m.group(1);
    }

    private void enviarSancion(SancionAplicadaEvent e) throws Exception {
        MessageProperties p = new MessageProperties();
        p.setContentType("application/json");
        p.setContentEncoding("UTF-8");
        p.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbitTemplate.send("killer.moderation", "sancion.aplicada",
                new Message(json.writeValueAsBytes(e), p));
    }

    private Message recibirHasta(String cola, long timeoutMs) {
        long limite = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < limite) {
            Message msg = rabbitTemplate.receive(cola, 500);
            if (msg != null) {
                return msg;
            }
        }
        return null;
    }

    private void esperarHasta(Supplier<Boolean> condicion, long timeoutMs) {
        long limite = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < limite) {
            if (Boolean.TRUE.equals(condicion.get())) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(100);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrumpido esperando condición", ie);
            }
        }
        throw new AssertionError("la condición no se cumplió en " + timeoutMs + " ms");
    }
}
