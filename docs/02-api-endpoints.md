# Referencia de API — Microservicio Cuentas (Killer Protocol)

Este documento es la **referencia REST completa** del microservicio de cuentas de Killer
Protocol: endpoints, request/response, mecanismo de autenticación y catálogo de errores.

- **Propósito:** servir de contrato para cualquier consumidor del servicio (gateway,
  frontend, otros microservicios).
- **Base URL:** `http://localhost:8081`
- **Especificación OpenAPI viva:** el servicio publica su especificación en
  [`/swagger-ui.html`](#operaciones-auxiliares) y el documento JSON en `/v3/api-docs`
  (configurado en [`application.yml`](../src/main/resources/application.yml:45)).
- **Formato de errores:** RFC 7807 (`application/problem+json`), ver
  [Errores](#errores-rfc-7807-problemdetail).

> Todos los ejemplos de este documento usan valores ilustrativos. Los campos son
> exactamente los definidos en los DTOs del código (ver [Fuentes](#fuentes)).

---

## Tabla resumen de endpoints

| Método | Ruta | Autenticación | Descripción |
|---|---|---|---|
| `POST` | `/api/v1/auth/google` | No (pública) | Inicia sesión con el ID token de Google; crea/envía un desafío 2FA por correo. |
| `POST` | `/api/v1/auth/2fa/verify` | No (pública) | Verifica el código de 6 dígitos del desafío 2FA y emite la sesión (access JWT + refresh token). |
| `POST` | `/api/v1/auth/refresh` | No (pública, usa refresh token) | Rota el refresh token y emite un nuevo par de tokens. |
| `POST` | `/api/v1/auth/logout` | No (pública, usa refresh token) | Revoca el refresh token enviado. |
| `GET` | `/api/v1/accounts/me` | Header `X-Player-Id` | Devuelve la cuenta del jugador identificado. |
| `PATCH` | `/api/v1/accounts/me` | Header `X-Player-Id` | Actualiza el `displayName` de la cuenta. |
| `GET` | `/api/v1/accounts/public` | No (pública) | Devuelve perfiles públicos (playerId + displayName) de un CSV de UUIDs. |
| `GET` | `/.well-known/jwks.json` | No (pública) | Expone la clave pública RS256 (JWKS) para verificar los JWTs emitidos. |

Además existen operaciones auxiliares: `/actuator/health`, `/swagger-ui.html` y
`/v3/api-docs` (ver [Operaciones auxiliares](#operaciones-auxiliares)).

---

## Endpoints de autenticación

Los cuatro endpoints de [`AuthController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/AuthController.java:29)
están bajo el prefijo `/api/v1/auth` y **no requieren** el header `X-Player-Id`.

### `POST /api/v1/auth/google`

**Descripción.** Autentica al jugador a partir del ID token de Google. Valida el token
contra Google (o en modo `dev`), busca la cuenta por `googleSubject` o la auto-crea,
rechaza cuentas baneadas/suspendidas, aplica el rate-limit de desafíos (máximo 3 por
ventana de 600 s) y envía un código de 6 dígitos por correo electrónico.

**Request** ([`GoogleLoginRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/GoogleLoginRequest.java:5)):

```json
{
  "idToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6ImEtYmJjZCJ9.eyJpc3MiOiJodHRwczovL2FjY291bnRzLmdvb2dsZS5jb20iLCJhdWQiOiJrdWxsZXItYXBpIiwic3ViIjoiMTA3ODk5ODc2NTQzMiIsImVtYWlsIjoiamFkb0BnbWFpbC5jb20ifQ.SflKxwRJSM..."
}
```

| Campo | Tipo | Validación |
|---|---|---|
| `idToken` | string | `@NotBlank` — obligatorio |

**Response `200 OK`** ([`ChallengeResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/ChallengeResponse.java:3)):

```json
{
  "challengeId": "3f8b6a1e-2c4d-4e5f-9a1b-7d2e8c4a6b09",
  "channel": "EMAIL",
  "expiresInSec": 300
}
```

| Campo | Tipo | Descripción |
|---|---|---|
| `challengeId` | string (UUID) | Identificador del desafío 2FA creado. |
| `channel` | string | Canal de envío del código (constante `"EMAIL"` en `AuthenticateWithGoogleService`). |
| `expiresInSec` | int | TTL del desafío en segundos (`cuentas.auth.two-factor.ttl-sec = 300`). |

**Errores posibles:**

- `401 id-token-invalido` — el ID token de Google es inválido o está mal firmado.
- `403 cuenta-baneada` — la cuenta existe y está baneada.
- `403 cuenta-suspendida` — la cuenta está suspendida (incluye propiedad `until`).
- `429 limite-desafios` — se superó el límite de 3 desafíos por ventana de 600 s.
- `400 validacion` — `idToken` ausente o en blanco.

---

### `POST /api/v1/auth/2fa/verify`

**Descripción.** Verifica el código de 6 dígitos recibido por correo. Comprueba que el
desafío exista, no haya expirado, no esté consumido y no haya agotado sus 5 intentos.
Si el código es correcto, consume el desafío, marca la cuenta como verificada, emite el
access JWT (15 min) y un refresh token opaco rotativo (7 días), y publica el evento
`JugadorRegistradoEvent` en la primera verificación.

**Request** ([`TwoFactorVerifyRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/TwoFactorVerifyRequest.java:6)):

```json
{
  "challengeId": "3f8b6a1e-2c4d-4e5f-9a1b-7d2e8c4a6b09",
  "code": "481920"
}
```

| Campo | Tipo | Validación |
|---|---|---|
| `challengeId` | string | `@NotBlank` — obligatorio |
| `code` | string | `@NotBlank` + `@Pattern(regexp = "\\d{6}")` — exactamente 6 dígitos ("debe tener 6 dígitos") |

**Response `200 OK`** ([`SessionResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/SessionResponse.java:3)
con [`PlayerResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/PlayerResponse.java:5)):

```json
{
  "accessToken": "eyJraWQiOiJjdWVudGFzIiwiYWxnIjoiUlMyNTYifQ.eyJpc3MiOiJraWxsZXItY3VlbnRhcyIsImF1ZCI6ImtpbGxlci1hcGkiLCJzdWIiOiI5YzJkMGUxZi0...",
  "refreshToken": "8f1e2d3c4b5a69788796a5b4c3d2e1f0",
  "expiresInSec": 900,
  "player": {
    "playerId": "9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f",
    "displayName": "JugadorEjemplo",
    "roles": ["PLAYER"]
  }
}
```

| Campo | Tipo | Descripción |
|---|---|---|
| `accessToken` | string | JWT firmado RS256 (issuer `killer-cuentas`, audience `killer-api`). |
| `refreshToken` | string | Token opaco, almacenado hasheado (SHA-256), con rotación. |
| `expiresInSec` | int | Vida del access JWT (`cuentas.jwt.ttl-sec = 900`). |
| `player.playerId` | string (UUID) | Identificador de la cuenta. |
| `player.displayName` | string | Nombre visible del jugador. |
| `player.roles` | string[] | Roles ordenados por ordinal (`PLAYER`, `MODERATOR`). |

**Errores posibles:**

- `401 desafio-inutilizable` — el desafío no existe o expiró (`EXPIRADO`).
- `401 desafio-inutilizable` — el desafío ya fue consumido (`CONSUMIDO`).
- `429 desafio-agotado` — el desafío agotó los 5 intentos permitidos (`AGOTADO`).
- `404 cuenta-no-encontrada` — la cuenta asociada al desafío desapareció.
- `400 validacion` — `challengeId` ausente o `code` con formato inválido.

---

### `POST /api/v1/auth/refresh`

**Descripción.** Rota el refresh token: busca el token por su hash SHA-256, comprueba
expiración y revocación, detecta reutilización (si el token ya fue rotado, **revoca toda
la familia** como medida anti-robo), genera un nuevo refresh token dentro de la misma
familia y emite un nuevo access JWT.

**Request** ([`RefreshRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/RefreshRequest.java:5)):

```json
{
  "refreshToken": "8f1e2d3c4b5a69788796a5b4c3d2e1f0"
}
```

| Campo | Tipo | Validación |
|---|---|---|
| `refreshToken` | string | `@NotBlank` — obligatorio |

**Response `200 OK`** ([`SessionResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/SessionResponse.java:3)):

```json
{
  "accessToken": "eyJraWQiOiJjdWVudGFzIiwiYWxnIjoiUlMyNTYifQ.eyJpc3MiOiJraWxsZXItY3VlbnRhcyIsImF1ZCI6ImtpbGxlci1hcGkiLCJzdWIiOiI5YzJkMGUxZi0...",
  "refreshToken": "2a3b4c5d6e7f8091a2b3c4d5e6f70819",
  "expiresInSec": 900,
  "player": {
    "playerId": "9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f",
    "displayName": "JugadorEjemplo",
    "roles": ["PLAYER"]
  }
}
```

**Errores posibles:**

- `401 refresco-invalido` — el token no existe, está expirado o revocado.
- `401 refresco-reutilizado` — el token ya fue rotado; se revocó toda la familia.
- `404 cuenta-no-encontrada` — la cuenta del token desapareció.
- `400 validacion` — `refreshToken` ausente o en blanco.

---

### `POST /api/v1/auth/logout`

**Descripción.** Revoca el refresh token enviado, cerrando la sesión.

**Request** ([`LogoutRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/LogoutRequest.java:5)):

```json
{
  "refreshToken": "8f1e2d3c4b5a69788796a5b4c3d2e1f0"
}
```

| Campo | Tipo | Validación |
|---|---|---|
| `refreshToken` | string | `@NotBlank` — obligatorio |

**Response `204 No Content`** — sin cuerpo.

**Errores posibles:**

- `400 validacion` — `refreshToken` ausente o en blanco.

---

## Endpoints de cuentas

Los endpoints de [`AccountController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/AccountController.java:30)
están bajo el prefijo `/api/v1/accounts`. Los dos `/me` requieren el header `X-Player-Id`
(ver [Autenticación y autorización](#autenticación-y-autorización)).

### `GET /api/v1/accounts/me`

**Descripción.** Devuelve la cuenta del jugador identificado por el header `X-Player-Id`.
Si la cuenta no existe, responde `404`.

**Request:** sin cuerpo. Headers:

```http
GET /api/v1/accounts/me HTTP/1.1
Host: localhost:8081
X-Player-Id: 9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f
```

**Response `200 OK`** ([`CuentaResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/CuentaResponse.java:10)):

```json
{
  "playerId": "9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f",
  "email": "juego@example.com",
  "displayName": "JugadorEjemplo",
  "roles": ["PLAYER"],
  "status": "ACTIVE",
  "createdAt": "2026-12-07T18:30:00Z"
}
```

| Campo | Tipo | Descripción |
|---|---|---|
| `playerId` | string (UUID) | Identificador de la cuenta. |
| `email` | string | Correo asociado (proveniente de Google). |
| `displayName` | string | Nombre visible (3–20 caracteres). |
| `roles` | string[] | Roles ordenados por ordinal. |
| `status` | string | Estado de la cuenta: `ACTIVE`, `SUSPENDED`, `BANNED` ([`AccountStatus`](../src/main/java/com/killerprotocol/cuentas/domain/model/AccountStatus.java:3)). |
| `createdAt` | string (ISO-8601) | Fecha de creación de la cuenta. |

**Errores posibles:**

- `401 jugador-no-identificado` — falta el header `X-Player-Id` o no es un UUID válido.
- `404 cuenta-no-encontrada` — no existe cuenta con ese `playerId`.

---

### `PATCH /api/v1/accounts/me`

**Descripción.** Actualiza el `displayName` de la cuenta propia.

**Request** ([`UpdateProfileRequest`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/UpdateProfileRequest.java:6)):

```json
{
  "displayName": "JugadorNuevo"
}
```

| Campo | Tipo | Validación |
|---|---|---|
| `displayName` | string | `@NotBlank` ("displayName no puede estar vacío") + `@Pattern(regexp = ".{3,20}")` ("displayName debe tener entre 3 y 20 caracteres") |

Headers:

```http
PATCH /api/v1/accounts/me HTTP/1.1
Host: localhost:8081
Content-Type: application/json
X-Player-Id: 9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f

{ "displayName": "JugadorNuevo" }
```

**Response `200 OK`** ([`CuentaResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/CuentaResponse.java:10)):

```json
{
  "playerId": "9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f",
  "email": "juego@example.com",
  "displayName": "JugadorNuevo",
  "roles": ["PLAYER"],
  "status": "ACTIVE",
  "createdAt": "2026-12-07T18:30:00Z"
}
```

**Errores posibles:**

- `401 jugador-no-identificado` — falta el header `X-Player-Id` o no es un UUID válido.
- `404 cuenta-no-encontrada` — no existe cuenta con ese `playerId`.
- `400 validacion` — `displayName` vacío o fuera del rango 3–20 caracteres (lista `errors`).

---

### `GET /api/v1/accounts/public`

**Descripción.** Devuelve los perfiles públicos (solo `playerId` y `displayName`) de las
cuentas solicitadas. Recibe el parámetro de consulta `ids` como **CSV de UUIDs**. Los IDs
se parsean en un `LinkedHashSet` (se descartan vacíos y duplicados); si la lista queda
vacía o hay un UUID inválido se responde `400`.

**Request:**

```http
GET /api/v1/accounts/public?ids=9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f,1b2c3d4e-5f60-7a8b-9c0d-1e2f3a4b5c6d HTTP/1.1
Host: localhost:8081
```

| Parámetro | Tipo | Descripción |
|---|---|---|
| `ids` | string | CSV de UUIDs (obligatorio, no vacío). Ej.: `uuid1,uuid2,uuid3`. |

**Response `200 OK`** (lista de [`PerfilPublicoResponse`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/dto/PerfilPublicoResponse.java:5)):

```json
[
  {
    "playerId": "9c2d0e1f-5a4b-3c2d-1e0f-9a8b7c6d5e4f",
    "displayName": "JugadorEjemplo"
  },
  {
    "playerId": "1b2c3d4e-5f60-7a8b-9c0d-1e2f3a4b5c6d",
    "displayName": "OtroJugador"
  }
]
```

**Errores posibles:**

- `400 validacion` — `ids` vacío o contiene un UUID inválido (`IllegalArgumentException`,
  mapeado al mismo código `validacion`).

---

## Autenticación y autorización

### El header `X-Player-Id`

El microservicio **NO valida el JWT directamente**. La verificación del `Authorization:
Bearer <jwt>` se delega a un **gateway** (fuera de este servicio). El gateway valida la
firma RS256 del token contra la clave pública publicada en `/.well-known/jwks.json` y,
si es válido, **inyecta el header `X-Player-Id`** con el `sub` del JWT (el UUID de la
cuenta) antes de reenviar la petición al servicio.

El consumo de ese header se hace en
[`HeaderJugadorResolver`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/HeaderJugadorResolver.java:10):

- Lee el **primer** valor del header `X-Player-Id` (`HEADER = "X-Player-Id"`).
- Si falta, está en blanco o no es un UUID válido, lanza
  [`JugadorNoIdentificadoException`](../src/main/java/com/killerprotocol/cuentas/domain/exception/JugadorNoIdentificadoException.java:3)
  ("falta el header X-Player-Id"), que `ApiExceptionHandler` traduce a
  **`401 jugador-no-identificado`**.
- `GET /api/v1/accounts/public` es el único endpoint de cuentas que **no** resuelve el
  jugador: es público y no necesita identidad.

> ⚠️ **Nota de seguridad:** el servicio confía ciegamente en el header. Si se expone
> directamente (sin gateway), cualquier cliente podría falsificar `X-Player-Id`. El
> despliegue debe garantizar que solo el gateway pueda alcanzar al servicio o que el
> gateway sobreescriba este header en cada petición.

### Ciclo de vida de la sesión

| Token | Vida | Almacenamiento | Renovación |
|---|---|---|---|
| Access JWT | 15 min (`cuentas.jwt.ttl-sec = 900`) | Cliente (header `Authorization`) | No se renueva; se re-emite en `/auth/refresh`. |
| Refresh token | 7 días (`cuentas.auth.refresh.ttl-days = 7`) | Servidor, **hasheado SHA-256** | **Rotativo**: cada `/auth/refresh` invalida el anterior y emite uno nuevo dentro de la misma *familia*. |

**Anti-robo por familias:** si un refresh token **ya rotado** se reutiliza, el servicio
deduce robo y **revoca TODA la familia** (todos los refresh tokens derivados de la misma
origen), obligando a un nuevo login. El error resultante es `401 refresco-reutilizado`.

Además, las sanciones (`SUSPENSION`/`BAN`) aplicadas vía RabbitMQ revocan los refresh
tokens del jugador, cerrando todas sus sesiones.

---

## Errores (RFC 7807 ProblemDetail)

Todas las respuestas de error siguen RFC 7807 (`application/problem+json`) y son
generadas por [`ApiExceptionHandler`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/ApiExceptionHandler.java:29).

**Estructura general:**

```json
{
  "type": "https://killerprotocol.dev/problems/cuenta-baneada",
  "title": "Cuenta baneada",
  "status": 403,
  "detail": "la cuenta está baneada",
  "instance": "/api/v1/auth/google",
  "traceId": "abc-123"
}
```

| Propiedad | Descripción |
|---|---|
| `type` | URI del catálogo: `https://killerprotocol.dev/problems/{codigo}`. |
| `title` | Título corto legible. |
| `status` | Código HTTP. |
| `detail` | Mensaje específico (proveniente de la excepción). |
| `instance` | URI de la petición que falló. |
| `traceId` | (Opcional) Se propaga desde el header de entrada `X-Request-Id` si está presente y no está en blanco. |

### Catálogo completo

| `type` (código) | HTTP | `title` | Cuándo ocurre |
|---|---|---|---|
| `id-token-invalido` | `401` | ID token inválido | El ID token de Google no pasó la verificación (firma/audiencia/emisión) en `POST /auth/google`. |
| `cuenta-baneada` | `403` | Cuenta baneada | La cuenta está en estado `BANNED` al intentar `POST /auth/google`. |
| `cuenta-suspendida` | `403` | Cuenta suspendida | La cuenta está en estado `SUSPENDED` al intentar `POST /auth/google`. **Propiedad extra: `until`** (ISO-8601, fin de la suspensión). |
| `desafio-agotado` | `429` | Demasiados intentos | El desafío 2FA agotó sus 5 intentos (`Motivo.AGOTADO`) en `POST /auth/2fa/verify`. |
| `desafio-inutilizable` | `401` | Desafío no disponible | El desafío no existe, expiró (`EXPIRADO`) o ya fue consumido (`CONSUMIDO`). |
| `limite-desafios` | `429` | Límite de desafíos excedido | Se superaron 3 desafíos por ventana de 600 s para ese correo en `POST /auth/google`. |
| `refresco-invalido` | `401` | Refresh token inválido | El refresh token no existe, está expirado o revocado en `POST /auth/refresh`. |
| `refresco-reutilizado` | `401` | Refresh token reutilizado | El refresh token ya fue rotado; se revocó toda la familia (anti-robo). |
| `cuenta-no-encontrada` | `404` | Cuenta no encontrada | No existe cuenta con el `playerId`/`accountId` solicitado. |
| `jugador-no-identificado` | `401` | Jugador no identificado | Falta el header `X-Player-Id` o no es un UUID válido (`HeaderJugadorResolver`). |
| `validacion` | `400` | Datos de entrada inválidos | Falla la validación de Bean Validation (`@Valid`) o un `IllegalArgumentException`. **Propiedad extra: `errors`**, lista de objetos `{ "field": "...", "message": "..." }`. |
| `metodo-no-soportado` | `405` | Método no soportado | El método HTTP no está permitido en la ruta. |
| `no-encontrado` | `404` | Ruta no encontrada | La ruta solicitada no existe en el servicio. |

**Ejemplo con propiedad `errors` (validación):**

```json
{
  "type": "https://killerprotocol.dev/problems/validacion",
  "title": "Datos de entrada inválidos",
  "status": 400,
  "detail": "Revisa los campos marcados",
  "instance": "/api/v1/auth/2fa/verify",
  "errors": [
    {
      "field": "code",
      "message": "debe tener 6 dígitos"
    }
  ]
}
```

**Ejemplo con propiedad `until` (suspensión):**

```json
{
  "type": "https://killerprotocol.dev/problems/cuenta-suspendida",
  "title": "Cuenta suspendida",
  "status": 403,
  "detail": "la cuenta está suspendida hasta 2026-12-14T18:30:00Z",
  "instance": "/api/v1/auth/google",
  "until": "2026-12-14T18:30:00Z"
}
```

---

## Operaciones auxiliares

| Operación | Ruta | Descripción |
|---|---|---|
| Health check | `GET /actuator/health` | Estado del servicio. El único endpoint expuesto (`management.endpoints.web.exposure.include: health`) y sin detalles (`show-details: never`). |
| Swagger UI | `GET /swagger-ui.html` | Interfaz visual de la especificación OpenAPI (springdoc). |
| OpenAPI JSON | `GET /v3/api-docs` | Especificación OpenAPI en JSON. |
| JWKS | `GET /.well-known/jwks.json` | Clave pública RS256 en formato JWKS ([`JwksController`](../src/main/java/com/killerprotocol/cuentas/adapter/in/web/JwksController.java:18)), usada por el gateway/otros servicios para verificar los access JWTs emitidos por este microservicio. |

**Ejemplo de `GET /actuator/health`:**

```http
GET /actuator/health HTTP/1.1
Host: localhost:8081
```

```json
{
  "status": "UP"
}
```

**Ejemplo de `GET /.well-known/jwks.json`:**

```json
{
  "keys": [
    {
      "kty": "RSA",
      "use": "sig",
      "alg": "RS256",
      "kid": "cuentas",
      "n": "0vx7agoebGcQSuuPiLJXZptN9nndrQmbXEps2aiA...",
      "e": "AQAB"
    }
  ]
}
```

---
