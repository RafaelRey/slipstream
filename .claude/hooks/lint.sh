#!/usr/bin/env bash
# PostToolUse: lints the edited file; findings go back to Claude (exit 2).
set -uo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
file=$(jq -r '.tool_input.file_path // .tool_response.filePath // empty')
[ -n "$file" ] && [ -f "$file" ] || exit 0

case "$file" in
    "$root"/slipstream-android/*.kt)
        out=$(cd "$root/slipstream-android" && mise exec -- detekt-cli --config detekt.yml --input "$file" 2>&1 \
            | grep -E '\[[A-Za-z]+\]$')
        ;;
    "$root"/*.rs)
        rel=${file#"$root"/}
        out=$(cd "$root" && cargo clippy --workspace --all-targets -q --message-format=short 2>&1 \
            | grep -F -- "$rel:")
        ;;
    *) exit 0 ;;
esac

[ -z "$out" ] && exit 0
echo "Lint findings in $file:" >&2
echo "$out" >&2
exit 2
