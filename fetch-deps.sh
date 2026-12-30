#!/usr/bin/env bash
# Fetch the binary libraries this app builds against, from their
# official sources, pinned by SHA-256. They are not stored in this
# repository (text-only snapshot). Re-running is safe: files whose
# hash already matches are skipped. Requires: curl, sha256sum.
set -euo pipefail
cd "$(dirname "$0")"

fetch() {  # dest url sha256
  if [ -f "$1" ] && echo "$3  $1" | sha256sum -c - >/dev/null 2>&1; then
    echo "ok (cached) $1"; return
  fi
  echo "==> $1"
  mkdir -p "$(dirname "$1")"
  curl -fsSL --retry 3 -o "$1.part" "$2"
  echo "$3  $1.part" | sha256sum -c -
  mv "$1.part" "$1"
}

# Gradle Wrapper jar for Gradle 8.9, from the official gradle/gradle
# repository at the v8.9.0 tag. Only needed for ./gradlew / Android
# Studio; ./build.sh does not use Gradle and needs no fetch.
fetch "gradle/wrapper/gradle-wrapper.jar" \
  "https://raw.githubusercontent.com/gradle/gradle/v8.9.0/gradle/wrapper/gradle-wrapper.jar" \
  "498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17"

echo "All dependencies present and verified."
