# SkyWalking GraalVM Distro (Experimental)
<img src="http://skywalking.apache.org/assets/logo.svg" alt="Sky Walking logo" height="90px" align="right" />

[Apache SkyWalking](https://skywalking.apache.org/) is an open-source APM and observability platform for
distributed systems, providing metrics, tracing, logging, and profiling capabilities.

**SkyWalking GraalVM Distro** is a distribution of the same Apache SkyWalking OAP server, compiled as a
GraalVM native image on JDK 25. It moves all dynamic code generation (OAL, MAL, LAL, TAL, Hierarchy via
ANTLR4 + Javassist) and classpath scanning from runtime to build time, producing a ~265MB self-contained
native binary with the full OAP feature set. No upstream source modifications required.

### Key Differences from Upstream

- **Native binary** instead of JVM — no warm-up, no rules to compile at boot, and about 300 MB of memory while idle
- **Optimized with a recorded profile** — a native image has no JIT compiler that learns which code is hot, so it is [built with a profile](docs/native-profile.md#always-build-with-a-profile) of an OAP under load. Build your own image with it too
- **BanyanDB or Elasticsearch / OpenSearch** — the two included storage providers, BanyanDB by default
- **Built-in module set** — the modules and providers are chosen at build time; `application.yml` turns each on or off (a `-` selector, e.g. `SW_RECEIVER_PPROF=-`) and picks its provider, as upstream
- **Pre-compiled DSL** — all DSL rules compiled at build time; the rule catalogs and the live debugger work, runtime hot-update does not

All existing SkyWalking agents, UI, and tooling work unchanged.

### Quick Start

```bash
docker run -d \
  -p 12800:12800 \
  -p 11800:11800 \
  -e SW_STORAGE_BANYANDB_TARGETS=<banyandb-host>:17912 \
  -e SW_CONFIGURATION=none \
  -e JAVA_OPTS=-Xmx2g \
  apache/skywalking-graalvm-distro:latest
```

[Quick Start](docs/quick-start.md) starts a BanyanDB of the right version with it.

### Docker Images

| Registry | Image |
|----------|-------|
| Docker Hub | `apache/skywalking-graalvm-distro` |
| GHCR | `ghcr.io/apache/skywalking-graalvm-distro` |

Available for `linux/amd64` and `linux/arm64`. Set the heap size with `-Xmx`; above 32 GB, take the `-large-heap` tags ([Heap Size](docs/docker-image.md#heap-size)). macOS arm64 (Apple Silicon) native binary is available on the [GitHub Release](https://github.com/apache/skywalking-graalvm-distro/releases) page.

## Documentation

Full documentation is available at [skywalking.apache.org/docs](https://skywalking.apache.org/docs/#ExperimentalGraalVMDistro).

## License

[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)
