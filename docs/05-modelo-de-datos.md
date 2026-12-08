# Modelo de datos y migraciones — Microservicio Cuentas (Killer Protocol)

## Propósito

Este documento describe el **modelo de datos** del microservicio Cuentas: el esquema de base de
datos que soporta registro, autenticación (2FA y refresh tokens) e idempotencia de eventos, la
estrategia de **migraciones con Flyway** y los **perfiles de datasource** (H2 en desarrollo,
PostgreSQL 16 en despliegue con Docker Compose).

**Resumen:**

- **4 tablas:** `accounts`, `two_factor_challenges`, `refresh_tokens`, `processed_events`.
- **Motor en producción:** PostgreSQL 16 (`postgres:16-alpine` en Docker Compose).
- **Motor en desarrollo:** H2 en memoria con `MODE=PostgreSQL` (perfil `dev`).
- **Gestión de esquema:** Flyway (`spring.flyway.enabled=true`), con `ddl-auto: none` — Hibernate
  nunca crea ni modifica tablas.
- **Origen del esquema:** [`src/main/resources/db/migration/V1__init.sql`](../src/main/resources/db/migration/V1__init.sql).

---

## 1. Diagrama Entidad-Relación

```mermaid
erDiagram
    accounts ||--o{ two_factor_challenges : "genera (1:N)"
    accounts ||--o{ refresh_tokens : "emite (1:N)"

    accounts {
        UUID id PK
        VARCHAR_255 email UK
        VARCHAR_20 display_name
        TEXT roles
        VARCHAR_20 status
        TIMESTAMP suspended_until
        VARCHAR_255 google_subject UK
        TIMESTAMP verified_at
        TIMESTAMP created_at
    }

    two_factor_challenges {
        UUID id PK
        UUID account_id FK
        VARCHAR_64 code_hash
        VARCHAR_64 salt
        TIMESTAMP expires_at
        INTEGER attempts
        TIMESTAMP consumed_at
        TIMESTAMP created_at
    }

    refresh_tokens {
        UUID id PK
        UUID account_id FK
        VARCHAR_64 token_hash UK
        UUID family_id
        TIMESTAMP expires_at
        TIMESTAMP rotated_at
        TIMESTAMP revoked_at
    }

    processed_events {
        VARCHAR_64 event_id PK
        TIMESTAMP processed_at
    }
```

**Lecturas del diagrama:**

- `accounts` **1:N** `two_factor_challenges` — una cuenta puede generar muchos desafíos 2FA
  (relación por `fk_challenges_account`).
- `accounts` **1:N** `refresh_tokens` — una cuenta puede emitir muchos refresh tokens a lo largo
  del tiempo (relación por `fk_refresh_account`).
- `processed_events` es **independiente**: no tiene claves foráneas; registra los `eventId` de
  eventos de mensajería ya consumidos para garantizar idempotencia.

---

## 2. Tablas

### 2.1 `accounts`

**Propósito:** entidad central del microservicio (RF_01). Almacena la identidad de cada jugador:
credencial vinculada a Google (`google_subject`), perfil (`email`, `display_name`), estado de la
cuenta (`status`, `suspended_until`), roles y marca de verificación 2FA (`verified_at`).

**Definición en el código:** [`V1__init.sql`](../src/main/resources/db/migration/V1__init.sql:2).

#### Campos

| Campo | Tipo SQL | Nulabilidad | Descripción |
|---|---|---|---|
| `id` | `UUID` | `NOT NULL` | Identificador único de la cuenta (PK). Se usa como `playerId` en los endpoints y eventos. |
| `email` | `VARCHAR(255)` | `NOT NULL` | Correo electrónico del jugador. Único por cuenta. |
| `display_name` | `VARCHAR(20)` | `NOT NULL` | Nombre visible del jugador. El dominio valida 3–20 caracteres. |
| `roles` | `TEXT` | `NOT NULL` | Roles serializados como texto (CSV: `PLAYER`, `MODERATOR`) vía [`RolesTextoConverter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/converters/RolesTextoConverter.java). |
| `status` | `VARCHAR(20)` | `NOT NULL` | Estado de la cuenta: `ACTIVE`, `SUSPENDED` o `BANNED` (enum [`AccountStatus`](../src/main/java/com/killerprotocol/cuentas/domain/model/AccountStatus.java) persistido como texto por [`AccountStatusTextoConverter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/converters/AccountStatusTextoConverter.java)). |
| `suspended_until` | `TIMESTAMP` | `NULL` | Fin de la suspensión vigente. `NULL` si no hay suspensión. |
| `google_subject` | `VARCHAR(255)` | `NOT NULL` | Identificador `sub` del ID token de Google. Único: vincula 1:1 la cuenta con la identidad de Google. |
| `verified_at` | `TIMESTAMP` | `NULL` | Momento de la primera verificación 2FA exitosa. `NULL` hasta entonces. |
| `created_at` | `TIMESTAMP` | `NOT NULL` | Fecha de creación de la cuenta (inmutable). |

