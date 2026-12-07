# Eventos y mensajería (RabbitMQ) — Microservicio Cuentas (Killer Protocol)

Este documento describe los **contratos de mensajería** del microservicio de cuentas: los
eventos que **publica**, el evento que **consume**, la topología de RabbitMQ, la política de
reintentos y la DLQ, y el mecanismo de **idempotencia** que garantiza que cada evento se
aplique una sola vez.

- **Broker:** RabbitMQ 3 (en la pila local, `docker-compose.yml`)
- **Librería:** Spring AMQP (`RabbitTemplate` + `@RabbitListener`)
- **Serialización:** JSON (Jackson, `application/json`, UTF-8, delivery mode `PERSISTENT`)

Resumen:

| Dirección | Evento | Exchange | Routing key | Cola | Origen del código |
|---|---|---|---|---|---|
| **Publica** (productor) | `jugador.registrado` | `killer.accounts` | `jugador.registrado` | (la definen los consumidores) | [`RabbitEventPublisher`](../src/main/java/com/killerprotocol/cuentas/adapter/out/messaging/RabbitEventPublisher.java) |
| **Consume** (consumidor) | `sancion.aplicada` | `killer.moderation` | `sancion.aplicada` | `cuentas.sancion.aplicada` (+ DLQ `cuentas.sancion.aplicada.dlq`) | [`SancionAplicadaListener`](../src/main/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListener.java) |

---

## Tabla de contenido

