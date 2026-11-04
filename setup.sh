#!/usr/bin/env bash
# BlockerDPC Universal Setup Launcher for macOS and Linux
DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" >/dev/null 2>&1 && pwd )"
python3 "$DIR/scripts/install_blockerdpc.py" "$@"