#### Constraints

| Constraint | Tipo | Columna(s) | Efecto |
|---|---|---|---|
| `pk_accounts` | PRIMARY KEY | `id` | Unicidad del identificador de cuenta. |
| `uq_accounts_email` | UNIQUE | `email` | No puede existir dos cuentas con el mismo correo. |
| `uq_accounts_google_subject` | UNIQUE | `google_subject` | No puede existir dos cuentas con el mismo `sub` de Google. |

#### Índices

La tabla `accounts` no declara índices adicionales: la PK (`id`) y los índices implícitos de las
constraints UNIQUE (`email`, `google_subject`) cubren los accesos del código
(`findByGoogleSubject`, `findByEmail`, `findByIdIn`).

---

### 2.2 `two_factor_challenges`

**Propósito:** persistir los **desafíos 2FA** emitidos durante el login. Cada desafío guarda el
hash del código enviado por correo (nunca el código en claro), su sal, expiración (TTL 300 s),
intentos usados y marca de consumo. Al verificar el código se consulta el desafío y se invalidan
los pendientes de la misma cuenta.

**Definición en el código:** [`V1__init.sql`](../src/main/resources/db/migration/V1__init.sql:18).

#### Campos

| Campo | Tipo SQL | Nulabilidad | Descripción |
|---|---|---|---|
| `id` | `UUID` | `NOT NULL` | Identificador del desafío (PK). Se expone como `challengeId` en la API. |
| `account_id` | `UUID` | `NOT NULL` | Cuenta que originó el desafío (FK → `accounts.id`). |
| `code_hash` | `VARCHAR(64)` | `NOT NULL` | Hash del código 2FA (SHA-256 en hex, 64 caracteres) — nunca se almacena el código en claro. |
| `salt` | `VARCHAR(64)` | `NOT NULL` | Sal aleatoria usada en el hash del código. |
| `expires_at` | `TIMESTAMP` | `NOT NULL` | Momento de expiración del desafío (TTL = `cuentas.auth.two-factor.ttl-sec`, 300 s por defecto). |
| `attempts` | `INTEGER` | `NOT NULL` | Intentos de verificación realizados (máximo `max-attempts`, 5 por defecto). |
| `consumed_at` | `TIMESTAMP` | `NULL` | Momento en que el desafío fue consumido (verificación exitosa) o invalidado. `NULL` si sigue vigente. |
| `created_at` | `TIMESTAMP` | `NOT NULL` | Momento de creación del desafío (inmutable). |

#### Constraints

| Constraint | Tipo | Columna(s) | Efecto |
|---|---|---|---|
| `pk_two_factor_challenges` | PRIMARY KEY | `id` | Unicidad del desafío. |
| `fk_challenges_account` | FOREIGN KEY | `account_id` → `accounts(id)` | Integridad referencial: todo desafío pertenece a una cuenta existente. |

#### Índices

| Índice | Columnas | Razón de existencia |
|---|---|---|
| `idx_challenges_account_created` | `(account_id, created_at)` | Los accesos más frecuentes filtran por cuenta **y por ventana de tiempo**: el rate-limit (`findByAccountIdAndCreatedAtAfter`, 3 desafíos por ventana de 600 s) y la consulta de conteo por correo. El índice compuesto cubre ambos patrones y evita escaneos de tabla completa. |

---

### 2.3 `refresh_tokens`

