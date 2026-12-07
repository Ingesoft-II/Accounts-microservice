package com.killerprotocol.cuentas.config;

import java.nio.file.Path;
import java.time.Clock;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.killerprotocol.cuentas.adapter.in.messaging.SancionAplicadaListener;
import com.killerprotocol.cuentas.adapter.in.web.HeaderJugadorResolver;
import com.killerprotocol.cuentas.adapter.out.identity.DevIdentityVerifier;
import com.killerprotocol.cuentas.adapter.out.identity.GoogleIdentityVerifierAdapter;
import com.killerprotocol.cuentas.adapter.out.jwt.KeyStore;
import com.killerprotocol.cuentas.adapter.out.jwt.NimbusTokenIssuer;
import com.killerprotocol.cuentas.adapter.out.mail.SmtpEmailSender;
import com.killerprotocol.cuentas.adapter.out.messaging.RabbitEventPublisher;
import com.killerprotocol.cuentas.adapter.out.persistence.JpaAccountRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.JpaChallengeRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.JpaProcessedEventStore;
import com.killerprotocol.cuentas.adapter.out.persistence.JpaRefreshTokenRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.AccountSpringDataRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ChallengeSpringDataRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ProcessedEventRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.RefreshTokenSpringDataRepository;
import com.killerprotocol.cuentas.application.ReglasAuth;
import com.killerprotocol.cuentas.application.port.in.AuthenticateWithGoogleUseCase;
import com.killerprotocol.cuentas.application.port.in.ApplySanctionUseCase;
import com.killerprotocol.cuentas.application.port.in.GetAccountUseCase;
import com.killerprotocol.cuentas.application.port.in.ListPublicProfilesUseCase;
import com.killerprotocol.cuentas.application.port.in.LogoutUseCase;
import com.killerprotocol.cuentas.application.port.in.RefreshSessionUseCase;
import com.killerprotocol.cuentas.application.port.in.UpdateProfileUseCase;
import com.killerprotocol.cuentas.application.port.in.VerifyTwoFactorUseCase;
import com.killerprotocol.cuentas.application.port.out.AccountRepository;
import com.killerprotocol.cuentas.application.port.out.ChallengeRepository;
import com.killerprotocol.cuentas.application.port.out.EmailSender;
import com.killerprotocol.cuentas.application.port.out.EventPublisher;
import com.killerprotocol.cuentas.application.port.out.GoogleIdentityVerifier;
import com.killerprotocol.cuentas.application.port.out.ProcessedEventStore;
import com.killerprotocol.cuentas.application.port.out.RefreshTokenRepository;
import com.killerprotocol.cuentas.application.port.out.TokenIssuer;
import com.killerprotocol.cuentas.application.service.ApplySanctionService;
import com.killerprotocol.cuentas.application.service.AuthenticateWithGoogleService;
import com.killerprotocol.cuentas.application.service.GetAccountService;
import com.killerprotocol.cuentas.application.service.ListPublicProfilesService;
import com.killerprotocol.cuentas.application.service.LogoutService;
import com.killerprotocol.cuentas.application.service.RefreshSessionService;
import com.killerprotocol.cuentas.application.service.UpdateProfileService;
import com.killerprotocol.cuentas.application.service.VerifyTwoFactorService;

@Configuration
public class CuentasConfig {

    public static final String EXCHANGE_ACCOUNTS = "killer.accounts";
    public static final String ROUTING_KEY_JUGADOR_REGISTRADO = "jugador.registrado";
    public static final String EXCHANGE_MODERACION = "killer.moderation";
    public static final String COLA_SANCION_APLICADA = "cuentas.sancion.aplicada";
    public static final String COLA_SANCION_DLQ = "cuentas.sancion.aplicada.dlq";
    public static final String ROUTING_KEY_SANCION_APLICADA = "sancion.aplicada";

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ReglasAuth reglasAuth(CuentasProperties p) {
        return new ReglasAuth(p.bootstrap().moderatorEmail(),
                p.auth().twoFactor().ttlSec(),
                p.auth().twoFactor().maxChallengesPerWindow(),
                p.auth().twoFactor().windowSec(),
                p.jwt().ttlSec(),
                p.auth().refresh().ttlDays());
    }

    @Bean
    public KeyStore keyStore(CuentasProperties properties) {
        return new KeyStore(Path.of(properties.jwt().keyPath()));
    }

    @Bean
    public TokenIssuer tokenIssuer(KeyStore keyStore, CuentasProperties properties, Clock clock) {
        CuentasProperties.Jwt jwt = properties.jwt();
        return new NimbusTokenIssuer(keyStore, jwt.issuer(), jwt.audience(), jwt.ttlSec(), clock);
    }

    @Bean
    public GoogleIdentityVerifier googleIdentityVerifier(CuentasProperties properties) {
        String modo = properties.auth().google().mode();
        if ("dev".equals(modo)) {
            return new DevIdentityVerifier();
        }
        return new GoogleIdentityVerifierAdapter(properties.auth().google().clientId());
    }

