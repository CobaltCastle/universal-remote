#!/usr/bin/env bash
# Runs ./gradlew in the current directory with the given arguments, and tries
# again if a download failed. Any other failure, such as a compile error or a
# failing test, ends at once and is never retried.
set -uo pipefail

attempts=${GRADLE_ATTEMPTS:-4}
wait=${GRADLE_RETRY_SECONDS:-20}
download_failed="could not resolve plugin artifact|Could not resolve all |Could not resolve [^ ]+:[^ ]+|Could not (GET|HEAD|download) |Failed to install the following Android SDK packages|Exception in thread \"main\" java\.(io|net)\."

errors=$(mktemp)
trap 'rm -f "$errors"' EXIT
refresh=()
for ((attempt = 1; ; attempt++)); do
  # Only errors are copied to the file, so that standard output can be redirected as usual.
  { ./gradlew ${refresh[@]+"${refresh[@]}"} "$@" 2>&1 >&3 | tee "$errors" >&2; } 3>&1
  status=$?
  if ((status == 0 || attempt >= attempts)) || ! grep -qE "$download_failed" "$errors"; then
    exit "$status"
  fi
  echo "::warning::A download failed (attempt $attempt of $attempts). Trying again in $wait seconds." >&2
  sleep "$wait"
  wait=$((wait * 2))
  # Gradle remembers what it did not find. Ask the repositories again.
  refresh=(--refresh-dependencies)
done
