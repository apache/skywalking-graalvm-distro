# FAQ

## General

### How is this different from upstream Apache SkyWalking?

This is a **distribution** of the same Apache SkyWalking OAP server, compiled as a GraalVM
native image. The observability features are identical. The differences are:

- **Native binary** instead of JVM — faster startup, lower memory
- **BanyanDB or Elasticsearch / OpenSearch storage** — no H2/MySQL/PostgreSQL support
- **Built-in module set** — the modules and providers are chosen at build time; `application.yml` turns each on or off (a `-` selector, e.g. `SW_RECEIVER_PPROF=-`) and picks its provider, as upstream
- **No runtime code generation** — all DSL compilation happens at build time

Your existing SkyWalking agents, UI, and tooling work unchanged.

### Can I use Elasticsearch as storage?

Yes. Set `SW_STORAGE=elasticsearch` and `SW_STORAGE_ES_CLUSTER_NODES`; the same provider serves OpenSearch, as
upstream. See the [storage settings](configuration.md#storage) and the versions CI runs in
[Supported Features](supported-features.md#storage). BanyanDB stays the default.

The JDBC storages (H2, MySQL, PostgreSQL) are not included. For those, use the standard upstream SkyWalking
distribution.

### Can I use the standard SkyWalking UI?

Yes. The SkyWalking Booster UI connects to the OAP server via the same GraphQL API
on port 12800. No changes needed.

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
2. Deploy the OAP native image with:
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

1. **Storage not reachable**: Ensure `SW_STORAGE_BANYANDB_TARGETS` points to a running BanyanDB, or
   `SW_STORAGE_ES_CLUSTER_NODES` to a running Elasticsearch / OpenSearch with `SW_STORAGE=elasticsearch`.
   The OAP server will retry but may fail if the storage is not available during schema installation.

2. **Port conflicts**: The default ports (12800, 11800) may be in use. Check with `netstat` or `ss`.

3. **Insufficient memory**: `OutOfMemoryError` in the log means that the heap is too small: raise `-Xmx`. A container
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

GraalVM 25.6 (JDK 25) with `native-image` installed, the release CI builds with. The Makefile
picks the newest GraalVM 25.6 under sdkman (`sdk install java 25.6.5.1-graal`), else a GraalVM
`JAVA_HOME`, and warns when that is another release. `make GRAAL_HOME=<dir>` overrides the pick.

### The native image build runs out of memory

The native image build requires ~8GB RAM. Set Maven memory limits:

```bash
export MAVEN_OPTS="-Xmx4g"
make native-image
```

### How do I cross-compile for Linux on macOS?

```bash
make native-image-macos
```

This runs the native-image build inside a Docker container, producing a Linux binary
while reusing your host Maven cache.
