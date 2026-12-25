#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
if [[ -z ${JAVA_HOME:-} && -x ../runtime/jdk/bin/java ]]; then
    export JAVA_HOME="$(realpath ../runtime/jdk)"
fi
export TMPDIR="$(realpath "${TMPDIR:-/tmp}")"
cache="$TMPDIR/paper-metrics-runtime"
mkdir -p -- "$cache"
paper="$cache/paper-26.4.1-81.jar"
if [[ -f ../paper-metrics-fixtures/paper-26.4.1-81.jar ]]; then
    paper="$(realpath ../paper-metrics-fixtures/paper-26.4.1-81.jar)"
fi
sha=4fb4350f1b0f19aab3b0f0467b7f0c2607b2d14f4b2920b8605eef35b2c28e20
if [[ ! -f "$paper" ]] || ! printf '%s  %s\n' "$sha" "$paper" | sha256sum --status -c -; then
    paper="$cache/paper-26.4.1-81.jar"
    download=$(mktemp "$cache/paper-download.XXXXXXXX")
    trap 'rm -f -- "$download"' EXIT
    curl --fail --location --silent --show-error --max-time 120 \
        "https://fill-data.papermc.io/v1/objects/$sha/paper-26.4.1-81.jar" -o "$download"
    printf '%s  %s\n' "$sha" "$download" | sha256sum -c -
    mv -- "$download" "$paper"
fi
options=()
if [[ -f ../instance-26.4.1/cache/mojang_26.4.1.jar ]]; then
    options+=(--mojang-jar ../instance-26.4.1/cache/mojang_26.4.1.jar)
fi
./gradlew --no-daemon clean build
python3 scripts/smoke.py --paper-jar "$paper" "${options[@]}" "$@"
