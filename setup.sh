#!/usr/bin/env bash
# CoreDPC Universal Setup Launcher for macOS and Linux
DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" >/dev/null 2>&1 && pwd )"

has_working_python3() {
  local py_bin
  py_bin="$(command -v python3 2>/dev/null || true)"
  [ -n "$py_bin" ] || return 1
  if [ "$(uname -s)" = "Darwin" ] && [ "$py_bin" = "/usr/bin/python3" ]; then
    # Avoid triggering macOS GUI popup to install Xcode Command Line Tools
    xcode-select -p >/dev/null 2>&1 || return 1
  fi
  python3 -c "import sys; sys.exit(0 if sys.version_info >= (3, 7) else 1)" >/dev/null 2>&1
}

if has_working_python3; then
  exec python3 "$DIR/scripts/install_coredpc.py" "$@"
fi
# No Python: fall back to the pure-bash installer
exec bash "$DIR/scripts/install_coredpc.sh" "$@"
