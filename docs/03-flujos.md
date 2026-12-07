# Flujos de negocio — Microservicio Cuentas (Killer Protocol)

Este documento documenta los **diagramas de secuencia** de los flujos críticos del
microservicio de cuentas: login con Google + 2FA, verificación de código, refresco de
sesión, cierre de sesión y aplicación de sanciones vía mensajería.

- **Propósito:** servir de referencia de comportamiento para desarrolladores, arquitectos y
  consumidores del servicio. Cada flujo sigue el código real de los casos de uso.
- **Arquitectura:** hexagonal (puertos y adaptadores). Los servicios de aplicación no usan
  anotaciones de Spring; el cableado se hace en
  [`CuentasConfig`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:60).
- **Formato de errores:** RFC 7807 (`application/problem+json`), ver
  [`docs/02-api-endpoints.md`](02-api-endpoints.md).

---

## Tabla de contenido

1. [Flujo 1 — Login con Google + creación de desafío 2FA](#flujo-1--login-con-google--creación-de-desafío-2fa)
2. [Flujo 2 — Verificación 2FA y emisión de sesión](#flujo-2--verificación-2fa--emisión-de-sesión)
3. [Flujo 3 — Refresco de sesión (rotación anti-robo)](#flujo-3--refresco-de-sesión-rotación-anti-robo)
4. [Flujo 4 — Logout (revocación del refresh token)](#flujo-4--logout-revocación-del-refresh-token)
5. [Flujo 5 — Sanciones vía RabbitMQ](#flujo-5--sanciones-vía-rabbitmq)
6. [Reglas de negocio transversales](#reglas-de-negocio-transversales)
7. [Known issues](#known-issues)

---

## Flujo 1 — Login con Google + creación de desafío 2FA

**Endpoint:** `POST /api/v1/auth/google` (pública).
**Servicio:** [`AuthenticateWithGoogleService`](../src/main/java/com/killerprotocol/cuentas/application/service/AuthenticateWithGoogleService.java:27).

**Propósito.** Autenticar al jugador a partir del ID token de Google, buscar o auto-crear su
cuenta, rechazar cuentas baneadas/suspendidas y enviar un código de verificación de 6 dígitos
por correo electrónico (desafío 2FA).

```mermaid
sequenceDiagram
    autonumber
    actor Cliente
    participant AC as AuthController
    participant SVC as AuthenticateWithGoogleService
    participant GV as GoogleIdentityVerifier
    participant AR as AccountRepository
    participant CR as ChallengeRepository
    participant ES as EmailSender
    participant DB as Base de datos

    Cliente->>AC: POST /api/v1/auth/google {idToken}
    AC->>SVC: authenticate(idToken)
    SVC->>GV: verify(idToken)
    GV-->>SVC: Identidad (subject y email)
    Note over GV: IdTokenInvalidoException si el token no es válido
    SVC->>AR: buscarPorGoogleSubject(subject)
    AR->>DB: SELECT accounts
    DB-->>AR: cuenta o null

    alt cuenta es null (auto-creación)
        Note over SVC: roles PLAYER. Si esModeratorBootstrap(email), se agrega MODERATOR
        SVC->>SVC: Account.nombreSaneado(email)
        SVC->>AR: guardar(nueva Account, status ACTIVE)
        AR->>DB: INSERT accounts
    end

    SVC->>SVC: cuenta.esBaneada()?
    Note over SVC: CuentaBaneadaException (403)
    SVC->>SVC: cuenta.estaSuspendidaHasta(ahora)?
    Note over SVC: CuentaSuspendidaException (403, con "until")
    opt Suspensión vencida
        SVC->>SVC: cuenta.levantarSuspencionVencida(ahora)
        SVC->>AR: guardar(cuenta)
        AR->>DB: UPDATE accounts
    end
    opt Email es moderador bootstrap
        SVC->>SVC: cuenta.otorgarRolModerator()
    end

    SVC->>CR: conteoRecientesPorEmail(email, ahora - ventanaSec)
    CR->>DB: COUNT two_factor_challenges
    DB-->>CR: recientes
    Note over SVC: Si recientes alcanza maxDesafiosPorVentana se lanza<br/>LimiteDesafiosExcedidoException con 429

    SVC->>CR: invalidarPendienteDe(cuenta)
    CR->>DB: UPDATE desafíos pendientes a consumidos
    SVC->>SVC: codigoAleatorio() (6 dígitos, SecureRandom)
    SVC->>SVC: TwoFactorChallenge.crear(accountId, codigo, salt, TTL, clock)
    Note over SVC: codeHash = SHA-256(salt + codigo)<br/>expiresAt = ahora + twoFactorTtlSec
    SVC->>CR: crear(desafio, email)
    CR->>DB: INSERT two_factor_challenges
    SVC->>ES: enviar(email, "Tu código de Killer Protocol", cuerpo)
    ES-->>SVC: (correo enviado)
    SVC-->>AC: ChallengeCreado (challengeId, canal EMAIL, expiresInSec)
    AC-->>Cliente: 200 ChallengeResponse (challengeId, channel, expiresInSec)
```

### Pasos

1. El cliente envía `POST /api/v1/auth/google` con el `idToken` de Google
   ([`GoogleLoginRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/GoogleLoginRequest.java:5), `@NotBlank`).
2. `AuthController.google()` delega en el caso de uso `AuthenticateWithGoogleUseCase.authenticate(idToken)`.
3. El servicio verifica el ID token con `GoogleIdentityVerifier.verify(idToken)`
   (modo `real`: `GoogleIdentityVerifierAdapter`; modo `dev`: `DevIdentityVerifier`). Si el
   token es inválido se lanza `IdTokenInvalidoException` → **401**.
4. Se busca la cuenta por `googleSubject` (`AccountRepository.buscarPorGoogleSubject`).
5. **Auto-creación:** si no existe, se crea una `Account` con rol `PLAYER` (más `MODERATOR`
   si `ReglasAuth.esModeratorBootstrap(email)` coincide con `cuentas.bootstrap.moderator-email`),
   `displayName` saneado desde el email (`Account.nombreSaneado`, 3–20 caracteres), estado
   `ACTIVE` y se persiste.
6. Chequeos de estado:
   - `cuenta.esBaneada()` → `CuentaBaneadaException` → **403** (`cuenta-baneada`).
   - `cuenta.estaSuspendidaHasta(ahora)` → `CuentaSuspendidaException` → **403**
     (`cuenta-suspendida`, con propiedad extra `until`).
   - Si la suspensión ya venció, `levantarSuspencionVencida` restaura el estado `ACTIVE` y se
     guarda.
7. Si el email coincide con el bootstrap de moderador, se otorga el rol `MODERATOR`
   (`cuenta.otorgarRolModerator()`).
8. **Rate-limit:** `ChallengeRepository.conteoRecientesPorEmail(email, ahora - ventanaSec)`;
   si hay ≥ `maxDesafiosPorVentana` desafíos (3) en la ventana (600 s), se lanza
   `LimiteDesafiosExcedidoException` → **429** (`limite-desafios`).
9. Se invalidan los desafíos pendientes anteriores (`invalidarPendienteDe(cuenta)`), se genera
   un código de 6 dígitos con `SecureRandom` y se crea el `TwoFactorChallenge` con
   `codeHash = SHA-256(salt + codigo)` y `expiresAt = ahora + twoFactorTtlSec` (300 s).
10. El desafío se persiste (`ChallengeRepository.crear`) y el correo se envía vía
    `EmailSender` (`SmtpEmailSender`) con asunto `"Tu código de Killer Protocol"`.
11. El controlador responde **200** con `ChallengeResponse {challengeId, channel: "EMAIL", expiresInSec}`.

### Excepciones y mapeo HTTP

| Excepción | HTTP | `type` |
|---|---|---|
| `IdTokenInvalidoException` | 401 | `id-token-invalido` |
| `CuentaBaneadaException` | 403 | `cuenta-baneada` |
| `CuentaSuspendidaException` | 403 (con `until`) | `cuenta-suspendida` |
| `LimiteDesafiosExcedidoException` | 429 | `limite-desafios` |

### Parámetros relevantes

| Parámetro | Propiedad | Valor por defecto |
|---|---|---|
| TTL del desafío | `cuentas.auth.two-factor.ttl-sec` | `300` |
| Máx. desafíos por ventana | `cuentas.auth.two-factor.max-challenges-per-window` | `3` |
| Ventana de conteo | `cuentas.auth.two-factor.window-sec` | `600` |
| Email bootstrap moderador | `cuentas.bootstrap.moderator-email` | `""` (deshabilitado) |

---

## Flujo 2 — Verificación 2FA y emisión de sesión

**Endpoint:** `POST /api/v1/auth/2fa/verify` (pública).
**Servicio:** [`VerifyTwoFactorService`](../src/main/java/com/killerprotocol/cuentas/application/service/VerifyTwoFactorService.java:24).

**Propósito.** Validar el código de 6 dígitos recibido por correo contra el desafío 2FA,
emitir la sesión (access JWT + refresh token opaco) y, en la primera verificación, marcar la
cuenta como verificada y publicar el evento `jugador.registrado`.

```mermaid
sequenceDiagram
    autonumber
    actor Cliente
    participant AC as AuthController
    participant SVC as VerifyTwoFactorService
    participant CR as ChallengeRepository
    participant AR as AccountRepository
    participant TI as TokenIssuer (NimbusTokenIssuer)
    participant RTR as RefreshTokenRepository
    participant EP as EventPublisher (RabbitEventPublisher)
    participant DB as Base de datos

    Cliente->>AC: POST /api/v1/auth/2fa/verify (challengeId, code)
    AC->>SVC: verify(challengeId, codigo)
    SVC->>CR: buscarPorId(challengeId)
    CR->>DB: SELECT two_factor_challenges
    DB-->>CR: desafio | vacío
    Note over SVC: Si no existe, DesafioInutilizableException(EXPIRADO) con 401

    SVC->>SVC: estaAgotado()? / estaExpirado(ahora)? / estaConsumido()?
    Note over SVC: Cualquier motivo da lugar a DesafioInutilizableException con 401.<br/>El motivo AGOTADO produce 429 (desafio-agotado)

    SVC->>SVC: coincideCodigo(codigo) (SHA-256 de salt+codigo contra codeHash)
    SVC->>SVC: registrarIntento(correcto) + guardar
    Note over SVC: Si no coincide y se agotó (5 intentos) DesafioInutilizableException(AGOTADO) con 429.<br/>Si no coincide, EXPIRADO con 401 (código incorrecto)

    SVC->>SVC: desafio.consumir() + guardar
    SVC->>CR: guardar(desafio)
    CR->>DB: UPDATE two_factor_challenges (consumedAt)

    SVC->>AR: buscarPorId(desafio.accountId)
    AR->>DB: SELECT accounts
    DB-->>AR: cuenta o null
    Note over SVC: null → CuentaNoEncontradaException (404)

    SVC->>TI: emitirAccess(cuenta)
    TI-->>SVC: access JWT (RS256, TTL accessTtlSec=900)
    SVC->>TI: nuevoRefresh(cuenta, familyId=null, TTL=refreshTtlDays=7d)
    TI-->>SVC: RefreshEmitido (valorOpaco y token)
    SVC->>RTR: guardar(refresh.token)
    RTR->>DB: INSERT refresh_tokens (hash SHA-256, nueva familia)

    opt Primera verificación (verifiedAt es null)
        SVC->>SVC: cuenta.marcarVerificada(ahora)
        SVC->>AR: guardar(cuenta)
        AR->>DB: UPDATE accounts (verified_at)
        SVC->>EP: publicar(JugadorRegistradoEvent)
        EP-->>EP: routing key jugador.registrado hacia exchange killer.accounts
    end

    SVC-->>AC: Sesion (access, refresh, expiresInSec, playerId, displayName, roles)
    AC-->>Cliente: 200 SessionResponse
```

### Pasos

1. El cliente envía `POST /api/v1/auth/2fa/verify` con `challengeId` y `code`
   ([`TwoFactorVerifyRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/TwoFactorVerifyRequest.java:5)).
2. `AuthController.verificar()` convierte el `challengeId` a `UUID` y delega en
   `VerifyTwoFactorUseCase.verify(challengeId, codigo)`.
3. Se carga el desafío por id (`ChallengeRepository.buscarPorId`). Si no existe →
   `DesafioInutilizableException(EXPIRADO)` → **401** (`desafio-inutilizable`).
4. Validaciones del desafío en este orden: `estaAgotado()` (≥ `MAX_INTENTOS`=5) →
   `DesafioInutilizableException(AGOTADO)` → **429** (`desafio-agotado`);
   `estaExpirado(ahora)` y `estaConsumido()` → **401** (`desafio-inutilizable`).
5. Se compara el código con `TwoFactorChallenge.coincideCodigo(codigo)`
   (SHA-256 de `salt + codigo`) y se registra el intento (`registrarIntento`). El desafío se
   guarda **en ambos casos** (correcto o no):
   - Incorrecto y agotado → `DesafioInutilizableException(AGOTADO)` → **429**.
   - Incorrecto → `DesafioInutilizableException(EXPIRADO, "código incorrecto")` → **401**.
6. Si el código es correcto, el desafío se marca consumido (`consumir()`) y se persiste.
7. Se carga la cuenta (`AccountRepository.buscarPorId`); si no existe →
   `CuentaNoEncontradaException` → **404**.
8. Se emite la sesión: `TokenIssuer.emitirAccess(cuenta)` produce el access JWT RS256
   (TTL 900 s) y `TokenIssuer.nuevoRefresh(cuenta, null, 7 días)` genera un refresh token
   opaco **con familia nueva** (el valor opaco se hashea con SHA-256 al persistirse).
9. Si la cuenta no estaba verificada, `Account.marcarVerificada(ahora)` marca `verifiedAt` y
   se publica `JugadorRegistradoEvent` vía `EventPublisher` (routing key
   `jugador.registrado` en el exchange `killer.accounts`).
10. El controlador responde **200** con `SessionResponse {accessToken, refreshToken, expiresInSec, player}`.

### Excepciones y mapeo HTTP

| Excepción | Motivo | HTTP | `type` |
|---|---|---|---|
| `DesafioInutilizableException` | no existe / expirado / consumido | 401 | `desafio-inutilizable` |
| `DesafioInutilizableException` | `AGOTADO` (5 intentos) | 429 | `desafio-agotado` |
| `CuentaNoEncontradaException` | cuenta del desafío inexistente | 404 | `cuenta-no-encontrada` |

### Parámetros relevantes

| Parámetro | Propiedad | Valor por defecto |
|---|---|---|
| TTL del desafío | `cuentas.auth.two-factor.ttl-sec` | `300` |
| Máx. intentos por desafío | `TwoFactorChallenge.MAX_INTENTOS` | `5` (constante de dominio) |
| TTL del access JWT | `cuentas.jwt.ttl-sec` | `900` |
| TTL del refresh | `cuentas.auth.refresh.ttl-days` | `7` |

---

## Flujo 3 — Refresco de sesión (rotación anti-robo)

**Endpoint:** `POST /api/v1/auth/refresh` (pública, usa el refresh token).
**Servicio:** [`RefreshSessionService`](../src/main/java/com/killerprotocol/cuentas/application/service/RefreshSessionService.java:21).

**Propósito.** Rotar el refresh token presentando el valor opaco vigente: se busca por su
hash SHA-256, se detecta expiración/reutilización/revocación y se emite un nuevo par de
tokens. Si se detecta **reutilización** de un token ya rotado, se revoca **toda la familia**
(mecanismo anti-robo).

```mermaid
sequenceDiagram
    autonumber
    actor Cliente
    participant AC as AuthController
    participant SVC as RefreshSessionService
    participant RTR as RefreshTokenRepository
    participant AR as AccountRepository
    participant TI as TokenIssuer Nimbus
    participant DB as Base de datos

    Cliente->>AC: POST /api/v1/auth/refresh {refreshToken}
    AC->>SVC: refresh(refreshToken)
    SVC->>SVC: hash = Sha256.sha256Hex(refreshToken)
    SVC->>RTR: buscarPorHash(hash)
    RTR->>DB: SELECT refresh_tokens WHERE token_hash = ?
    DB-->>RTR: token o vacío
    Note over SVC: Si no existe, RefrescoInvalidoException con 401 (refresco-invalido)

    SVC->>SVC: token.estaExpirado(ahora)?
    Note over SVC: Si está expirado, RefrescoInvalidoException con 401

    alt token esta rotado (reutilización)
        SVC->>RTR: revocarFamilia(token.familyId)
        RTR->>DB: UPDATE refresh_tokens SET revoked_at WHERE family_id = ?
        Note over SVC: RefrescoReutilizadoException (401 refresco-reutilizado)
    end

    SVC->>SVC: token.esRevocado()?
    Note over SVC: Si está revocado, RefrescoInvalidoException con 401

    SVC->>SVC: token.rotar() (rotatedAt queda en ahora)
    SVC->>RTR: guardar(token)
    RTR->>DB: UPDATE refresh_tokens (rotated_at)

    SVC->>AR: buscarPorId(token.accountId)
    AR->>DB: SELECT accounts
    DB-->>AR: cuenta o null
    Note over SVC: null → CuentaNoEncontradaException (404)

    SVC->>TI: emitirAccess(cuenta)
    TI-->>SVC: nuevo access JWT (TTL 900 s)
    SVC->>TI: nuevoRefresh(cuenta, token.familyId, 7 días)
    TI-->>SVC: RefreshEmitido (nuevo valorOpaco y nuevo token)
    SVC->>RTR: guardar(nuevo.token)
    RTR->>DB: INSERT refresh_tokens (misma familia)

    SVC-->>AC: Sesion (access, nuevo refresh, expiresInSec, playerId, displayName, roles)
    AC-->>Cliente: 200 SessionResponse
```

### Pasos

1. El cliente envía `POST /api/v1/auth/refresh` con el `refreshToken` opaco vigente
   ([`RefreshRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/RefreshRequest.java:5)).
2. `RefreshSessionService.refresh()` calcula el hash SHA-256 (`Sha256.sha256Hex`) y busca el
   token (`RefreshTokenRepository.buscarPorHash`). Si no existe →
   `RefrescoInvalidoException` → **401** (`refresco-invalido`).
3. Si `token.estaExpirado(ahora)` → `RefrescoInvalidoException` → **401**.
4. **Detección de reutilización:** si `token.esRotado()` (el token ya se usó una vez), se
   asume que el token fue robado: se revoca **toda la familia**
   (`RefreshTokenRepository.revocarFamilia(familyId)`) y se lanza
   `RefrescoReutilizadoException` → **401** (`refresco-reutilizado`). Esto invalida todos los
   refresh tokens derivados de esa familia, obligando a re-autenticarse al atacante y a la
   víctima legítima.
5. Si `token.esRevocado()` → `RefrescoInvalidoException` → **401**.
6. El token vigente se marca rotado (`rotar()`) y se persiste.
7. Se carga la cuenta; si no existe → `CuentaNoEncontradaException` → **404**.
8. Se emite un nuevo access JWT y un nuevo refresh token **dentro de la misma familia**
   (`nuevoRefresh(cuenta, token.familyId, 7 días)`), que se persiste hasheado.
9. El controlador responde **200** con `SessionResponse` incluyendo el nuevo refresh token.

### Excepciones y mapeo HTTP

| Excepción | HTTP | `type` |
|---|---|---|
| `RefrescoInvalidoException` (no existe / expirado / revocado) | 401 | `refresco-invalido` |
| `RefrescoReutilizadoException` (token ya rotado) | 401 | `refresco-reutilizado` |
| `CuentaNoEncontradaException` | 404 | `cuenta-no-encontrada` |

### Parámetros relevantes

| Parámetro | Propiedad | Valor por defecto |
|---|---|---|
| TTL del refresh | `cuentas.auth.refresh.ttl-days` | `7` |
| TTL del access JWT | `cuentas.jwt.ttl-sec` | `900` |

---

## Flujo 4 — Logout (revocación del refresh token)

**Endpoint:** `POST /api/v1/auth/logout` (pública, usa el refresh token).
**Servicio:** [`LogoutService`](../src/main/java/com/killerprotocol/cuentas/application/service/LogoutService.java:12).

**Propósito.** Cerrar la sesión revocando el refresh token presentado. El access JWT ya
emitido **no** se invalida en el servidor (es stateless y expira solo, en 900 s).

```mermaid
sequenceDiagram
    autonumber
    actor Cliente
    participant AC as AuthController
    participant SVC as LogoutService
    participant RTR as RefreshTokenRepository
    participant DB as Base de datos

    Cliente->>AC: POST /api/v1/auth/logout (refreshToken)
    AC->>SVC: logout(refreshToken)
    SVC->>SVC: hash = Sha256.sha256Hex(refreshToken)
    SVC->>RTR: buscarPorHash(hash)
    RTR->>DB: SELECT refresh_tokens WHERE token_hash = ?
    DB-->>RTR: token o vacío
    Note over SVC: Si no existe, RefrescoInvalidoException con 401
    SVC->>SVC: token.revocar() (revokedAt queda en ahora)
    SVC->>RTR: guardar(token)
    RTR->>DB: UPDATE refresh_tokens (revoked_at)
    SVC-->>AC: (void)
    AC-->>Cliente: 204 No Content
```

### Pasos

1. El cliente envía `POST /api/v1/auth/logout` con el `refreshToken`
   ([`LogoutRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/LogoutRequest.java:5)).
2. `LogoutService.logout()` calcula el hash SHA-256 y busca el token. Si no existe →
   `RefrescoInvalidoException` → **401**.
3. Se marca el token como revocado (`revocar()`) y se persiste (`guardar`).
4. El controlador responde **204 No Content** sin cuerpo.

### Excepciones y mapeo HTTP

| Excepción | HTTP | `type` |
|---|---|---|
| `RefrescoInvalidoException` (token inexistente) | 401 | `refresco-invalido` |

> **Nota:** a diferencia del refresco, el logout no aplica la detección de reutilización de
> familia: solo revoca el token puntual presentado.

---

## Flujo 5 — Sanciones vía RabbitMQ

**Evento consumido:** `sancion.aplicada` (cola `cuentas.sancion.aplicada`, exchange
`killer.moderation`, routing key `sancion.aplicada`).
**Componentes:** [`SancionAplicadaListener`](../src/main/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListener.java:16)
+ [`ApplySanctionService`](../src/main/java/com/killerprotocol/cuentas/application/service/ApplySanctionService.java:15).

**Propósito.** Reaccionar a las sanciones dictadas por el servicio de Moderación: aplicar
suspensión o ban a la cuenta y revocar sus refresh tokens activos. El flujo es asíncrono y
garantiza **idempotencia** por `eventId` (tabla `processed_events`).

```mermaid
sequenceDiagram
    autonumber
    participant MQ as RabbitMQ<br/>(exchange killer.moderation)
    participant L as SancionAplicadaListener
    participant OM as ObjectMapper
    participant PES as ProcessedEventStore
    participant SVC as ApplySanctionService
    participant AR as AccountRepository
    participant RTR as RefreshTokenRepository
    participant DB as Base de datos

    MQ->>L: mensaje en cola "cuentas.sancion.aplicada"
    L->>OM: readValue(body, SancionAplicadaEvent.class)
    alt no deserializable
        Note over L: AmqpRejectAndDontRequeueException y mensaje a la DLQ<br/>cuentas.sancion.aplicada.dlq
    end

    L->>PES: existe(evento.eventId)?
    PES->>DB: SELECT processed_events WHERE event_id = ?
    DB-->>PES: existe o no
    alt eventId ya procesado
        Note over L: Log "ya procesado" y retorno (idempotencia)
    end

    L->>SVC: aplicar(evento)
    SVC->>AR: buscarPorId(evento.playerId)
    AR->>DB: SELECT accounts
    DB-->>AR: cuenta o null
    Note over SVC: Si es null, CuentaNoEncontradaException

    alt type es SUSPENSION
        Note over SVC: until es evento.until() o clock.instant() si es nulo (TODO(contrato))
        SVC->>SVC: cuenta.aplicarSuspencion(until)
        SVC->>AR: guardar(cuenta)
        AR->>DB: UPDATE accounts (status SUSPENDED)
        SVC->>RTR: revocarPorAccount(cuenta.id)
        RTR->>DB: UPDATE refresh_tokens SET revoked_at
    else type es BAN
        SVC->>SVC: cuenta.aplicarBan()
        SVC->>AR: guardar(cuenta)
        AR->>DB: UPDATE accounts (status BANNED)
        SVC->>RTR: revocarPorAccount(cuenta.id)
        RTR->>DB: UPDATE refresh_tokens SET revoked_at
    else type es WARNING
        Note over SVC: Bloque vacío (TODO) — sin efecto
    end

    L->>PES: registrar(evento.eventId)
    PES->>DB: INSERT processed_events
    Note over L: Log "sancion.aplicada aplicado"
```

### Pasos

1. RabbitMQ entrega el mensaje a `SancionAplicadaListener.onSancionAplicada` (anotación
   `@RabbitListener(queues = "cuentas.sancion.aplicada")`).
2. El listener deserializa el body con `ObjectMapper.readValue(..., SancionAplicadaEvent.class)`.
   Si falla (JSON malformado), lanza `AmqpRejectAndDontRequeueException` → el mensaje **no se
   reintroduce** en la cola y cae a la DLQ `cuentas.sancion.aplicada.dlq`
   (configurado con `x-dead-letter-exchange` en [`CuentasConfig`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:228)).
3. **Idempotencia:** `ProcessedEventStore.existe(eventId)`; si el evento ya fue procesado se
   descarta con un log y el listener termina (evita dobles aplicaciones en reentregas).
4. Se invoca el caso de uso `ApplySanctionUseCase.aplicar(evento)`:
   - Se busca la cuenta por `evento.playerId()`; si no existe →
     `CuentaNoEncontradaException` (el mensaje se rechaza y, tras 3 reintentos con backoff
     exponencial, va a la DLQ).
   - **`SUSPENSION`:** `cuenta.aplicarSuspencion(until)` (si `evento.until()` es nulo se usa
     `clock.instant()` — ver [Known issues](#known-issues)), se guarda la cuenta con estado
     `SUSPENDED` y se revocan **todos** los refresh tokens de la cuenta
     (`RefreshTokenRepository.revocarPorAccount`).
   - **`BAN`:** `cuenta.aplicarBan()` (estado `BANNED`, `suspendedUntil = null`), se guarda y
     se revocan todos los refresh tokens de la cuenta.
   - **`WARNING`:** bloque vacío — no tiene efecto (ver [Known issues](#known-issues)).
5. Si la aplicación tuvo éxito, el listener registra el `eventId` en
   `ProcessedEventStore` (tabla `processed_events`) y loguea la operación.

### Excepciones y comportamiento

| Excepción | Origen | Comportamiento |
|---|---|---|
| `IOException`/`RuntimeException` de deserialización | `ObjectMapper` | `AmqpRejectAndDontRequeueException` → DLQ |
| `CuentaNoEncontradaException` | `ApplySanctionService` | El listener no la captura → reintento (3 intentos, backoff 1 s → 10 s) y luego DLQ |

> **Nota:** este flujo es asíncrono; no hay mapeo HTTP. Los efectos se ven después en la
> respuesta de los endpoints de autenticación: un jugador suspendido/baneado recibirá
> `cuenta-suspendida` (403) o `cuenta-baneada` (403) en el [Flujo 1](#flujo-1--login-con-google--creación-de-desafío-2fa).

### Parámetros relevantes

| Parámetro | Propiedad | Valor por defecto |
|---|---|---|
| Cola de consumo | `COLA_SANCION_APLICADA` (constante) | `cuentas.sancion.aplicada` |
| DLQ | `COLA_SANCION_DLQ` (constante) | `cuentas.sancion.aplicada.dlq` |
| Reintentos | `spring.rabbitmq.listener.simple.retry.max-attempts` | `3` |
| Backoff | `initial-interval` / `max-interval` / `multiplier` | `1000` / `10000` / `2.0` |
| Requeue de rechazados | `spring.rabbitmq.listener.simple.default-requeue-rejected` | `false` |
| Mensajería habilitada | `cuentas.messaging.enabled` | `true` (`CUENTAS_MESSAGING_ENABLED`) |

---

## Reglas de negocio transversales

| Regla | Valor | Origen |
|---|---|---|
| TTL del access JWT | `900` s (15 min) | `cuentas.jwt.ttl-sec` en [`application.yml`](../src/main/resources/application.yml:67) |
| TTL del refresh token | `7` días | `cuentas.auth.refresh.ttl-days` en [`application.yml`](../src/main/resources/application.yml:62) |
| Refresh rotativo y por familias | rotación en cada refresco; reutilización revoca toda la familia | [`RefreshToken`](../src/main/java/com/killerprotocol/cuentas/domain/model/RefreshToken.java:11) + [`RefreshSessionService`](../src/main/java/com/killerprotocol/cuentas/application/service/RefreshSessionService.java:48) |
| TTL del desafío 2FA | `300` s | `cuentas.auth.two-factor.ttl-sec` |
| Intentos máximos por desafío | `5` | `TwoFactorChallenge.MAX_INTENTOS` (constante de dominio) |
| Límite de desafíos por ventana | `3` por `600` s | `cuentas.auth.two-factor.max-challenges-per-window` / `window-sec` |
| Almacenamiento de secretos | códigos 2FA y refresh tokens se guardan **hasheados** (SHA-256); el refresh usa además salt | [`Sha256`](../src/main/java/com/killerprotocol/cuentas/domain/model/Sha256.java:1), [`TwoFactorChallenge`](../src/main/java/com/killerprotocol/cuentas/domain/model/TwoFactorChallenge.java:56) |
| Sanciones | suspensión/ban revocan todos los refresh tokens del jugador | [`ApplySanctionService`](../src/main/java/com/killerprotocol/cuentas/application/service/ApplySanctionService.java:44) |
| Bootstrap de moderador | email configurado recibe rol `MODERATOR` en su login | `cuentas.bootstrap.moderator-email` + [`ReglasAuth.esModeratorBootstrap`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java:30) |

Los parámetros se materializan en el record [`ReglasAuth`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java:5),
construido en [`CuentasConfig.reglasAuth`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:76)
a partir de `CuentasProperties`.

---

## Known issues

1. **`WARNING` sin implementación.** En [`ApplySanctionService`](../src/main/java/com/killerprotocol/cuentas/application/service/ApplySanctionService.java:51)
   el caso `WARNING -> { }` del `switch` está **vacío**: el evento se consume y se marca como
   procesado (idempotencia), pero no se registra ni notifica nada. Pendiente de definir el
   efecto de negocio (p. ej. persistir advertencias o notificar al jugador).
2. **`TODO(contrato)` en `until` de sanciones.** En
   [`ApplySanctionService.aplicar`](../src/main/java/com/killerprotocol/cuentas/application/service/ApplySanctionService.java:39)
   si `evento.until()` es nulo en una `SUSPENSION` se usa `clock.instant()` como fecha de fin,
   lo que produce una suspensión que vence de inmediato. El contrato con el servicio de
   Moderación debe garantizar que `until` sea obligatorio para suspensiones (o definir un
   valor por defecto explícito).
3. **`TODO(contrato)` en `Account.aplicarSuspencion`.** En
   [`Account.aplicarSuspencion`](../src/main/java/com/killerprotocol/cuentas/domain/model/Account.java:80)
   hay un `TODO(contrato)` sin detalle; el método ignora silenciosamente la suspensión si la
   cuenta ya está baneada (`if (esBaneada()) return;`).
4. **Access JWT no revocable.** El logout solo revoca el refresh token; el access JWT sigue
   siendo válido hasta su expiración natural (900 s), pues el servicio no mantiene blacklist.

---
