#!/usr/bin/env bash
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
bash "$scripts/test-ci-downloads.sh"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Newer runs for a fork, a PR, another commit or this run itself must never
# supply the APK. A successful Verify job can be reused while release signing runs.
export GITHUB_SHA=abc REPOSITORY_ID=42 GITHUB_RUN_ID=105 GITHUB_RUN_ATTEMPT=1
export GITHUB_REPOSITORY=example/player GITHUB_OUTPUT="$work/result"
gh() {
    case "$*" in
        *workflows/ci.yml/runs*)
            jq -n '[{workflow_runs: ([100,101,102,103,104,105] | map({
                id: ., run_attempt: 2, status: "in_progress",
                head_sha: (if . == 101 then "other" else "abc" end),
                head_repository: {id: (if . == 102 then 1 else 42 end)},
                event: (if . == 103 then "pull_request" else "push" end)
            }))}]'
            ;;
        *runs/100/attempts/2/jobs*)
            jq -n --arg status "$verification" '{jobs:[{name:"Verify", conclusion:$status}]}'
            ;;
        *runs/104/attempts/2/jobs*)
            echo '{"jobs":[{"name":"Verify","conclusion":"cancelled"}]}'
            ;;
        *runs/100/artifacts*)
            jq -n --argjson expired "$expired" '{artifacts:[
                {id: 11, name:"verified-release-1", expired:false},
                {id: 12, name:"verified-release-2", expired:$expired}
            ]}'
            ;;
        *) echo "Unexpected API call $*" >&2; return 1 ;;
    esac
}
export -f gh
verification=success expired=false bash "$scripts/reuse-verified-release.sh"
[[ $(cat result) == $'artifact-id=12\nrun-id=100' ]]
: > result
verification=success expired=true bash "$scripts/reuse-verified-release.sh"
[[ ! -s result ]]
if verification=failure bash "$scripts/reuse-verified-release.sh" > output 2>&1; then
    echo 'Accepted a failed verification' >&2
    exit 1
fi
[[ ! -s result ]]
echo 'CI script tests passed.'
