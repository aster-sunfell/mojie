#!/bin/sh
set -eu
repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$repo_root/web"
# npm refreshes its installed lockfile on both npm ci and npm install.
installed=node_modules/.package-lock.json
if [ ! -x node_modules/.bin/vite ] || [ ! -f "$installed" ] ||
   [ package.json -nt "$installed" ] || [ package-lock.json -nt "$installed" ]; then
  npm ci --prefer-offline --no-audit
fi
exec npm run dev -- --port 5173 --strictPort