1. [Topología RabbitMQ](#topología-rabbitmq)
2. [Evento publicado: `jugador.registrado`](#evento-publicado-jugadorregistrado)
3. [Evento consumido: `sancion.aplicada`](#evento-consumido-sancionaplicada)
4. [Política de entrega](#política-de-entrega)
5. [Configuración](#configuración)

---

## Topología RabbitMQ

Toda la topología se declara **automáticamente al arrancar la aplicación**, mediante los
beans declarados en la clase interna
[`MensajeriaRabbit`](../src/main/java/com/killerprotocol/cuentas/config/CuentasConfig.java)
de `CuentasConfig` (condicional a `cuentas.messaging.enabled=true`, valor por defecto).

```mermaid
graph LR
    subgraph PRODUCTOR["Microservicio Cuentas (productor)"]
        PUB["RabbitEventPublisher<br/>(EventPublisher)"]
    end

    subgraph BROKER["RabbitMQ"]
        EXACC(["exchange killer.accounts<br/>(topic, durable)"])
        EXMOD(["exchange killer.moderation<br/>(topic, durable)"])
        QCUENTA[/"cola cuentas.sancion.aplicada<br/>(durable, DLQ configurada)"/]
        QDLQ[/"DLQ cuentas.sancion.aplicada.dlq<br/>(durable)"/]
        OTROS[/"otros consumidores<br/>(p. ej. Perfil/Reputación)"/]
    end

    subgraph EXTERNO["Microservicio Moderación (productor externo)"]
        MOD["Publica sanciones"]
    end

    subgraph CONSUMIDOR["Microservicio Cuentas (consumidor)"]
        LIS["SancionAplicadaListener<br/>@RabbitListener(queues = cuentas.sancion.aplicada)"]
    end

    PUB -->|"routing key: jugador.registrado"| EXACC
    EXACC -->|"jugador.registrado"| OTROS

    MOD -->|"publish sancion.aplicada"| EXMOD
    EXMOD -->|"binding: sancion.aplicada"| QCUENTA
    QCUENTA --> LIS
    QCUENTA -.->|"reject sin reenqueue<br/>(o 3 fallos de proceso)"| QDLQ
```

### Exchanges

| Exchange | Tipo | Durabilidad | Auto-delete | Declarado en | Uso |
|---|---|---|---|---|---|
| `killer.accounts` (`EXCHANGE_ACCOUNTS`) | `topic` | Sí (`true`) | No (`false`) | `CuentasConfig.MensajeriaRabbit.exchangeKillerAccounts` | El servicio **publica** `jugador.registrado`; los demás consumidores se enlazan a este exchange. |
| `killer.moderation` (`EXCHANGE_MODERACION`) | `topic` | Sí (`true`) | No (`false`) | `CuentasConfig.MensajeriaRabbit.exchangeKillerModeration` | Exchange de **entrada**: el servicio de Moderación publica `sancion.aplicada`. |

### Colas y bindings

| Cola | Durabilidad | Dead-letter | Declarada en |
|---|---|---|---|
| `cuentas.sancion.aplicada` (`COLA_SANCION_APLICADA`) | Sí | `x-dead-letter-exchange: ""` (exchange por defecto) + `x-dead-letter-routing-key: cuentas.sancion.aplicada.dlq` | `CuentasConfig.MensajeriaRabbit.colaSancionAplicada` |
| `cuentas.sancion.aplicada.dlq` (`COLA_SANCION_DLQ`) | Sí | — | `CuentasConfig.MensajeriaRabbit.colaSancionAplicadaDlq` |

| Binding | Exchange | Routing key | Cola destino |
|---|---|---|---|
| `bindingSancionAplicada` | `killer.moderation` | `sancion.aplicada` (`ROUTING_KEY_SANCION_APLICADA`) | `cuentas.sancion.aplicada` |

> Nota: el binding de `jugador.registrado` hacia otras colas **no** lo declara este servicio:
> sólo declara el exchange `killer.accounts`. Cada servicio consumidor declara sus propias
> colas y bindings (así lo hace el test de integración en
> [`RabbitMqIntegrationTest`](../src/integration-test/java/com/killerprotocol/cuentas/RabbitMqIntegrationTest.java)).

---

## Evento publicado: `jugador.registrado`

### Identidad del evento

| Propiedad | Valor |
|---|---|
| Exchange | `killer.accounts` |
| Routing key | `jugador.registrado` |
| Contenido | `application/json`, codificación UTF-8 |
| Delivery mode | `PERSISTENT` (messageId = `eventId`, usado como `correlationId`) |
| Implementación | [`RabbitEventPublisher.publicar()`](../src/main/java/com/killerprotocol/cuentas/adapter/out/messaging/RabbitEventPublisher.java) |

### Esquema JSON (record [`JugadorRegistradoEvent`](../src/main/java/com/killerprotocol/cuentas/application/event/JugadorRegistradoEvent.java))

| Campo | Tipo Java | Tipo JSON | Obligatorio | Descripción |
|---|---|---|---|---|
| `eventId` | `String` | string | Sí | Identificador único del evento (UUID generado al publicar). Clave de idempotencia para el consumidor. |
| `occurredAt` | `Instant` | string (ISO-8601, p. ej. `2026-11-25T20:30:00Z`) | Sí | Momento UTC en que ocurrió el registro/verificación. |
| `version` | `int` | number | Sí (valor actual `1`) | Versión del contrato de eventos. |
| `playerId` | `String` | string (UUID) | Sí | Id de la cuenta (`Account.id()`). |
| `displayName` | `String` | string | Sí | Nombre público del jugador (3–20 caracteres). |

> Validaciones del record: `Objects.requireNonNull` sobre `eventId`, `occurredAt`, `playerId`
> y `displayName`.

### ¿Cuándo se publica?

Se publica **después de la primera verificación 2FA exitosa** de una cuenta, en
[`VerifyTwoFactorService`](../src/main/java/com/killerprotocol/cuentas/application/service/VerifyTwoFactorService.java):

```java
if (cuenta.marcarVerificada(ahora)) {
    cuentas.guardar(cuenta);
    eventos.publicar(new JugadorRegistradoEvent(UUID.randomUUID().toString(),
            ahora, 1, cuenta.id().toString(), cuenta.displayName()));
}
```

`marcarVerificada` sólo devuelve `true` la **primera vez** (cuando `verifiedAt` es `null`),
por lo que un mismo jugador **no** genera varios eventos de registro: las verificaciones
posteriores de 2FA no vuelven a publicar.

### Ejemplo JSON realista

```json
{
  "eventId": "6f2c1a3e-9d4b-4c8a-b7e1-2f5a9d0c3b64",
  "occurredAt": "2026-11-25T20:30:00Z",
  "version": 1,
  "playerId": "3f8a1c2d-4e5b-6a7c-8d9e-0f1a2b3c4d5e",
  "displayName": "AnaKp"
}
```

---

## Evento consumido: `sancion.aplicada`

> ⚠️ **CONTRATO CON EL SERVICIO DE MODERACIÓN.** El evento `sancion.aplicada` lo **publica el
> microservicio de Moderación** hacia el exchange `killer.moderation`. El esquema descrito aquí
> es el contrato que Moderación **debe respetar** para que Cuentas pueda procesarlo; cualquier
> cambio de campos es un breaking change para este consumidor.

### Identidad del evento

| Propiedad | Valor |
|---|---|
| Exchange (origen) | `killer.moderation` |
| Routing key | `sancion.aplicada` |
| Cola destino | `cuentas.sancion.aplicada` (binding declarado en `CuentasConfig.MensajeriaRabbit.bindingSancionAplicada`) |
| DLQ | `cuentas.sancion.aplicada.dlq` (dead-letter de la cola anterior) |
| Consumidor | [`SancionAplicadaListener.onSancionAplicada()`](../src/main/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListener.java) con `@RabbitListener(queues = "cuentas.sancion.aplicada")` |

### Esquema JSON (record [`SancionAplicadaEvent`](../src/main/java/com/killerprotocol/cuentas/application/event/SancionAplicadaEvent.java))

| Campo | Tipo Java | Tipo JSON | Obligatorio | Validación / Descripción |
|---|---|---|---|---|
| `eventId` | `String` | string | Sí | Identificador único de la sanción-evento. Se usa para **idempotencia** (tabla `processed_events`). |
| `occurredAt` | `Instant` | string ISO-8601 | Sí | Momento UTC en que Moderación aplicó la sanción. |
| `version` | `int` | number | Sí | Debe ser **≥ 1** (`IllegalArgumentException` si es menor). Valor actual: `1`. |
| `sanctionId` | `String` | string | Sí | Id de la sanción en el sistema de Moderación. |
| `playerId` | `String` | string (UUID de cuenta) | Sí | Cuenta afectada. Debe existir en `accounts`; si no, el servicio lanza `CuentaNoEncontradaException` (el mensaje termina en la DLQ tras los reintentos). |
| `type` | `SancionType` | string enum | Sí | Uno de `WARNING`, `SUSPENSION`, `BAN` ([`SancionType`](../src/main/java/com/killerprotocol/cuentas/application/event/SancionType.java)). |
| `until` | `Instant` | string ISO-8601 | No | Fecha de fin de la suspensión. Obligatorio en la práctica para `SUSPENSION`; si viene `null`, `ApplySanctionService` usa el momento actual (nota `TODO(contrato)` en el código). |
| `reason` | `String` | string | No | Motivo de la sanción (texto libre). |
| `reportId` | `String` | string | No | Id del reporte de Moderación que originó la sanción. |

> Validaciones del record: `Objects.requireNonNull` sobre `eventId`, `occurredAt`, `sanctionId`,
> `playerId` y `type`; además `version >= 1`.

### Efectos en el servicio

La aplicación se delega en [`ApplySanctionUseCase` → `ApplySanctionService`](../src/main/java/com/killerprotocol/cuentas/application/service/ApplySanctionService.java):

| `type` | Efecto en Cuentas |
|---|---|
| `SUSPENSION` | `Account.aplicarSuspencion(until)` → estado `SUSPENDED` hasta `until`; **se revocan todos los refresh tokens** del jugador (`refreshTokens.revocarPorAccount`). |
| `BAN` | `Account.aplicarBan()` → estado `BANNED` (permanente); **se revocan todos los refresh tokens** del jugador. |
| `WARNING` | **Sin efecto en el código** (rama vacía con `TODO` en `ApplySanctionService`): el evento se consume y se marca como procesado, pero la cuenta no cambia. |

Además, si la cuenta no existe, se lanza `CuentaNoEncontradaException`; como el listener
**propaga** la excepción, Spring AMQP la trata como fallo de procesamiento (reintentos y,
finalmente, DLQ). El `eventId` **no** se registra como procesado.

### Ejemplos JSON realistas

**BAN** (ban definitivo, sin `until`):

```json
{
  "eventId": "a1b2c3d4-e5f6-7a8b-9c0d-1e2f3a4b5c6d",
  "occurredAt": "2026-11-25T20:30:00Z",
  "version": 1,
  "sanctionId": "s-101",
  "playerId": "3f8a1c2d-4e5b-6a7c-8d9e-0f1a2b3c4d5e",
  "type": "BAN",
  "until": null,
  "reason": "Tricheo confirmado por tres reportes y revisión humana",
  "reportId": "r-77"
}
```

**SUSPENSION** (suspensión temporal de 7 días):

```json
{
  "eventId": "b2c3d4e5-f6a7-8b9c-0d1e-2f3a4b5c6d7e",
  "occurredAt": "2026-11-25T20:30:00Z",
  "version": 1,
  "sanctionId": "s-102",
  "playerId": "3f8a1c2d-4e5b-6a7c-8d9e-0f1a2b3c4d5e",
  "type": "SUSPENSION",
  "until": "2026-12-02T20:30:00Z",
  "reason": "Lenguaje ofensivo en chat de voz",
  "reportId": "r-78"
}
```

**WARNING** (advertencia; hoy no tiene efecto en Cuentas):

```json
{
  "eventId": "c3d4e5f6-a7b8-9c0d-1e2f-3a4b5c6d7e8f",
  "occurredAt": "2026-11-25T20:30:00Z",
  "version": 1,
  "sanctionId": "s-103",
  "playerId": "3f8a1c2d-4e5b-6a7c-8d9e-0f1a2b3c4d5e",
  "type": "WARNING",
  "until": null,
  "reason": "Comportamiento tóxico recurrente (primer aviso formal)",
  "reportId": "r-79"
}
```

---

## Política de entrega

### Reintentos con backoff exponencial

Configurados en [`application.yml`](../src/main/resources/application.yml) (bloque
`spring.rabbitmq.listener.simple.retry`):

```yaml
spring:
  rabbitmq:
    listener:
      simple:
        retry:
          enabled: true
          max-attempts: 3
          initial-interval: 1000
          max-interval: 10000
          multiplier: 2.0
        default-requeue-rejected: false
```

| Propiedad | Valor | Significado |
|---|---|---|
| `retry.enabled` | `true` | Los fallos de procesamiento se reintentan. |
| `retry.max-attempts` | `3` | Máximo **3 intentos** de consumo (1 inicial + 2 reintentos). |
| `retry.initial-interval` | `1000` ms | Espera inicial entre reintentos (**1 s**). |
| `retry.max-interval` | `10000` ms | Espera máxima entre reintentos (**10 s**). |
| `retry.multiplier` | `2.0` | Backoff **exponencial**: 1 s → 2 s → 4 s (tope 10 s). |
| `default-requeue-rejected` | `false` | Un mensaje rechazado **no se reencola**; si agota los reintentos, se manda a la DLQ. |

> El test de integración [`RabbitMqIntegrationTest`](../src/integration-test/java/com/killerprotocol/cuentas/RabbitMqIntegrationTest.java)
> verifica este comportamiento con Testcontainers (`mensajeQueLanzaTresVecesTerminaEnLaDlq`):
> un mensaje cuyo `playerId` no existe agota los 3 intentos y termina en
> `cuentas.sancion.aplicada.dlq`, sin quedar marcado como procesado.

### Mensajes no deserializables → DLQ

El listener no intenta deserializar con el conversor de Spring; lee el cuerpo con Jackson
directamente y, si el JSON es inválido o no encaja con el record, lanza
`AmqpRejectAndDontRequeueException`, lo que provoca un **rechazo inmediato sin reintentos** y
el envío del mensaje a la DLQ:

```java
try {
    evento = json.readValue(message.getBody(), SancionAplicadaEvent.class);
} catch (java.io.IOException | RuntimeException e) {
    log.error("mensaje sancion.aplicada no deserializable; se rechaza sin reintentar "
            + "(caerá a la DLQ): {}", e.getMessage());
    throw new AmqpRejectAndDontRequeueException("sancion.aplicada no deserializable", e);
}
```

Verificado en [`SancionAplicadaListenerContractTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListenerContractTest.java)
(`mensajeCorruptoSeRechazaSinReintentarYNoTocaElCasoDeUso`).

### Idempotencia por `eventId`

RabbitMQ garantiza **at-least-once**: un mismo mensaje puede entregarse varias veces (por
reintentos, red, etc.). Para evitar efectos duplicados, el listener usa el puerto de salida
[`ProcessedEventStore`](../src/main/java/com/killerprotocol/cuentas/application/port/out/ProcessedEventStore.java)
implementado por [`JpaProcessedEventStore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/JpaProcessedEventStore.java)
sobre la tabla [`processed_events`](../src/main/resources/db/migration/V1__init.sql):

```sql
CREATE TABLE processed_events (
    event_id     VARCHAR(64) NOT NULL,
    processed_at TIMESTAMP   NOT NULL,
    CONSTRAINT pk_processed_events PRIMARY KEY (event_id)
);
```

Flujo del listener:

```mermaid
sequenceDiagram
    participant B as RabbitMQ<br/>(cola cuentas.sancion.aplicada)
    participant L as SancionAplicadaListener
    participant S as ProcessedEventStore<br/>(tabla processed_events)
    participant A as ApplySanctionService

    B->>L: mensaje (JSON)
    L->>L: deserializa (Jackson)
    alt JSON inválido
        L-->>B: AmqpRejectAndDontRequeueException → DLQ
    end
    L->>S: existe(eventId)?
    alt ya existe
        S-->>L: true
        L-->>B: ack (mensaje descartado, sin efectos)
    else no existe
        S-->>L: false
        L->>A: aplicar(evento)
        A-->>L: OK
        L->>S: registrar(eventId)
        L-->>B: ack
    end
```

Detalles:

- `existe(eventId)` se implementa con `repo.existsById(eventId)` (PK de `processed_events`).
- `registrar(eventId)` usa un `INSERT ... WHERE NOT EXISTS`
  ([`ProcessedEventRepository.insertIgnore`](../src/main/java/com/killerprotocol/cuentas/adapter/out/persistence/repository/ProcessedEventRepository.java)),
  de modo que un registro concurrente duplicado **no** lanza excepción.
- El registro se hace **después** de aplicar la sanción; si el caso de uso lanza excepción
  (p. ej. jugador inexistente), el `eventId` **no** se marca como procesado y el mensaje
  pasa a la DLQ tras los reintentos (comportamiento verificado en el test de integración y en
  el test de contrato `jugadorInexistentePropagaYNoQuedaMarcadoComoProcesado`).
- El contrato completo está cubierto por
  [`SancionAplicadaListenerContractTest`](../src/test/java/com/killerprotocol/cuentas/adapter/in/messaging/SancionAplicadaListenerContractTest.java)
  y por el test de extremo a extremo `sancionAplicadaSeAplicaDePuntaAPuntaYElDuplicadoSeProcesaUnaVez`.

---

## Configuración

### Variables y propiedades

| Variable / propiedad | Valor por defecto | Definida en | Propósito |
|---|---|---|---|
| `CUENTAS_MESSAGING_ENABLED` → `cuentas.messaging.enabled` | `true` | [`application.yml`](../src/main/resources/application.yml) | Activa/desactiva la mensajería RabbitMQ. |
| `RABBITMQ_HOST` → `spring.rabbitmq.host` | `localhost` (yml) / `rabbitmq` (compose) | [`application.yml`](../src/main/resources/application.yml), [`application-compose.yml`](../src/main/resources/application-compose.yml) | Host del broker. |
| `RABBITMQ_PORT` → `spring.rabbitmq.port` | `5672` | ídem | Puerto AMQP del broker. |
| `RABBITMQ_USER` → `spring.rabbitmq.username` | `guest` | ídem | Usuario del broker. |
| `RABBITMQ_PASSWORD` → `spring.rabbitmq.password` | `guest` | ídem | Contraseña del broker. |
| `MAIL_HOST` / `MAIL_PORT` | `localhost:1025` / `mailhog:1025` | ídem | SMTP (no relacionado con AMQP; se lista por completitud del bloque `spring`). |

> En el perfil `compose`, las credenciales del broker se sobreescriben con
> `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER` y `RABBITMQ_PASSWORD` (ver
> [`application-compose.yml`](../src/main/resources/application-compose.yml) y
> [`env.properties.example`](../env.properties.example)).

### Deshabilitar la mensajería (`CUENTAS_MESSAGING_ENABLED=false`)

Cuando la propiedad `cuentas.messaging.enabled` vale `false`:

- La configuración interna `MensajeriaRabbit` de `CuentasConfig` **no se activa**
  (`@ConditionalOnProperty(havingValue = "true", matchIfMissing = true)`): no se declaran
  exchanges, colas ni bindings, y no existe el listener de sanciones.
- Entra en juego [`LocalMessagingConfig`](../src/main/java/com/killerprotocol/cuentas/config/LocalMessagingConfig.java)
  (`@ConditionalOnProperty(havingValue = "false")`), que:
  1. Sustituye el `EventPublisher` por `LoggingEventPublisher`, que **serializa el evento y lo
     registra por log** en lugar de enviarlo a RabbitMQ (`evento jugador.registrado (sin broker, no enviado): {...}`), y emite un `log.warn` al arrancar.
  2. Registra un `HealthIndicator` que responde `UP` con el detalle
     `cuentas.messaging.enabled=false (broker no requerido)`, para que `/actuator/health`
     no marque el servicio como caído por falta de broker.

Con esto, el microservicio puede ejecutarse **sin RabbitMQ** (útil en desarrollo local),
manteniendo intactos los casos de uso HTTP; lo único que se pierde es la publicación de
`jugador.registrado` (queda en el log) y el consumo de `sancion.aplicada` (no hay listener).

---
