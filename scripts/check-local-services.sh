#!/usr/bin/env bash
set -euo pipefail
repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
show_image=false
if (( $# == 1 )) && [[ $1 == --image ]]; then
  show_image=true
elif (( $# != 0 )); then
  echo "Usage: $0 [--image]" >&2
  exit 2
fi

containers=$(docker compose -f "$repo_root/deploy/compose.yaml" -p deploy ps --all \
  --format '{{.Service}}|{{.State}}|{{.Health}}|{{.Image}}')
declare -A status image
while IFS='|' read -r service state health tag; do
  [[ -n $service ]] || continue
  status[$service]=${health:-$state}
  image[$service]=${tag%@sha256:*}
done <<< "$containers"

probe() {
  curl --noproxy '*' --silent --max-time 3 "http://127.0.0.1:$1"
}

status[backend]=unavailable
if response=$(probe 8080/api/v1/health); then
  status[backend]=unhealthy
  if [[ $response =~ '"status"'[[:space:]]*:[[:space:]]*'"UP"' ]]; then
    status[backend]=healthy
  elif [[ $response =~ '"status"'[[:space:]]*:[[:space:]]*'"DEGRADED"' ]]; then
    status[backend]=degraded
  fi
fi
status[frontend]=unavailable
if response=$(probe 5173/) && [[ $response == *'/@vite/client'* ]]; then
  status[frontend]=running
fi

row() {
  printf '%-12s %-9s %-14s %-7s' "$1" "$2" "$3" "$4"
  if $show_image; then
    printf ' %s' "$5"
  fi
  printf '\n'
}
row SERVICE RUNTIME STATUS PORT IMAGE
row postgres Docker "${status[postgres]:-absent}" 5432 "${image[postgres]:--}"
row seaweedfs Docker "${status[seaweedfs]:-absent}" 8333 "${image[seaweedfs]:--}"
row nginx Docker "${status[nginx]:-absent}" 8088 "${image[nginx]:--}"
row backend Local "${status[backend]}" 8080 -
row frontend Local "${status[frontend]}" 5173 -
