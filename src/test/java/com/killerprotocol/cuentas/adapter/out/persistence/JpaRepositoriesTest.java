package com.killerprotocol.cuentas.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.killerprotocol.cuentas.adapter.out.persistence.repository.AccountSpringDataRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ChallengeSpringDataRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ProcessedEventRepository;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.RefreshTokenSpringDataRepository;
import com.killerprotocol.cuentas.application.port.out.AccountRepository;
import com.killerprotocol.cuentas.application.port.out.ChallengeRepository;
import com.killerprotocol.cuentas.application.port.out.RefreshTokenRepository;
import com.killerprotocol.cuentas.domain.model.Account;
import com.killerprotocol.cuentas.domain.model.AccountStatus;
import com.killerprotocol.cuentas.domain.model.RefreshToken;
import com.killerprotocol.cuentas.domain.model.Role;
import com.killerprotocol.cuentas.domain.model.Sha256;
import com.killerprotocol.cuentas.domain.model.TwoFactorChallenge;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class JpaRepositoriesTest {

    static final String URL = "jdbc:h2:mem:cuentas-jpa;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
            + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired
    AccountSpringDataRepository cuentasRepo;

    @Autowired
    ChallengeSpringDataRepository desafiosRepo;

    @Autowired
    RefreshTokenSpringDataRepository refreshRepo;

    @Autowired
    ProcessedEventRepository eventosRepo;

    @Autowired
    TestEntityManager entityManager;

    final Clock clock = Clock.systemUTC();

    AccountRepository cuentas;
    ChallengeRepository desafios;
    RefreshTokenRepository refreshTokens;

    @BeforeEach
    void cableaAdaptadores() {
        this.cuentas = new JpaAccountRepository(cuentasRepo);
        this.desafios = new JpaChallengeRepository(desafiosRepo, clock);
        this.refreshTokens = new JpaRefreshTokenRepository(refreshRepo, clock);
    }

    private Account cuenta(String email) {
        return new Account(UUID.randomUUID(), email, "jugador", Set.of(Role.PLAYER),
                AccountStatus.ACTIVE, null, "dev:" + email, null, clock.instant());
    }

    private RefreshToken token(UUID accountId, UUID familyId, String secreto) {
        return new RefreshToken(UUID.randomUUID(), accountId, Sha256.sha256Hex(secreto),
                familyId, clock.instant().plus(Duration.ofDays(7)), clock);
    }

    @Nested
    class Cuentas {

        @Test
        void guardaYBuscaPorGoogleSubjectYId() {
            Account cuenta = cuenta("ana@kp.test");
            cuentas.guardar(cuenta);

            Account porSubject = cuentas.buscarPorGoogleSubject("dev:ana@kp.test");
            assertThat(porSubject).isNotNull();
            assertThat(porSubject.email()).isEqualTo("ana@kp.test");
            assertThat(porSubject.displayName()).isEqualTo("jugador");
            assertThat(porSubject.roles()).containsExactly(Role.PLAYER);
            assertThat(porSubject.status()).isEqualTo(AccountStatus.ACTIVE);

            Account porId = cuentas.buscarPorId(cuenta.id());
            assertThat(porId).isNotNull();
            assertThat(porId.googleSubject()).isEqualTo("dev:ana@kp.test");
            assertThat(porId.createdAt()).isEqualTo(cuenta.createdAt());
        }

        @Test
        void rolesConModeratorViajanComoTextoYVuelven() {
            Account cuenta = new Account(UUID.randomUUID(), "mod@kp.test", "moderador",
                    Set.of(Role.PLAYER, Role.MODERATOR), AccountStatus.ACTIVE, null,
                    "dev:mod@kp.test", null, clock.instant());
            cuentas.guardar(cuenta);

            assertThat(cuentas.buscarPorId(cuenta.id()).roles())
                    .containsExactlyInAnyOrder(Role.PLAYER, Role.MODERATOR);
        }

        @Test
        void suspendidaConservaSuspendedUntil() {
            Instant hasta = clock.instant().plus(Duration.ofHours(24));
            Account cuenta = cuenta("pau@kp.test");
            cuenta.aplicarSuspencion(hasta);
            cuentas.guardar(cuenta);

            Account recargada = cuentas.buscarPorId(cuenta.id());
            assertThat(recargada.status()).isEqualTo(AccountStatus.SUSPENDED);
            assertThat(recargada.suspendedUntil()).isEqualTo(hasta);
        }

        @Test
        void listarPublicosPorIdsDevuelveSoloLosQueExisten() {
            Account a = cuenta("uno@kp.test");
            Account b = cuenta("dos@kp.test");
            cuentas.guardar(a);
            cuentas.guardar(b);
            UUID inexistente = UUID.randomUUID();

            Set<Account> publicos = cuentas.listarPublicosPorIds(Set.of(a.id(), b.id(), inexistente));

            assertThat(publicos).hasSize(2)
                    .extracting(Account::id).containsExactlyInAnyOrder(a.id(), b.id());
        }

        @Test
        void emailUnicoSegundoInsertLanza() {
            cuentas.guardar(cuenta("dup@kp.test"));
            cuentas.guardar(new Account(UUID.randomUUID(), "dup@kp.test", "otro",
                    Set.of(Role.PLAYER), AccountStatus.ACTIVE, null,
                    "dev:otro-subject", null, clock.instant()));

            assertThatThrownBy(cuentasRepo::flush)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void googleSubjectUnicoSegundoInsertLanza() {
            cuentas.guardar(cuenta("uno@kp.test"));
            cuentas.guardar(new Account(UUID.randomUUID(), "otra@kp.test", "otro",
                    Set.of(Role.PLAYER), AccountStatus.ACTIVE, null,
                    "dev:uno@kp.test", null, clock.instant()));

            assertThatThrownBy(cuentasRepo::flush)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Nested
    class Desafios {

        @Test
        void guardaYBuscaPorIdConservandoHashYSalt() {
            Account cuenta = cuenta("dos@kp.test");
            cuentas.guardar(cuenta);
            TwoFactorChallenge desafio = TwoFactorChallenge.crear(cuenta.id(), "123456", "salt-1",
                    Duration.ofMinutes(5), clock);
            desafios.crear(desafio, "dos@kp.test");

            Optional<TwoFactorChallenge> buscado = desafios.buscarPorId(desafio.id());
            assertThat(buscado).isPresent();
            TwoFactorChallenge recargado = buscado.orElseThrow();
            assertThat(recargado.codeHash()).isEqualTo(desafio.codeHash());
            assertThat(recargado.salt()).isEqualTo("salt-1");
            assertThat(recargado.coincideCodigo("123456")).isTrue();
            assertThat(recargado.coincideCodigo("654321")).isFalse();
        }

        @Test
        void conteoEnVentanaDeDiezMinutos() {
            Instant base = Instant.parse("2026-11-28T10:00:00Z");
            Clock reloj = Clock.fixed(base, ZoneOffset.UTC);
            Account cuenta = cuenta("ana@kp.test");
            cuentas.guardar(cuenta);

            for (int i = 0; i < 3; i++) {
                desafios.crear(TwoFactorChallenge.crear(cuenta.id(), "00000" + i, "s" + i,
                        Duration.ofMinutes(5), reloj), "ana@kp.test");
            }

            Clock viejo = Clock.fixed(base.minus(Duration.ofMinutes(20)), ZoneOffset.UTC);
            desafios.crear(TwoFactorChallenge.crear(cuenta.id(), "000009", "sv",
                    Duration.ofMinutes(5), viejo), "ana@kp.test");

            Instant desde = base.minus(Duration.ofMinutes(10));
            assertThat(desafios.conteoRecientesPorEmail("ana@kp.test", desde)).isEqualTo(3);

            assertThat(desafios.conteoRecientesPorEmail("ana@kp.test",
                    base.minus(Duration.ofMinutes(30)))).isEqualTo(4);

            assertThat(desafios.conteoRecientesPorEmail("otra@kp.test", desde)).isZero();
        }

        @Test
        void invalidarPendienteDeConsumeTodosLosPendientesDeLaCuenta() {
            Account cuenta = cuenta("tres@kp.test");
            cuentas.guardar(cuenta);
            TwoFactorChallenge d1 = TwoFactorChallenge.crear(cuenta.id(), "111111", "a",
                    Duration.ofMinutes(5), clock);
            TwoFactorChallenge d2 = TwoFactorChallenge.crear(cuenta.id(), "222222", "b",
                    Duration.ofMinutes(5), clock);
            desafios.crear(d1, "tres@kp.test");
            desafios.crear(d2, "tres@kp.test");

            desafios.invalidarPendienteDe(cuenta);
            entityManager.clear();

            assertThat(desafios.buscarPorId(d1.id()).orElseThrow().estaConsumido()).isTrue();
            assertThat(desafios.buscarPorId(d2.id()).orElseThrow().estaConsumido()).isTrue();
        }
    }

    @Nested
    class RefreshTokens {

        @Test
        void buscaPorHash() {
            Account cuenta = cuenta("cuatro@kp.test");
            cuentas.guardar(cuenta);
            RefreshToken token = token(cuenta.id(), UUID.randomUUID(), "secreto-1");
            refreshTokens.guardar(token);

            Optional<RefreshToken> buscado = refreshTokens.buscarPorHash(token.tokenHash());
            assertThat(buscado).isPresent();
            RefreshToken recargado = buscado.orElseThrow();
            assertThat(recargado.accountId()).isEqualTo(cuenta.id());
            assertThat(recargado.familyId()).isEqualTo(token.familyId());
            assertThat(recargado.esRotado()).isFalse();
            assertThat(recargado.esRevocado()).isFalse();

            assertThat(refreshTokens.buscarPorHash(Sha256.sha256Hex("inexistente"))).isEmpty();
        }

        @Test
        void buscaPorFamilia() {
            Account cuenta = cuenta("cinco@kp.test");
            cuentas.guardar(cuenta);
            UUID familia = UUID.randomUUID();
            refreshTokens.guardar(token(cuenta.id(), familia, "hijo-1"));
            refreshTokens.guardar(token(cuenta.id(), familia, "hijo-2"));
            refreshTokens.guardar(token(cuenta.id(), UUID.randomUUID(), "otra-familia"));

            var porFamilia = refreshRepo.findByFamilyId(familia);
            assertThat(porFamilia).hasSize(2);
        }

        @Test
        void revocarFamiliaAfectaATodosLosTokensDeLaFamilia() {
            Account cuenta = cuenta("seis@kp.test");
            cuentas.guardar(cuenta);
            UUID familia = UUID.randomUUID();
            RefreshToken t1 = token(cuenta.id(), familia, "f-1");
            RefreshToken t2 = token(cuenta.id(), familia, "f-2");
            RefreshToken otraFamilia = token(cuenta.id(), UUID.randomUUID(), "g-1");
            refreshTokens.guardar(t1);
            refreshTokens.guardar(t2);
            refreshTokens.guardar(otraFamilia);

            refreshTokens.revocarFamilia(familia);
            entityManager.clear();

            assertThat(refreshTokens.buscarPorHash(t1.tokenHash()).orElseThrow().esRevocado())
                    .isTrue();
            assertThat(refreshTokens.buscarPorHash(t2.tokenHash()).orElseThrow().esRevocado())
                    .isTrue();
            assertThat(refreshTokens.buscarPorHash(otraFamilia.tokenHash()).orElseThrow().esRevocado())
                    .isFalse();
        }

        @Test
        void revocarFamiliaEsIdempotente() {
            Account cuenta = cuenta("siete@kp.test");
            cuentas.guardar(cuenta);
            UUID familia = UUID.randomUUID();
            RefreshToken t1 = token(cuenta.id(), familia, "f-1");
            refreshTokens.guardar(t1);

            refreshTokens.revocarFamilia(familia);
            entityManager.clear();
            Instant revocadoEn = refreshTokens.buscarPorHash(t1.tokenHash()).orElseThrow().revokedAt();
            assertThat(revocadoEn).isNotNull();

            refreshTokens.revocarFamilia(familia);
            entityManager.clear();

            assertThat(refreshTokens.buscarPorHash(t1.tokenHash()).orElseThrow().revokedAt())
                    .isEqualTo(revocadoEn);
        }

        @Test
        void revocarPorAccountLimpiaTodosLosTokensDelJugador() {
            Account a1 = cuenta("ocho@kp.test");
            Account a2 = cuenta("nueve@kp.test");
            cuentas.guardar(a1);
            cuentas.guardar(a2);
            RefreshToken t1 = token(a1.id(), UUID.randomUUID(), "a-1");
            RefreshToken t2 = token(a1.id(), UUID.randomUUID(), "a-2");
            RefreshToken tOtro = token(a2.id(), UUID.randomUUID(), "b-1");
            refreshTokens.guardar(t1);
            refreshTokens.guardar(t2);
            refreshTokens.guardar(tOtro);

            refreshTokens.revocarPorAccount(a1.id());
            entityManager.clear();

            assertThat(refreshTokens.buscarPorHash(t1.tokenHash()).orElseThrow().esRevocado())
                    .isTrue();
            assertThat(refreshTokens.buscarPorHash(t2.tokenHash()).orElseThrow().esRevocado())
                    .isTrue();
            assertThat(refreshTokens.buscarPorHash(tOtro.tokenHash()).orElseThrow().esRevocado())
                    .isFalse();
        }
    }

    @Nested
    class EventosProcesados {

        @Test
        void insertIgnoreEsIdempotente() {
            Instant ahora = clock.instant();

            int primera = eventosRepo.insertIgnore("e-1", ahora);
            int segunda = eventosRepo.insertIgnore("e-1", ahora);

            assertThat(primera).isEqualTo(1);
            assertThat(segunda).isEqualTo(0);
            assertThat(eventosRepo.findById("e-1")).isPresent();
        }
    }
}
