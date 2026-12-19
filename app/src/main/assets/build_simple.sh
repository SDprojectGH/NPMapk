#!/data/data/com.termux/files/usr/bin/bash
# Template: the app replaces __ZIP__ and __OUT__ with quoted paths. Output is shown in this terminal.
ZIP=__ZIP__
OUT=__OUT__

set -e
export DEBIAN_FRONTEND=noninteractive
export NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=2048}"
termux-wake-lock || true

if [ ! -f "$ZIP" ]; then
  echo "ERROR: ZIP not found: $ZIP"
  echo "Run termux-setup-storage once and check the ZIP path."
  exit 1
fi

echo "==> Checking prerequisites (nodejs, npm, unzip)"
if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1 || ! command -v unzip >/dev/null 2>&1; then
  echo "==> Installing prerequisites (first run only, this can take a few minutes)"
  apt-get update
  apt-get -y -o Dpkg::Options::="--force-confold" upgrade
  apt-get -y -o Dpkg::Options::="--force-confold" install nodejs unzip
fi
echo "node $(node -v) / npm $(npm -v)"

SRC="$HOME/rdb-src"
rm -rf "$SRC"
mkdir -p "$SRC"
echo "==> Extracting ZIP"
unzip -q -o "$ZIP" -d "$SRC"

PKG_JSON=$(find "$SRC" -maxdepth 4 -name package.json -not -path '*/node_modules/*' -not -path '*/__MACOSX/*' | awk '{ print length, $0 }' | sort -n | head -n 1 | cut -d' ' -f2-)
if [ -z "$PKG_JSON" ]; then
  echo "ERROR: package.json was not found in the ZIP"
  exit 2
fi
cd "$(dirname "$PKG_JSON")"
echo "==> Project folder: $(pwd)"

echo "==> npm i"
npm i

echo "==> npm run build"
npm run build

if [ ! -d dist ]; then
  echo "ERROR: the build finished but no dist folder was created"
  exit 3
fi

echo "==> Saving dist to $OUT/dist"
mkdir -p "$OUT"
rm -rf "$OUT/dist"
cp -r dist "$OUT/dist"
termux-wake-unlock >/dev/null 2>&1 || true
echo
echo "DONE. dist saved to: $OUT/dist"
