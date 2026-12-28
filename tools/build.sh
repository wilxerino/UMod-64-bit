#!/bin/bash
# Build the UMod APK. Works on Linux, macOS and Windows (Git Bash); see tools/build.py for everything it does.
# usage: build.sh OFFICIAL.apk UMOD.apk OUT.apk [shell | classic [THEME | BG_HEX[:BG2_HEX] TILE_HEX]]
#   shell (default)  our own UI, the game's engine only plays the songs
#   classic          the original game UI (ads/promos removed, 120 Hz fix), optionally with a competitive theme
# PYTHON=/path/to/python chooses the interpreter (classic themes need Pillow in it).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
if command -v cygpath >/dev/null; then HERE="$(cygpath -m "$HERE")"; fi
for py in ${PYTHON:+"$PYTHON"} python3 python; do  # Windows has a python3 that only opens the Store
  if "$py" -c 'import sys; sys.exit(sys.version_info < (3, 9))' 2>/dev/null; then exec "$py" -I -X utf8 "$HERE/build.py" "$@"; fi
  if [ -n "${PYTHON:-}" ]; then break; fi
done
echo "Python 3.9 or newer not found${PYTHON:+ at PYTHON=$PYTHON}" >&2; exit 1
