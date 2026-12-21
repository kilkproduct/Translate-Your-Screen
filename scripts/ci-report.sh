#!/usr/bin/env bash
# Emits GitHub Actions error annotations from a build log so failure details are
# retrievable through the Checks/Annotations API. Usage: ci-report.sh <logfile> <label>
set -uo pipefail

log="${1:-}"
label="${2:-build}"
[ -n "$log" ] && [ -f "$log" ] || exit 0

emit() {
  local msg="$1"
  msg="${msg//'%'/'%25'}"
  msg="${msg//$'\r'/'%0D'}"
  msg="${msg//$'\n'/'%0A'}"
  echo "::error title=${label} failed::$msg"
}

# Priority sections so the important detail always survives the size cap:
# 1) Rust compiler diagnostics (error[E....] titles + --> source spans),
# 2) failing tests with their assertion/stack context,
# 3) Kotlin compiler diagnostics (K2 prints message + Location blocks),
# 4) a tail of generic error matches as fallback.
rust_errors="$(grep -E '^(error\[E[0-9]+\]|error:|  --> |[[:space:]]+--> )' "$log" | head -n 160)"
test_failures="$(grep -E -A8 'FAILED$|AssertionError|expected:|ArrayComparisonFailure|Caused by:' "$log" | head -n 160)"
kotlin_errors="$(grep -E -B2 -A2 'Location: .*\.kt' "$log" | head -n 240)"
general="$(grep -E -i -n '(^|[[:space:]])(error|failed|failure|fatal|panicked)(:|[[:space:]]|$)|Caused by:|What went wrong:|^e: |^FAILURE:|tests? failed' "$log" | tail -n 80)"
if [ -z "$rust_errors$test_failures$kotlin_errors$general" ]; then
  general="$(tail -n 40 "$log")"
fi
excerpt=""
if [ -n "$rust_errors" ]; then
  excerpt="Rust compiler diagnostics:
${rust_errors}
"
fi
if [ -n "$test_failures" ]; then
  excerpt="${excerpt}Failing tests and assertions:
${test_failures}
"
fi
if [ -n "$kotlin_errors" ]; then
  excerpt="${excerpt}Kotlin compiler diagnostics:
${kotlin_errors}
"
fi
if [ -n "$general" ]; then
  excerpt="${excerpt}Log tail:
${general}"
fi

# Split into annotation-sized chunks (leave headroom for the title prefix).
chunk_size=24000
total=${#excerpt}
if [ "$total" -eq 0 ]; then
  emit "(log was empty)"
  exit 0
fi
offset=0
part=1
while [ "$offset" -lt "$total" ] && [ "$part" -le 3 ]; do
  emit "${excerpt:$offset:$chunk_size}"
  offset=$((offset + chunk_size))
  part=$((part + 1))
done
exit 0
