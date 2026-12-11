#!/usr/bin/env bash
set -euo pipefail
repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
format='table {{.Service}}\t{{.Status}}\t{{.Ports}}'
if (( $# == 1 )) && [[ $1 == --image ]]; then
  format+='\t{{.Image}}'
elif (( $# != 0 )); then
  echo "Usage: $0 [--image]" >&2
  exit 2
fi

docker compose -f "$repo_root/deploy/compose.yaml" -p deploy ps --all --format "$format" |
  sed -E 's/@sha256:[[:xdigit:]]{64}([[:space:]]*)$/\1/'
