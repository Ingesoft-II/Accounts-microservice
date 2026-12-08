# Desarrollo y testing — Microservicio Cuentas

Guía de contribución del microservicio **Cuentas** de *Killer Protocol*: cómo compilar,
ejecutar y probar el proyecto, la estrategia de testing por capas y las convenciones del código.

**Stack:** Java 21 · Spring Boot 3.5.16 · Maven · PostgreSQL 16 · RabbitMQ 3 · Flyway · JUnit 5 · Testcontainers 1.21.0 · ArchUnit 1.5.1

---

## Requisitos previos

| Requisito | Uso | Obligatorio |
|---|---|---|
| **Java 21** (`<java.version>21</java.version>`) | Compilar y ejecutar el proyecto | ✅ |
| **Maven** — *no hace falta instalarlo* | El proyecto incluye el **Maven Wrapper**: [`mvnw`](../mvnw) (Unix) y [`mvnw.cmd`](../mvnw.cmd) (Windows) | ✅ |
| **Docker / Docker Compose** | Levantar la pila local (PostgreSQL, RabbitMQ, MailHog) y los **tests de integración** (Testcontainers) | Solo si vas a usar Docker |
| **Docker daemon activo** | Es **requisito** para `./mvnw verify -Pintegration`: los tests de integración arrancan contenedores reales con Testcontainers | Solo para tests de integración |

> 💡 El wrapper descarga la versión de Maven automáticamente; no necesitas configuración adicional.

---

## Compilación y ejecución local

Todos los comandos funcionan en Windows (`cmd` / PowerShell) y Unix. En Windows usa `.\mvnw.cmd`;
en Unix/Linux/macOS usa `./mvnw`.

### Construir el proyecto

```bash
./mvnw package          # Unix
.\mvnw.cmd package      # Windows (cmd / PowerShell)
```

El build genera `target/cuentas.jar` (el `finalName` del proyecto es `cuentas`, definido en el [`pom.xml`](../pom.xml)).

### Correr con Docker (pila completa)

Sigue el flujo del [README](../README.md):

```bash
cp env.properties.example env.properties   # en Windows: copy env.properties.example env.properties
# Edita env.properties: DB_PASSWORD, GOOGLE_CLIENT_ID, etc.
docker compose up -d --build
docker compose ps          # espera a que "cuentas" quede healthy
```

Detener: `docker compose down` (conserva datos y clave JWT) o `docker compose down -v` (los borra).

### Correr sin Docker (perfil `dev` con H2 en memoria)

El perfil [`dev`](../src/main/resources/application-dev.yml) usa **H2 en memoria** (`MODE=PostgreSQL`),
Google en modo `dev` (acepta `idToken` con formato `dev:<email>`) y deshabilita las comprobaciones de salud de Rabbit y Mail:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev          # Unix
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"    # Windows
```

Equivalente con variable de entorno (PowerShell / Unix):

```bash
SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run
```

La API queda en `http://localhost:8081` y la consola H2 habilitada en `/h2-console`.

---

## Estrategia de testing

El proyecto sigue una pirámide de pruebas apoyada en **fakes in-memory**: la lógica de negocio se
prueba sin Spring ni infraestructura (rápido y determinista), y la integración real se reserva para
Testcontainers. Las 7 capas son:

### 1. Unitarios de servicios de aplicación (sin Spring)

Prueban la lógica de los casos de uso con **fakes in-memory** del paquete [`fakes/`](../src/test/java/com/killerprotocol/cuentas/fakes/),
construyendo los servicios a mano (los servicios **no llevan anotaciones Spring**, por eso pueden
instanciarse directamente):

| Test | Cubre |
|---|---|
| [`ApplySanctionServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/ApplySanctionServiceTest.java) | Aplicación de sanciones (SUSPENSION/BAN), revocación de refresh tokens |
| [`GetAccountServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/GetAccountServiceTest.java) | Obtención de cuenta |
| [`ListPublicProfilesServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/ListPublicProfilesServiceTest.java) | Listado de perfiles públicos |
| [`LogoutServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/LogoutServiceTest.java) | Revocación del refresh token |
| [`RefreshServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/RefreshServiceTest.java) | Rotación de refresh tokens y detección de reutilización |
| [`UpdateProfileServiceTest`](../src/test/java/com/killerprotocol/cuentas/application/UpdateProfileServiceTest.java) | Actualización de perfil |
| [`HeaderJugadorResolverTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/web/HeaderJugadorResolverTest.java) | Resolución del jugador desde el header `X-Player-Id` |

Además, [`CuentasApplicationTests`](../src/test/java/com/killerprotocol/cuentas/CuentasApplicationTests.java)
(`contextLoads`, con `@SpringBootTest` + perfil `dev`) verifica que el contexto de Spring arranca.

### 2. Tests de dominio