    @Bean
    public SmtpEmailSender smtpEmailSender(JavaMailSender mailSender) {
        return new SmtpEmailSender(mailSender);
    }

    @Bean
    public AuthenticateWithGoogleUseCase authenticateWithGoogle(
            GoogleIdentityVerifier identidad,
            AccountRepository cuentas,
            ChallengeRepository desafios,
            EmailSender correo,
            ReglasAuth reglas,
            Clock clock) {
        return new AuthenticateWithGoogleService(identidad, cuentas, desafios, correo, reglas, clock);
    }

    @Bean
    public VerifyTwoFactorUseCase verifyTwoFactor(
            ChallengeRepository desafios,
            AccountRepository cuentas,
            RefreshTokenRepository refreshTokens,
            TokenIssuer tokens,
            EventPublisher eventos,
            ReglasAuth reglas,
            Clock clock) {
        return new VerifyTwoFactorService(desafios, cuentas, refreshTokens, tokens, eventos,
                reglas, clock);
    }

    @Bean
    public RefreshSessionUseCase refreshSession(
            RefreshTokenRepository refreshTokens,
            AccountRepository cuentas,
            TokenIssuer tokens,
            ReglasAuth reglas,
            Clock clock) {
        return new RefreshSessionService(refreshTokens, cuentas, tokens, reglas, clock);
    }

    @Bean
    public LogoutUseCase logout(RefreshTokenRepository refreshTokens, Clock clock) {
        return new LogoutService(refreshTokens, clock);
    }

    @Bean
    public HeaderJugadorResolver headerJugadorResolver() {
        return new HeaderJugadorResolver();
    }

    @Bean
    public GetAccountUseCase getAccount(AccountRepository cuentas) {
        return new GetAccountService(cuentas);
    }

    @Bean
    public UpdateProfileUseCase updateProfile(AccountRepository cuentas) {
        return new UpdateProfileService(cuentas);
    }

    @Bean
    public ListPublicProfilesUseCase listPublicProfiles(AccountRepository cuentas) {
        return new ListPublicProfilesService(cuentas);
    }

    // --- Persistencia JPA (mismo adaptador para dev/H2 y compose/PostgreSQL) ---

    @Bean
    public AccountRepository jpaAccountRepository(AccountSpringDataRepository repo) {
        return new JpaAccountRepository(repo);
    }

    @Bean
    public ChallengeRepository jpaChallengeRepository(ChallengeSpringDataRepository repo, Clock clock) {
        return new JpaChallengeRepository(repo, clock);
    }

    @Bean
    public RefreshTokenRepository jpaRefreshTokenRepository(RefreshTokenSpringDataRepository repo,
            Clock clock) {
        return new JpaRefreshTokenRepository(repo, clock);
    }

    @Bean
    public ProcessedEventStore jpaProcessedEventStore(ProcessedEventRepository repo, Clock clock) {
        return new JpaProcessedEventStore(repo, clock);
    }

    @Bean
    public ApplySanctionUseCase applySanction(AccountRepository cuentas,
            RefreshTokenRepository refreshTokens, Clock clock) {
        return new ApplySanctionService(cuentas, refreshTokens, clock);
    }

    /**
     * Beans de mensajería RabbitMQ
     */
    @Configuration
    @ConditionalOnProperty(prefix = "cuentas.messaging", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    static class MensajeriaRabbit {

        @Bean
        public EventPublisher rabbitEventPublisher(RabbitTemplate rabbit, ObjectMapper json) {
            return new RabbitEventPublisher(rabbit, json);
        }

        @Bean
        public SancionAplicadaListener sancionAplicadaListener(ObjectMapper json,
                ProcessedEventStore eventosProcesados, ApplySanctionUseCase aplicarSancion) {
            return new SancionAplicadaListener(json, eventosProcesados, aplicarSancion);
        }

        @Bean
        public TopicExchange exchangeKillerAccounts() {
            return new TopicExchange(EXCHANGE_ACCOUNTS, true, false);
        }

        @Bean
        public TopicExchange exchangeKillerModeration() {
            return new TopicExchange(EXCHANGE_MODERACION, true, false);
        }

        @Bean
        public Queue colaSancionAplicada() {
            return QueueBuilder.durable(COLA_SANCION_APLICADA)
                    .withArgument("x-dead-letter-exchange", "")
                    .withArgument("x-dead-letter-routing-key", COLA_SANCION_DLQ)
                    .build();
        }

        @Bean
        public Queue colaSancionAplicadaDlq() {
            return QueueBuilder.durable(COLA_SANCION_DLQ).build();
        }

        @Bean
        public Binding bindingSancionAplicada(Queue colaSancionAplicada,
                TopicExchange exchangeKillerModeration) {
            return BindingBuilder.bind(colaSancionAplicada)
                    .to(exchangeKillerModeration)
                    .with(ROUTING_KEY_SANCION_APLICADA);
        }
    }
}
