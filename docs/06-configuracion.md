# Configuración, perfiles y variables de entorno — Microservicio Cuentas (Killer Protocol)

## Propósito

Este documento describe **toda la configuración** del microservicio Cuentas: las propiedades
tipadas `cuentas.*`, los perfiles de Spring Boot (`dev` y `compose`), las variables de entorno
del contenedor Docker y la mecánica del script [`docker-entrypoint.sh`](../docker-entrypoint.sh)
que parsea el archivo de variables de estado.

**Estrategia de configuración en 3 niveles:**

| Nivel | Mecanismo | Alcance |
|---|---|---|
| 1. Propiedades tipadas | [`CuentasProperties`](../src/main/java/com/killerprotocol/cuentas/config/CuentasProperties.java) (`@ConfigurationProperties(prefix = "cuentas")`) | Valores por defecto y validación fuertemente tipada del dominio. |
| 2. Archivos de perfil | `application.yml` + `application-{perfil}.yml` | Separación entre desarrollo (`dev`) y despliegue (`compose`). |
| 3. Variables de entorno | `env.properties` (parseado por `docker-entrypoint.sh`) o `environment:` / `-e` del compose | Valores por despliegue, secretos y rutas del contenedor. |

**Puntos clave:**

- El puerto de la API es **8081** (`server.port` en [`application.yml`](../src/main/resources/application.yml)).
- `CuentasProperties` se activa con `@ConfigurationPropertiesScan` en [`CuentasApplication`](../src/main/java/com/killerprotocol/cuentas/CuentasApplication.java).
- Las propiedades se propagan al dominio a través del registro [`ReglasAuth`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java) (ver §4.2).
- El perfil por defecto del contenedor es `compose`; sin perfil activo, Spring usa solo `application.yml`.

---

## 1. Propiedades de la aplicación (`cuentas.*`)

Estructura declarada en [`CuentasProperties`](../src/main/java/com/killerprotocol/cuentas/config/CuentasProperties.java):

```java
@ConfigurationProperties(prefix = "cuentas")
public record CuentasProperties(Auth auth, Jwt jwt, Bootstrap bootstrap, Messaging messaging) { ... }
```

### 1.1 Tabla completa de propiedades

