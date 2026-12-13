#!/bin/sh
# Увеличивает номер сборки в version.properties и печатает, как назвать APK.
# Использование: tools/bump-version.sh [--no-bump]   (--no-bump — просто показать текущий)
set -e
cd "$(dirname "$0")/.."
F=version.properties
cur=$(sed -n 's/^build=\([0-9][0-9]*\).*/\1/p' "$F")
[ -n "$cur" ] || { echo "version.properties: нет строки build=N" >&2; exit 1; }
if [ "$1" = "--no-bump" ]; then
  next=$cur
else
  next=$((cur + 1))
  # Переносимо: BSD sed (macOS) требует `-i ''`, GNU — без него.
  sed "s/^build=.*/build=$next/" "$F" > "$F.tmp" && mv "$F.tmp" "$F"
fi
echo "build=$next"
echo "APK: lucia-debug-$next.apk"
