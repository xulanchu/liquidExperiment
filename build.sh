#!/usr/bin/env bash
# Build LiquidGlass14 (generic framework, libxposed API 102) with the
# desktop-entry settings UI retained in the manifest.
# Adapted from lengroo/pdd-LiquidGlass (MIT) build.sh; reuses the toolchain
# its setup-tools.sh downloaded into ../research/pdd-LiquidGlass/tools
# (user approved running the upstream scripts on 2026-12-21).
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOL_ROOT="${TOOL_ROOT:-$PROJ/../research/pdd-LiquidGlass/tools}"
OUT="$PROJ/build"
VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$PROJ/AndroidManifest.xml")"

PLATFORM="$TOOL_ROOT/plat/android-34/android.jar"
BT="$TOOL_ROOT/bt/android-14"
XAPI="$TOOL_ROOT/xapi/classes.jar"

for f in "$PLATFORM" "$BT/aapt2" "$BT/lib/d8.jar" "$XAPI"; do
    [ -e "$f" ] || { echo "missing: $f (run upstream setup-tools.sh first)" >&2; exit 1; }
done

if [ -f "$TOOL_ROOT/java-home.txt" ]; then
    JAVA_HOME="$(cat "$TOOL_ROOT/java-home.txt")"
    export JAVA_HOME
    export PATH="$JAVA_HOME/bin:$PATH"
fi
command -v javac >/dev/null 2>&1 || { echo "no javac on PATH" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/stage"

echo "[1/7] javac"
find "$PROJ/src" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 --release 11 -Xlint:-options \
    -classpath "$PLATFORM:$XAPI" \
    -d "$OUT/classes" \
    @"$OUT/sources.txt"

echo "[2/7] jar + d8"
(cd "$OUT/classes" && jar cf "$OUT/classes.jar" .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --release --lib "$PLATFORM" --min-api 26 \
    --output "$OUT/dex" \
    "$OUT/classes.jar"

echo "[3/7] aapt2 compile/link"
"$BT/aapt2" compile --dir "$PROJ/res" -o "$OUT/res.zip"
"$BT/aapt2" link \
    -o "$OUT/base.apk" \
    -I "$PLATFORM" \
    --manifest "$PROJ/AndroidManifest.xml" \
    "$OUT/res.zip"

echo "[4/7] inject classes.dex + META-INF/xposed"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
cp "$OUT/dex/classes.dex" "$OUT/stage/classes.dex"
cp -r "$PROJ/META-INF" "$OUT/stage/"
python3 - "$OUT/stage" "$OUT/unsigned.apk" <<'PYZIP'
import os, sys, zipfile
stage, apk = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a') as z:
    z.write(os.path.join(stage, 'classes.dex'), 'classes.dex',
            compress_type=zipfile.ZIP_DEFLATED)
    for root, _, files in os.walk(os.path.join(stage, 'META-INF')):
        for f in sorted(files):
            full = os.path.join(root, f)
            z.write(full, os.path.relpath(full, stage),
                    compress_type=zipfile.ZIP_DEFLATED)
PYZIP

echo "[5/7] zipalign"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/7] sign"
# Prefer the project's own release keystore (../signing, git-ignored,
# password in a sibling 600-perm file, never committed or logged).
# Fall back to the debug keystore only if it is missing, with a warning:
# debug-signed builds cannot upgrade release-signed installs.
SIGN_DIR="${SIGN_DIR:-$PROJ/../signing}"
KS="$SIGN_DIR/liquidExperiment.keystore"
KS_ALIAS="liquidExperiment"
if [ -f "$KS" ] && [ -f "$SIGN_DIR/keystore-password.txt" ]; then
    KS_PASS="$(cat "$SIGN_DIR/keystore-password.txt")"
    echo "signing with release keystore (alias $KS_ALIAS)"
else
    echo "WARNING: release keystore not found in $SIGN_DIR, falling back to debug keystore" >&2
    KS="$TOOL_ROOT/debug.keystore"
    KS_ALIAS="androiddebugkey"
    KS_PASS="android"
    if [ ! -f "$KS" ]; then
        keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" \
            -keypass "$KS_PASS" -alias androiddebugkey \
            -keyalg RSA -keysize 2048 -validity 10000 \
            -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
    fi
fi
export KS_PASS
FINAL="$PROJ/LiquidExperiment-v$VERSION.apk"
rm -f "$FINAL" "$FINAL.idsig"
# --min-sdk-version 21 at signing time only: with manifest minSdk 33
# apksigner would otherwise drop the v1/v2 signatures as unneeded.
# The manifest minSdk stays 33; this just keeps V1+V2+V3 all present.
java -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
    --ks "$KS" --ks-pass env:KS_PASS --key-pass env:KS_PASS \
    --ks-key-alias "$KS_ALIAS" --min-sdk-version 21 \
    --v1-signing-enabled true --v2-signing-enabled true \
    --v3-signing-enabled true --v4-signing-enabled false \
    --out "$FINAL" "$OUT/aligned.apk"
unset KS_PASS

echo "[7/7] verify"
LANG=C.UTF-8 java -Dfile.encoding=UTF-8 -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool verify \
    --verbose --print-certs --min-sdk-version 21 "$FINAL" \
    | grep -E 'Verified using|Signer #1 certificate (DN|SHA-256)'
"$BT/aapt2" dump badging "$FINAL" | grep -E "package:|application-label:|launchable-activity:"
ls -la "$FINAL"
