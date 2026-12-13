#!/usr/bin/env bash
# Keep existing launchers that invoke this file with sh working.
if [ -z "${BASH_VERSION:-}" ]; then exec bash "$0" "$@"; fi
set -e
repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$repo_root"

export SDKMAN_DIR="${SDKMAN_DIR:-$HOME/.sdkman}"
if [[ -f .sdkmanrc && -s "$SDKMAN_DIR/bin/sdkman-init.sh" ]]; then
  source "$SDKMAN_DIR/bin/sdkman-init.sh"
  # Auto-env may have already loaded this project during initialization.
  [[ ${SDKMAN_ENV:-} == "$PWD" ]] || sdk env
fi
set -u

# Use Compose's dotenv parser and shell precedence without executing .env as shell code.
config=$(docker compose -f deploy/compose.yaml -p deploy config --environment)
while IFS= read -r entry; do
  case "$entry" in
    MOJIE_*=*) export "$entry" ;;
  esac
done <<ENV
$config
ENV
unset config entry

export MOJIE_DB_URL=jdbc:postgresql://127.0.0.1:5432/mojie
export MOJIE_DB_USER=mojie
export MOJIE_DB_PASSWORD="${MOJIE_DB_PASSWORD:-mojie_dev_only}"
export MOJIE_S3_ENDPOINT=http://127.0.0.1:8333
export MOJIE_S3_BUCKET=mojie
export MOJIE_S3_ACCESS_KEY="${MOJIE_S3_ACCESS_KEY:-mojie_dev}"
export MOJIE_S3_SECRET_KEY="${MOJIE_S3_SECRET_KEY:-mojie_dev_secret}"
export MOJIE_BIND_HOST=127.0.0.1 MOJIE_PORT=8080 MOJIE_SESSION_SECURE=false

cd backend
exec mvn spring-boot:run
