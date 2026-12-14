#!/bin/sh
# Linux host tests. Use the JDK's JNI headers, no Android device required.
set -eu
cd "$(dirname "$0")"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
jni=../../main/jni
: "${JAVA_HOME:?Set JAVA_HOME to a JDK}"
cc -std=gnu11 -ffunction-sections -fdata-sections -Wl,--gc-sections -pthread \
   -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$jni" -I"$jni/hev-socks5-tunnel/src" \
   hev-worker.c -o "$out/hev"
"$out/hev"
cc -std=gnu99 -ffunction-sections -fdata-sections -Wl,--gc-sections \
   -fsanitize=undefined -fno-sanitize-recover=all -I"$jni/byedpi/byedpi_core" \
   parser-bounds.c -o "$out/parser"
"$out/parser"
cc -std=gnu11 -ffunction-sections -fdata-sections -Wl,--gc-sections -pthread \
   -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$jni/byedpi" -I"$jni/byedpi/byedpi_core" \
   byedpi-stop.c -o "$out/byedpi-stop"
"$out/byedpi-stop"
