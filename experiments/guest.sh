#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
root=$PWD
jdk=${JAVA_HOME:-$(echo ~/.gradle/jdks/*21*/jdk*/Contents/Home)}
name=${1:?experiment name}
case "$name" in race|paired|sustained-pair|short-read-linux|short-read-paired|held) ;; *) exit 2;; esac
src=$root/experiments/$name
dir=$root/build/$name-$(date +%s)
mkdir -p "$dir" "$root/events"
cd "$dir"
cp ../paired/{old,next}.txt .
cp "$root/experiments/race/init" .
if [ "$name" = held ]; then
 cp "$src/init" .
 "$jdk/bin/javac" -cp "$(cat next.txt)" -d overlay "$src/Fast.java" "$src/Probe.java"
else
 "$jdk/bin/javac" -d . "$src/Run.java"
 if [ -f "$src/Async.java" ]; then
  "$jdk/bin/javac" -cp "../classes/java/main:$(cat old.txt)" -d overlay "$src/Async.java"
 fi
fi
if [ "$name" = race ] || [ "$name" = held ]; then
 flag=--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
 "$jdk/bin/javac" "$flag" -cp "$(cat next.txt)" -d overlay "$src/Probe.java" "$root/experiments/race/Weave.java"
 "$jdk/bin/java" "$flag" -cp "overlay:$(cat next.txt)" Weave trace
 "$jdk/bin/java" "$flag" -cp "overlay:$(cat next.txt)" Weave forced delay
fi
python3 "$root/experiments/pack.py"
mv ready.img ramdisk
echo "Starting $name in $dir"
../guest > run.log 2>&1 || { head -c 1000 run.log; exit 1; }
out="$root/events/$(basename "$dir")"
python3 "$root/experiments/unpack.py" run.log "$out"
if [ "$name" = held ]; then
 python3 "$src/checkfast.py" "$out"
else
 grep COMPLETE "$out/journal.log"
 cp "$src/analyze.py" "$out/"
 python3 "$out/analyze.py"
fi
echo "Results $out"
