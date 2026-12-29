#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
out=events/probe-$(date +%s)
mkdir -p "$out"
for version in project 5.6.6 5.7; do
 args=(--console=plain)
 if [ "$version" != project ]; then args+=("-PprobeVersion=$version"); fi
 ./gradlew -I experiments/cancellation/probe.gradle cancellationProbe "${args[@]}"
 mkdir "$out/$version"
 cp build/cancel-probe/"$version"/*.log "$out/$version/"
done
