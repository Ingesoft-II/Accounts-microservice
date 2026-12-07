# Deployment y Release — Killer Protocol Cuentas

**Propósito:** documentar el proceso de release y despliegue del microservicio Cuentas, incluyendo el pipeline de GitHub Actions, la construcción y publicación de imágenes Docker multiplataforma en GHCR, la firma con cosign y el despliegue local/producción.

## Flujo de Release

El proceso de release sigue un flujo basado en etiquetas semánticas estrictas:

1. **Crear etiqueta anotada** con formato `vX.Y.Z`:
   ```bash
   git tag -a v1.2.3 -m "Release 1.2.3"
   ```

2. **Subir la etiqueta** al repositorio:
   ```bash
   git push origin v1.2.3
   ```

3. **El pipeline se dispara automáticamente** solo con etiquetas que cumplan el patrón `^v[0-9]+\.[0-9]+\.[0-9]+$`.

> **Importante:** Las etiquetas que no cumplan el formato semántico estricto no activarán el pipeline de release.

## Pipeline (GitHub Actions)

El workflow `.github/workflows/release.yml` se compone de **3 jobs secuenciales**:

```mermaid
graph TD
    A["Push de etiqueta vX.Y.Z"] --> B["Job 1: release (validar tag + borrador)"]
    B --> C{"¿Tag coincide con vMAJOR.MINOR.PATCH?"}
    C -->|No| D["❌ Job falla: formato inválido"]
    C -->|Sí| E["Job 2: build (imagen multi-arquitectura + firma cosign)"]
    E --> F["Job 3: publish (borrador → release definitivo)"]
    F --> G["✅ Release publicado en GitHub"]
```

### Job 1: `release` — Validar y crear borrador del Release

**Responsabilidades:**
- Validar que la etiqueta cumpla el formato semver estricto `vMAJOR.MINOR.PATCH`
- Extraer la versión (sin la `v` inicial) y exponerla como output
- Crear un **borrador (draft)** del GitHub Release con notas generadas

**Pasos reales:**
1. **Checkout del código** (`actions/checkout@v4`)
2. **Validar formato de etiqueta** (bash script):
   - Verifica que `GITHUB_REF_NAME` coincida con `^v[0-9]+\.[0-9]+\.[0-9]+$`
   - Si no coincide, falla con error `::error::`
   - Extrae `VERSION="${TAG#v}"` y lo guarda en `$GITHUB_OUTPUT`
3. **Crear borrador del GitHub Release** (`gh release create`):
   - Genera notas con comandos de `docker pull` y despliegue
   - Crea el release en modo `--draft`
   - Título: `Cuentas $VERSION`

**Notas del release generadas:**

````markdown
## Cuentas 1.2.3

Microservicio de cuentas de Killer Protocol.

### Imagen publicada

```bash
docker pull ghcr.io/<org>/<repo>:v1.2.3
docker pull ghcr.io/<org>/<repo>:latest
```

### Despliegue

Actualizar la imagen en el compose de Platform y levantar:

```bash
IMAGE_TAG=v1.2.3 docker compose up -d
```
````

### Job 2: `build` — Construcción y publicación de imagen

**Responsabilidades:**
- Construir imagen Docker multiplataforma (linux/amd64, linux/arm64)
- Publicar en GitHub Container Registry (GHCR)
- Firmar la imagen con cosign (keyless, OIDC)
- Generar SBOM y provenance attestations

**Pasos reales:**
1. **Checkout del código** (`actions/checkout@v4`)
2. **Configurar QEMU** (`docker/setup-qemu-action@v3`):
   - Habilita emulación para construir arquitecturas no nativas
3. **Configurar Docker Buildx** (`docker/setup-buildx-action@v3`):
   - Habilita builds multiplataforma
4. **Login en GHCR** (`docker/login-action@v3`):
   - Registry: `ghcr.io`
   - Username: `${{ github.actor }}`
   - Password: `${{ github.token }}` (GITHUB_TOKEN nativo)
5. **Metadatos de imagen** (`docker/metadata-action@v5`):
   - Genera tags semver: `1.2.3`, `1.2`, `1`, `latest`
   - Aplica labels OCI:
     - `org.opencontainers.image.title=cuentas-service`
     - `org.opencontainers.image.description=Killer Protocol — Cuentas (registro, autenticación, JWT, sanciones)`
     - `org.opencontainers.image.licenses=SEE LICENSE IN REPO`
