#!/usr/bin/env bash
# Fetch the pinned libbox AAR (sing-box v1.14.10) used by :app.
# Usage: scripts/fetch-libbox.sh [output-path]
set -euo pipefail

VERSION="1.14.10"
URL="https://github.com/singbox-libbox/libbox-android/releases/download/${VERSION}/libbox.aar"
SHA256="f5cc11c29327651560d78cb1d70d46625d9da042c72099148e97b1215eca0fa7"
OUT="${1:-$(cd "$(dirname "$0")/.." && pwd)/app/libs/libbox.aar}"

mkdir -p "$(dirname "$OUT")"

if [ -f "$OUT" ]; then
  CURRENT="$(sha256sum "$OUT" | awk '{print $1}')"
  if [ "$CURRENT" = "$SHA256" ]; then
    echo "libbox.aar already present and verified ($SHA256)"
    exit 0
  fi
  echo "existing $OUT has a different checksum, re-downloading"
fi

echo "Downloading libbox.aar (${VERSION})..."
TMP="${OUT}.download"
curl -fL --retry 3 --connect-timeout 20 -o "$TMP" "$URL"
ACTUAL="$(sha256sum "$TMP" | awk '{print $1}')"
if [ "$ACTUAL" != "$SHA256" ]; then
  rm -f "$TMP"
  echo "checksum mismatch: expected $SHA256, got $ACTUAL" >&2
  exit 1
fi
mv "$TMP" "$OUT"
echo "libbox.aar verified ($SHA256)"
