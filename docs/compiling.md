# Compiling from Source

This guide covers building the SkyWalking GraalVM Distro from source, producing both the
JVM distribution and the GraalVM native image binary.

## Prerequisites

- **Oracle GraalVM 25.6** (JDK 25). The Makefile picks it from sdkman (`sdk install java 25.6.5.1-graal`) and warns
  when the GraalVM it uses is another release. GraalVM Community compiles the image too, but has neither recorded profiles nor
  the G1 collector: use it to try a change only
- **16 GB of memory** for the native image: its build takes 11 to 13 GB at its peak. On CI's machines, with 4 CPUs, it takes 9
  to 13 minutes
- **curl, zstd and Python 3**, which `make fetch-profile` gets the recorded profile with
- **Docker** (for macOS cross-compilation and container packaging)
- **Git** (with submodule support; not required when building from Apache source tarball)

Maven comes with the wrapper (`./mvnw`).

The Makefile picks the GraalVM itself: the newest sdkman `25.6*-graal` (Oracle before `-graalce`), else a GraalVM
`JAVA_HOME` or `GRAALVM_HOME`, else the newest sdkman GraalVM 25. An exported `JAVA_HOME` therefore does not win over an installed
sdkman 25.6; to build with a specific installation, name it:

```bash
make GRAAL_HOME=/path/to/graalvm-25.6 build-distro
```

`./mvnw` invoked directly uses `JAVA_HOME` as usual.

## Building from Apache Source Tarball

If you are building from the official Apache source release tarball (no Git required):

```bash
tar -xzf apache-skywalking-graalvm-distro-<version>-src.tar.gz
cd apache-skywalking-graalvm-distro-<version>-src

# Install SkyWalking submodule artifacts to local Maven repo
cd skywalking && ../mvnw flatten:flatten install -DskipTests -Dmaven.javadoc.skip=true -Dcheckstyle.skip=true -Dgpg.skip=true
cd ..

# Build the native image, with the recorded profile
make fetch-profile
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof

# Or the JVM distribution
make build-distro
```

## Building from Git Repository

### Step 1: Clone the Repository

```bash
git clone --recurse-submodules https://github.com/apache/skywalking-graalvm-distro.git
cd skywalking-graalvm-distro
```

If you already cloned without `--recurse-submodules`:

```bash
git submodule update --init --recursive
```

### Step 2: Install SkyWalking Submodule (First Time Only)

The upstream SkyWalking artifacts must be installed into your local Maven repository before
the distro modules can compile against them:

```bash
make init-skywalking
```

This runs `mvn install` on the `skywalking/` submodule. The result is cached in `~/.m2/repository`
and only needs to be re-run when the submodule is updated.

### Step 3: Build the JVM Distribution

```bash
make build-distro
```

This runs the complete build pipeline:

1. Runs the build-time precompiler: the OAL, MAL, LAL, TAL and hierarchy rules into classes, the rule registry, the
   reflection metadata
2. Compiles and installs the repackaged `*-for-graalvm` libraries
3. Packages the JVM distribution with assembly

Output:

```
oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/   # exploded
oap-graalvm-server/target/oap-graalvm-jvm-distro.tar.gz                     # tarball
```

### Running the JVM Distribution Locally

Start BanyanDB, and the OAP server from the distribution built above. Outside Kubernetes it needs `SW_CONFIGURATION=none`:

```bash
docker compose -f docker/docker-compose.yml up -d --wait banyandb
SW_STORAGE_BANYANDB_TARGETS=localhost:17912 SW_CONFIGURATION=none \
  oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/bin/oapService.sh
```

It runs in the foreground, and logs to `logs/` in the distribution. To stop both, press Ctrl-C and run:

```bash
make docker-down
```

### Step 4: Build the Native Image

```bash
make fetch-profile                                                        # the newest recorded profile
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
```

