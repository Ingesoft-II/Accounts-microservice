#!/bin/sh
# Punto de entrada de la imagen de Cuentas.

ENV_FILE="${CUENTAS_ENV_FILE:-/app/env.properties}"

if [ -f "$ENV_FILE" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    line=$(printf '%s' "$line" | tr -d '\r')
    case "$line" in
      ''|\#*) continue ;;
    esac
    key=${line%%=*}
    if [ "$key" = "$line" ]; then
      continue
    fi
    value=${line#*=}
    export "$key=$value"
  done < "$ENV_FILE"
  echo "cuentas: variables de estado leidas de $ENV_FILE"
else
  echo "cuentas: sin archivo $ENV_FILE; usando el entorno del contenedor"
fi

if [ -z "$SPRING_PROFILES_ACTIVE" ]; then
  export SPRING_PROFILES_ACTIVE=compose
  echo "cuentas: SPRING_PROFILES_ACTIVE no fijado; asumiendo 'compose'"
fi

exec "$@"