**Propósito:** almacenar los **refresh tokens opacos y rotativos** organizados en **familias**
(mecanismo anti-robo). Nunca se persiste el token en claro: solo su hash SHA-256. La rotación
marca `rotated_at` en el token viejo; la detección de reutilización de un token ya rotado revoca
**toda la familia**; sanciones (ban/suspensión) revocan todos los tokens de la cuenta.

**Definición en el código:** [`V1__init.sql`](../src/main/resources/db/migration/V1__init.sql:34).

#### Campos

| Campo | Tipo SQL | Nulabilidad | Descripción |
|---|---|---|---|
| `id` | `UUID` | `NOT NULL` | Identificador del registro (PK). |
| `account_id` | `UUID` | `NOT NULL` | Cuenta propietaria del token (FK → `accounts.id`). |
| `token_hash` | `VARCHAR(64)` | `NOT NULL` | Hash SHA-256 en hex del token opaco. Único: permite la búsqueda por hash (`findByTokenHash`) sin exponer el valor real. |
| `family_id` | `UUID` | `NOT NULL` | Identificador de la familia de rotación a la que pertenece el token. Todos los tokens derivados de una misma sesión original comparten `family_id`. |
| `expires_at` | `TIMESTAMP` | `NOT NULL` | Expiración del token (TTL = `cuentas.auth.refresh.ttl-days`, 7 días por defecto). |
| `rotated_at` | `TIMESTAMP` | `NULL` | Momento en que el token fue rotado (se emitió uno nuevo en su lugar). `NULL` si sigue siendo el vigente. |
| `revoked_at` | `TIMESTAMP` | `NULL` | Momento de revocación (logout, revocación de familia o sanción). `NULL` si sigue activo. |

#### Constraints

| Constraint | Tipo | Columna(s) | Efecto |
|---|---|---|---|
| `pk_refresh_tokens` | PRIMARY KEY | `id` | Unicidad del registro. |
| `fk_refresh_account` | FOREIGN KEY | `account_id` → `accounts(id)` | Integridad referencial con la cuenta. |
| `uq_refresh_tokens_token_hash` | UNIQUE | `token_hash` | Garantiza que cada hash identifique a lo sumo un token (búsqueda determinista y anti-colisión). |

#### Índices

| Índice | Columnas | Razón de existencia |
|---|---|---|
| `idx_refresh_tokens_account` | `(account_id)` | Revocación masiva por cuenta (`revocarPorAccount` al aplicar sanciones) y consultas de todos los tokens de un jugador (`findByAccountId`). |
| `idx_refresh_tokens_family` | `(family_id)` | Revocación de familia completa (`revocarFamilia`) cuando se detecta reutilización de un token rotado, y trazabilidad de la cadena de rotación (`findByFamilyId`). |

---

### 2.4 `processed_events`

**Propósito:** tabla de **idempotencia** para la mensajería. Registra el `eventId` de cada evento
consumido (por ejemplo, `sancion.aplicada` recibido desde RabbitMQ) para que un mensaje
reentregado no vuelva a aplicarse. El listener comprueba `existe(eventId)` antes de procesar y
`registrar(eventId)` al confirmar el procesamiento.

**Definición en el código:** [`V1__init.sql`](../src/main/resources/db/migration/V1__init.sql:50).

#### Campos

| Campo | Tipo SQL | Nulabilidad | Descripción |
|---|---|---|---|
| `event_id` | `VARCHAR(64)` | `NOT NULL` | Identificador único del evento (PK). Proviene del campo `eventId` del evento de mensajería. |
| `processed_at` | `TIMESTAMP` | `NOT NULL` | Momento en que el evento fue registrado como procesado. |

#### Constraints

