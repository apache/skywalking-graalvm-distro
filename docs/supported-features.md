# Supported Features

This distro packages the Apache SkyWalking OAP server as a GraalVM native image with a
**built-in module set**: the modules and providers are chosen at build time, and only those are in the
image. As upstream, `application.yml` decides which of them run and picks each one's provider.

## What's Included

### Storage

| Provider | Status |
|----------|--------|
| **BanyanDB** | Included (default) |
| **Elasticsearch / OpenSearch** | Included (`SW_STORAGE=elasticsearch`) |
| MySQL / PostgreSQL | Not included |

CI runs the storage suite on BanyanDB at the version in upstream's e2e environment, on Elasticsearch 9.3.0, on
Elasticsearch 8.18.8 with the metrics sharded into an index per aggregation function
(`SW_STORAGE_ES_LOGIC_SHARDING=true`), and on OpenSearch 3.0.0 over HTTPS, which requires a client certificate, and
basic auth. Whole-trace queries and the streaming trace queries need BanyanDB: see
[Configuration](configuration.md#storage).

### Cluster

| Provider | Status |
|----------|--------|
| **Standalone** | Included (default) |
| **Kubernetes** | Included |
| ZooKeeper / Consul / Etcd / Nacos | Not included |

### Configuration

| Provider | Status |
|----------|--------|
| **none** | Included |
| **k8s-configmap** | Included (default) |
| Apollo / Consul / Etcd / Nacos / ZooKeeper / gRPC | Not included |

### Data Receivers

All receivers are included:

| Receiver | Protocol | Notes |
|----------|----------|-------|
| Trace (SkyWalking) | gRPC / HTTP | Java, .NET, Go, Python, Node.js, PHP, Rust, Ruby agents |
| JVM Metrics | gRPC | Java agent JVM metrics |
| CLR Metrics | gRPC | .NET CLR metrics |
| Meter (SkyWalking) | gRPC | Custom meter protocol |
| Log | gRPC / HTTP | SkyWalking log protocol |
| Browser | gRPC / HTTP | Browser JS agent |
| Event | gRPC / HTTP | K8s events, custom events |
| Profile | gRPC | On-demand profiling |
| Async Profiler | gRPC | Java async-profiler |
| pprof | gRPC | Go pprof profiling |
| OpenTelemetry | gRPC / HTTP (OTLP) | Traces, metrics and logs. Traces are analyzed by TAL and stored natively (`otlp_span`, queried through TraceQL `/otlp`), or converted to Zipkin with `SW_OTEL_TRACE_STORAGE=zipkin` |
| Envoy / Istio ALS | gRPC | Access log service (HTTP and TCP entries), metrics |
| Zipkin | HTTP / Kafka | Zipkin v1 and v2 spans (disabled by default) |
| Zabbix | TCP | Zabbix agent protocol (disabled by default) |
| Telegraf | HTTP | Telegraf metrics |
| AWS Firehose | HTTP | CloudWatch metrics via Firehose |
| Kafka Fetcher | Kafka | Traces, metrics, logs from Kafka (disabled by default) |
| Cilium Fetcher | gRPC | Hubble flow data (disabled by default) |
| eBPF | gRPC | eBPF profiling data (Rover) |

### Query APIs

| API | Port | Notes |
|-----|------|-------|
| **GraphQL** | 12800 | Primary query API for SkyWalking UI; served by `query-server`, which moves it (with the AI agent conversation API and `/status/config/ttl`) to a port of its own when `SW_QUERY_SERVER_REST_PORT` is set |
| **Streaming query** | 12800 | `POST /query/stream/traces` and `/query/stream/otlp-traces`, and with `SW_ENABLE_ON_DEMAND_POD_LOG=true` the on-demand Pod logs of `/query/stream/pod-logs`, as JSON lines on the port of `query-server`; the traces need BanyanDB |
| **PromQL** | 9090 | Prometheus-compatible query |
| **LogQL** | 3100 | Loki-compatible log query |
| **Zipkin** | 9412 | Zipkin v2 query API (disabled by default) |
| **TraceQL** | 3200 | Tempo-compatible trace query for Grafana; `/otlp` (native OTLP spans), `/zipkin` and `/skywalking` datasources (disabled by default) |
| **Status** | 17128 | Cluster / alarm / TTL status + `/debugging/*` debug-query trace, on the admin-server host (relocated from the query plugin in 11.0.0) |
| **Inspect** | 17128 | SWIP-14 metric catalog + entity enumeration (`/inspect/*`), on the admin-server host |
| **UI Management** | 17128 | Dashboard-template REST (`/ui-management/*`) consumed by the Horizon UI, on the admin-server host |

### Analyzers

| Analyzer | Included |
|----------|----------|
| Agent Analyzer (SkyWalking agent traces and meters, MAL) | Yes |
| Log Analyzer (LAL) | Yes |
| Trace Analyzer (TAL: OTLP spans and SkyWalking agent segments into services, topology, metrics and slow statements) | Yes — rules compiled at build time, see [Configuration](configuration.md#trace-analyzer) |
| iOS / iPadOS span analysis (OpenTelemetry Swift SDK) | Yes |
| GenAI Analyzer (virtual GenAI services from LLM-call spans) | Yes |
| AI Evaluation (SWIP-16 LLM-as-judge) | Yes (disabled by default) |
| AI Agent Conversations (AI Sessionizer files) | Yes |
| Event Analyzer | Yes |

### Other Modules

| Module | Status |
|--------|--------|
| Alarm | Included (webhook, gRPC, Slack, WeChat, DingTalk, Feishu, WeLink, PagerDuty and Discord hooks) |
| Telemetry | Prometheus (self-monitoring metrics on port 1234), or none |
| Exporter | Included (disabled by default) |
| Health Checker | Included |
| AI Pipeline | Included (baseline prediction) |
| DSL live debugger (SWIP-13) | Included — sampling sessions over the bundled MAL/LAL/OAL/TAL rules, probes compiled in at build time |
| Trace pairing debugging | Included — on-demand capture of the OTLP network-alias pairing (`/trace-pairing-debugging/*`) |

### TLS

The same settings as upstream. gRPC TLS runs on the JDK TLS provider instead of OpenSSL
(`netty_tcnative`): the distro replaces `DynamicSslContext` with a `SslProvider.JDK` copy.
So the native image encrypts with the CPU's AES instructions only when it is compiled for CPUs that have them, which the
build does (`-march=haswell` on amd64, `armv8.1-a+aes` on arm64). On a CPU without them, the binary names the features it
needs and exits.

| Endpoint | Settings | Status |
|----------|----------|--------|
| Agent gRPC (`11800`) | `SW_CORE_GRPC_SSL_*` | TLS (`ssl` e2e). As upstream, no client certificate is asked for: `SW_CORE_GRPC_SSL_TRUSTED_CA_PATH` is the CA OAP nodes trust when they call each other |
| Receiver gRPC (`SW_RECEIVER_GRPC_PORT`) | `SW_RECEIVER_GRPC_SSL_*` | TLS; mTLS with `SW_RECEIVER_GRPC_SSL_TRUSTED_CAS_PATH` (`mtls` e2e) |
| gRPC of ALS, the admin server and eBPF, on ports of their own | `SW_ALS_GRPC_SSL_*`, `SW_ADMIN_SERVER_GRPC_SSL_*`, `SW_EBPF_GRPC_SSL_*` | TLS |
| REST servers | `SW_*_REST_SSL_*`; `SW_RECEIVER_AWS_FIREHOSE_HTTP_ENABLE_TLS` and `..._HTTP_TLS_*`; `SW_TELEMETRY_PROMETHEUS_SSL_*` | HTTPS |
| OAP → BanyanDB | `SW_STORAGE_BANYANDB_SSL_TRUST_CA_PATH` | TLS, CA reloaded on rotation (`banyandb-ca-rotation` e2e) |
| OAP → Elasticsearch / OpenSearch | `SW_STORAGE_ES_HTTP_PROTOCOL=https`, `SW_STORAGE_ES_SSL_*` | TLS and mTLS with a JKS or PKCS12 truststore and keystore (`storage-opensearch` e2e) |

## Optional Modules

These modules are disabled by default. Enable them with environment variables:

| Module | Enable With |
|--------|-------------|
| Zipkin Receiver | `SW_RECEIVER_ZIPKIN=default` |
| Zipkin Query | `SW_QUERY_ZIPKIN=default` |
| Zabbix Receiver | `SW_RECEIVER_ZABBIX=default` |
| Kafka Fetcher | `SW_KAFKA_FETCHER=default` |
| Cilium Fetcher | `SW_CILIUM_FETCHER=default` |
| Exporter | `SW_EXPORTER=default` |
| TraceQL | `SW_TRACEQL=default` (plus `SW_TRACEQL_ENABLE_DATASOURCE_OTLP=true` etc. per datasource) |
| AI Evaluation | `SW_AI_EVALUATION=default` |

The Trace Analyzer (TAL) is on by default and analyzes the SkyWalking agents' segments as well as OTLP spans, so the
native trace receiver and the Kafka fetcher require it, as does `trace-pairing-debugging`; `SW_TRACE_ANALYZER=-` fails
the boot while any of them is loaded.

## Known Limitations

### DSL Rules Are Read-Only (Live Debugger Yes, Hot-Update No)

All MAL / LAL / OAL / TAL rules are pre-compiled at build time. The precompiler compiles the SWIP-13
debug probes into every MAL / LAL / OAL / TAL rule class (the same codegen switch the upstream OAP flips at boot), so
the live debugger works on the bundled rules; only runtime-rule hot-update, which generates
bytecode at runtime, is unavailable. Upstream has no runtime rules for TAL either. To change a rule of any of them,
build the image with your rule files ([Compiling Your Own Rules](rules-overlay.md)).

| Admin API | Status |
|-----------|--------|
| `/dsl-debugging/*` (SWIP-13 live debugger: sessions over MAL, LAL, OAL and TAL rules) | Supported on the bundled rules |
| `GET /runtime/oal/files`, `/runtime/oal/files/{name}`, `/runtime/oal/rules[/{source}]` | Supported (upstream handler) |
| `GET /runtime/tal/files`, `/runtime/tal/files/{name}` | Supported (upstream handler) |
| `/trace-pairing-debugging/*` (capture of the OTLP network-alias pairing) | Supported (upstream module) |
| `GET /runtime/rule/list`, `/runtime/rule/bundled`, `/runtime/rule/status`, `GET /runtime/rule` (YAML + `X-Sw-*` headers) | Supported: answered as upstream answers on a node with no runtime rule; every rule it lists is `BUNDLED`, no apply is ever found |
| `POST /runtime/rule/addOrUpdate`, `/inactivate`, `/delete`, `GET /runtime/rule/dump`, `/runtime/mal/*`, `/runtime/lal/*` | **HTTP 501** (runtime-rule hot-update) |
| GraphQL `test(requests: LogTestRequest!)`, the LAL log test tool (`SW_QUERY_GRAPHQL_ENABLE_LOG_TEST_TOOL`) | **Not supported**: it compiles the rule it is given at runtime; answers an error saying so |

The Horizon UI's DSL catalog, editor, OAL and live-debug pages therefore work against this distro;
saving or deleting a rule is refused with a structured 501. `SW_DSL_DEBUGGING_INJECTION_ENABLED`
only gates the debug API here — the probes are always compiled in. Use the upstream JVM OAP
distribution if you need hot-update.

## Differences from Upstream SkyWalking

| Aspect | Upstream | This Distro |
|--------|----------|-------------|
| Runtime | JVM (JDK 11+) | GraalVM native image |
| Startup | Compiles the DSL rules at every boot | Compiled into the image when it is built |
| Optimization | The JIT compiler learns at run time which code is hot | A [recorded profile](native-profile.md#always-build-with-a-profile) tells the compiler when the image is built |
| Binary | ~200MB+ of JARs + JVM | ~265MB self-contained binary |
| Storage | BanyanDB, ES / OpenSearch, MySQL, PostgreSQL | BanyanDB, ES / OpenSearch |
| Cluster | ZK, K8s, Consul, Etcd, Nacos | Standalone, K8s |
| Dynamic configuration | Apollo, Consul, Etcd, Nacos, ZooKeeper, gRPC, K8s ConfigMap or none | K8s ConfigMap or none |
| Module loading | SPI discovery of the providers on the classpath, selected by `application.yml` | Same, over the providers built into the image |
| DSL rules | Hot-update + live debugger | Live debugger on bundled rules; read-only catalogs; no hot-update |
| TLS/SSL | gRPC TLS on OpenSSL (`netty_tcnative`) | Same settings; gRPC TLS on the JDK TLS provider |

## Compatibility

- **SkyWalking agents**: All official SkyWalking agents are compatible (Java, .NET, Go, Python, Node.js, PHP, Rust, Ruby, C++, Satellite)
- **SkyWalking UI**: Fully compatible — use the Horizon UI, the official UI since SkyWalking 11.0.0
- **OpenTelemetry**: OTLP traces, metrics and logs via gRPC and HTTP; traces analyzed by TAL
- **Grafana**: TraceQL (Tempo) datasource when `traceQL` is enabled
- **Zipkin**: Zipkin v2 API (receiver + query) when enabled
- **Prometheus**: PromQL query API for Grafana integration
- **Storage**: Requires BanyanDB or Elasticsearch / OpenSearch as the storage backend

## Architecture

```
                    ┌──────────────────────────────────┐
                    │   SkyWalking GraalVM Native OAP  │
Agents ──gRPC──────►│                                  │
OTLP ──gRPC/HTTP───►│  Receivers → Analyzers → Storage │──► BanyanDB, or Elasticsearch / OpenSearch
Zipkin ──HTTP──────►│                                  │
                    │  Query APIs (GraphQL/PromQL/...)  │◄── SkyWalking UI
                    │  Alarm → Webhooks                │
                    └──────────────────────────────────┘
```
