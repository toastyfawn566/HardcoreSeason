#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
server="$root/server"

if [[ ! -f "$server/paper.jar" ]]; then
  echo "Paper is not set up yet. Run ./scripts/setup-server.sh" >&2
  exit 1
fi

cd "$server"
exec java -Xms2G -Xmx4G -jar paper.jar --nogui "$@"