| Propiedad | Valor por defecto | Definida en | Se sobreescribe con | Descripción |
|---|---|---|---|---|
| `cuentas.auth.google.mode` | `real` | `application.yml` (línea 54) | `CUENTAS_AUTH_GOOGLE_MODE` (solo perfil `compose`, línea 19) / `dev` en `application-dev.yml` | Modo del verificador de identidad: `real` usa [`GoogleIdentityVerifierAdapter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/GoogleIdentityVerifierAdapter.java); `dev` usa [`DevIdentityVerifier`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/DevIdentityVerifier.java) (tokens `dev:<email>`). |
| `cuentas.auth.google.client-id` | vacío (`${GOOGLE_CLIENT_ID:}`) | `application.yml` (línea 55) | `GOOGLE_CLIENT_ID` (perfiles `compose` y `dev`) | Client ID de Google OAuth. **Obligatorio en modo `real`** ([`GoogleIdentityVerifierAdapter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/GoogleIdentityVerifierAdapter.java:23) lanza `IllegalArgumentException` si está vacío). |
| `cuentas.auth.two-factor.ttl-sec` | `300` | `application.yml` (línea 57) | Propiedad de Spring (`--cuentas.auth.two-factor.ttl-sec=`) | Segundos de validez de un desafío 2FA (5 minutos). |
| `cuentas.auth.two-factor.max-attempts` | `5` | `application.yml` (línea 58) | Propiedad de Spring | Intentos máximos de verificación del código 2FA. ⚠️ El límite efectivo en el dominio es la constante [`TwoFactorChallenge.MAX_INTENTOS = 5`](../src/main/java/com/killerprotocol/cuentas/domain/model/TwoFactorChallenge.java:16); esta propiedad **no** se propaga a [`ReglasAuth`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java). |
| `cuentas.auth.two-factor.max-challenges-per-window` | `3` | `application.yml` (línea 59) | Propiedad de Spring | Rate-limit: máximo de desafíos 2FA por ventana temporal por correo. |
| `cuentas.auth.two-factor.window-sec` | `600` | `application.yml` (línea 60) | Propiedad de Spring | Ventana del rate-limit anterior (10 minutos). |
| `cuentas.auth.refresh.ttl-days` | `7` | `application.yml` (línea 62) | Propiedad de Spring | Días de validez del refresh token opaco (rotativo). |
| `cuentas.jwt.key-path` | `/keys/private.pem` | `application.yml` (línea 64) | `${JWT_KEY_PATH}` en `application-compose.yml` (línea 22) / `${java.io.tmpdir}/cuentas-keys/private.pem` en `application-dev.yml` | Ruta del archivo PEM con la clave RSA (privada + pública) usada para firmar los JWT. |
| `cuentas.jwt.issuer` | `killer-cuentas` | `application.yml` (línea 65) | Propiedad de Spring | Claim `iss` de los access tokens. |
| `cuentas.jwt.audience` | `killer-api` | `application.yml` (línea 66) | Propiedad de Spring | Claim `aud` de los access tokens. |
| `cuentas.jwt.ttl-sec` | `900` | `application.yml` (línea 67) | Propiedad de Spring | Segundos de validez del access JWT (15 minutos). |
| `cuentas.bootstrap.moderator-email` | `""` (vacío) | `application.yml` (línea 69) | `${BOOTSTRAP_MODERATOR_EMAIL}` (solo perfil `compose`, línea 24) | Correo que recibe el rol `MODERATOR` en su primer login (ver §6). |
| `cuentas.messaging.enabled` | `true` (`${CUENTAS_MESSAGING_ENABLED:true}`) | `application.yml` (línea 71) | `CUENTAS_MESSAGING_ENABLED` | Si `false`, se deshabilita RabbitMQ y se activa [`LocalMessagingConfig`](../src/main/java/com/killerprotocol/cuentas/config/LocalMessagingConfig.java) (publisher que solo loguea, sin consumidor de sanciones). |

> **Cómo sobreescribir:** cualquier propiedad puede fijarse con la sintaxis nativa de Spring Boot:
> variable de entorno (`CUENTAS_AUTH_GOOGLE_MODE` → `cuentas.auth.google.mode`), flag de JVM
> (`-Dcuentas.jwt.ttl-sec=1800`) o argumento (`--cuentas.auth.two-factor.ttl-sec=600`).
> El perfil activo (`application-{perfil}.yml`) tiene prioridad sobre `application.yml`.

### 1.2 Propiedades de infraestructura usadas

| Propiedad | Valor por defecto | Definida en | Descripción |
|---|---|---|---|
| `server.port` | `8081` | `application.yml` | Puerto HTTP de la API. |
| `spring.application.name` | `cuentas-service` | `application.yml` | Nombre de la aplicación. |
| `spring.jpa.hibernate.ddl-auto` | `none` | `application.yml` | El esquema lo gobierna Flyway, no Hibernate. |
| `spring.flyway.enabled` | `true` | `application.yml` | Migraciones automáticas (`V1__init.sql`). |
| `spring.mail.host` / `spring.mail.port` | `localhost` / `1025` | `application.yml` (líneas 13–14) | SMTP; en `compose` pasa a `${MAIL_HOST:mailhog}` / `${MAIL_PORT:1025}`. |
| `spring.rabbitmq.host` | `localhost` | `application.yml` (línea 22) | En `compose`: `${RABBITMQ_HOST:rabbitmq}`. |
| `spring.rabbitmq.port` | `5672` | `application.yml` (línea 23) | En `compose`: `${RABBITMQ_PORT:5672}`. |
| `spring.rabbitmq.username` / `password` | `guest` / `guest` | `application.yml` (líneas 24–25) | En `compose`: `${RABBITMQ_USER:guest}` / `${RABBITMQ_PASSWORD:guest}`. |
| `spring.rabbitmq.listener.simple.retry.*` | enabled, `max-attempts: 3`, `initial-interval: 1000`, `max-interval: 10000`, `multiplier: 2.0` | `application.yml` (líneas 26–33) | Política de reintento del consumidor `sancion.aplicada`. |
| `spring.rabbitmq.listener.simple.default-requeue-rejected` | `false` | `application.yml` (línea 34) | Los mensajes rechazados van a la DLQ, no se reencolan. |
| `spring.datasource.*` | — | solo `application-dev.yml` / `application-compose.yml` | `application.yml` **no** define datasource; es obligatorio activar un perfil. |
| `management.endpoints.web.exposure.include` | `health` | `application.yml` (línea 40) | Solo se expone `/actuator/health`. |
| `springdoc.api-docs.path` / `springdoc.swagger-ui.path` | `/v3/api-docs` / `/swagger-ui.html` | `application.yml` (líneas 47–49) | Especificación OpenAPI y UI. |

