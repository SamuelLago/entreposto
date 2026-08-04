#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME="${B2B_PROFILE:-b2b-demo}"
case "$COMPOSE_PROJECT_NAME" in
  b2b-demo) export HTTPS_PORT=8443 ;;
  b2b-eval) export HTTPS_PORT=8444 ;;
  *) printf '%s\n' 'Use B2B_PROFILE=b2b-demo ou B2B_PROFILE=b2b-eval.' >&2; exit 1 ;;
esac

command="${1:-up}"
if [[ "$command" == reset-evaluation && "$COMPOSE_PROJECT_NAME" != b2b-eval ]]; then
  printf '%s\n' 'A restauração é exclusiva do perfil b2b-eval.' >&2
  exit 1
fi
if ! docker compose version >/dev/null 2>&1; then
  printf '%s\n' 'Docker com o plugin Compose é necessário.' >&2
  exit 1
fi

umask 077
mkdir -p .local/tls
touch .local/config.env
chmod 600 .local/config.env
secret_keys=(
  ROOT_PASSWORD JWT_SECRET INTERNAL_SECRET RABBIT_PASSWORD
  COMMERCIAL_APP_PASSWORD CATALOG_APP_PASSWORD PAYMENT_APP_PASSWORD
  COMMERCIAL_OWNER_PASSWORD CATALOG_OWNER_PASSWORD PAYMENT_OWNER_PASSWORD
)
for key in "${secret_keys[@]}"; do
  if ! grep -q "^${key}=" .local/config.env; then
    value="$(openssl rand -hex 32)"
    printf '%s=%s\n' "$key" "$value" >> .local/config.env
  fi
  # Compose dá prioridade ao ambiente do processo sobre --env-file.
  unset "$key"
done

case "$command" in
  up|reset-evaluation)
    if [[ ! -s .local/tls/key.pem || ! -s .local/tls/cert.pem ]] ||
       ! openssl x509 -in .local/tls/cert.pem -noout -checkend 0 >/dev/null 2>&1; then
      openssl req -x509 -newkey rsa:2048 -nodes \
        -keyout .local/tls/key.pem -out .local/tls/cert.pem -days 365 \
        -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' >/dev/null
    fi
    chmod 600 .local/tls/key.pem
    ;;
esac

compose=(docker compose --env-file .local/config.env)
case "$command" in
  up) "${compose[@]}" up -d --build --wait --wait-timeout 300 ;;
  down) "${compose[@]}" down ;;
  status) "${compose[@]}" ps ;;
  logs) "${compose[@]}" logs --tail 100 "${2:-commercial}" ;;
  reset-evaluation)
    "${compose[@]}" down -v
    "${compose[@]}" up -d --wait --wait-timeout 300
    ;;
  *) "${compose[@]}" "$@" ;;
esac