| Constraint | Tipo | Columna(s) | Efecto |
|---|---|---|---|
| `pk_processed_events` | PRIMARY KEY | `event_id` | Unicidad del evento; la inserción duplicada se descarta mediante `INSERT ... WHERE NOT EXISTS` ([`ProcessedEventRepository.insertIgnore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/ProcessedEventRepository.java)). |

#### Índices

No declara índices adicionales: la PK sobre `event_id` (cadena) cubre el único patrón de acceso
(comprobación de existencia por id).

---

## 3. Estrategia de migraciones

### Flyway como única fuente de verdad del esquema

- [`application.yml`](../src/main/resources/application.yml:10) define `spring.flyway.enabled: true`.
  Flyway aplica los scripts versionados de [`src/main/resources/db/migration/`](../src/main/resources/db/migration/)
  al arrancar la aplicación, antes de que JPA gestione el `EntityManager`.
- El esquema inicial se crea con [`V1__init.sql`](../src/main/resources/db/migration/V1__init.sql),
  que contiene las 4 tablas, sus constraints (PK/UNIQUE/FK) y los 3 índices.
- [`application.yml`](../src/main/resources/application.yml:9) define `spring.jpa.hibernate.ddl-auto: none`:
  **Hibernate NO crea, valida ni altera tablas**. El esquema lo gobierna exclusivamente Flyway,
  lo que evita divergencias entre las anotaciones JPA y el esquema real.

### Cómo agregar nuevas migraciones

1. Crear un nuevo archivo SQL en [`src/main/resources/db/migration/`](../src/main/resources/db/migration/)
   con el formato `V<n>__<descripcion>.sql` (por ejemplo, `V2__agregar_campo_x.sql`), respetando
   la numeración secuencial y el doble guion bajo.
2. Flyway aplicará automáticamente las migraciones pendientes al arrancar (su tabla de control
   `flyway_schema_history` registra qué versiones se ejecutaron).
3. Nunca editar una migración ya aplicada en entornos existentes: para cambiar el esquema, crear
   una nueva versión (`V3__*.sql`) y, si es necesario, una de corrección.

> [!NOTE]
> En desarrollo (`dev`) la base es H2 **en memoria**, así que Flyway recrea el esquema completo en
> cada arranque; no hay datos persistentes ni historial de migraciones entre sesiones.

---

## 4. Perfiles de base de datos

### Perfil `dev` — H2 en memoria

[`application-dev.yml`](../src/main/resources/application-dev.yml:2) configura un datasource H2
embebido:

```yaml
spring:
  datasource:
    url: jdbc:h2:mem:cuentas;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  h2:
    console:
      enabled: true
```

- **`MODE=PostgreSQL`:** H2 emula la sintaxis y tipos de PostgreSQL (UUID, VARCHAR, TIMESTAMP,
  etc.) para que el mismo `V1__init.sql` y las consultas JPA funcionen sin cambios.
- **`DATABASE_TO_LOWER=TRUE` y `DEFAULT_NULL_ORDERING=HIGH`:** alinean el comportamiento de
  identifiers y ordenamiento de `NULL` con PostgreSQL.
- **`DB_CLOSE_DELAY=-1`:** la base sobrevive a lo largo de la JVM (no se cierra al cerrar la
  última conexión).
- **Consola H2 habilitada** (`spring.h2.console.enabled: true`) para inspeccionar los datos en
  desarrollo.
- Flyway corre igual sobre H2: el esquema se crea en cada arranque.

### Perfil `compose` — PostgreSQL 16

[`application-compose.yml`](../src/main/resources/application-compose.yml:2) configura el
datasource de producción local:

```yaml
spring:
  datasource:
    url: ${DB_URL:jdbc:postgresql://postgres:5432/cuentas}
    driver-class-name: org.postgresql.Driver
    username: ${DB_USER:cuentas}
    password: ${DB_PASSWORD:cuentas_pw}
```

- Credenciales y URL parametrizables por variables de entorno (`DB_URL`, `DB_USER`,
  `DB_PASSWORD`), con valores por defecto alineados con el servicio `postgres` de Docker Compose.
- Flyway aplica `V1__init.sql` (y futuras `V*__*.sql`) sobre PostgreSQL al arrancar.

### `docker-compose.yml` — persistencia

[`docker-compose.yml`](../docker-compose.yml:9) define el servicio de base de datos:

| Aspecto | Detalle |
|---|---|
| Imagen | `postgres:16-alpine` (container `cuentas-postgres`). |
| Base de datos | `cuentas`; usuario `cuentas`; contraseña `cuentas_pw` (`POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`). |
| Healthcheck | `pg_isready -U cuentas -d cuentas` (intervalo 5 s, 12 reintentos); el servicio `cuentas` arranca solo cuando `postgres` está `service_healthy`. |
| Volumen | **`cuentas-postgres-data`** montado en `/var/lib/postgresql/data` — los datos (y el historial de Flyway) persisten entre reinicios del contenedor. |
| Red | Sin puerto publicado: accesible solo desde la red interna de compose como `postgres:5432`. |

---

## 5. Mapeo con el código

Cada tabla SQL se gestiona a través de una entidad JPA, un repositorio Spring Data y un adaptador
de salida (puerto de salida de la capa de aplicación), siguiendo la arquitectura hexagonal:

| Tabla SQL | Entidad JPA | Repositorio Spring Data | Puerto de salida | Adaptador de salida |
|---|---|---|---|---|
| `accounts` | [`AccountEntity`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/entity/AccountEntity.java) | [`AccountSpringDataRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/AccountSpringDataRepository.java) | `AccountRepository` | [`JpaAccountRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaAccountRepository.java) |
| `two_factor_challenges` | [`TwoFactorChallengeEntity`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/entity/TwoFactorChallengeEntity.java) | [`ChallengeSpringDataRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/ChallengeSpringDataRepository.java) | `ChallengeRepository` | [`JpaChallengeRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaChallengeRepository.java) |
| `refresh_tokens` | [`RefreshTokenEntity`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/entity/RefreshTokenEntity.java) | [`RefreshTokenSpringDataRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/RefreshTokenSpringDataRepository.java) | `RefreshTokenRepository` | [`JpaRefreshTokenRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaRefreshTokenRepository.java) |
| `processed_events` | [`ProcessedEventEntity`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/entity/ProcessedEventEntity.java) | [`ProcessedEventRepository`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/ProcessedEventRepository.java) | `ProcessedEventStore` | [`JpaProcessedEventStore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaProcessedEventStore.java) |

### Consultas destacadas por repositorio

| Repositorio | Método | Uso / índice aprovechado |
|---|---|---|
| `AccountSpringDataRepository` | `findByGoogleSubject` / `findByEmail` / `findByIdIn` | Login (búsqueda por `sub` de Google), perfil y perfiles públicos. |
| `ChallengeSpringDataRepository` | `findByAccountIdAndCreatedAtAfter` | Rate-limit de desafíos (3 por ventana de 600 s) → `idx_challenges_account_created`. |
| `ChallengeSpringDataRepository` | `invalidarPendientes` | Invalida desafíos sin consumir al verificar uno (UPDATE por `account_id`). |
| `ChallengeSpringDataRepository` | `conteoPorEmailDesde` | Conteo de desafíos recientes por correo (JOIN con `accounts`). |
| `RefreshTokenSpringDataRepository` | `findByTokenHash` | Búsqueda del token en refresco de sesión → `uq_refresh_tokens_token_hash`. |
| `RefreshTokenSpringDataRepository` | `revocarFamilia` | Anti-robo: revoca la familia al detectar reutilización → `idx_refresh_tokens_family`. |
| `RefreshTokenSpringDataRepository` | `revocarPorAccount` | Sanciones (ban/suspensión): revoca todos los tokens de la cuenta → `idx_refresh_tokens_account`. |
| `ProcessedEventRepository` | `insertIgnore` (native query) | Idempotencia: inserta solo si el `eventId` no existe → PK `event_id`. |

### Conversores JPA

- [`RolesTextoConverter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/converters/RolesTextoConverter.java):
  serializa/deserializa `Set<Role>` a texto CSV (orden canónico de [`Role`](../src/main/java/com/killerprotocol/cuentas/domain/model/Role.java):
  `PLAYER`, `MODERATOR`) para la columna `accounts.roles TEXT`.
- [`AccountStatusTextoConverter`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/converters/AccountStatusTextoConverter.java):
  persiste [`AccountStatus`](../src/main/java/com/killerprotocol/cuentas/domain/model/AccountStatus.java)
  como su nombre (`ACTIVE`, `SUSPENDED`, `BANNED`) en `accounts.status VARCHAR(20)`.

### Hashing de secretos

Los secretos nunca se almacenan en claro:

- **Refresh tokens:** `token_hash` contiene el SHA-256 en hex del token opaco
  ([`Sha256`](../src/main/java/com/killerprotocol/cuentas/domain/model/Sha256.java), 64 caracteres → `VARCHAR(64)`).
- **Códigos 2FA:** `code_hash` + `salt` guardan el hash del código enviado por correo.

---
