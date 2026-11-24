#!/usr/bin/env bash
# Source-only bootstrap, NOT the generated Gradle Wrapper (no wrapper JAR bundled).
# Fetches the fixed official Gradle distribution and verifies its published SHA-256.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
VERSION=8.9
CACHE="${GRADLE_USER_HOME:-$HOME/.gradle}/explorer-bootstrap"
BIN="$CACHE/gradle-$VERSION/bin/gradle"
if [[ ! -x "$BIN" ]]; then
  command -v curl >/dev/null && command -v unzip >/dev/null || { echo 'curl and unzip are required' >&2; exit 1; }
  mkdir -p "$CACHE"
  ZIP="$CACHE/gradle-$VERSION-bin.zip"
  curl --fail --location --retry 2 "https://services.gradle.org/distributions/gradle-$VERSION-bin.zip" -o "$ZIP"
  curl --fail --location --retry 2 "https://services.gradle.org/distributions/gradle-$VERSION-bin.zip.sha256" -o "$ZIP.sha256"
  EXPECTED="$(tr -d '[:space:]' < "$ZIP.sha256")"
  [[ "$EXPECTED" =~ ^[a-fA-F0-9]{64}$ ]] || { echo 'Invalid checksum response' >&2; exit 1; }
  if command -v sha256sum >/dev/null; then ACTUAL="$(sha256sum "$ZIP" | awk '{print $1}')"; else ACTUAL="$(shasum -a 256 "$ZIP" | awk '{print $1}')"; fi
  [[ "$EXPECTED" == "$ACTUAL" ]] || { echo 'Gradle checksum mismatch' >&2; exit 1; }
  unzip -oq "$ZIP" -d "$CACHE"
fi
cd "$ROOT"
exec "$BIN" "$@"