---

## 2. Variables de entorno del contenedor

Todas las variables del despliegue Docker (perfil `compose`) documentadas en
[`env.properties.example`](../env.properties.example):

| Variable | Propósito | Valor por defecto | Consumida por |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | Perfil de Spring Boot a activar. | `compose` (plantilla) — el entrypoint la fija a `compose` si no está definida | `docker-entrypoint.sh` / Spring |
| `DB_URL` | JDBC de PostgreSQL. | `jdbc:postgresql://postgres:5432/cuentas` | `spring.datasource.url` en `application-compose.yml` |
| `DB_USER` | Usuario de la BD. | `cuentas` | `spring.datasource.username` |
| `DB_PASSWORD` | Contraseña de la BD. | `cuentas_pw` | `spring.datasource.password` |
| `RABBITMQ_HOST` | Host del broker AMQP. | `rabbitmq` | `spring.rabbitmq.host` |
| `RABBITMQ_PORT` | Puerto del broker AMQP. | `5672` | `spring.rabbitmq.port` |
| `RABBITMQ_USER` | Usuario del broker. | `guest` | `spring.rabbitmq.username` |
| `RABBITMQ_PASSWORD` | Contraseña del broker. | `guest` | `spring.rabbitmq.password` |
| `MAIL_HOST` | Host SMTP. | `mailhog` | `spring.mail.host` |
| `MAIL_PORT` | Puerto SMTP. | `1025` | `spring.mail.port` |
| `CUENTAS_MESSAGING_ENABLED` | `false` desactiva RabbitMQ (modo "sin broker"). | `true` | `cuentas.messaging.enabled` |
| `CUENTAS_AUTH_GOOGLE_MODE` | `real` o `dev`. | `real` (plantilla pone `dev` para desarrollo local) | `cuentas.auth.google.mode` |
| `GOOGLE_CLIENT_ID` | Client ID de Google OAuth (obligatorio en modo `real`). | vacío | `cuentas.auth.google.client-id` |
| `JWT_KEY_PATH` | Ruta del PEM de la clave RSA. | `/keys/private.pem` | `cuentas.jwt.key-path` |
| `BOOTSTRAP_MODERATOR_EMAIL` | Correo que recibe el rol `MODERATOR`. | vacío | `cuentas.bootstrap.moderator-email` |
| `CUENTAS_ENV_FILE` | Ruta del archivo de variables de estado dentro del contenedor. | `/app/env.properties` | `docker-entrypoint.sh` (no es propiedad Spring) |
| `CUENTAS_IMAGE` | Nombre de la imagen del contenedor `cuentas`. | `cuentas-local` | [`docker-compose.yml`](../docker-compose.yml:45) |
| `CUENTAS_VERSION` | Versión/tag de la imagen. | derivada de `IMAGE_TAG`, o `0.0.1` | [`docker-compose.yml`](../docker-compose.yml:45) |
| `IMAGE_TAG` | Tag alternativo de la imagen (usado en despliegues de plataforma). | `0.0.1` | [`docker-compose.yml`](../docker-compose.yml:45) |

> **Nota:** `env.properties` está en [`.gitignore`](../.gitignore:12) — **no se versiona**.
> En [`docker-compose.yml`](../docker-compose.yml:56) se monta como `./env.properties:/app/env.properties:ro`
> (solo lectura). Si el archivo no existe, el contenedor usa las variables del bloque `environment:`.
>
> `CUENTAS_IMAGE`, `CUENTAS_VERSION` e `IMAGE_TAG` aparecen comentados al final de
> [`env.properties.example`](../env.properties.example:51); se usan en la interpolación de la imagen
> del servicio `cuentas` (`${CUENTAS_IMAGE:-cuentas-local:${CUENTAS_VERSION:-${IMAGE_TAG:-0.0.1}}}`).

