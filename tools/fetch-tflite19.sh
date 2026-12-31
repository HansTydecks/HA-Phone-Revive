#!/usr/bin/env bash
# Erzeugt die Android-4.4-Variante von TensorFlow Lite (libtflite19.so + libtflshim.so)
# aus dem offiziellen AAR (Apache-2.0). Siehe tools/tflite19/build.sh.
# Braucht: curl, unzip, clang, ld.lld, patchelf (pip install patchelf)
set -euo pipefail
VERSION="2.16.1"
SHA256="${TFLITE_SHA256:-34b065817e294e7dd3569504e8b9454938ceae453b6a459da54d5f6e45d3c94e}"
URL="https://maven-central.storage-download.googleapis.com/maven2/org/tensorflow/tensorflow-lite/$VERSION/tensorflow-lite-$VERSION.aar"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
echo "Lade $URL"
curl -fsSL --retry 3 -o "$WORK/tfl.aar" "$URL"
echo "$SHA256  $WORK/tfl.aar" | sha256sum -c -
mkdir -p "$WORK/aar" && unzip -q "$WORK/tfl.aar" 'jni/*' -d "$WORK/aar"
"$ROOT/tools/tflite19/build.sh" "$WORK/aar" "$ROOT/android/app/src/main/jniLibs"
ls -la "$ROOT"/android/app/src/main/jniLibs/{x86,armeabi-v7a}/libtfl*
