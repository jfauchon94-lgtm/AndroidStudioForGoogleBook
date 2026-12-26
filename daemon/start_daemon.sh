#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORKSPACE_DIR="${1:-$(cd "$SCRIPT_DIR/../.." && pwd)}"
STATE_DIR="${HOME}/.cache/smallstudio-daemon"

exec python3 "$SCRIPT_DIR/studio_daemon.py" \
  --workspace "$WORKSPACE_DIR" \
  --state-dir "$STATE_DIR" \
  --host 0.0.0.0 \
  --port 8443 \
  --http
