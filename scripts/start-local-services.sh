#!/bin/sh
set -eu
repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
exec docker compose -f "$repo_root/deploy/compose.yaml" -p deploy up -d --wait postgres seaweedfs nginx
