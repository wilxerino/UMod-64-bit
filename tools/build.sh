#!/bin/bash
# Build UMod content on official Piano Tiles 2 3.1.0.1132 (64-bit) with the 120 Hz speed fix.
# usage: build.sh OFFICIAL.apk UMOD.apk OUT.apk [normal | THEME | BG_HEX[:BG2_HEX] TILE_HEX]   (see modernize_assets.py)
#   normal (default) = original look (ads/promos removed, 120 Hz fix); anything else = competitive mode with that theme
# Needs Pillow for the theme step: PYTHON=/path/to/venv/bin/python (default python3).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
OFFICIAL="$1" UMOD="$2" OUT="$3"; shift 3
PY="${PYTHON:-python3}"
BT="$HOME/Library/Android/sdk/build-tools/37.0.0"
export JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
WORK="$(mktemp -d)"; trap 'rm -rf -- "${WORK:?}"' EXIT
LIB=lib/arm64-v8a/libcocos2dcpp.so
# Signing key: keep the same one for every build, or updates won't install over the app (never commit it).
KS="${UMOD_KEYSTORE:-$HERE/umod-port.jks}" KSPASS="${UMOD_KEYSTORE_PASS:-$HERE/umod-port.pass}"
if [ ! -f "$KS" ]; then
  (umask 077; openssl rand -hex 16 > "$KSPASS")
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -storepass:file "$KSPASS" -alias umod \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=UMod 64-bit port" >/dev/null
  echo "created new signing key $KS"
fi

python3 -I "$HERE/merge_umod.py" "$OFFICIAL" "$UMOD" "$WORK/merged0.apk"
python3 -I "$HERE/declutter_assets.py" "$WORK/merged0.apk" "$WORK/merged1.apk"
if [ "${1:-normal}" = normal ]; then mv "$WORK/merged1.apk" "$WORK/merged.apk"  # original look, no comp restyle
else "$PY" -I "$HERE/modernize_assets.py" "$WORK/merged1.apk" "$WORK/merged.apk" "$@"; fi
unzip -q -o "$OFFICIAL" "$LIB" -d "$WORK/orig"
python3 -I "$HERE/patch_120hz.py" "$WORK/orig/$LIB" "$WORK/lib120.so"
python3 -I "$HERE/patch_declutter.py" "$WORK/lib120.so" "$WORK/libcocos2dcpp.so" >/dev/null
python3 -I - "$WORK/merged.apk" "$WORK/libcocos2dcpp.so" "$WORK/patched.apk" "$LIB" <<'EOF'
import sys, zipfile
src, lib, dst, name = sys.argv[1:5]
with zipfile.ZipFile(src) as zi, zipfile.ZipFile(dst, "w") as zo:
    for info in zi.infolist():
        zo.writestr(info, open(lib, "rb").read() if info.filename == name else zi.read(info))
EOF
"$BT/zipalign" -f -P 16 4 "$WORK/patched.apk" "$WORK/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass file:"$KSPASS" --ks-key-alias umod --out "$OUT" "$WORK/aligned.apk" 2>/dev/null
"$BT/apksigner" verify "$OUT" 2>/dev/null && echo "built $OUT"
