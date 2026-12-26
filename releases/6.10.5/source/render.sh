#!/usr/bin/env bash
set -eu
case "${1:-}" in
    tailsocks|birdsocks) ;;
    *) echo "Usage: bash render.sh tailsocks|birdsocks" >&2; exit 2 ;;
esac
d=$(dirname "$(realpath "$0")")
pkg=tailscaled; app=TailSocks; preset=emerald; args="Modifier, false, null"; bird=false
if [ "$1" = birdsocks ];then pkg=birdsocks; app=BirdSocks; preset=amber; args=""; bird=true;fi
version=$(sed -n 's/^VERSION_NAME=//p' version.properties)
path=app/src/screenshotTest/kotlin/io/github/bropines/$pkg/ui/ReleaseGraphic.kt
test -d "$(dirname "$path")" && test ! -e "$path" || { echo "Check the project and preview path: $path"; exit 1; }
activity=app/src/main/java/io/github/bropines/$pkg/ui/MainActivity.kt
work=$(mktemp -d)
cleanup() {
    rm -f "$path"
    if test -f "$work/edited" && cmp -s "$work/edited" "$activity"; then
        cp "$work/original" "$activity"
    fi
    rm -rf "$work"
}
trap cleanup EXIT
if [ "$bird" = true ] && grep -q '^private fun ProxyAddressCard()' "$activity"; then
    cp "$activity" "$work/original"
    sed 's/^private fun ProxyAddressCard()/internal fun ProxyAddressCard()/' "$activity" > "$work/edited"
    cp "$work/edited" "$activity"
fi
sed -e "s/@PACKAGE@/$pkg/g;s/@APP@/$app/g;s/@PRESET@/$preset/g;s/@VERSION@/$version/g;s/@ARGS@/$args/g;s/@BIRD@/$bird/g" "$d/ReleaseGraphic.kt.in" > "$path"
./gradlew :app:updateDebugScreenshotTest --tests '*ReleaseProxyBlock*' -PtargetAbi=arm64-v8a
for lang in en ru;do
 cp "$(ls -t app/src/screenshotTestDebug/reference/io/github/bropines/$pkg/ui/ReleaseGraphicKt/ReleaseProxyBlock_${lang}_*_0.png | head -1)" "$d/$pkg-$lang.png"
done
