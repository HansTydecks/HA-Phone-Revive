#!/bin/sh
# Baut die Android-4.4-Variante von TensorFlow Lite (libtflite19.so + libtflshim.so) für 32-Bit-ABIs.
# Android 4.4 exportiert getpagesize() nicht; TFLite 2.16.1 (aus dem AAR) braucht es.
# Lösung: kleine Ersatzbibliothek und ein Eintrag DT_NEEDED in einer Kopie der TFLite-Bibliothek.
# Voraussetzungen: clang, ld.lld, patchelf (pip install patchelf), das entpackte AAR in $1.
set -e
AAR_DIR=${1:?Pfad zum entpackten tensorflow-lite-2.16.1.aar}
OUT=${2:-../../android/app/src/main/jniLibs}
HERE=$(cd "$(dirname "$0")" && pwd)
for t in i686-linux-android:x86 armv7a-linux-androideabi:armeabi-v7a; do
  triple=${t%%:*}; abi=${t#*:}
  mkdir -p "$OUT/$abi"
  clang --target=$triple -O2 -fPIC -shared -nostdlib -fuse-ld=lld -Wl,-soname,libtflshim.so -Wl,--hash-style=both \
    -o "$OUT/$abi/libtflshim.so" "$HERE/shim.c"
  cp "$AAR_DIR/jni/$abi/libtensorflowlite_jni.so" "$OUT/$abi/libtflite19.so"
  patchelf --add-needed libtflshim.so --set-soname libtflite19.so "$OUT/$abi/libtflite19.so"
done
