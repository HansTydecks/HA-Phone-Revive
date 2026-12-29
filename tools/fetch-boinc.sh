#!/usr/bin/env bash
# Holt den offiziellen BOINC-Client (LGPL-3.0) aus dem von F-Droid gebauten BOINC-APK
# und legt ihn als lib/<abi>/libboinc.so in die App. Android führt Programme
# zuverlässig nur aus dem Bibliotheksverzeichnis der App aus.
#
# Quelltext des Clients: https://github.com/BOINC/boinc (Tag client_release/8.2/8.2.9)
set -euo pipefail

VERSION_CODE="${BOINC_VERSION_CODE:-80209}"
SHA256="${BOINC_SHA256:-5dae73c8f31dc760b4f856f996b99b45fc4055a75f5db96544adbfe3bdece963}"
URL="https://f-droid.org/repo/edu.berkeley.boinc_${VERSION_CODE}.apk"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android/app/src/main"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "Lade $URL"
curl -fsSL --retry 3 -o "$WORK/boinc.apk" "$URL"
if [ -n "$SHA256" ] && [ "$SHA256" != "skip" ]; then
  echo "$SHA256  $WORK/boinc.apk" | sha256sum -c -
fi

mkdir -p "$WORK/x"
unzip -q -o "$WORK/boinc.apk" 'assets/*/boinc' 'assets/ca-bundle.crt' -d "$WORK/x"

for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  src="$WORK/x/assets/$abi/boinc"
  [ -f "$src" ] || { echo "Fehlt: $abi"; continue; }
  mkdir -p "$APP/jniLibs/$abi"
  install -m 0755 "$src" "$APP/jniLibs/$abi/libboinc.so"
  echo "  $abi: $(du -h "$APP/jniLibs/$abi/libboinc.so" | cut -f1)"
done

mkdir -p "$APP/assets/boinc"
install -m 0644 "$WORK/x/assets/ca-bundle.crt" "$APP/assets/boinc/ca-bundle.crt"
echo "Fertig. Jetzt die App bauen: cd android && gradle :app:assembleRelease"
