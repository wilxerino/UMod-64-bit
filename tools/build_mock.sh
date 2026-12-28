#!/bin/bash
# Build the UI on its own as umod.mock, above a simulated engine (shell/mock).
# usage: build_mock.sh MERGED.apk OUT.apk KEYSTORE KEYSTORE_PASSWORD [WORKDIR]
#   MERGED.apk supplies the few engine assets the UI reads. ANDROID_HOME must hold platforms/android-34 and build-tools.
#   WORKDIR (kept between runs) caches those assets, so later builds take a few seconds.
set -euo pipefail
MERGED="$1" OUT="$2" KS="$3" PASS="$4" WORK="${5:-}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
[ -n "$WORK" ] || { WORK="$(mktemp -d)"; trap 'rm -rf -- "${WORK:?}"' EXIT; }
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/android-34/android.jar"
PY="${PYTHON:-python3}"
mkdir -p "$WORK"; rm -rf "$WORK/classes" "$WORK/dex"; mkdir -p "$WORK/classes" "$WORK/dex"
if command -v cygpath >/dev/null; then HERE="$(cygpath -m "$HERE")" WORK="$(cygpath -m "$WORK")"; fi

[ -f "$HERE/shell/assets/umod/songs.json" ] || "$PY" -I "$HERE/tools/song_index.py" "$MERGED" "$HERE/shell/assets/umod/songs.json"
find "$HERE/shell/src/umod/"{app/Shell.java,engine/Engine.java,ui,skin,song} "$HERE/shell/mock/src" -name '*.java' > "$WORK/sources.txt"
javac -nowarn -Xlint:-options --release 8 -encoding UTF-8 -cp "$JAR" -d "$WORK/classes" "@$WORK/sources.txt"
(cd "$WORK/classes" && jar cf ../classes.jar .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --min-api 21 --lib "$JAR" --output "$WORK/dex" "$WORK/classes.jar"
"$BT/aapt2" link -o "$WORK/base.apk" -I "$JAR" --manifest "$HERE/shell/mock/AndroidManifest.xml"
"$PY" -I - "$MERGED" "$WORK" "$HERE/shell/assets" <<'EOF'
import os, sys, zipfile
merged, work, ours = sys.argv[1:]
KEEP = ("assets/res/song/", "assets/res/music/", "assets/res/gameImage/", "assets/res/UI/Prop/")
with zipfile.ZipFile(f"{work}/unaligned.apk", "w", zipfile.ZIP_DEFLATED) as out:
    with zipfile.ZipFile(f"{work}/base.apk") as z:
        for i in z.infolist(): out.writestr(i, z.read(i))
    out.write(f"{work}/dex/classes.dex", "classes.dex")
    for d, _, fs in os.walk(ours):
        for f in fs:
            p = os.path.join(d, f)
            out.write(p, "assets/" + os.path.relpath(p, ours).replace(os.sep, "/"))
    with zipfile.ZipFile(merged) as z:
        for i in z.infolist():
            if i.filename.startswith(KEEP): out.writestr(i, z.read(i), zipfile.ZIP_STORED if i.filename.endswith(".mp3") else None)
EOF
"$BT/zipalign" -f 4 "$WORK/unaligned.apk" "$WORK/aligned.apk"
java -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass "pass:$PASS" --out "$OUT" "$WORK/aligned.apk"
echo "built $OUT"
