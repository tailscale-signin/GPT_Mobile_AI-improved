#!/usr/bin/env bash
# Run the focused native suites and the portable Gateway controls without live GitHub writes.
set -euo pipefail
cd "$(dirname "$0")/../.."
declare -a filters=()
while IFS= read -r suite; do
    filters+=(--tests "*.$suite")
done < <(grep -oE '`[[:alnum:]]+Test`' docs/repairs/intelligence-22-recovery.md | tr -d '`' | sort -u)
(( ${#filters[@]} > 0 )) || { echo 'Missing Intelligence 22 suite selectors' >&2; exit 1; }
if [[ "${1:-}" != --gateway-only ]]; then
    ./gradlew :app:testDebugUnitTest "${filters[@]}" "$@"
fi
(
    cd gateway/tests
    PYTHONPATH="..:${PYTHONPATH:-}" python3 -m unittest test_gateway_page_recovery test_gateway_v13 \
        test_gateway_v14_github test_gateway_github_surface test_gateway_autonomous_recovery \
        test_gateway_workspace_evidence test_gateway_completion_recovery test_gateway_batch_deferral
)
