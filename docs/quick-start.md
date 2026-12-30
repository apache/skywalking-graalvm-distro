# Quick Start

Get the SkyWalking GraalVM native OAP server running in under 5 minutes.

## Option 1: Docker Compose (Recommended)

The Compose file starts BanyanDB and the OAP server. Take it from the version you run: an OAP accepts certain BanyanDB
versions only, and fails to start with `Incompatible BanyanDB server API version` on another.

```bash
git clone --branch v<version> https://github.com/apache/skywalking-graalvm-distro.git
cd skywalking-graalvm-distro
OAP_IMAGE=apache/skywalking-graalvm-distro:<version> docker compose -f docker/docker-compose.yml up
```

`<version>` is a [release](https://github.com/apache/skywalking-graalvm-distro/releases) from 0.6.0 on. To run the `main`
branch, take the image CI built of the same commit:

```bash
git clone https://github.com/apache/skywalking-graalvm-distro.git
cd skywalking-graalvm-distro
OAP_IMAGE=ghcr.io/apache/skywalking-graalvm-distro:$(git rev-parse HEAD) docker compose -f docker/docker-compose.yml up
```

The OAP server is ready when you see the module init table in logs. A few seconds later this answers `200 OK`:

```bash
curl -i http://localhost:12800/healthcheck
```

### Connect Your Application

Point your SkyWalking agent to the OAP server:

```bash
# Java agent example
java -javaagent:skywalking-agent.jar \
  -Dskywalking.collector.backend_service=localhost:11800 \
  -jar your-app.jar
```

Or send OpenTelemetry data:

```bash
# OTLP gRPC endpoint
export OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost:11800
```

### Ports

| Port | Service |
|------|---------|
| 12800 | REST API (GraphQL query, health check, HTTP receivers) |
| 11800 | gRPC (agent data collection, OTLP) |
| 17912 | BanyanDB |

## Option 2: Docker Run

If you already have BanyanDB running, of a version this release accepts:

```bash
docker run -d \
  -p 12800:12800 \
  -p 11800:11800 \
  -e SW_STORAGE_BANYANDB_TARGETS=<banyandb-host>:17912 \
  -e SW_CLUSTER=standalone \
  -e SW_CONFIGURATION=none \
  -e JAVA_OPTS=-Xmx2g \
  ghcr.io/apache/skywalking-graalvm-distro:latest
```

If you already have Elasticsearch or OpenSearch running:

```bash
docker run -d \
  -p 12800:12800 \
  -p 11800:11800 \
  -e SW_STORAGE=elasticsearch \
  -e SW_STORAGE_ES_CLUSTER_NODES=<elasticsearch-host>:9200 \
  -e SW_CLUSTER=standalone \
  -e SW_CONFIGURATION=none \
  -e JAVA_OPTS=-Xmx2g \
  ghcr.io/apache/skywalking-graalvm-distro:latest
```

## Option 3: Build from Source

See [Compiling from Source](compiling.md) for what it needs, and for the full instructions. Always build the native image with
the recorded profile, as [without one it runs slower](native-profile.md#always-build-with-a-profile).

```bash
# Quick build + run
git clone --recurse-submodules https://github.com/apache/skywalking-graalvm-distro.git
cd skywalking-graalvm-distro
make init-skywalking    # first time only
make fetch-profile
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
make docker-native
docker compose -f docker/docker-compose.yml up
```

## What's Next

- [Configuration](configuration.md) — all environment variables and module settings
- [Pre-Built Docker Images](docker-image.md) — image tags, architectures, heap size
- [Supported Features](supported-features.md) — what's included in this distro
