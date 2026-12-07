# Accounts-microservice

Servicio de **registro, autenticación y sanciones** de *Killer Protocol*.
Autentica jugadores con **Google + código de un solo uso por correo (2FA)**, emite **JWT (RS256)**,
rota **refresh tokens** y aplica **sanciones** desde Moderación.

Puerto: **8081** · BD: `cuentas` (PostgreSQL 16) · Paquete base: `com.killerprotocol.cuentas`

---

## Despliegue con Docker

El [`docker-compose.yml`](docker-compose.yml) levanta la pila completa:

- **PostgreSQL 16** — base de datos `cuentas`
- **RabbitMQ 3** — broker de eventos (UI en `http://localhost:15672`, usuario/contraseña: `guest`/`guest`)
- **MailHog** — SMTP para códigos 2FA (UI en `http://localhost:8025`)
- **cuentas** — el microservicio (API en `http://localhost:8081`)

### Variables de estado

Las variables se pasan mediante el archivo [`env.properties`](env.properties.example) en la raíz del repo
(el propio `env.properties` **no se sube a Git**). Copia la plantilla y ajusta los valores:

```bash
cp env.properties.example env.properties
# Edita: DB_PASSWORD, GOOGLE_CLIENT_ID, BOOTSTRAP_MODERATOR_EMAIL, etc.
```

Variables clave:

| Variable | Descripción |
|---|---|
| `DB_PASSWORD` | Contraseña de PostgreSQL |
| `GOOGLE_CLIENT_ID` | ID del cliente OAuth de Google (formato: `xxx.apps.googleusercontent.com`) |
| `CUENTAS_AUTH_GOOGLE_MODE` | `real` (producción) o `dev` (pruebas sin Google) |
| `BOOTSTRAP_MODERATOR_EMAIL` | Correo que recibe el rol `MODERATOR` |

### Levantar la pila

```bash
docker compose up -d --build
docker compose ps          # espera a que "cuentas" quede healthy
```

### Detener la pila

```bash
docker compose down        # conserva volúmenes (datos y clave JWT)
docker compose down -v     # Borra también los volúmenes
```

---

## Puertos

| Servicio | Puerto | Descripción |
|---|---|---|
| **API Cuentas** | `8081` | Endpoints REST (`/api/v1/*`, `/.well-known/jwks.json`, `/actuator/health`) |
| **RabbitMQ UI** | `15672` | Panel de administración del broker |
| **MailHog UI** | `8025` | Interfaz web para ver correos (códigos 2FA) |
| **PostgreSQL** | `5432` | Base de datos (no expuesto al host por defecto) |

---

## Flujo básico de login

El servicio implementa autenticación en **3 pasos**:

### 1. Autenticación con Google

El frontend obtiene un **ID token** de Google (usando Google Identity Services) y lo envía al backend:

```http
POST /api/v1/auth/google
Content-Type: application/json

{
  "idToken": "<id-token-de-google>"
}
```

**Respuesta (200):**
```json
{
  "challengeId": "uuid-del-challenge",
  "channel": "EMAIL",
  "expiresInSec": 300
}
```

El backend verifica el ID token contra Google, crea la cuenta si es nueva y envía un **código de 6 dígitos** por correo.

### 2. Verificación 2FA

El usuario recibe el código por correo (en MailHog: `http://localhost:8025`) y lo envía junto con el `challengeId`:

```http
POST /api/v1/auth/2fa/verify
Content-Type: application/json

{
  "challengeId": "uuid-del-challenge",
  "code": "123456"
}
```

**Respuesta (200):**
```json
{
  "accessToken": "eyJhbG...",
  "refreshToken": "abc123...",
  "expiresInSec": 900,
  "player": {
    "playerId": "uuid-del-jugador",
    "displayName": "Nombre del usuario",
    "roles": ["PLAYER"]
  }
}
```

Guarda el `accessToken` (JWT de 15 min) y el `refreshToken` (opaco, 7 días, rotativo).

### 3. Usar el accessToken

Incluye el `accessToken` en el header `Authorization` de las peticiones protegidas:

```http
GET /api/v1/accounts/me
Authorization: Bearer eyJhbG...
```

---

## Modo de desarrollo (`dev`)

Para probar sin configurar Google, cambia el modo a `dev` en [`env.properties`](env.properties.example):

```properties
CUENTAS_AUTH_GOOGLE_MODE=dev
```

En este modo, el endpoint `/api/v1/auth/google` acepta `idToken` con formato `dev:<email>`:

```bash
curl -X POST http://localhost:8081/api/v1/auth/google \
  -H "Content-Type: application/json" \
  -d '{"idToken": "dev:test@example.com"}'
```

Luego reinicia el contenedor:

```bash
docker compose restart cuentas
```

---

## Documentación adicional

- **API OpenAPI/Swagger**: `http://localhost:8081/swagger-ui.html`
- **Salud del servicio**: `http://localhost:8081/actuator/health`
- **JWKS (clave pública JWT)**: `http://localhost:8081/.well-known/jwks.json`

Para más detalles sobre endpoints, arquitectura hexagonal y configuración avanzada, consulta el código fuente en [`src/main/java`](src/main/java) y [`src/main/resources`](src/main/resources).
