#!/usr/bin/env bash
set -eu
d=$(dirname "$(realpath "$0")")
path=app/src/screenshotTest/kotlin/io/github/bropines/tailscaled/ui/ReleaseGraphic.kt
test ! -e "$path"
trap 'rm -f "$path"' EXIT
sed 's/@PACKAGE@/tailscaled/g;s/@APP@/TailSocks/g;s/@PRESET@/emerald/g;s/@VERSION@/7.0.0/g;s/@BIRD@/false/g' "$d/ReleaseGraphic.kt.in" > "$path"
./gradlew :app:updateDebugScreenshotTest --tests '*ReleaseTailShare*' -PtargetAbi=arm64-v8a
for lang in en ru;do
 cp "$(ls -t app/src/screenshotTestDebug/reference/io/github/bropines/tailscaled/ui/ReleaseGraphicKt/ReleaseTailShare_${lang}_*_0.png | head -1)" "$d/tailshare-$lang.png"
done
