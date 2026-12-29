#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ $(uname -s) != Darwin || $(uname -m) != x86_64 || $(sysctl -n hw.optional.arm64 2>/dev/null || true) == 1 || $(sysctl -n kern.hv_support 2>/dev/null || true) != 1 ]]; then
  echo "The x86_64 Alpine guest requires an Intel Mac with hardware virtualization." >&2
  exit 1
fi
for tool in python3 curl swiftc codesign; do
  command -v "$tool" >/dev/null || { echo "Missing $tool. See README.md." >&2; exit 1; }
done
python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3,11) else "Use Python 3.11 or newer.")'
export VM_BASE="${VM_BASE:-$PWD/.vm}"
python3 experiments/alpine.py
VM_BASE=$(cd "$VM_BASE" && pwd)
mkdir -p build
swiftc experiments/guest.swift -o build/guest
codesign --force --sign - --entitlements experiments/vm.plist build/guest
root=$PWD
scratch=$(mktemp -d "$root/build/vm-check.XXXXXXXX")
trap 'rm -f "$scratch/ramdisk" "$scratch/kernel" "$scratch/ready.img" "$scratch/init"; rmdir "$scratch"' EXIT
cp experiments/smoke-init "$scratch/init"
(
  cd "$scratch"
  python3 "$root/experiments/pack.py" --smoke
  mv ready.img ramdisk
  "$root/build/guest"
) 2>&1 | tee build/vm-check.log
grep -q '^ALPINE_READY' build/vm-check.log || { echo "Guest self-test failed. See build/vm-check.log." >&2; exit 1; }
echo "Guest boot, Java and packet filter verified."
