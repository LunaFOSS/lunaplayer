#!/usr/bin/env bash
set +x
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: ./build-release.sh [keystore [alias]]

Build an optimized release APK using an existing signing key.
Defaults to ~/LunaSigning/lunaplayer/release.jks and alias lunaplayer.
Use positional arguments or set LUNA_KEYSTORE_FILE and LUNA_KEY_ALIAS.
Relative paths are resolved from the current directory.
Set LUNA_KEYSTORE_PASSWORD and LUNA_KEY_PASSWORD or enter them at the prompts.
EOF
}

fail() {
    printf '%s\n' "$1" >&2
    exit 1
}

read_password() {
    local variable=$1 label=$2
    [[ -t 0 ]] || fail "Missing $variable. Set it or run in a terminal."
    if ! IFS= read -r -s -p "$label" "$variable"; then
        printf '\n' >&2
        fail "Input cancelled."
    fi
    printf '\n' >&2
}

if [[ ${1-} == --help || ${1-} == -h ]]; then
    usage
    exit 0
fi
if (( $# > 2 )); then
    usage >&2
    exit 1
fi

LUNA_KEYSTORE_FILE=${1-${LUNA_KEYSTORE_FILE:-"$HOME/LunaSigning/lunaplayer/release.jks"}}
LUNA_KEY_ALIAS=${2-${LUNA_KEY_ALIAS:-lunaplayer}}

[[ -n $LUNA_KEYSTORE_FILE ]] || fail 'Keystore path is required.'
[[ -f $LUNA_KEYSTORE_FILE && -r $LUNA_KEYSTORE_FILE ]] || fail "Keystore is not a readable file: $LUNA_KEYSTORE_FILE"
if [[ $LUNA_KEYSTORE_FILE != /* ]]; then
    LUNA_KEYSTORE_FILE="$PWD/$LUNA_KEYSTORE_FILE"
fi

[[ -n $LUNA_KEY_ALIAS ]] || fail 'Key alias is required.'

if [[ -z ${LUNA_KEYSTORE_PASSWORD-} ]]; then
    read_password LUNA_KEYSTORE_PASSWORD 'Keystore password: '
fi
[[ -n $LUNA_KEYSTORE_PASSWORD ]] || fail 'Keystore password is required.'

if [[ -z ${LUNA_KEY_PASSWORD-} ]]; then
    read_password LUNA_KEY_PASSWORD 'Key password (Enter to use keystore password): '
    LUNA_KEY_PASSWORD=${LUNA_KEY_PASSWORD:-$LUNA_KEYSTORE_PASSWORD}
fi

export LUNA_KEYSTORE_FILE LUNA_KEY_ALIAS LUNA_KEYSTORE_PASSWORD LUNA_KEY_PASSWORD
release_project_dir=$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd -- "$release_project_dir"
./gradlew --no-daemon :app:assembleRelease -PsignReleaseWithDebugKey=false
printf '\nSigned APK: %s/app/build/outputs/apk/release/app-release.apk\n' "$release_project_dir"
