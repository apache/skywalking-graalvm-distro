# FAQ

## General

### How is this different from upstream Apache SkyWalking?

This is a **distribution** of the same Apache SkyWalking OAP server, compiled as a GraalVM
native image. The observability features are identical. The differences are:

- **Native binary** instead of JVM — faster startup, lower memory; [optimized with a recorded profile](native-profile.md#always-build-with-a-profile) in place of a JIT compiler
- **BanyanDB or Elasticsearch / OpenSearch storage** — no MySQL/PostgreSQL support
- **Built-in module set** — the modules and providers are chosen at build time; `application.yml` turns each on or off (a `-` selector, e.g. `SW_RECEIVER_PPROF=-`) and picks its provider, as upstream
- **No runtime code generation** — all DSL compilation happens at build time

Your existing SkyWalking agents, UI, and tooling work unchanged.

### Can I use Elasticsearch as storage?

Yes. Set `SW_STORAGE=elasticsearch` and `SW_STORAGE_ES_CLUSTER_NODES`; the same provider serves OpenSearch, as
upstream. See the [storage settings](configuration.md#storage) and the versions CI runs in
[Supported Features](supported-features.md#storage). BanyanDB stays the default.

The JDBC storages (MySQL, PostgreSQL) are not included. For those, use the standard upstream SkyWalking
distribution.

### Can I use the standard SkyWalking UI?

Yes. [Horizon UI](https://github.com/apache/skywalking-horizon-ui), the official UI since SkyWalking 11.0.0, connects to the
OAP server as to the upstream one: the GraphQL API on port 12800, and the admin API on port 17128.

### What agents are compatible?

All official SkyWalking agents work with this distro — they communicate via the same
gRPC/HTTP protocols. OpenTelemetry agents sending OTLP data also work.

### Can I enable TLS/SSL for gRPC?

Yes, with the upstream settings: `SW_CORE_GRPC_SSL_*` for the agent port, `SW_RECEIVER_GRPC_SSL_*` for a
separate receiver port (mTLS when `SW_RECEIVER_GRPC_SSL_TRUSTED_CAS_PATH` is set), and `SW_*_REST_SSL_*` for the
HTTP servers. The native image runs gRPC TLS on the JDK TLS provider instead of OpenSSL (`netty_tcnative`); see
[Supported Features](supported-features.md#tls).

---

## Deployment

### What are the system requirements?

- **CPU**: amd64 with `x86-64-v3` (AVX2, BMI2, FMA), AES and PCLMULQDQ, such as Intel Haswell, AMD Zen, or later; or arm64 from ARMv8.1 with AES and PMULL
- **Memory**: a heap of 1 GB or more for production, set with `-Xmx`, and a container with more memory than the heap; see [Heap Size](docker-image.md#heap-size). An idle server takes about 300 MB
- **Storage**: a BanyanDB instance or an Elasticsearch / OpenSearch cluster (can run on same host or separately)
- **OS**: Linux (native binary). Docker images based on `debian:bookworm-slim`

### How do I run in Kubernetes?

1. Deploy BanyanDB (see [BanyanDB docs](https://skywalking.apache.org/docs/skywalking-banyandb/latest/readme/))
2. Deploy the OAP native image, of a release that accepts your BanyanDB version, with:
   ```yaml
   env:
     - name: SW_STORAGE_BANYANDB_TARGETS
       value: "banyandb:17912"
     - name: SW_CLUSTER
       value: "kubernetes"
     - name: SW_CLUSTER_K8S_NAMESPACE
       value: "skywalking"
     - name: JAVA_OPTS
       value: "-Xmx2g"
   resources:
     limits:
       memory: 3Gi
   ```
3. Configure health checks on port 12800 (`/healthcheck`)

### How do I enable Zipkin support?

Set two environment variables:

```bash
SW_RECEIVER_ZIPKIN=default   # Zipkin span receiver on port 9411
SW_QUERY_ZIPKIN=default      # Zipkin query API on port 9412
```

### How do I configure alarms?

Mount a custom `alarm-settings.yml` into the container at `/skywalking/config/alarm-settings.yml`.
The alarm configuration format is the same as upstream SkyWalking.
See [Alarm documentation](https://skywalking.apache.org/docs/main/next/en/setup/backend/backend-alarm/).

---

## Troubleshooting

### The native binary fails to start

Check for these common issues:

1. **Another BanyanDB version**: `Incompatible BanyanDB server API version` names the ones this OAP accepts. Take the
   BanyanDB image that `docker/docker-compose.yml` of the same distro version names.

2. **Storage not reachable**: Ensure `SW_STORAGE_BANYANDB_TARGETS` points to a running BanyanDB, or
   `SW_STORAGE_ES_CLUSTER_NODES` to a running Elasticsearch / OpenSearch with `SW_STORAGE=elasticsearch`.
   The OAP server will retry but may fail if the storage is not available during schema installation.

3. **Outside Kubernetes**: `listSyncAndWatch failed for ... configmaps` means that the OAP looks for its dynamic
   configuration in Kubernetes, the default here. Set `SW_CONFIGURATION=none`.

4. **Port conflicts**: The default ports (12800, 11800) may be in use. Check with `netstat` or `ss`.

5. **Insufficient memory**: `OutOfMemoryError` in the log means that the heap is too small: raise `-Xmx`. A container
   that is killed (`OOMKilled`, exit code 137) has a limit too close to the heap: raise the limit.

### The boot fails with "no provider found"

A module's selector names a provider the image does not ship, for example `SW_STORAGE=mysql`: only
BanyanDB and Elasticsearch / OpenSearch are included. Upstream fails its boot the same way for a provider it does not have. Check
[Supported Features](supported-features.md) for the list of included modules and providers.

### The native OAP fails with "No .../config"

The native binary reads its configuration from the `config/` directory next to it (`oap-native/config/` in the
distribution, `/skywalking/config/` in the Docker image), whatever the working directory. Keep `config/` beside
`oap-server`, or mount your own over it.

### How do I change the log level?

Set the `SW_LOG_LEVEL` environment variable:

```bash
SW_LOG_LEVEL=DEBUG   # Options: TRACE, DEBUG, INFO, WARN, ERROR
```

The native image uses console-only logging (no file rotation).

---

## Building

### Do I need GraalVM to use this distro?

No. Pre-built Docker images are available at `ghcr.io/apache/skywalking-graalvm-distro`.
GraalVM is only needed if you want to build from source.

### What GraalVM version is required for building?

Oracle GraalVM 25.6 (JDK 25), the release CI builds with. The Makefile picks the newest GraalVM 25.6 under sdkman
(`sdk install java 25.6.5.1-graal`), else a GraalVM `JAVA_HOME` or `GRAALVM_HOME`, and warns when that is another release.
`make GRAAL_HOME=<dir>` overrides the pick. GraalVM Community compiles the image too, without a recorded profile and with the
Serial collector.

### Why do I have to build with a profile?

Because a native image never optimizes itself. A JVM finds its hot code while it runs; the native image keeps what the compiler
decided before the first run, and without a profile the compiler guesses. The same OAP took 27% more CPU without one. The
published profile is a small download:

```bash
make fetch-profile
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
```

[Always Build with a Profile](native-profile.md#always-build-with-a-profile) has the measurement, and when to record one of your own.

### The native image build runs out of memory

It takes 11 to 13 GB at its peak: use a machine, or a Docker Desktop, with 16 GB. The compiler is a process of its own, so
`MAVEN_OPTS` does not reach it. `NATIVE_IMAGE_OPTIONS` does, and gives it the heap CI's builds have:

```bash
NATIVE_IMAGE_OPTIONS=-J-Xmx13g make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
```

### How do I cross-compile for Linux on macOS?

```bash
make native-image-macos
```

This runs the native-image build inside a Docker container, producing a Linux binary while reusing your host Maven cache.
The container has GraalVM Community, so the binary has no recorded profile and the Serial collector: try a change with it, but
take the published image, or one built on Linux, to deploy.