**Always build with the recorded profile.** A native image has no JIT compiler that finds the hot code while the server runs, so
the compiler has to know it beforehand. The same source without a profile took 27% more CPU under the same load:
see [Always Build with a Profile](native-profile.md#always-build-with-a-profile). `make native-image` alone builds without one, which
is enough to see whether a change compiles and boots.

`make native-image` compiles everything itself, so it does not need Step 3, and then invokes `native-maven-plugin` with the
`-Pnative` profile.

Output:

```
oap-graalvm-native/target/oap-graalvm-native-*-native-dist/oap-native/     # exploded
oap-graalvm-native/target/oap-graalvm-native-*-native-dist.tar.gz          # tarball
```

The `oap-native/` directory contains:

```
oap-native/
├── oap-server          # ~265MB native binary
├── config/             # application.yml, alarm-settings.yml, log4j2.xml (console-only), etc.
└── compiled-rules/     # the rule files the image was compiled from (not read at runtime)
```

The binary reads its configuration from the `config/` directory next to it, whatever the working directory, and from
nothing else: without that directory it fails at once.

It runs on CPUs with all of `x86-64-v3` (AVX2, BMI2, FMA), AES and PCLMULQDQ, such as Intel Haswell, AMD Zen, or later, or
from ARMv8.1 with AES and PMULL. A virtual machine may hide some of them. For others,
`make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof MVN_ARGS=-Dnative.march=<type>` compiles it;
`native-image -march=list` prints the types. For a type without the AES instructions, it encrypts AES-GCM in Java code:
47 MB/s of an amd64 core instead of 3,175, in 16 KB records.

#### The Image for Large Heaps

`LARGE_HEAP=true` makes the image for a [heap above 32 GB](docker-image.md#heap-size), with the same profile. A build
replaces the binary of the last one, so package each before the next:

```bash
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
make docker-native                    # skywalking-oap-native:latest
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof LARGE_HEAP=true
make docker-native                    # skywalking-oap-native:latest-large-heap
```

`OAP_IMAGE=skywalking-oap-native:latest-large-heap` names it for Docker Compose.

The collector is G1. `G1_REGION_SIZE=<size>` changes the size of its regions, 16 MB or 32 MB with `LARGE_HEAP=true`.
GraalVM Community has no G1 and no recorded profiles: with it, and with an empty `G1_REGION_SIZE=`, the image has the
Serial collector.

### Cross-Compiling for Linux on macOS

If you are on macOS and need a Linux native binary (e.g., for Docker):

```bash
make native-image-macos
```

This runs the `native-image` step inside a `ghcr.io/graalvm/native-image-community:25i6`
container (GraalVM Community 25.6; `make GRAALVM_IMAGE=<image>` picks another), producing a Linux binary while reusing
your host's Maven cache and compiled classes. It has the Serial collector and no recorded profile: use it to try a change,
not to deploy or to measure one.

### Step 5: Package as Docker Image

After building the native image:

```bash
make docker-native
```

This builds a Docker image `skywalking-oap-native:latest` based on `debian:bookworm-slim`
containing only the native binary and config files.

### Running with Docker Compose

```bash
docker compose -f docker/docker-compose.yml up
```

This starts BanyanDB and the OAP native image together. Ports exposed:

| Port | Service |
|------|---------|
| 12800 | REST API (GraphQL, health check) |
| 11800 | gRPC (agent data collection) |
| 17912 | BanyanDB |

## Other Make Targets

| Target | Description |
|--------|-------------|
| `make compile` | Compile and install to local repo (no tests) |
| `make test` | Run all tests (includes MAL/LAL comparison tests) |
| `make javadoc` | Validate javadoc correctness |
| `make info` | Print the SkyWalking version and the GraalVM the build uses |
| `make dist` | Build JVM distro and print output path |
| `make native-dist` | Build native image and print output path; takes `PGO_PROFILE` as `make native-image` does |
| `make check-native-image` | Send traffic of every kind to the image `make docker-native` made, and see that it answers |
| `make clean` | Clean all build artifacts |
| `make docker-up` | Start what the Compose file has: BanyanDB and the native image `make docker-native` made |
| `make docker-down` | Stop what the Compose file has |
| `make shutdown` | Stop an OAP server started from the JVM distribution |
| `make verify-rules` | Compile the rules and run the tests that check them, without the native image |
| `make fetch-profile` | Fetch the published profile; `PROFILE_TAG=<timestamp>` an earlier one |
| `make record-profile`, `make profile-coverage`, `make read-profile`, `make test-profile` | Record a profile, and see what it covers: [Building with a Recorded Profile](native-profile.md) |

## Compiling Your Own Rules

Every target that compiles takes `RULES_OVERLAY=<absolute path>`, a directory of your own rule files that is compiled
into the image with the bundled ones, and `M2_REPO=<dir>` to build with a Maven repository other than `~/.m2`. Rules
can't be selected or added at runtime. See [Compiling Your Own Rules](rules-overlay.md).

## CI Pipeline

The GitHub Actions CI (`.github/workflows/ci.yml`) runs on every pull request, every push to `main` and every release tag:

1. **License header check** — Apache SkyWalking Eyes
2. **Recorded profile** — fetched once, for the native images of step 5
3. **Build & Test** — compile, javadoc, test, build-distro
4. **Rules overlay** — a native image with rules of its own, built and tested; without a profile, as it only checks the rules
5. **Native image** — built with the profile on both `amd64` and `arm64` runners; the one for large heaps too, but not for pull
   requests
6. **E2E tests** — run end-to-end tests against the native image
7. **Docker images** — multi-arch manifests pushed to GHCR, for a release to Docker Hub too; not for pull requests
8. **GitHub release** — the Linux binaries with their checksums; for a release only

A release tag leaves out steps 3, 4 and 6.

See [Pre-Built Docker Images](docker-image.md) for using the CI-built images directly.
