#!/usr/bin/env bash
# Checks gradle-retry.sh against a stand-in ./gradlew: retries a download failure, not a test failure.
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/gradle-retry.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"

# The stand-in prints what MODE says and counts how often it ran.
cat > gradlew <<'STUB'
#!/usr/bin/env bash
n=$(( $(cat runs 2>/dev/null || echo 0) + 1 ))
echo "$n" > runs
case "$MODE" in
  ok) exit 0 ;;
  flaky-network) if [[ "$n" -lt 3 ]]; then echo "java.io.IOException: Server returned HTTP response code: 429 for URL: x"; exit 1; fi; exit 0 ;;
  always-network) echo "Failed to fetch maven artifact org.robolectric:android-all"; exit 1 ;;
  test-failure) echo "SomeTest > it works FAILED"; exit 1 ;;
esac
STUB
chmod +x gradlew

run() { rm -f runs; MODE="$1" MAX_ATTEMPTS=3 BACKOFF_SECONDS=0 bash "$script" test >/dev/null 2>&1 && echo ok || echo failed; cat runs; }

check() {
  local mode="$1" want_result="$2" want_runs="$3" got
  got="$(run "$mode" | tr '\n' ' ')"
  if [[ "$got" != "$want_result $want_runs " ]]; then
    echo "FAIL $mode: expected '$want_result $want_runs', got '$got'"
    exit 1
  fi
  echo "ok   $mode"
}

check ok ok 1
check flaky-network ok 3
check always-network failed 3
check test-failure failed 1
