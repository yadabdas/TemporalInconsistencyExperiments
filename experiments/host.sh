#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
jdk=${JAVA_HOME:-$(echo ~/.gradle/jdks/*21*/jdk*/Contents/Home)}
case "$1" in
read)
 mkdir -p build/sample
 cp="$PWD/build/classes/java/main:$PWD/build/resources/main:$(cat build/paired/old.txt)"
 printf '%s' "$cp" > build/sample/cp.txt
 "$jdk/bin/javac" -cp "$cp" -d build/sample experiments/read/ReadSweep.java
 "$jdk/bin/java" -cp "build/sample:$cp" ReadSweep
 dir=$(cat build/sample/read-last)
 cp experiments/read/analyze.py "$dir"
 python3 "$dir/analyze.py"
 ;;
mac)
 out=$PWD/events/mac-$(date +%s)
 mkdir -p "$out" build/mac
 cp="build/mac:build/resources/main:$(cat build/paired/next.txt)"
 flag=--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
 "$jdk/bin/javac" "$flag" -cp "$cp" -d build/mac experiments/held/mac/Fast.java experiments/held/Probe.java experiments/race/Weave.java
 "$jdk/bin/java" "$flag" -cp "$cp" Weave build/mac/trace
 for mode in stock trace; do
  lab="$cp"
  if [ "$mode" = trace ]; then lab="build/mac/trace:$cp"; fi
  "$jdk/bin/java" -Dprobe="$mode" -cp "$lab" Fast 1000 > "$out/$mode.log" 2>&1
 done
 python3 experiments/held/checkfast.py "$out"
 ;;
*) exit 2;;
esac
