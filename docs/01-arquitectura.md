# Arquitectura — Microservicio Cuentas (Killer Protocol)

Este documento describe la **arquitectura hexagonal (puertos y adaptadores)** del
microservicio de cuentas de Killer Protocol: sus capas, puertos, adaptadores, modelo de
dominio y las reglas de dependencia que están **verificadas automáticamente con ArchUnit**
en cada build.

- **Paquete base:** `com.killerprotocol.cuentas`
- **Stack:** Java 21 · Spring Boot 3.5.x · PostgreSQL 16 · RabbitMQ 3 · Flyway
- **Puerto HTTP:** 8081

---

## Tabla de contenido

1. [Diagrama de capas](#diagrama-de-capas)
2. [Reglas de dependencia verificadas](#reglas-de-dependencia-verificadas)
3. [Puertos de entrada](#puertos-de-entrada)
4. [Puertos de salida](#puertos-de-salida)
5. [Modelo de dominio](#modelo-de-dominio)
6. [Composición e inyección de dependencias](#composición-e-inyección-de-dependencias)
7. [Excepciones de dominio](#excepciones-de-dominio)

---

---

## Diagrama de capas

Las dependencias apuntan siempre **hacia el núcleo**. La capa `application` define los
puertos; los adaptadores (dentro y fuera) los implementan/consumen.

```mermaid
graph TD
    subgraph EXT["Infraestructura externa"]
        GW["Gateway (inyecta X-Player-Id)"]
        GOOGLE["Google OAuth2"]
        SMTP["Servidor SMTP"]
        RABBIT["RabbitMQ"]
        PG[("PostgreSQL 16")]
    end

    subgraph AIN["adapter/in"]
        AC["AuthController"]
        ACC["AccountController"]
        JK["JwksController"]
        HJR["HeaderJugadorResolver"]
        SAL["SancionAplicadaListener"]
    end

    subgraph APP["application"]
        PIN["port/in<br/>(8 casos de uso)"]
        SVC["service<br/>(AuthenticateWithGoogleService, VerifyTwoFactorService,<br/>RefreshSessionService, LogoutService, GetAccountService,<br/>UpdateProfileService, ListPublicProfilesService, ApplySanctionService)"]
        POUT["port/out<br/>(8 interfaces de salida)"]
        RA["ReglasAuth"]
    end

    subgraph DOM["domain (núcleo puro)"]
        MODEL["model<br/>(Account, AccountStatus, RefreshToken,<br/>TwoFactorChallenge, Role, Sha256)"]
        EXC["exception<br/>(jerarquía de excepciones de negocio)"]
    end

    subgraph AOUT["adapter/out"]
        JPA["persistence<br/>(JpaAccountRepository, JpaChallengeRepository,<br/>JpaRefreshTokenRepository, JpaProcessedEventStore)"]
        JWT["jwt<br/>(NimbusTokenIssuer, KeyStore)"]
        MAIL["mail<br/>(SmtpEmailSender)"]
        MSG["messaging<br/>(RabbitEventPublisher)"]
        ID["identity<br/>(GoogleIdentityVerifierAdapter, DevIdentityVerifier)"]
    end

    GW --> AC
    GW --> ACC
    HJR --> ACC
    RABBIT --> SAL

    AC --> PIN
    ACC --> PIN
    SAL --> PIN

    PIN --> SVC
    SVC --> MODEL
    SVC --> EXC
    SVC --> RA
    SVC -.->|"implementa / usa"| POUT

    ID -.->|"implementa"| POUT
    JWT -.->|"implementa"| POUT
    JPA -.->|"implementa"| POUT
    MAIL -.->|"implementa"| POUT
    MSG -.->|"implementa"| POUT

    GOOGLE --> ID
    SMTP --> MAIL
    RABBIT <--> MSG
    RABBIT --> SAL
    PG --> JPA
```

> Nota: los puertos de salida (`port/out`) viven en `application`; los adaptadores de
> `adapter/out` los **implementan**. Las líneas punteadas (`-.->`) representan esa
> implementación; las sólidas (`-->`) llamadas típicas en tiempo de ejecución.

---

## Reglas de dependencia verificadas

Las restricciones están codificadas en
[`HexagonalArchitectureTest`](../src/test/java/com/killerprotocol/cuentas/architecture/HexagonalArchitectureTest.java)
y se ejecutan en cada build (`./mvnw test`). Si alguien introduce una dependencia
prohibida, **el build falla**.

| # | Test | Paquete que NO puede depender de… | Propósito |
|---|---|---|---|
| 1 | `elDominioNoDependeDeLasDemasCapasNiDeInfraestructura` | `..domain..` no depende de `..application..`, `..adapter..`, `org.springframework..`, `jakarta.persistence..`, `javax.persistence..`, `com.nimbusds..`, `org.springframework.amqp..` | El núcleo del dominio permanece **puro**: ni Spring, ni JPA, ni Nimbus, ni AMQP. |
| 2 | `laAplicacionNoDependeDeLosAdaptadoresNiDeInfraestructura` | `..application..` no depende de `..adapter..`, `org.springframework..`, `jakarta.persistence..`, `javax.persistence..`, `com.nimbusds..`, `org.springframework.amqp..` | La capa de aplicación conoce los puertos, nunca las implementaciones concretas. |
| 3 | `losServiciosNoTienenAnotacionesDeSpring` | Ninguna clase cuyo nombre termine en `Service` puede depender de `org.springframework..` | Los servicios de aplicación son **POJOs sin anotaciones** de Spring; se cablean manualmente (ver [Composición](#composición-e-inyección-de-dependencias)). |

**Consecuencia práctica:** un servicio de aplicación recibe todas sus colaboraciones por
constructor (repositorios, emisor de tokens, correo, reloj) y puede instanciarse en un
test unitario con fakes, sin contexto de Spring.

---

## Puertos de entrada

Los 8 casos de uso están en
[`application/port/in/`](../src/main/java/com/killerprotocol/cuentas/application/port/in).
Sus implementaciones (servicios) están en [`application/service/`](../src/main/java/com/killerprotocol/cuentas/application/service)
y son expuestos por los adaptadores de entrada listados.

| Puerto (caso de uso) | Método | Descripción | Servicio que lo implementa | Adaptador de entrada que lo expone |
|---|---|---|---|---|
| [`AuthenticateWithGoogleUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/AuthenticateWithGoogleUseCase.java) | `authenticate(String idToken)` | Valida el ID token de Google, busca/crea la cuenta, comprueba bans/suspensiones y crea+envía un desafío 2FA por correo. | `AuthenticateWithGoogleService` | [`AuthController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/AuthController.java) → `POST /api/v1/auth/google` |
| [`VerifyTwoFactorUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/VerifyTwoFactorUseCase.java) | `verify(UUID challengeId, String codigo)` | Valida el desafío 2FA (expiración/intentos/consumo), marca la cuenta verificada, emite access JWT + refresh token y publica `JugadorRegistradoEvent`. | `VerifyTwoFactorService` | `AuthController` → `POST /api/v1/auth/2fa/verify` |
| [`RefreshSessionUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/RefreshSessionUseCase.java) | `refresh(String refreshToken)` | Rota el refresh token (buscando por hash SHA-256), detecta reutilización (revoca la familia) y emite un nuevo par de tokens. | `RefreshSessionService` | `AuthController` → `POST /api/v1/auth/refresh` |
| [`LogoutUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/LogoutUseCase.java) | `logout(String refreshToken)` | Revoca el refresh token enviado por el cliente. | `LogoutService` | `AuthController` → `POST /api/v1/auth/logout` |
| [`GetAccountUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/GetAccountUseCase.java) | `me(UUID playerId)` | Devuelve la cuenta del jugador identificado por el header `X-Player-Id`. | `GetAccountService` | [`AccountController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/AccountController.java) → `GET /api/v1/accounts/me` |
| [`UpdateProfileUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/UpdateProfileUseCase.java) | `update(UUID playerId, String displayName)` | Actualiza el `displayName` (valida 3–20 caracteres vía `Account.validarNombre`). | `UpdateProfileService` | `AccountController` → `PATCH /api/v1/accounts/me` |
| [`ListPublicProfilesUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/ListPublicProfilesUseCase.java) | `listar(Set<UUID> ids)` | Devuelve perfiles públicos (playerId + displayName) para un conjunto de ids. | `ListPublicProfilesService` | `AccountController` → `GET /api/v1/accounts/public?ids=…` |
| [`ApplySanctionUseCase`](../src/main/java/com/killerprotocol/cuentas/application/port/in/ApplySanctionUseCase.java) | `aplicar(SancionAplicadaEvent evento)` | Aplica una sanción (`SUSPENSION` / `BAN` / `WARNING`); suspensión y ban revocan los refresh tokens del jugador. | `ApplySanctionService` | [`SancionAplicadaListener`](../src/main/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListener.java) → cola RabbitMQ `cuentas.sancion.aplicada` |

Los puertos de entrada también definen los **modelos de salida** que consumen los
adaptadores: [`ChallengeCreado`](../src/main/java/com/killerprotocol/cuentas/application/port/in/ChallengeCreado.java),
[`Sesion`](../src/main/java/com/killerprotocol/cuentas/application/port/in/Sesion.java),
[`Cuenta`](../src/main/java/com/killerprotocol/cuentas/application/port/in/Cuenta.java) y
[`PerfilPublico`](../src/main/java/com/killerprotocol/cuentas/application/port/in/PerfilPublico.java).

Además, [`JwksController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/JwksController.java)
exponer `GET /.well-known/jwks.json` delegando directamente en el adaptador de salida
`KeyStore` (clave pública RS256).

---

## Puertos de salida

Las 8 interfaces de salida están en
[`application/port/out/`](../src/main/java/com/killerprotocol/cuentas/application/port/out)
y se implementan en [`adapter/out/`](../src/main/java/com/killerprotocol/cuentas/adapter/out).

| Puerto | Propósito | Implementación(es) concreta(s) | Tecnología |
|---|---|---|---|
| [`AccountRepository`](../src/main/java/com/killerprotocol/cuentas/application/port/out/AccountRepository.java) | Buscar/guardar cuentas (por `googleSubject`, `UUID` o `String`; listar públicos). | [`JpaAccountRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaAccountRepository.java) (delegando en `AccountSpringDataRepository`) | Spring Data JPA → PostgreSQL / H2 |
| [`ChallengeRepository`](../src/main/java/com/killerprotocol/cuentas/application/port/out/ChallengeRepository.java) | Persistir desafíos 2FA, invalidar pendientes, contar recientes por email. | [`JpaChallengeRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaChallengeRepository.java) | Spring Data JPA |
| [`RefreshTokenRepository`](../src/main/java/com/killerprotocol/cuentas/application/port/out/RefreshTokenRepository.java) | Buscar por hash, guardar, revocar familia, revocar por cuenta. | [`JpaRefreshTokenRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaRefreshTokenRepository.java) | Spring Data JPA |
| [`TokenIssuer`](../src/main/java/com/killerprotocol/cuentas/application/port/out/TokenIssuer.java) | Emitir access JWT y refresh token opaco (`RefreshEmitido`). | [`NimbusTokenIssuer`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/NimbusTokenIssuer.java) (con [`KeyStore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/KeyStore.java), firma RS256) | Nimbus JOSE+JWT |
| [`EmailSender`](../src/main/java/com/killerprotocol/cuentas/application/port/out/EmailSender.java) | Enviar el código 2FA por correo (`destinatario, asunto, cuerpo`). | [`SmtpEmailSender`](../src/main/java/com/killerprotocol/cuentas/adapter/out/mail/SmtpEmailSender.java) (delegando en `JavaMailSender`) | Spring Mail / SMTP (MailHog en compose) |
| [`GoogleIdentityVerifier`](../src/main/java/com/killerprotocol/cuentas/application/port/out/GoogleIdentityVerifier.java) | Verificar el ID token de Google y devolver `Identidad(subject, email, nombre)`. | [`GoogleIdentityVerifierAdapter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/GoogleIdentityVerifierAdapter.java) (modo real) · [`DevIdentityVerifier`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/DevIdentityVerifier.java) (modo `dev`, acepta `dev:<email>`) | Google API Client (seleccionado por `cuentas.auth.google.mode`) |
| [`EventPublisher`](../src/main/java/com/killerprotocol/cuentas/application/port/out/EventPublisher.java) | Publicar `JugadorRegistradoEvent`. | [`RabbitEventPublisher`](../src/main/java/com/killerprotocol/cuentas/adapter/out/messaging/RabbitEventPublisher.java) (exchange `killer.accounts`, routing key `jugador.registrado`) · `LocalMessagingConfig.LoggingEventPublisher` cuando `cuentas.messaging.enabled=false` | Spring AMQP / RabbitMQ (o logger local) |
| [`ProcessedEventStore`](../src/main/java/com/killerprotocol/cuentas/application/port/out/ProcessedEventStore.java) | Idempotencia de eventos consumidos (`existe` / `registrar` por `eventId`). | [`JpaProcessedEventStore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaProcessedEventStore.java) (delegando en `ProcessedEventRepository`) | Spring Data JPA → tabla `processed_events` |

---

## Modelo de dominio

El dominio (`domain/model`) no depende de nada externo. Está compuesto por el agregado
raíz [`Account`](../src/main/java/com/killerprotocol/cuentas/domain/model/Account.java)
y dos entidades de soporte ligadas a la sesión.

### `Account` — agregado raíz

| Campo | Tipo | Notas |
|---|---|---|
| `id` | `UUID` | Identificador del jugador (`playerId`). |
| `email` | `String` | Obligatorio, no vacío; único en la BD. |
| `googleSubject` | `String` | Identificador del usuario en Google; único. |
| `displayName` | `String` | **Entre 3 y 20 caracteres** (`NOMBRE_MIN=3`, `NOMBRE_MAX=20`), validado por `validarNombre`. |
| `roles` | `Set<Role>` | **No puede estar vacío** (invariante del constructor). |
| `status` | `AccountStatus` | `ACTIVE`, `SUSPENDED` o `BANNED`. |
| `suspendedUntil` | `Instant` | Fin de la suspensión (nullable). |
| `verifiedAt` | `Instant` | Momento de la primera verificación 2FA (nullable). |
| `createdAt` | `Instant` | Inmutable. |

Invariantes y métodos de negocio:

| Método | Comportamiento |
|---|---|
| `validarNombre(String)` | Rechaza nulos/vacíos y nombres fuera de 3–20 caracteres (`IllegalArgumentException`). |
| `nombreSaneado(String email)` | Deriva un `displayName` del email (prefijo antes de `@`, sólo alfanuméricos, relleno con `x` hasta 3, truncado a 20). |
| `aplicarSuspencion(Instant hasta)` | Pone `status=SUSPENDED` y fija `suspendedUntil`; **no actúa si la cuenta ya está baneada**. Contiene un `TODO(contrato)` documentado en el código. |
| `aplicarBan()` | Pone `status=BANNED` y limpia `suspendedUntil`. |
| `levantarSuspencionVencida(Instant now)` | Si la suspensión ya venció, vuelve a `ACTIVE` y limpia `suspendedUntil` (devuelve `true` si cambió). |
| `estaSuspendidaHasta(Instant now)` | `true` si está suspendida y el fin de suspensión es futuro. |
| `marcarVerificada(Instant cuando)` | Fija `verifiedAt` sólo la primera vez (idempotente: devuelve `false` si ya estaba verificada). |
| `otorgarRolModerator()` | Añade `Role.MODERATOR` al conjunto de roles (usado por el bootstrap de moderador). |
| `actualizarNombre(String)` | Revalida el nuevo nombre con las mismas reglas 3–20. |

### `TwoFactorChallenge` — desafío 2FA por correo

[`TwoFactorChallenge`](../src/main/java/com/killerprotocol/cuentas/domain/model/TwoFactorChallenge.java)

- El código **nunca se almacena en claro**: se guarda `codeHash = SHA-256(salt + codigo)`
  (validación previa: el código debe coincidir con `\d{6}`).
- `crear(accountId, codigo, salt, ttl, clock)` crea el desafío con `expiresAt = ahora + ttl`.
- Estados y límites: campo `attempts` con máximo `MAX_INTENTOS = 5`, `estaExpirado(now)`,
  `estaConsumido()`, `estaAgotado()` y el agregado `estaInutilizable(now)` que combina los
  tres.
- `registrarIntento(boolean)` lanza `DesafioInutilizableException(Motivo.AGOTADO)` si ya se
  superó el máximo (`MAX_INTENTOS = 5`); `agoto()` fuerza el agotamiento y `consumir()` fija
  `consumedAt`.
- `coincideCodigo(codigo)` vuelve a calcular el hash con el salt y lo compara con el
  almacenado (`codeHash`).

### `RefreshToken` — refresh token opaco rotativo

[`RefreshToken`](../src/main/java/com/killerprotocol/cuentas/domain/model/RefreshToken.java)

- Se persiste **sólo el hash** (`tokenHash`, SHA-256 del valor opaco); el valor en claro se
  entrega una única vez al cliente.
- `familyId` agrupa los tokens de una misma cadena de login. Cada rotación marca `rotar()`
  (`rotatedAt`) y genera un token nuevo en la misma familia; la reutilización de un token ya
  rotado revoca **toda la familia** (mecanismo anti-robo en `RefreshSessionService`).
- `revocar()` marca `revokedAt`; `estaActivo(now)` exige no rotado, no revocado y no
  expirado.

### `Role` y `AccountStatus`

| Enum | Valores | Significado |
|---|---|---|
| [`Role`](../src/main/java/com/killerprotocol/cuentas/domain/model/Role.java) | `PLAYER`, `MODERATOR` | Rol base de todo jugador; `MODERATOR` se otorga por `otorgarRolModerator()` (bootstrap por email). |
| [`AccountStatus`](../src/main/java/com/killerprotocol/cuentas/domain/model/AccountStatus.java) | `ACTIVE`, `SUSPENDED`, `BANNED` | Estado de la cuenta; determinan si puede autenticar (`SUSPENDED`/`BANNED` bloquean con 403). |

Utilidad del dominio: [`Sha256`](../src/main/java/com/killerprotocol/cuentas/domain/model/Sha256.java)
(`sha256Hex`) — hashing compartido por desafío y refresh token, sin dependencias externas.

---

## Composición e inyección de dependencias

Los servicios de aplicación **NO llevan anotaciones de Spring** (regla 3 de ArchUnit).
Todo el cableado se hace manualmente en
[`CuentasConfig`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java)
con métodos `@Bean` que reciben las interfaces (puertos) y devuelven las implementaciones:

```java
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
```

Beneficios: los servicios son POJOs testeables sin Spring, y el grafo de dependencias es
explícito y revisable en un solo lugar.

### Grafo de dependencias de los casos de uso

```mermaid
graph TD
    subgraph CasosDeUso["Casos de uso (application/port/in)"]
        A1["AuthenticateWithGoogleUseCase"]
        A2["VerifyTwoFactorUseCase"]
        A3["RefreshSessionUseCase"]
        A4["LogoutUseCase"]
        A5["GetAccountUseCase"]
        A6["UpdateProfileUseCase"]
        A7["ListPublicProfilesUseCase"]
        A8["ApplySanctionUseCase"]
    end

    subgraph PuertosSalida["Puertos de salida (application/port/out)"]
        P1["AccountRepository"]
        P2["ChallengeRepository"]
        P3["RefreshTokenRepository"]
        P4["TokenIssuer"]
        P5["EmailSender"]
        P6["GoogleIdentityVerifier"]
        P7["EventPublisher"]
        P8["ProcessedEventStore"]
    end

    RA["ReglasAuth"]
    CLK["Clock"]

    A1 --> P1
    A1 --> P2
    A1 --> P5
    A1 --> P6
    A1 --> RA
    A1 --> CLK

    A2 --> P2
    A2 --> P1
    A2 --> P3
    A2 --> P4
    A2 --> P7
    A2 --> RA
    A2 --> CLK

    A3 --> P3
    A3 --> P1
    A3 --> P4
    A3 --> RA
    A3 --> CLK

    A4 --> P3
    A4 --> CLK

    A5 --> P1
    A6 --> P1
    A7 --> P1

    A8 --> P1
    A8 --> P3
    A8 --> CLK
```

Otros beans relevantes cableados en `CuentasConfig`:

| Bean | Fabricante | Dependencias |
|---|---|---|
| `Clock` | `Clock.systemUTC()` | — |
| `ReglasAuth` | `new ReglasAuth(...)` desde `CuentasProperties` | `CuentasProperties` |
| `KeyStore` | `new KeyStore(Path.of(...))` | `CuentasProperties` |
| `TokenIssuer` | `new NimbusTokenIssuer(...)` | `KeyStore`, propiedades JWT, `Clock` |
| `GoogleIdentityVerifier` | `DevIdentityVerifier` o `GoogleIdentityVerifierAdapter` según `cuentas.auth.google.mode` | `CuentasProperties` |
| `SmtpEmailSender` | `new SmtpEmailSender(JavaMailSender)` | `JavaMailSender` |
| Repositorios JPA | `JpaAccountRepository`, `JpaChallengeRepository`, `JpaRefreshTokenRepository`, `JpaProcessedEventStore` | Repositorios Spring Data + `Clock` |
| `EventPublisher` | `RabbitEventPublisher` (clase interna `MensajeriaRabbit`, activa con `cuentas.messaging.enabled=true`) o `LoggingEventPublisher` (`LocalMessagingConfig`) | `RabbitTemplate` + `ObjectMapper` / `ObjectMapper` |
| `SancionAplicadaListener` | `new SancionAplicadaListener(json, eventosProcesados, aplicarSancion)` | `ObjectMapper`, `ProcessedEventStore`, `ApplySanctionUseCase` |

La clase interna `MensajeriaRabbit` de `CuentasConfig` también declara la topología de
RabbitMQ (exchanges `killer.accounts` y `killer.moderation`, cola `cuentas.sancion.aplicada`
y su DLQ) mediante `@Bean`.

---

## Excepciones de dominio

Todas las excepciones de negocio viven en
[`domain/exception/`](../src/main/java/com/killerprotocol/cuentas/domain/exception) y se
mapean a HTTP (RFC 7807 `application/problem+json`) en
[`ApiExceptionHandler`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/ApiExceptionHandler.java)
(cada problema lleva `type` = `https://killerprotocol.dev/problems/<código>` y, si llega,
`traceId` desde el header `X-Request-Id`). El catálogo completo está en
[docs/02-api-endpoints.md](02-api-endpoints.md).

| Excepción de dominio | Se lanza cuando… | HTTP | `type` |
|---|---|---|---|
| [`IdTokenInvalidoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/IdTokenInvalidoException.java) | El ID token de Google (o `dev:`) no es válido, no verifica o no trae email verificado. | `401` | `id-token-invalido` |
| [`CuentaBaneadaException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/CuentaBaneadaException.java) | Se intenta autenticar/operar con una cuenta en estado `BANNED`. | `403` | `cuenta-baneada` |
| [`CuentaSuspendidaException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/CuentaSuspendidaException.java) | La cuenta está suspendida; la respuesta añade la propiedad extra `until` (fin de la suspensión). | `403` | `cuenta-suspendida` |
| [`DesafioInutilizableException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/DesafioInutilizableException.java) | El desafío 2FA está `EXPIRADO` o `CONSUMIDO` → `401`; si el motivo es `AGOTADO` → `429`. | `401` / `429` | `desafio-inutilizable` / `desafio-agotado` |
| [`LimiteDesafiosExcedidoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/LimiteDesafiosExcedidoException.java) | Se superó el número máximo de desafíos 2FA por email en la ventana de tiempo. | `429` | `limite-desafios` |
| [`RefrescoInvalidoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/RefrescoInvalidoException.java) | El refresh token no existe, está expirado o revocado. | `401` | `refresco-invalido` |
| [`RefrescoReutilizadoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/RefrescoReutilizadoException.java) | Se reutilizó un refresh token ya rotado; se revoca la familia completa. | `401` | `refresco-reutilizado` |
| [`CuentaNoEncontradaException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/CuentaNoEncontradaException.java) | No existe cuenta para el `playerId` dado. | `404` | `cuenta-no-encontrada` |
| [`JugadorNoIdentificadoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/JugadorNoIdentificadoException.java) | Falta (o es inválido) el header `X-Player-Id` en rutas protegidas (lanzada por `HeaderJugadorResolver`). | `401` | `jugador-no-identificado` |

> Las excepciones del dominio son `RuntimeException` y **no conocen HTTP**: el mapeo vive
> exclusivamente en el adaptador de entrada web (`ApiExceptionHandler`), lo que mantiene el
> núcleo independiente de la tecnología de transporte.

---