---

## 3. Mecánica de `docker-entrypoint.sh`

El script [`docker-entrypoint.sh`](../docker-entrypoint.sh) es el `ENTRYPOINT` de la imagen
([`Dockerfile`](../Dockerfile:32)); el `CMD` es `["java", "-jar", "/app/app.jar"]`.

### 3.1 Flujo paso a paso

```
1. ENV_FILE="${CUENTAS_ENV_FILE:-/app/env.properties}"
      → Determina la ruta del archivo de variables de estado.
      → Por defecto /app/env.properties; configurable con CUENTAS_ENV_FILE.

2. Si el archivo EXISTE ([ -f "$ENV_FILE" ]):
      → Lee línea por línea (bucle while IFS= read -r, con || [ -n "$line" ] para
        soportar archivos que no terminan en salto de línea).
      → Elimina el \r de cada línea (tr -d '\r') para tolerar archivos con CRLF.
      → Descarta líneas vacías y comentarios (#...).
      → Extrae key=${line%%=*} y value=${line#*=}.
      → Si la línea no contiene '=', se ignora (key == line).
      → Exporta cada par como variable de entorno: export "$key=$value".
      → Imprime: "cuentas: variables de estado leidas de $ENV_FILE".

3. Si el archivo NO existe:
      → Imprime: "cuentas: sin archivo $ENV_FILE; usando el entorno del contenedor".
      → No exporta nada: se usan las variables del entorno del contenedor
        (environment: / -e del compose).

4. Si SPRING_PROFILES_ACTIVE está vacía ([ -z "$SPRING_PROFILES_ACTIVE" ]):
      → export SPRING_PROFILES_ACTIVE=compose.
      → Imprime: "cuentas: SPRING_PROFILES_ACTIVE no fijado; asumiendo 'compose'".

5. exec "$@"
      → Reemplaza el proceso shell por la JVM (java -jar /app/app.jar),
        que hereda todas las variables exportadas.
```

### 3.2 Reglas del parseo

| Caso | Comportamiento |
|---|---|
| Línea vacía | Se descarta. |
| Línea que empieza por `#` | Se descarta (comentario). |
| Línea sin `=` | Se descarta (no es un par clave=valor). |
| `KEY=value` | Se exporta `KEY=value` (el valor se toma íntegro tras el primer `=`). |
| Archivo ausente | Fallback a las variables de entorno del contenedor. |
| `SPRING_PROFILES_ACTIVE` no definida | Se fija a `compose`. |

### 3.3 Ejemplo de `env.properties`

```properties
SPRING_PROFILES_ACTIVE=compose
DB_URL=jdbc:postgresql://postgres:5432/cuentas
DB_USER=cuentas
DB_PASSWORD=cuentas_pw
CUENTAS_MESSAGING_ENABLED=true
RABBITMQ_HOST=rabbitmq
MAIL_HOST=mailhog
CUENTAS_AUTH_GOOGLE_MODE=dev
JWT_KEY_PATH=/keys/private.pem
BOOTSTRAP_MODERATOR_EMAIL=
```

---

## 4. Perfiles de Spring

### 4.1 Matriz comparativa

