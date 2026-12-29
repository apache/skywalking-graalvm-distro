# Pre-Built Docker Images

Pre-built multi-architecture Docker images are published to **GitHub Container Registry (GHCR)**
on every push to the `main` branch and for every release via CI. Releases are on **Docker Hub** too.

## Image Repository

```
ghcr.io/apache/skywalking-graalvm-distro
apache/skywalking-graalvm-distro            # Docker Hub, releases only
```

GitHub Packages page: [https://github.com/apache/skywalking-graalvm-distro/pkgs/container/skywalking-graalvm-distro](https://github.com/apache/skywalking-graalvm-distro/pkgs/container/skywalking-graalvm-distro)

## Tags

| Tag | Description |
|-----|-------------|
| `latest` | The newest release |
| `<version>` | A release, such as `0.6.0` |
| `<commit-sha>` | A build of the `main` branch, by the full commit SHA. GHCR only |
| `latest-large-heap`, `<version>-large-heap`, `<commit-sha>-large-heap` | The same, for a heap above 32 GB: see [Heap Size](#heap-size) |

## Supported Architectures

Each tag is a multi-architecture manifest supporting:

- `linux/amd64`
- `linux/arm64`

Docker automatically selects the correct architecture for your platform.

## Pull the Image

```bash
docker pull ghcr.io/apache/skywalking-graalvm-distro:latest
```

Or pin to a specific commit:

```bash
docker pull ghcr.io/apache/skywalking-graalvm-distro:<commit-sha>
```

## Run with Docker

### Standalone with BanyanDB

The simplest way is to use the included `docker-compose.yml`, replacing the locally built image
with the pre-built one:

```bash
# Clone the repo (for docker-compose.yml and config files only)
git clone https://github.com/apache/skywalking-graalvm-distro.git
cd skywalking-graalvm-distro

# Run with pre-built image
OAP_IMAGE=ghcr.io/apache/skywalking-graalvm-distro:latest docker compose -f docker/docker-compose.yml up
```

`OAP_JAVA_OPTS=-Xmx4g` changes the heap size, 2 GB in that file.

### Manual Docker Run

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

With Elasticsearch or OpenSearch as the storage:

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

## Environment Variables

All settings from [Configuration](configuration.md) are configurable via environment variables.
Common ones for Docker deployment:

| Variable | Description | Default |
|----------|-------------|---------|
| `SW_STORAGE` | Storage provider (`banyandb`, or `elasticsearch` for Elasticsearch / OpenSearch) | `banyandb` |
| `SW_STORAGE_BANYANDB_TARGETS` | BanyanDB server address | `127.0.0.1:17912` |
| `SW_STORAGE_ES_CLUSTER_NODES` | Elasticsearch / OpenSearch addresses, separated by commas | `localhost:9200` |
| `SW_CLUSTER` | Cluster mode (`standalone` or `kubernetes`) | `standalone` |
| `SW_CONFIGURATION` | Dynamic config provider (`none` or `k8s-configmap`) | `k8s-configmap` |
| `SW_CORE_REST_PORT` | REST API port | `12800` |
| `SW_CORE_GRPC_PORT` | gRPC port | `11800` |
| `SW_TELEMETRY_PROMETHEUS_PORT` | Prometheus metrics port | `1234` |
| `SW_LOG_LEVEL` | Log4j2 log level | `INFO` |
| `JAVA_OPTS` | Flags passed to the native binary: the [heap size](#heap-size) (`-Xmx4g`), `-Dmode=init` | *(empty)* |

## Heap Size

As with the JVM image, set the heap where you deploy: `-Xmx` in `JAVA_OPTS`, or `oap.javaOpts` of the Helm chart. The
examples here use `-Xmx2g`; give the container more memory than that, as the heap is not all a process needs.

For a heap above 32 GB, take the `<tag>-large-heap` image. The collector is G1, and the size of its regions is fixed when
the image is compiled: 16 MB in the default image, 32 MB in this one, which also uses references that reach beyond 32 GB.
They take more memory for the same data, so use the default image below that. The default image does not boot with an
`-Xmx` above it.

`-Xmx`, `-Xms` and `-D` work as in a JVM. An option the binary does not know, such as `-XX:+UseG1GC`, stops the boot with
`Could not find option`.

## Exposed Ports

| Port | Protocol | Service |
|------|----------|---------|
| 12800 | HTTP | REST API — GraphQL query, health check, HTTP data receivers |
| 11800 | gRPC | Agent data collection — traces, metrics, logs, profiling |
| 1234 | HTTP | Prometheus self-telemetry metrics |

## Image Details

- **Base image**: `debian:bookworm-slim`
- **Contents**: Native binary (`oap-server`, ~265MB) + `config/` directory
- **Collector**: G1. The binary is built with a [recorded profile](native-profile.md), which the label
  `org.apache.skywalking.compiling-policy` names
- **Entrypoint**: `./oap-server` with `JAVA_OPTS` forwarded as command-line arguments
- **No JVM**: The image does not contain a JVM — the binary is a self-contained GraalVM native image
