#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ ${1:-} == watch ]]; then
    shift
    exec python3 -B scripts/watch_ui.py "$@"
fi
exec python3 -B scripts/dev.py "$@"
