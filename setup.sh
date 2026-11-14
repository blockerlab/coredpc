#!/usr/bin/env bash
# CoreDPC Universal Setup Launcher for macOS and Linux
DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" >/dev/null 2>&1 && pwd )"
if command -v python3 >/dev/null 2>&1; then
  exec python3 "$DIR/scripts/install_coredpc.py" "$@"
fi
# No Python: fall back to the pure-bash installer
exec bash "$DIR/scripts/install_coredpc.sh" "$@"
