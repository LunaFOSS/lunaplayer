#!/usr/bin/env bash
# Test dependency handling and artifact selection without network access or Gradle.
set -euo pipefail
trap 'echo "CI script test failed at line $LINENO" >&2' ERR
scripts=$(realpath "$(dirname "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

# Supply a tiny runtime with a known digest. Simulate a rate limit followed by
# a successful download, and a corrupt cache followed by an invalid response.
cp "$scripts/prepare-robolectric.sh" .
jar=android-all-instrumented-example.jar
item=org/robolectric/android-all-instrumented/example/$jar
echo "$(printf 'good' | sha256sum | cut -d ' ' -f 1)  $item" > robolectric.sha256
sleep() { echo "$1" >> waits; }
curl() {
    local dest=${@: -2:1} url=${!#}
    echo "$url" >> fetches
    if [[ $url == https://maven-central.storage-download.googleapis.com/* ]]; then
        return 22
    fi
    printf '%s' "$payload" > "$dest"
}
export -f curl sleep
export payload=good
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good && $(wc -l < fetches) == 2 ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(wc -l < fetches) == 2 ]]
echo corrupt > "cache/maven/$item"
if payload=bad bash prepare-robolectric.sh cache > output 2>&1; then
    echo 'Accepted an invalid runtime' >&2
    exit 1
fi
[[ $(cat "cache/maven/$item") == corrupt ]]
bash prepare-robolectric.sh cache > output 2>&1
[[ $(cat "cache/sdk/$jar") == good ]]

cat > gradlew <<'GRADLE'
#!/usr/bin/env bash
echo "$LUNA_MAVEN_MIRROR" >> attempts
if [[ $result == transient && $LUNA_MAVEN_MIRROR == false ]]; then exit 0; fi
echo 'Unrelated output containing HTTP status code 429'
echo '* What went wrong:'
case "$result" in
    transient) echo 'Could not GET artifact. Received status code 429 from server' ;;
    plugin) echo 'Plugin Repositories (could not resolve plugin artifact)' ;;
    test) echo 'There were failing tests.' ;;
    missing) echo 'Could not GET artifact. Received status code 404 from server' ;;
esac
echo '* Try:'
exit 42
GRADLE
chmod +x gradlew
result=transient bash "$scripts/ci-gradle.sh" :check > output 2>&1
[[ $(cat attempts) == $'true\nfalse' ]]
for result in plugin test missing; do
    : > attempts
    : > waits
    status=0
    result=$result bash "$scripts/ci-gradle.sh" :check > output 2>&1 || status=$?
    [[ $status == 42 ]]
    if [[ $result == plugin ]]; then
        [[ $(cat attempts) == $'true\nfalse\ntrue' && $(cat waits) == $'10\n30' ]]
    else
        [[ $(cat attempts) == true && ! -s waits ]]
    fi
done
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
