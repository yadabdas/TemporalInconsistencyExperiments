# TemporalInconsistencyExperiments

Reproduce the Apache HttpClient experiments in [Temporal Configuration Inconsistency (Part 2): What Exactly Timed Out?](doc/SO_TIMEOUT.md). The [measured results](doc/results.md) cover the delayed Jetty response, packet loss, pool recovery and both cancellation races.

**AI assistance** — The idea and direction were my own. I used OpenAI’s ChatGPT and Codex to help write the test code, set up and run the experiments, analyze the results, and draft and edit the project documentation.

I ran the reference experiments on a **MacBook Pro with a 2.0 GHz Intel Core i5 and 16 GB of RAM**. The Alpine guest used four virtual CPUs and 4 GiB of RAM. Timing and race frequency can vary with hardware, system load and thread scheduling.

## Review before running

Download the repository as a ZIP and extract it, or clone it with Git. I recommend reading the code before running it. Start with [run.sh](run.sh), then review [VM setup](setup-vm.sh), the [package downloader](experiments/alpine.py), the [guest launcher](experiments/guest.sh) and the [experiment drivers](experiments/). You can also [read the results](doc/results.md) without installing anything.

Once you’re comfortable with the code, follow the [command-line instructions](#run-locally) below. Run as your normal user on a test machine. The suite downloads dependencies, starts local Java processes and boots temporary VMs. Packet loss is confined to the guest’s loopback interface. **Never run the guest init scripts or guest Java drivers directly on the host.**

## Firewall safeguards and Gradle verification

**Packet loss stays inside the guest.** The [firewall helper](experiments/guest-firewall) checks for the VM marker file and kernel boot flag, then verifies that loopback is the only network interface. If any check fails, it refuses to change firewall rules. During an outage, a dedicated `TEMPORAL_18080` chain drops only loopback TCP traffic to or from port 18080. Cleanup removes the experiment’s rules and chain without flushing `OUTPUT`.

**Gradle verifies new downloads.** The wrapper checks the Gradle 9.3.0 binary ZIP against the SHA-256 value pinned in [gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties). A mismatch stops the build. The [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html) skips this check when reusing a cached distribution. You can compare the pinned value with [Gradle’s published checksums](https://gradle.org/release-checksums/).

## License and disclaimer

This project is licensed under the [Apache License, Version 2.0](LICENSE). I provide these experiments as is, without warranty. You’re responsible for deciding whether to run them in your environment. See sections 7 and 8 of the license for the warranty disclaimer and limits on liability.

## Run locally

The full suite targets **Intel macOS** with hardware virtualization. The launcher uses Apple's Virtualization framework and an x86_64 Alpine kernel. Apple Silicon, Linux and Windows hosts need a different launcher or guest. Allow four virtual CPUs, 4 GiB for the guest, additional memory for the host JVMs and several GiB of free disk space.

Install the Xcode Command Line Tools (including Swift and Git), a **JDK 21** and **Python 3.11 or newer**. The setup also uses macOS `curl` and `codesign`. The first run needs HTTPS access to Alpine's CDN, Gradle and Maven repositories. The Gradle wrapper is included.

Open Terminal in the cloned or extracted project directory. If the ZIP extraction removed executable permissions, run `chmod +x gradlew run.sh setup-vm.sh` first. If your JDK is outside the macOS Java registry, set `JAVA_HOME` to its home directory instead of using `java_home`.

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

The [self-test](experiments/smoke-init) boots a disposable guest, starts Java and exercises the firewall. It simulates an interrupted round and verifies that an unrelated rule survives cleanup before powering off. Look for `ALPINE_READY` in `build/vm-check.log`. The guest has no external network adapter.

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

The first measurement pass overlapped part of the read sweep with the race guest. Timing and scheduling can vary. The full script runs sequentially to reduce interference. The guest used Java 21.0.11 and the host used Java 21.0.13.1. Apache versions are 5.5.2 and 5.7, with 5.6.6 also tested in the separate acquisition probe.
