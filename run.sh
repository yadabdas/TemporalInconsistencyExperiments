#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME=$(/usr/libexec/java_home -v 21 2>/dev/null || true)
fi
if [[ ! -x "$JAVA_HOME/bin/javac" || $("$JAVA_HOME/bin/javac" -version 2>&1) != "javac 21"* ]]; then
  echo "Set JAVA_HOME to a JDK 21 installation. See README.md." >&2
  exit 1
fi
export JAVA_HOME
export VM_BASE="${VM_BASE:-$PWD/.vm}"
./setup-vm.sh
VM_BASE=$(cd "$VM_BASE" && pwd)
./gradlew -I experiments/classpath.gradle pairClasspath test
bash experiments/host.sh read
for name in short-read-linux paired short-read-paired sustained-pair race held; do
 bash experiments/guest.sh "$name"
done
bash experiments/host.sh mac
bash experiments/probe.sh
python3 experiments/report.py
