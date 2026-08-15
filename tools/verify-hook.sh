#!/usr/bin/env bash
# Verify the contacts-only patch's assumptions against a real Google Voice APK.
#
#   ./tools/verify-hook.sh /path/to/googlevoice.apk
#
# Answers four questions, in order of how badly a "no" hurts:
#   1. Does a ConnectionService subclass with onCreateIncomingConnection exist?  (patch target)
#   2. Is that ConnectionService self-managed?                                   (does the simpler
#                                                                                 CallScreeningService
#                                                                                 route work instead?)
#   3. Does the app already hold READ_CONTACTS?                                  (else the manifest
#                                                                                 needs a resource patch)
#   4. What package/version did we just inspect?                                 (compatibleWith)
set -euo pipefail

APK="${1:?usage: verify-hook.sh <googlevoice.apk>}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="${HERE}/../work/verify"
JADX="${HERE}/jadx/bin/jadx"
APKTOOL="${HERE}/apktool.jar"

[[ -f "$APK" ]]     || { echo "no such APK: $APK" >&2; exit 1; }
[[ -x "$JADX" ]]    || { echo "missing jadx at $JADX" >&2; exit 1; }
[[ -f "$APKTOOL" ]] || { echo "missing apktool at $APKTOOL" >&2; exit 1; }

mkdir -p "$OUT"

echo "=== 4. identity ==="
java -jar "$APKTOOL" d -s -f -o "$OUT/res" "$APK" >/dev/null 2>&1
grep -oE 'package="[^"]*"|versionName="[^"]*"' "$OUT/res/AndroidManifest.xml" | head -2 || true
grep -oE "versionName: .*" "$OUT/res/apktool.yml" 2>/dev/null | head -1 || true

echo
echo "=== 3. READ_CONTACTS already granted? ==="
if grep -q 'android.permission.READ_CONTACTS' "$OUT/res/AndroidManifest.xml"; then
  echo "YES - no manifest patch needed"
else
  echo "NO  - add a resource patch inserting <uses-permission android:name=\"android.permission.READ_CONTACTS\"/>"
fi

echo
echo "=== ConnectionService declaration ==="
grep -B2 -A6 'BIND_TELECOM_CONNECTION_SERVICE' "$OUT/res/AndroidManifest.xml" || \
  echo "none found - Google Voice may not expose a telecom ConnectionService on this build"

echo
echo "=== decompiling (slow, a few minutes) ==="
"$JADX" --no-res --no-debug-info -d "$OUT/src" "$APK" >/dev/null 2>&1 || true

echo
echo "=== 1. patch target: onCreateIncomingConnection ==="
# The framework signature survives obfuscation, so grep on it directly.
grep -rln 'Connection onCreateIncomingConnection' "$OUT/src/sources" 2>/dev/null | while read -r f; do
  echo "--- $f"
  grep -n 'class .*extends\|onCreateIncomingConnection' "$f" | head -5
done || echo "NOT FOUND - the fingerprint will not match; see README troubleshooting"

echo
echo "=== 2. self-managed? (decides whether CallScreeningService is a simpler option) ==="
if grep -rq 'CAPABILITY_SELF_MANAGED\|setCapabilities(.*SELF_MANAGED' "$OUT/src/sources" 2>/dev/null; then
  echo "SELF-MANAGED - CallScreeningService will NOT see these calls. This patch is the only route."
else
  echo "MANAGED (or capability set at runtime) - a CallScreeningService app would likely also work,"
  echo "with no patching at all. Worth testing before committing to the patch."
fi
