#!/data/data/com.termux/files/usr/bin/bash
# Template: the app replaces __WORK__ and __OUT__ with quoted paths before running it in Termux.
WORK=__WORK__
OUT=__OUT__
LOG="$WORK/log.txt"
STATUS="$WORK/status.txt"

echo "RUNNING" > "$STATUS"

(
  set -e
  export DEBIAN_FRONTEND=noninteractive
  export NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=2048}"
  termux-wake-lock || true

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
  unzip -q -o "$WORK/input.zip" -d "$SRC"

  # Use the shallowest package.json (handles ZIPs that wrap the project in a folder).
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
  echo "==> Finished"
) > "$LOG" 2>&1
CODE=$?

termux-wake-unlock >/dev/null 2>&1 || true
if [ "$CODE" -eq 0 ]; then
  echo "SUCCESS" > "$STATUS"
else
  echo "FAILED:$CODE" > "$STATUS"
fi
exit "$CODE"