6. **Construir y publicar imagen** (`docker/build-push-action@v6`):
   - Plataformas: `linux/amd64,linux/arm64`
   - Caché: `type=gha` (GitHub Actions cache, mode=max)
   - Provenance: `mode=max` (attestations de build)
   - SBOM: `true` (Software Bill of Materials)
   - Push: `true` (publica en GHCR)
7. **Instalar cosign** (`sigstore/cosign-installer@v3`)
8. **Firmar la imagen** (keyless con OIDC de GitHub):
   - Firma por **digest** (inmutable): `cosign sign --yes "${REGISTRY}/${IMAGE_NAME}@${DIGEST}"`
   - Se firma cada tag generado (todos apuntan al mismo digest)

**Imagen publicada:**
```
ghcr.io/<organizacion>/<repo>:1.2.3
ghcr.io/<organizacion>/<repo>:1.2
ghcr.io/<organizacion>/<repo>:1
ghcr.io/<organizacion>/<repo>:latest
```

> **Nota:** las etiquetas de la imagen NO llevan el prefijo `v` (las genera `docker/metadata-action` desde la versión semántica), a diferencia de la tag del repositorio (`v1.2.3`) ni del tag en las notas del borrador.

### Job 3: `publish` — Publicar release definitivo

**Responsabilidades:**
- Convertir el borrador en release definitivo
- Comentar en el PR que originó la etiqueta (si existe)

**Pasos reales:**
1. **Publicar el borrador** (`gh release edit`):
   - Convierte `--draft` a `--draft=false`
   - Marca como `--latest`
2. **Comentar en PR** (best-effort):
   - Busca PRs fusionados en `main` cuyo `mergeCommit.oid` coincida con `$GITHUB_SHA`
   - Si existe, comenta: `🚀 Release \`v1.2.3\` publicada: imagen \`ghcr.io/<org>/<repo>:1.2.3\` disponible en GHCR.`

**Condicional:** El paso lleva `if: github.event.pull_request == null` (siempre cierto en eventos de tag). La búsqueda del PR es *best-effort*: si no encuentra ninguno, no falla el release.

## Imagen Docker

### Imagen publicada

```
ghcr.io/<organizacion>/<repo>:TAG
ghcr.io/<organizacion>/<repo>:latest
```

Donde `TAG` es la versión semántica sin prefijo `v` (ej. `1.2.3`), generada por los patrones `type=semver` del paso de metadatos.

### Dockerfile

El `Dockerfile` utiliza un build multi-etapa:

**Etapa 1: Build**
- Base: `maven:3.9-eclipse-temurin-21`
- Copia `pom.xml` y `.mvn/`
- Descarga dependencias con caché (`--mount=type=cache,target=/root/.m2`)
- Compila y empaqueta: `./mvnw -B -DskipTests package`
- Resultado: `/build/target/cuentas.jar` (finalName: `cuentas` según `pom.xml`)

**Etapa 2: Runtime**
- Base: `eclipse-temurin:21-jre`
- Instala `curl` (para healthcheck)
- Crea usuario/grupo `kp` (sin privilegios)
- Crea directorio `/keys` (para clave JWT persistente)
- Copia `target/cuentas.jar` → `/app/app.jar`
- Copia `docker-entrypoint.sh` → `/app/docker-entrypoint.sh`
- Usuario: `kp` (no root)
- Puerto expuesto: `8081` (configurable con `ARG PORT`)
- **Healthcheck:** `curl -fsS "http://localhost:${PORT}/actuator/health"`
- **Entrypoint:** `/app/docker-entrypoint.sh`
- **CMD:** `["java", "-jar", "/app/app.jar"]`

### Volúmenes

El contenedor monta dos volúmenes:

1. **`./env.properties:/app/env.properties:ro`** (read-only):
   - Archivo de configuración con variables de entorno
   - Parseado por `docker-entrypoint.sh` al iniciar
   - Si no existe, usa variables de entorno directas

2. **`cuentas-keys:/keys`** (persistente):
   - Almacena la clave privada RSA para firma JWT
   - Generada por `KeyStore` en el primer arranque
   - **CRÍTICO:** No perder este volumen (invalidaría todos los JWTs emitidos)

### docker-entrypoint.sh

El script de entrada realiza:

1. **Lee `env.properties`** (ruta configurable con `CUENTAS_ENV_FILE`, por defecto `/app/env.properties`)
2. **Parsea cada línea** `KEY=value`:
   - Ignora líneas vacías y comentarios (`#`)
   - Exporta cada variable de entorno
3. **Fallback a entorno del contenedor** si no existe el archivo
4. **Fija `SPRING_PROFILES_ACTIVE=compose`** si no está definida
5. **Ejecuta el CMD** (`exec "$@"`)

