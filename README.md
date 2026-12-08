# Accounts-microservice

Servicio de **registro, autenticación y sanciones** de *Killer Protocol*. Autentica jugadores con
**Google + 2FA por correo**, emite **JWT (RS256)** con **refresh tokens rotativos** y aplica
**sanciones** de Moderación vía **RabbitMQ**.

Puerto: **8081** · BD: `cuentas` (PostgreSQL 16) · Paquete base: `com.killerprotocol.cuentas`

---

## Requisitos previos

- **Docker + Docker Compose** — para levantar la pila local completa (API, PostgreSQL, RabbitMQ, MailHog).
- **Java 21** — solo para desarrollo/ejecución sin Docker (perfil `dev` con el Maven Wrapper incluido).

---

## Arquitectura

```mermaid
graph TD
    C[Cliente / Frontend] -->|REST 8081| A[API Cuentas - Spring Boot]
    A --> P[(PostgreSQL 16)]
    A --> R[RabbitMQ - sanciones y eventos]
    A --> S[SMTP - códigos 2FA]
    A --> G[Google Identity - verificación idToken]
```

Más detalle: [docs/01-arquitectura.md](docs/01-arquitectura.md) — arquitectura hexagonal, capas y reglas de dependencia.

---

## Despliegue rápido con Docker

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

### Puertos

| Servicio | Puerto | Descripción |
|---|---|---|
| **API Cuentas** | `8081` | Endpoints REST (`/api/v1/*`, `/.well-known/jwks.json`, `/actuator/health`) |
| **RabbitMQ UI** | `15672` | Panel de administración del broker |
| **MailHog UI** | `8025` | Interfaz web para ver correos (códigos 2FA) |
| **PostgreSQL** | `5432` | Base de datos (no expuesto al host por defecto) |

---

## Autenticación en resumen

1. **`POST /api/v1/auth/google`** con el `idToken` de Google → el servicio lo verifica, crea la cuenta si es nueva y envía un código de 6 dígitos por correo; devuelve el `challengeId`.
2. **`POST /api/v1/auth/2fa/verify`** con el `challengeId` y el código del correo → devuelve `accessToken` (JWT RS256, 15 min) + `refreshToken` (opaco, 7 días, rotativo).
3. Usa el token en las rutas protegidas con el header `Authorization: Bearer <accessToken>`.

- Diagramas de secuencia de los flujos: [docs/03-flujos.md](docs/03-flujos.md)
- Referencia completa de endpoints, DTOs y errores (RFC 7807): [docs/02-api-endpoints.md](docs/02-api-endpoints.md)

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

También puedes ejecutar la app sin Docker con el perfil `dev` (H2 en memoria): `./mvnw spring-boot:run` con `SPRING_PROFILES_ACTIVE=dev`.

---

## Documentación

| Documento | Descripción |
|---|---|
| [docs/01-arquitectura.md](docs/01-arquitectura.md) | Arquitectura hexagonal, capas y reglas de dependencia |
| [docs/02-api-endpoints.md](docs/02-api-endpoints.md) | Referencia REST completa (endpoints, DTOs, errores RFC 7807) |
| [docs/03-flujos.md](docs/03-flujos.md) | Diagramas de secuencia de los flujos de negocio |
| [docs/04-eventos-mensajeria.md](docs/04-eventos-mensajeria.md) | Contratos RabbitMQ (eventos publicados/consumidos) |
| [docs/05-modelo-de-datos.md](docs/05-modelo-de-datos.md) | Esquema PostgreSQL y migraciones Flyway |
| [docs/06-configuracion.md](docs/06-configuracion.md) | Propiedades, perfiles y variables de entorno |
| [docs/07-desarrollo-y-testing.md](docs/07-desarrollo-y-testing.md) | Guía de contribución y estrategia de pruebas |
| [docs/08-deployment-y-release.md](docs/08-deployment-y-release.md) | CI/CD, imágenes Docker y proceso de release |

---

## Enlaces útiles

- **Swagger UI**: `http://localhost:8081/swagger-ui.html`
- **Salud del servicio**: `http://localhost:8081/actuator/health`
- **JWKS (clave pública RS256)**: `http://localhost:8081/.well-known/jwks.json`
- **RabbitMQ UI**: `http://localhost:15672` (`guest`/`guest`)
- **MailHog UI**: `http://localhost:8025`
