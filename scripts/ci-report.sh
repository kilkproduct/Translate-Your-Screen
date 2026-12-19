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

# Kotlin compiler diagnostics first: the K2 build-tools reporter prints
# "<message> / Location: <file> line <n>" blocks for every error, so one
# failed run can surface the whole error set instead of just the tail.
kotlin_errors="$(grep -E -B2 -A2 'Location: .*\.kt' "$log" | head -n 240)"
excerpt="$(grep -E -i -n -A6 '(^|[[:space:]])(error|failed|failure|fatal|panicked)(:|[[:space:]]|$)|Caused by:|What went wrong:|^e: |^FAILURE:|tests? failed' "$log" | tail -n 240)"
if [ -n "$kotlin_errors" ]; then
  excerpt="Kotlin compiler diagnostics:
${kotlin_errors}

Log tail:
${excerpt}"
fi
if [ -z "$excerpt" ]; then
  excerpt="$(tail -n 40 "$log")"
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
