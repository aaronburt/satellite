#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, and runs it again only when the failure looks like a
# download problem (HTTP 429/5xx from Maven Central, a timeout, a dropped connection). A test that
# genuinely fails is never retried, so this cannot hide a real regression.
#
# Gradle skips tasks that already passed, so a retry only repeats the work that was cut short.
#
# Usage: gradle-retry.sh <gradle args...>      (MAX_ATTEMPTS and BACKOFF_SECONDS can be overridden)
set -uo pipefail

max_attempts="${MAX_ATTEMPTS:-3}"
backoff="${BACKOFF_SECONDS:-60}"
network_failure='HTTP response code: (429|5[0-9][0-9])|Failed to fetch maven artifact|Could not (resolve|download|GET|HEAD)|Read timed out|Connect timed out|Connection reset|Remote host terminated|Premature end of'

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

for ((attempt = 1; attempt <= max_attempts; attempt++)); do
  ./gradlew "$@" 2>&1 | tee "$log"
  status="${PIPESTATUS[0]}"
  if [[ "$status" -eq 0 ]]; then
    exit 0
  fi
  if ! grep -Eq "$network_failure" "$log"; then
    echo "::error::Gradle failed and the log shows no download problem, so it is not being retried."
    exit "$status"
  fi
  if ((attempt == max_attempts)); then
    echo "::error::Gradle still hit a download problem after ${max_attempts} attempts."
    exit "$status"
  fi
  wait=$((backoff * attempt))
  echo "::warning::Download problem on attempt ${attempt}/${max_attempts}; trying again in ${wait}s."
  sleep "$wait"
done