| Aspecto | `dev` ([`application-dev.yml`](../src/main/resources/application-dev.yml)) | `compose` ([`application-compose.yml`](../src/main/resources/application-compose.yml)) |
|---|---|---|
| Base de datos | H2 en memoria: `jdbc:h2:mem:cuentas;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | PostgreSQL 16: `${DB_URL:jdbc:postgresql://postgres:5432/cuentas}` (`DB_USER`/`DB_PASSWORD`) |
| Consola H2 | Habilitada (`spring.h2.console.enabled=true`) | No aplica |
| Mensajería RabbitMQ | **No requerida** (el perfil no la define; si `cuentas.messaging.enabled=true` se intentaría conectar a `localhost:5672`) | `${RABBITMQ_HOST:rabbitmq}:${RABBITMQ_PORT:5672}` con `${RABBITMQ_USER:guest}` |
| SMTP | `localhost:1025` | `${MAIL_HOST:mailhog}:${MAIL_PORT:1025}` |
| Health checks | `management.health.rabbit.enabled: false` y `management.health.mail.enabled: false` | Habilitados por defecto |
| Google | `mode: dev` ([`DevIdentityVerifier`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/DevIdentityVerifier.java)) | `mode: ${CUENTAS_AUTH_GOOGLE_MODE:real}` ([`GoogleIdentityVerifierAdapter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/identity/GoogleIdentityVerifierAdapter.java)) |
| Clave JWT | `${java.io.tmpdir}/cuentas-keys/private.pem` (efímera) | `${JWT_KEY_PATH:/keys/private.pem}` (volumen persistente `cuentas-keys`) |
| Bootstrap moderador | No definido (queda el `""` de `application.yml`) | `${BOOTSTRAP_MODERATOR_EMAIL:}` |
| Uso típico | Desarrollo local sin Docker (`./mvnw spring-boot:run`) | Despliegue con Docker Compose (`docker compose up -d --build`) |

### 4.2 Propagación al dominio

[`CuentasConfig.reglasAuth()`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:76)
construye el registro [`ReglasAuth`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java)
a partir de `CuentasProperties`:

| Campo de `ReglasAuth` | Origen (`cuentas.*`) | Validación |
|---|---|---|
| `moderatorEmail` | `bootstrap.moderator-email` | — |
| `twoFactorTtlSec` | `auth.two-factor.ttl-sec` | Debe ser positivo |
| `maxDesafiosPorVentana` | `auth.two-factor.max-challenges-per-window` | Debe ser positivo |
| `ventanaSec` | `auth.two-factor.window-sec` | Debe ser positivo |
| `accessTtlSec` | `jwt.ttl-sec` | Debe ser positivo |
| `refreshTtlDays` | `auth.refresh.ttl-days` | Debe ser positivo |

El constructor de `ReglasAuth` lanza `IllegalArgumentException` si algún valor es no positivo, de
modo que una configuración inválida hace fallar el arranque.

### 4.3 Activación de perfiles

| Escenario | Comando / configuración |
|---|---|
| Desarrollo local (sin Docker) | `SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run` |
| Docker Compose | `docker compose up -d --build` (el entrypoint fija `compose`) |
| Contenedor sin `env.properties` | El entrypoint asume `compose` |

---

## 5. Clave JWT (`KeyStore`)

### 5.1 Generación y persistencia

[`KeyStore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/KeyStore.java) se crea en
[`CuentasConfig.keyStore()`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:86)
con la ruta `cuentas.jwt.key-path`:

1. **Si el archivo no existe** ([`asegurarArchivo()`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/KeyStore.java:50)):
   se crean los directorios padre, se genera un **par de claves RSA de 2048 bits**
   (`KeyPairGenerator`) y se escribe en el archivo un PEM con dos bloques:
   `-----BEGIN PRIVATE KEY-----` (PKCS#8) y `-----BEGIN PUBLIC KEY-----` (X.509).
2. **Si el archivo existe**: se carga la clave privada (`PKCS8EncodedKeySpec`) y la pública
   (`X.509EncodedKeySpec`) desde los mismos bloques.
3. El `kid` se calcula como `base64url(SHA-256(DER de la clave pública))`
   ([`kidDe()`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/KeyStore.java:129)) y se
   publica en `/.well-known/jwks.json` vía [`KeyStore.jwksJson()`](../src/main/java/com/killerprotocol/cuentas/adapter/out/jwt/KeyStore.java:139).

El `Dockerfile` crea el directorio `/keys` y le da permisos al usuario `kp`
([`Dockerfile`](../Dockerfile:20)). En el compose, `/keys` es un **volumen Docker nombrado**
([`docker-compose.yml`](../docker-compose.yml:57): `cuentas-keys:/keys`), por lo que la clave
sobrevive a recreaciones y actualizaciones del contenedor.

### 5.2 Por qué no se debe perder la clave

- **Los access JWT se invalidan**: están firmados con la clave privada; si se regenera la clave,
  todos los tokens ya emitidos dejan de verificar (aunque el JWT dure 900 s, el gateway que valida
  los tokens ya no los aceptará).
- **Se rompe el JWKS**: el `kid` cambia y los consumidores que cacheaban la clave pública por `kid`
  no podrán verificar los tokens nuevos hasta refrescar el JWKS.
- **Los refresh tokens no dependen de la clave** (son opacos, con hash SHA-256 en BD), pero la
  pérdida de la clave obliga a revalidar sesiones de todos los usuarios.

**Recomendación:** mantener el volumen `cuentas-keys` entre despliegues y incluirlo en los backups.

---

## 6. Bootstrap del moderador

### 6.1 Mecanismo

La variable `BOOTSTRAP_MODERATOR_EMAIL` (perfil `compose`) se propaga a
`cuentas.bootstrap.moderator-email` → [`ReglasAuth.moderatorEmail`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java).

El comparison se hace en [`ReglasAuth.esModeratorBootstrap()`](../src/main/java/com/killerprotocol/cuentas/application/ReglasAuth.java:30):

```java
public boolean esModeratorBootstrap(String email) {
    return moderatorEmail != null && !moderatorEmail.isBlank()
            && moderatorEmail.equalsIgnoreCase(Objects.requireNonNull(email, "email"));
}
```

- La comparación es **insensible a mayúsculas/minúsculas** (`equalsIgnoreCase`).
- Si el valor está vacío (el por defecto), la comprobación es siempre `false` y nadie recibe el rol.

### 6.2 Efecto en el login

En [`AuthenticateWithGoogleService.authenticate()`](../src/main/java/com/killerprotocol/cuentas/application/service/AuthenticateWithGoogleService.java:55):

1. **Al crear la cuenta** (primer login, cuenta inexistente): se crea con `Role.PLAYER` y, si
   `esModeratorBootstrap(email)` es verdadero, se añade `Role.MODERATOR`
   ([línea 63](../src/main/java/com/killerprotocol/cuentas/application/service/AuthenticateWithGoogleService.java:63)).
2. **En cada login posterior**: si el correo coincide, se llama a
   `cuenta.otorgarRolModerator()` ([línea 82](../src/main/java/com/killerprotocol/cuentas/application/service/AuthenticateWithGoogleService.java:82)),
   que es idempotente — permite recuperar el rol si se perdió.

> **Uso típico:** en el primer despliegue se fija `BOOTSTRAP_MODERATOR_EMAIL` con el correo del
> operador; tras el primer login y la verificación 2FA, la cuenta queda con los roles
> `PLAYER,MODERATOR`. Es una práctica segura dejarlo vacío en producción una vez otorgado el rol.

---

## 7. Mensajería deshabilitada (`LocalMessagingConfig`)

Cuando `cuentas.messaging.enabled=false` (variable `CUENTAS_MESSAGING_ENABLED=false`):

- [`LocalMessagingConfig`](../src/main/java/com/killerprotocol/cuentas/config/LocalMessagingConfig.java)
  se activa por `@ConditionalOnProperty(prefix = "cuentas.messaging", name = "enabled", havingValue = "false")`.
- Provee un `EventPublisher` alternativo (**`LoggingEventPublisher`**) que solo **loguea** el evento
  `jugador.registrado` en lugar de publicarlo en RabbitMQ.
- Registra un `HealthIndicator` que devuelve `UP` con el motivo
  `"cuentas.messaging.enabled=false (broker no requerido)"`.
- **No se crea** el consumidor `sancion.aplicada` ni la topología de colas: el servicio no recibe
  sanciones (modo útil solo para desarrollo o despliegues sin broker).
- En el perfil `dev`, además, `management.health.rabbit.enabled: false` evita que el health check
  falle por falta de broker.

Cuando `cuentas.messaging.enabled=true` (valor por defecto), entra en juego la clase interna
[`MensajeriaRabbit`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java:204)
(con `matchIfMissing = true`), que crea el `RabbitEventPublisher`, el listener de sanciones y la
topología (`killer.accounts`, `killer.moderation`, `cuentas.sancion.aplicada`,
`cuentas.sancion.aplicada.dlq`).

---