Pruebas puras de las reglas de negocio del modelo, sin dependencias externas:

| Test | Cubre |
|---|---|
| [`AccountTest`](../src/test/java/com/killerprotocol/cuentas/domain/AccountTest.java) | Suspensiones activas/vencidas, bans, verificación, roles |
| [`RefreshTokenTest`](../src/test/java/com/killerprotocol/cuentas/domain/RefreshTokenTest.java) | Hash SHA-256, expiración, revocación |
| [`TwoFactorChallengeTest`](../src/test/java/com/killerprotocol/cuentas/domain/TwoFactorChallengeTest.java) | TTL, intentos, consumo del desafío |

### 3. Tests web (`@WebMvcTest`)

Prueban la capa HTTP (controladores, serialización, mapeo de errores RFC 7807) con **MockMvc** y
casos de uso mockeados con `@MockBean`:

| Test | Cubre |
|---|---|
| [`AuthControllerWebMvcTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/web/AuthControllerWebMvcTest.java) | `POST /auth/google`, `POST /auth/2fa/verify`, `POST /auth/refresh`, `POST /auth/logout` (incluye `@Nested` por endpoint y `problem+json`) |
| [`AccountControllerWebMvcTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/web/AccountControllerWebMvcTest.java) | `GET/PATCH /accounts/me`, `GET /accounts/public` |

### 4. Test de contrato del listener

[`SancionAplicadaListenerContractTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListenerContractTest.java)
verifica que el contrato del evento `sancion.aplicada` se cumple **sin RabbitMQ**:

- La **fixture JSON** se deserializa correctamente en `SancionAplicadaEvent` (todos sus campos).
- La fixture aplicada deja la cuenta `SUSPENDED` con sus refresh tokens revocados.
- **Idempotencia:** un evento duplicado se procesa una sola vez (probado con `InMemoryProcessedEventStore`).
- Un mensaje **corrupto** se rechaza con `AmqpRejectAndDontRequeueException` y no toca el caso de uso.

### 5. Tests de flujo completo

Combinan **varios servicios reales + fakes** para probar extremos a extremos dentro del proceso:

| Test | Cubre |
|---|---|
| [`AuthenticateWithGoogleFlowTest`](../src/test/java/com/killerprotocol/cuentas/application/AuthenticateWithGoogleFlowTest.java) | Login: alta de cuenta, baneado/suspensión, límite de desafíos, rol MODERATOR bootstrap |
| [`VerifyTwoFactorFlowTest`](../src/test/java/com/killerprotocol/cuentas/application/VerifyTwoFactorFlowTest.java) | Verificación 2FA: emisión de sesión, `verifiedAt`, publicación única de `JugadorRegistradoEvent` |

### 6. Tests de arquitectura (ArchUnit)

[`HexagonalArchitectureTest`](../src/test/java/com/killerprotocol/cuentas/architecture/HexagonalArchitectureTest.java)
garantiza que la arquitectura hexagonal no se rompa, con 3 reglas verificadas en cada build:

1. `elDominioNoDependeDeLasDemasCapasNiDeInfraestructura` — `..domain..` no depende de `..application..`, `..adapter..`, Spring, JPA, Nimbus ni AMQP.
2. `laAplicacionNoDependeDeLosAdaptadoresNiDeInfraestructura` — `..application..` no depende de `..adapter..` ni de infraestructura.
3. `losServiciosNoTienenAnotacionesDeSpring` — ninguna clase `*Service` depende de `org.springframework..`.

### 7. Integración con Testcontainers (perfil `integration`)

[`RabbitMqIntegrationTest`](../src/integration-test/java/com/killerprotocol/cuentas/RabbitMqIntegrationTest.java)
arranca un **contenedor RabbitMQ real** (`@Testcontainers` + `RabbitMQContainer`) y prueba de
punta a punta:

- `loginNuevoPublicaJugadorRegistradoEnRabbitReal` — el evento `jugador.registrado` viaja por el broker real (modo persistente, JSON, campos de la fixture).
- `sancionAplicadaSeAplicaDePuntaAPuntaYElDuplicadoSeProcesaUnaVez` — sanción aplicada y reenvío duplicado sin efecto doble.
- `mensajeQueLanzaTresVecesTerminaEnLaDlq` — tras 3 fallos el mensaje acaba en `cuentas.sancion.aplicada.dlq` y **no** se marca como procesado.

Este test vive en `src/integration-test/java` (fuera del ciclo de vida por defecto) y se habilita
con el perfil Maven `integration` (ver abajo).

---

## Comandos de testing

```bash
# Unitarios + smoke de contexto (NO incluye los tests de integración)
./mvnw test                          # Unix
.\mvnw.cmd test                      # Windows

# Todos los tests, incluida la integración con RabbitMQ (requiere Docker)
./mvnw verify -Pintegration          # Unix
.\mvnw.cmd verify -Pintegration      # Windows

# Un solo test (ejemplo)
./mvnw test -Dtest=AccountTest

# Paquetes de prueba concretos
./mvnw test -Dtest="com.killerprotocol.cuentas.domain.*Test"
```

### El perfil Maven `integration`

Definido en el [`pom.xml`](../pom.xml), el perfil `integration`:

1. Añade `src/integration-test/java` como **fuente de pruebas** mediante el plugin
   `build-helper-maven-plugin` (goal `add-test-source`, fase `generate-test-sources`).
2. Agrega las dependencias **Testcontainers** (`testcontainers`, `junit-jupiter`,
   `rabbitmq`, `postgresql`) con `scope=test`.

Sin el perfil, `./mvnw test` **ignora** `src/integration-test/java` (Maven solo compila
`src/test/java`), por lo que los tests de RabbitMQ no requieren Docker en el día a día.
Con el perfil, `mvn test` compila y ejecuta también esos tests — asegúrate de tener el daemon de
Docker corriendo.

> ⚠️ El test de integración usa `@ActiveProfiles("dev")`: se apoya en el datasource H2 en memoria
> del perfil dev y solo sustituye RabbitMQ por el contenedor (host/puerto vía `@DynamicPropertySource`).

---

## Convenciones del código

Verificadas en los archivos fuente leídos:

- **Nombres de tests en español**, en estilo "frase" (métodos de test y clases):
  - [`elDominioNoDependeDeLasDemasCapasNiDeInfraestructura`](../src/test/java/com/killerprotocol/cuentas/architecture/HexagonalArchitectureTest.java)
  - [`loginNuevoCreaLaCuentaYEnviaExactamenteUnCodigo`](../src/test/java/com/killerprotocol/cuentas/application/AuthenticateWithGoogleFlowTest.java)
  - [`rotacionEncadenadaFuncionaYConservaLaMismaFamilia`](../src/test/java/com/killerprotocol/cuentas/application/RefreshServiceTest.java)
  - En los tests web se usa `@DisplayName` para el enunciado legible (ej. `"200: crea el desafío y devuelve challengeId, channel y expiresInSec"`).
- **Fakes centralizados** en el paquete [`fakes/`](../src/test/java/com/killerprotocol/cuentas/fakes/) y **fixtures** en [`fixtures/`](../src/test/java/com/killerprotocol/cuentas/fixtures/).
- **Arquitectura hexagonal: los servicios NO llevan anotaciones Spring** (regla de ArchUnit); se cablean a mano en `CuentasConfig`. Por eso los unitarios instancian los servicios con `new`.
- **Imports explícitos, sin wildcards** (`import com.foo.Bar;`, nunca `import com.foo.*;`).
- **Reloj controlable en las pruebas**: los servicios reciben un `Clock`; en tests se usa [`RelojMutable`](../src/test/java/com/killerprotocol/cuentas/fakes/RelojMutable.java) (permite `avanzar(...)` para simular el paso del tiempo) o `Clock.fixed(...)`.
- **Mocks solo donde hace falta**: los tests web usan `@MockBean`/Mockito; el resto usa fakes propios.

### Fakes disponibles (`src/test/java/com/killerprotocol/cuentas/fakes/`)

| Fake | Implementa | Propósito |
|---|---|---|
| [`InMemoryAccountRepository`](../src/test/java/com/killerprotocol/cuentas/fakes/InMemoryAccountRepository.java) | `AccountRepository` | Almacén de cuentas en memoria con `sembrar(...)` para preparar escenarios |
| [`InMemoryChallengeRepository`](../src/test/java/com/killerprotocol/cuentas/fakes/InMemoryChallengeRepository.java) | `ChallengeRepository` | Desafíos 2FA en memoria |
| [`InMemoryRefreshTokenRepository`](../src/test/java/com/killerprotocol/cuentas/fakes/InMemoryRefreshTokenRepository.java) | `RefreshTokenRepository` | Refresh tokens en memoria (búsqueda por hash SHA-256) |
| [`InMemoryEventPublisher`](../src/test/java/com/killerprotocol/cuentas/fakes/InMemoryEventPublisher.java) | `EventPublisher` | Captura los eventos publicados en una lista |
| [`InMemoryProcessedEventStore`](../src/test/java/com/killerprotocol/cuentas/fakes/InMemoryProcessedEventStore.java) | `ProcessedEventStore` | Registro de eventos ya procesados (idempotencia) |
| [`FakeTokenIssuer`](../src/test/java/com/killerprotocol/cuentas/fakes/FakeTokenIssuer.java) | `TokenIssuer` | Emite tokens falsos (`access-<uuid>`, `refresh-<uuid>`) con reloj configurable |
| [`FakeEmailSender`](../src/test/java/com/killerprotocol/cuentas/fakes/FakeEmailSender.java) | `EmailSender` | Guarda los correos en memoria (`mensajes()`) para extraer el código 2FA |
| [`DevIdentityVerifier`](../src/test/java/com/killerprotocol/cuentas/fakes/DevIdentityVerifier.java) | `GoogleIdentityVerifier` | Verificador de desarrollo: acepta `idToken` `dev:<email>` |
| [`RelojMutable`](../src/test/java/com/killerprotocol/cuentas/fakes/RelojMutable.java) | `Clock` (extends) | Reloj que se puede avanzar manualmente |

### Fixtures (`src/test/java/com/killerprotocol/cuentas/fixtures/`)

[`EventFixtureLoader`](../src/test/java/com/killerprotocol/cuentas/fixtures/EventFixtureLoader.java)
carga ejemplos JSON de eventos:

1. Primero busca el archivo local `.env/events/<routingKey>.example.json`.
2. Si no existe, usa la **copia incorporada** en la propia clase para `jugador.registrado` y `sancion.aplicada`.

Así los tests de contrato y los de integración validan contra esquemas JSON reales y estables.

---

## Estructura del proyecto

```text
Accounts-microservice/
├── mvnw / mvnw.cmd              # Maven Wrapper (no requiere instalar Maven)
├── pom.xml                      # Build: Spring Boot 3.5.16, perfil "integration", build-helper, Testcontainers
├── Dockerfile                   # Imagen multi-stage (build con Maven → runtime JRE 21)
├── docker-compose.yml           # Pila local: PostgreSQL 16, RabbitMQ 3, MailHog, cuentas
├── docker-entrypoint.sh         # Parsea env.properties y lanza la JVM
├── env.properties.example       # Plantilla de variables de estado
├── docs/                        # Documentación (este directorio)
└── src/
    ├── main/
    │   ├── java/com/killerprotocol/cuentas/
    │   │   ├── CuentasApplication.java      # @SpringBootApplication
    │   │   ├── adapter/
    │   │   │   ├── in/                      # Controladores web + listener RabbitMQ
    │   │   │   │   ├── web/                 # AuthController, AccountController, JwksController, ApiExceptionHandler, HeaderJugadorResolver, dto/
    │   │   │   │   └── messaging/           # SancionAplicadaListener
    │   │   │   └── out/                     # Adaptadores de salida (JPA, JWT/Nimbus, SMTP, RabbitMQ, Google)
    │   │   ├── application/                 # Casos de uso (servicios SIN anotaciones Spring)
    │   │   │   ├── event/                   # JugadorRegistradoEvent, SancionAplicadaEvent, SancionType
    │   │   │   ├── identity/                # Jugador
    │   │   │   ├── port/in/                 # 8 casos de uso (puertos de entrada)
    │   │   │   ├── port/out/                # 8 interfaces (puertos de salida)
    │   │   │   ├── service/                 # Implementaciones de los casos de uso
    │   │   │   └── ReglasAuth.java          # Parámetros de negocio (TTLs, límites)
    │   │   ├── config/                      # CuentasConfig, CuentasProperties, LocalMessagingConfig
    │   │   └── domain/                      # Núcleo puro
    │   │       ├── exception/               # Jerarquía de excepciones de dominio
    │   │       └── model/                   # Account, RefreshToken, TwoFactorChallenge, Role, AccountStatus, Sha256
    │   └── resources/
    │       ├── application.yml              # Config por defecto (puerto 8081)
    │       ├── application-dev.yml          # Perfil dev: H2 en memoria, Google dev
    │       ├── application-compose.yml      # Perfil compose: PostgreSQL/RabbitMQ/MailHog
    │       └── db/migration/V1__init.sql    # Esquema Flyway
    ├── test/java/com/killerprotocol/cuentas/          # Unitarios y tests de arquitectura
    │   ├── CuentasApplicationTests.java               # Smoke: contextLoads
    │   ├── adapter/in/messaging/                      # SancionAplicadaListenerContractTest
    │   ├── adapter/in/web/                            # AuthControllerWebMvcTest, AccountControllerWebMvcTest, HeaderJugadorResolverTest
    │   ├── application/                               # Tests de servicios + flujos (ApplySanctionServiceTest, AuthenticateWithGoogleFlowTest, ...)
    │   ├── architecture/                              # HexagonalArchitectureTest (ArchUnit)
    │   ├── domain/                                    # AccountTest, RefreshTokenTest, TwoFactorChallengeTest
    │   ├── fakes/                                     # Fakes in-memory (9 clases)
    │   └── fixtures/                                  # EventFixtureLoader
    └── integration-test/java/com/killerprotocol/cuentas/   # Solo con perfil -Pintegration
        └── RabbitMqIntegrationTest.java                   # Testcontainers (RabbitMQ real)
```

---
