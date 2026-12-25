#!/usr/bin/env bash
set -euo pipefail

# Pass a checkout of https://github.com/stablyai/orca with this revision available.
orca_revision=a7598f09b34db8dd3cad55acf69f08fe23e69cb0
studio_sources=$(cd "$(dirname "$0")" && pwd)
output="$studio_sources/../resources/dyontop/agent/agent-process-host.cjs"
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT

mkdir "$scratch/orca-source"
git -C "$1" archive "$orca_revision" src/packages/process-host/src \
    src/cli/bot-orchestration-eval/bot-orchestration-eval-agent-stream.ts |
    tar -x -C "$scratch/orca-source"
cp "$studio_sources/stdio-bridge.ts" "$scratch/"
cd "$scratch"
npm exec --cache "$scratch/npm-cache" --yes --package esbuild@0.27.7 -- esbuild \
    stdio-bridge.ts --bundle --platform=node --format=cjs --target=node22 \
    --banner:js="// Bundled Orca MIT sources at $orca_revision. See third-party/ORCA-LICENSE.txt." \
    --outfile="$output"
