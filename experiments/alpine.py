"""Build a minimal, offline x86_64 guest from verified Alpine v3.22 APKs."""
import gzip
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

PROJECT = Path(__file__).resolve().parents[1]
MANIFEST = Path(__file__).with_name("alpine.sha256")
CACHE = PROJECT / "build" / "alpine-cache"
MIRROR = "https://dl-cdn.alpinelinux.org/alpine/"
MODULES = ("x_tables", "ip_tables", "iptable_filter", "xt_tcpudp")
JAVA = "usr/lib/jvm/java-21-openjdk/bin/java"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(path, expected):
    target = CACHE / Path(path).name
    if target.is_file() and digest(target) == expected:
        return target
    print("Downloading", path, flush=True)
    with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as tmp:
        part = Path(tmp.name)
    try:
        subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location",
                        "--proto", "=https", "--retry", "3", "--connect-timeout", "20",
                        "-o", str(part), MIRROR + path], check=True)
        if digest(part) != expected:
            raise SystemExit(f"Checksum mismatch for {path}. Guest creation stopped.")
        part.replace(target)
    finally:
        part.unlink(missing_ok=True)
    return target


def unpack(apk, base, links):
    # APK v2 concatenates signature, metadata and payload tar streams.
    with tarfile.open(apk, "r:gz", ignore_zeros=True) as archive:
        for member in archive:
            name = Path(member.name)
            if name.is_absolute() or ".." in name.parts:
                raise ValueError(member.name)
            if apk.name.startswith("linux-virt-"):
                if member.name == "boot/vmlinuz-virt":
                    (base / "kernel").write_bytes(archive.extractfile(member).read())
                elif name.name in {f"{mod}.ko.gz" for mod in MODULES}:
                    data = gzip.decompress(archive.extractfile(member).read())
                    (base / "root" / name.stem).write_bytes(data)
                continue
            if not name.parts or name.parts[0] not in {"bin", "lib", "usr", "etc", "sbin"}:
                continue
            dest = base / "root" / name
            if member.isfile():
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open("wb") as out:
                    shutil.copyfileobj(archive.extractfile(member), out)
                dest.chmod(member.mode & 0o777)
            elif member.issym() and not os.path.isabs(member.linkname):
                # Link only after every file has been written. No host CA store is needed.
                links[dest] = member.linkname


def validate(base):
    required = ["kernel", "root/bin/sh", "root/bin/busybox", "root/" + JAVA,
                "root/usr/sbin/iptables-legacy", "root/usr/lib/libip4tc.so.2",
                "root/usr/lib/libip6tc.so.2", "root/usr/lib/libxtables.so.12",
                "root/lib/ld-musl-x86_64.so.1"]
    required.extend(f"root/{m}.ko" for m in MODULES)
    for item in required:
        if not (base / item).is_file():
            raise SystemExit(f"Missing {base / item}. Set VM_BASE to a new directory and retry.")


def main():
    base = Path(os.environ["VM_BASE"]).resolve()
    if base.exists():
        validate(base)
        print("Reusing", base)
        return
    base.parent.mkdir(parents=True, exist_ok=True)
    CACHE.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base.parent, prefix=".alpine-") as temp:
        stage = Path(temp) / "vm"
        root = stage / "root"
        for folder in ("dev", "tmp", "proc", "sys", "run", "etc"):
            (root / folder).mkdir(parents=True)
        links = {root / "bin/sh": "busybox"}
        for line in MANIFEST.read_text().splitlines():
            expected, path = line.split()
            unpack(fetch(path, expected), stage, links)
        (root / "etc/hosts").write_text("127.0.0.1 localhost (none)\n")
        for dest, link in links.items():
            if not (dest.parent / link).resolve().is_relative_to(root):
                raise ValueError(link)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.symlink_to(link)
        validate(stage)
        shutil.copyfile(MANIFEST, stage / MANIFEST.name)
        stage.rename(base)
    print("Prepared", base)


if __name__ == "__main__":
    main()