## Despliegue

### Despliegue local

Construir y levantar la pila completa (PostgreSQL, RabbitMQ, MailHog, Cuentas):

```bash
docker compose up -d --build
```

**Servicios levantados:**
- **postgres:** `postgres:16-alpine` (puerto 5432)
- **rabbitmq:** `rabbitmq:3-management-alpine` (puerto 15672 UI)
- **mailhog:** `mailhog/mailhog` (puerto 8025 UI)
- **cuentas:** imagen construida localmente (puerto 8081)

**Verificación:**
```bash
# Ver estado de contenedores
docker compose ps

# Ver logs del servicio
docker compose logs cuentas

# Healthcheck
curl http://localhost:8081/actuator/health
```

### Despliegue en Plataforma

1. **Actualizar la imagen** en el compose de Platform:
   ```yaml
   services:
     cuentas:
       image: ghcr.io/<organizacion>/<repo>:${IMAGE_TAG:-latest}
   ```

2. **Levantar con la versión deseada:**
   ```bash
   IMAGE_TAG=v1.2.3 docker compose up -d
   ```

   O editar el archivo `.env` o el compose directamente:
   ```yaml
   environment:
     IMAGE_TAG: v1.2.3
   ```

3. **Verificar el despliegue:**
   ```bash
   docker compose ps
   docker compose logs cuentas
   curl http://<host>:8081/actuator/health
   ```

## Seguridad de la Cadena de Suministro

### Firma cosign keyless

El pipeline firma cada imagen con **cosign** en modo keyless (OIDC de GitHub):

- **Qué se firma:** el **digest** de la imagen (inmutable)
- **Por qué:** cualquier etiqueta que apunte al digest queda implícitamente firmada
- **Cómo se verifica:** usando el certificado OIDC de GitHub Actions

### Verificar una imagen

Para verificar que una imagen fue firmada por este repositorio:

```bash
cosign verify \
  --certificate-identity-regexp='https://github.com/<org>/<repo>/.github/workflows/release.yml@refs/tags/v.*' \
  --certificate-oidc-issuer=https://token.actions.githubusercontent.com \
  ghcr.io/<organizacion>/<repo>@sha256:<digest>
```

**Salida esperada:**
```
Verification for ghcr.io/<org>/<repo>@sha256:... --
The following checks were performed on each of these signatures:
  - The cosign claims were validated
  - The signatures were verified against the specified public key
  - Any certificates were verified against the Fulcio roots of trust.
```

**Beneficios:**
- Garantiza que la imagen fue construida por el workflow legítimo
- Previene suplantación de imágenes
- Auditable: cualquier usuario puede verificar la procedencia

## Variables de Entorno del Workflow

| Variable | Origen | Descripción |
|----------|--------|-------------|
| `REGISTRY` | Definida en workflow | `ghcr.io` (GitHub Container Registry) |
| `IMAGE_NAME` | `${{ github.repository }}` | Nombre del repo (ej. `org/accounts-microservice`) |
| `GITHUB_TOKEN` | Nativo de GitHub Actions | Token para login en GHCR y crear releases |
| `COSIGN_EXPERIMENTAL` | `"1"` | Habilita modo keyless en cosign |

## Permisos del Workflow

El workflow requiere los siguientes permisos (ya son default en org):

```yaml
permissions:
  contents: write    # Crear releases y editar releases
  packages: write    # Publicar imágenes en GHCR
  id-token: write    # OIDC para firma cosign keyless
```

## Concurrency

El workflow usa concurrencia para evitar releases simultáneos del mismo tag:

```yaml
concurrency:
  group: release-${{ github.ref }}
  cancel-in-progress: false
```

## Troubleshooting

### Error: "La etiqueta no cumple el formato semver"

**Causa:** La etiqueta no coincide con `^v[0-9]+\.[0-9]+\.[0-9]+$`

**Solución:**
```bash
# Eliminar la etiqueta local y remota
git tag -d v1.2
git push origin :refs/tags/v1.2

# Crear con formato correcto
git tag -a v1.2.0 -m "Release 1.2.0"
git push origin v1.2.0
```

### Error: "denied: permission denied" al publicar en GHCR

**Causa:** Falta el permiso `packages: write` o el GITHUB_TOKEN expiró

**Solución:** Verificar que el workflow tenga los permisos correctos y que el token no haya expirado.

### Imagen no firmada

**Causa:** Falló el paso de firma con cosign

**Solución:** Verificar que el paso `Firmar la imagen` haya tenido éxito y que `COSIGN_EXPERIMENTAL=1` esté configurado.

---
