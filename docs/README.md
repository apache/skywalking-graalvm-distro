# SkyWalking GraalVM Distro

**GraalVM native-image distribution of [Apache SkyWalking](https://skywalking.apache.org/) OAP Server.**

[Apache SkyWalking](https://skywalking.apache.org/) is an open-source APM and observability platform for
distributed systems, providing metrics, tracing, logging, and profiling capabilities.
The standard SkyWalking OAP server runs on the JVM with runtime code generation and dynamic module loading.

This project produces a **GraalVM native-image build** of the same OAP server — a self-contained binary
with faster startup, lower memory footprint, and single-file deployment. It wraps the upstream
SkyWalking repository as a git submodule and moves all runtime code generation to build time,
without modifying upstream source code.

All your existing SkyWalking agents, UI, and tooling work unchanged. The observability features
are identical — the differences are in how the server is built and deployed:

- **Native binary** instead of JVM — no warm-up, no rules to compile at boot, and about 300 MB of memory while idle
- **Optimized with a recorded profile** — [always build with one](native-profile.md#always-build-with-a-profile), as the published images are
- **BanyanDB or Elasticsearch / OpenSearch** — the two included storage providers, BanyanDB by default
- **Built-in module set** — the modules and providers are chosen at build time; `application.yml` turns each on or off (a `-` selector, e.g. `SW_RECEIVER_PPROF=-`) and picks its provider, as upstream
- **Pre-compiled DSL** — OAL, MAL, LAL, TAL and Hierarchy rules compiled at build time

Official documentation is published at [skywalking.apache.org/docs](https://skywalking.apache.org/docs/#ExperimentalGraalVMDistro).

## For Users

- [Quick Start](quick-start.md) — get running in under 5 minutes
- [Supported Features](supported-features.md) — what's included, optional modules, compatibility
- [Configuration](configuration.md) — environment variables and module settings
- [Pre-Built Docker Images](docker-image.md) — tags, architectures, heap size
- [Version Mapping](version-mapping.md) — the upstream version of each release
- [FAQ](faq.md) — common questions and troubleshooting

## For Contributors

- [Compiling from Source](compiling.md) — build JVM distro, native image, and Docker image
- [Building with a Recorded Profile](native-profile.md) — why every image is built with one, what it covers, how to record your own
- [Compiling Your Own Rules](rules-overlay.md) — add, override or exclude rule files
- [Distribution Policy](distro-policy.md) — module table, architecture constraints, build workflow
- [Release Guide](release-guide.md) — how a release is made

### Build-Time Internals

These docs describe how the distro moves runtime code generation to build time:

- [DSL Pre-Compilation](internals/dsl-immigration.md) — unified OAL/MAL/LAL/TAL/Hierarchy build-time compilation via ANTLR4 + Javassist v2
- [OAL Pre-Compilation](internals/oal-immigration.md) — OAL-specific details: Javassist class export, annotation scan manifests
- [Config Initialization](internals/config-init-immigration.md) — generated config loading: setter calls, and `Field.set` for a field no setter writes, as upstream

## Why Native Image

- **Fast startup** — native binary boots directly to full module initialization
- **Lower memory footprint** — no JIT compiler, no class-loading overhead
- **Fast from the first request** — nothing warms up: a [recorded profile](native-profile.md#always-build-with-a-profile) told the compiler what a JIT compiler has to find out in every process
- **Single binary deployment** — ~265MB self-contained executable, ideal for containers

## Project Structure

```
skywalking-graalvm-distro/
├── skywalking/              # Git submodule — apache/skywalking (read-only)
├── build-tools/
│   ├── precompiler/         # OAL + MAL + LAL + TAL + Hierarchy build-time compilation
│   └── config-generator/    # Config code generator (YamlConfigLoaderUtils)
├── oap-libs-for-graalvm/    # Per-JAR same-FQCN replacement modules (shade plugin)
├── oap-graalvm-server/      # GraalVM-ready OAP server (JVM distro)
├── oap-graalvm-native/      # Native image build (native-maven-plugin)
├── docker/                  # Dockerfile.native + docker-compose.yml
├── test/e2e/                # End-to-end cases CI runs against the native image
├── test/profile/            # Records the profile the native image is optimized with
└── docs/                    # Documentation
```
