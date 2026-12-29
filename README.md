# TemporalInconsistencyExperiments

Reproduce the Apache HttpClient experiments in [The Curious Case of `SO_TIMEOUT`](doc/SO_TIMEOUT.md). The [measured results](doc/results.md) cover the delayed Jetty response, packet loss, pool recovery and both cancellation races.

## Run locally

The full suite targets **Intel macOS** with hardware virtualization. The launcher uses Apple's Virtualization framework and an x86_64 Alpine kernel. Apple Silicon, Linux and Windows hosts need a different launcher or guest. Allow four virtual CPUs, 4 GiB for the guest, additional memory for the host JVMs and several GiB of free disk space.

Install the Xcode Command Line Tools (including Swift and Git), a **JDK 21** and **Python 3.11 or newer**. The setup also uses macOS `curl` and `codesign`. The first run needs HTTPS access to Alpine's CDN, Gradle and Maven repositories. The Gradle wrapper is included.

After cloning the repository, run these commands from its root. If your JDK is outside the macOS Java registry, set `JAVA_HOME` to its home directory instead of using `java_home`.

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
"$JAVA_HOME/bin/javac" -version
python3 --version
./run.sh
```

[run.sh](run.sh) prepares and checks the VM, runs the Java tests, builds both Apache classpaths, executes the experiments sequentially and regenerates **[doc/results.md](doc/results.md)**. Allow several minutes. Keep the Mac awake. A new run replaces the report in your checkout and leaves the article unchanged. Each run saves its logs and CSV files under `events/`. Git ignores these files, the guest and build outputs.

## Check the VM separately

```bash
./setup-vm.sh
```

[setup-vm.sh](setup-vm.sh) uses a [Python builder](experiments/alpine.py) and a [SHA-256 manifest](experiments/alpine.sha256) to fetch about 103 MiB of Alpine 3.22 packages. It verifies each package before unpacking it, then assembles the kernel, matching modules, BusyBox, OpenJDK 21 and legacy iptables under `.vm/`. It compiles and locally signs the [Swift launcher](experiments/guest.swift).

The self-test boots a disposable guest, starts Java, loads the filter modules, checks a loopback rule and powers off. Look for `ALPINE_READY` in `build/vm-check.log`. The guest has no external network adapter. Run the suite as your normal user. **Never run the guest init scripts or guest Java drivers directly on the host.**

The setup reuses an existing guest after checking its files and booting it. To prepare a separate copy, run the following with a new directory path.

```bash
export VM_BASE="$PWD/build/alternate-guest"
./setup-vm.sh
```

Keep `VM_BASE` exported for subsequent runs. The directory must either be absent or contain a compatible `kernel` and `root/`. To rebuild without downloading again, retain the verified APKs in `build/alpine-cache/`. If a mirror retires a pinned release, restore the exact APKs from a saved cache. The builder checks cached files against the same manifest.

## Run a subset or regenerate results

- Run `./gradlew test` for the Java checks alone.
- For an individual experiment, first run `./setup-vm.sh` and `./gradlew -I experiments/classpath.gradle pairClasspath`. Use the commands below from the project root with JDK 21 selected.
- Run `python3 experiments/report.py` after all groups finish to regenerate the report without rerunning Java. The generator reads local event directories. A fresh checkout contains the reference report but no raw events. If the latest run of a group is incomplete, rerun that group before regenerating the report.

| Article | Command | Purpose |
|---|---|---|
| Table 1, Appendix 3 | `bash experiments/host.sh read` | Pool saturation, delayed headers and idle limits |
| Table 2, Appendix 4 | `bash experiments/guest.sh short-read-linux` | Brief loss with Classic and Async |
| Appendix 5 | `bash experiments/guest.sh paired` | Shared outages on 5.5.2 and 5.7 |
| Appendix 5 | `bash experiments/probe.sh` | Direct cancellation on fresh and reused connections |
| Appendix 6 | `bash experiments/guest.sh short-read-paired` | Sustained loss on 5.5.2 |
| Appendix 6 | `bash experiments/guest.sh sustained-pair` | Sustained loss on both versions |
| Appendix 6 | `bash experiments/guest.sh race` | Stock, traced, delayed registration and diagnostic holder |
| Appendix 6 | `bash experiments/guest.sh held` | Held responses on Linux |
| Appendix 6 | `bash experiments/host.sh mac` | Held responses on macOS |

The first measurement pass overlapped part of the read sweep with the race guest. Timing and scheduling can vary. The full script runs sequentially to reduce interference. The guest uses Java 21.0.11, four vCPUs and 4 GiB. The host used Java 21.0.13.1. Apache versions are 5.5.2 and 5.7, with 5.6.6 also tested in the separate acquisition probe.
