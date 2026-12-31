# E2E Test Cases — GraalVM Native OAP

Applicable end-to-end test cases immigrated from upstream `skywalking/test/e2e-v2/cases/`.

**Constraints:**
- OAP runs as **native binary** (not JVM)
- Storage: **BanyanDB**, with the storage suite also on **Elasticsearch** and **OpenSearch**
- Cluster: **standalone** or **Kubernetes** (no Zookeeper, no etcd)

Upstream cases that use MySQL/PostgreSQL storage, or require Zookeeper/etcd clustering, are excluded, and so are
the Elasticsearch variants of cases adopted on BanyanDB: the storage cases cover that provider.

---

## Implemented

Every case below runs in CI (`.github/workflows/ci.yml`) against the native image: in the `e2e` matrix, the rules overlay in a job
of its own.

| Case | Dir | Modules Tested |
|------|-----|----------------|
| Simple Java Agent | `simple-java-agent/` | Core tracing, metrics, topology (Java agent) |
| Istio ALS | `istio-als/` | Envoy ALS receiver, LAL input-type routing, K8s cluster |
| Event | `event/` | `receiver-event` |
| Alarm | `alarm/` | `alarm` module, webhook, admin `/status/alarm/*` (rules, rule detail, running context) |
| Rules Overlay | `rules-overlay/` | A native image built with an external rules overlay (`rules-overlay/rules/`, copied out of the checkout): its own MAL / LAL / TAL rules under a custom layer and an OAL script over agent services, kept bundled `core.oal` and native TAL, excluded bundled rules absent. Runs in the `Rules Overlay` CI job, which builds that image |
| Log | `log/` | `receiver-log`, LAL engine |
| Meter | `meter/` | `receiver-meter`, MAL (`meter-analyzer-config`), virtual cache/DB |
| Trace Profiling | `trace-profiling/` | Trace profiling lifecycle |
| Async Profiler | `async-profiler/` | `receiver-async-profiler`: task, JFR upload and parsing, stored frame trees |
| pprof | `pprof/` | `receiver-pprof`: task, profile upload and parsing, stored frame trees (Go agent) |
| VM Telegraf | `vm-telegraf/` | `receiver-telegraf` |
| VM Zabbix | `vm-zabbix/` | `receiver-zabbix` (disabled by default) |
| Zipkin | `zipkin/` | `receiver-zipkin`, `query-zipkin` (disabled by default) |
| PromQL | `promql/` | `promql` query API |
| LogQL | `logql/` | `logql` query API |
| TraceQL | `traceql/` | `traceQL` (Zipkin datasource) |
| Baseline | `baseline/` | Baseline prediction, alarm |
| Auth | `auth/` | gRPC token authentication |
| OTLP Traces | `otlp-traces/` | OTLP traces / metrics / logs |
| Virtual MQ | `virtual-mq/` | Virtual MQ layer (Kafka-instrumented) |
| Server Clusters | `server-clusters/` | `server-clusters.yml` on the native trace analysis: two Java-agent Kafka producers reporting the broker by different `;`-joined lists, and the consumer's broker, drawn as one `VIRTUAL_MQ` service |
| Kafka Exporter | `exporter/` | Kafka exporter |
| SSL | `ssl/` | gRPC TLS (JDK SSL provider) |
| mTLS | `mtls/` | gRPC mutual TLS |
| Query Port | `query-port/` | Query APIs on their own port (`query-server`), receivers on theirs (`receiver-sharing-server`) |
| RabbitMQ | `rabbitmq/` | RabbitMQ OTel rules |
| RocketMQ | `rocketmq/` | RocketMQ OTel rules |
| ActiveMQ | `activemq/` | ActiveMQ OTel rules |
| Pulsar | `pulsar/` | Pulsar / BookKeeper OTel rules |
| Kafka Monitoring | `kafka-monitoring/` | Kafka OTel rules |
| Redis | `redis/` | Redis OTel rules |
| MongoDB | `mongodb/` | MongoDB OTel rules |
| Flink | `flink/` | Flink OTel rules |
| AWS DynamoDB | `aws-dynamodb/` | AWS DynamoDB (Firehose) |
| AWS S3 | `aws-s3/` | AWS S3 metrics (OTLP over gRPC) + the Firehose HTTP receiver (`/aws/firehose/metrics` request and answer) |
| AWS EKS | `aws-eks/` | AWS EKS OTel rules |
| AWS API Gateway | `aws-api-gateway/` | AWS API Gateway (Firehose) |
| Self Observability | `so11y/` | OAP self-observability (Prometheus telemetry via OTel collector) |
| MQE | `mqe/` | Metrics Query Engine |
| Virtual GenAI | `virtual-genai/` | GenAI provider/model metrics (`gen-ai-analyzer`), LLM-as-judge evaluation (`ai-evaluation`, `gen-ai-model` MAL) |
| TraceQL SkyWalking | `traceql-skywalking/` | `traceQL` (SkyWalking datasource) |
| DSL Management | `dsl-management/` | Read-only DSL catalogs (`/runtime/rule/*`, `/runtime/oal/*`) + HTTP 501 for runtime-rule mutations, via curl and `swctl admin` |
| DSL Debugging | `dsl-debugging/` | SWIP-13 live debugger: status + session cycles on bundled MAL and LAL rules |
| Airflow | `airflow/` | Airflow layer OTel rules (upstream mock replay sender) |
| BanyanDB Self Observability | `banyandb-so11y/` | BanyanDB self-observability (SWIP-15: liaison + data node, endpoint + instance-relation rules) |
| DSL Debugging OAL | `dsl-debugging-oal/` | Upstream OAL live-debug flow (real samples on `service_relation_server_cpm`) |
| DSL Debugging TAL native | `dsl-debugging-tal-native/` | Upstream TAL live-debug flow over agent segments: the `/runtime/tal/*` listing, statement and block sessions on the bundled native rules |
| DSL Debugging TAL OTLP | `dsl-debugging-tal-otlp/` | Upstream TAL live-debug flow over OTLP spans (`otlp-general`, paged session records) plus the `trace-pairing-debugging` capture |
| DSL Debugging Cluster Paging | `dsl-debugging-cluster-paging/` | kind, two OAP replicas on the Kubernetes coordinator: upstream's cluster-paging flow (a TAL session through one node collects the other's records over the admin-internal gRPC bus; pages across both nodes cover the capture), with the nodes named by pod IP |
| AI Agent Conversations | `ai-agent/` | `ai-agent-conversation` (AI Sessionizer files via `lal/ai-agent.yaml`, `asz.view` fold), `ai-agent/*` OTel rules |
| BanyanDB Trace Sampling | `banyandb-trace-sampling/` | `banyandb-trace-sampling` OTel rules (plugin-capable BanyanDB running the sampler chain) |
| BanyanDB Auth Rotation | `banyandb-auth-rotation/` | BanyanDB credential hot-reload (`secretsManagementFile`) + storage suite |
| BanyanDB CA Rotation | `banyandb-ca-rotation/` | BanyanDB TLS trust CA rotation (old+new CA, new server cert, new CA only) + storage suite, then rejection of an unrelated CA |
| Storage Elasticsearch | `storage-elasticsearch/` | Storage suite on Elasticsearch 9 (`SW_STORAGE=elasticsearch`) + upstream's extra Elasticsearch queries |
| Storage Elasticsearch Sharding | `storage-elasticsearch-sharding/` | The same on Elasticsearch 8 with an index per aggregation function (`SW_STORAGE_ES_LOGIC_SHARDING`) |
| Storage Elasticsearch Time Series | `storage-elasticsearch-time-series/` | Upstream's `storage/es/es-time-series` on Elasticsearch 9.6: the metrics in `index.mode: time_series` indices (`enableMetricsTimeSeries: auto`), the other ones in plain indices, a point overwritten in place |
| Storage Elasticsearch Pre-install Check | `storage-elasticsearch-pre-install-check/` | Upstream's `storage/es/pre-install-check` on Elasticsearch 8 with logic sharding: the storage is checked before its install, over the data a stock 11.1.0 OAP left |
| Storage OpenSearch | `storage-opensearch/` | Storage suite on OpenSearch 3 over HTTPS with mTLS (JKS truststore, PKCS12 keystore) and basic auth |
| OTLP Traces Native | `otlp-traces-native/` | Native OTLP span storage (`otlpTraceStorage: otlp`), TraceQL `/otlp` datasource, `trace-analyzer` (TAL `otlp-general`: services, topology, metrics, slow statements) |
| Server Clusters OTLP | `server-clusters-otlp/` | `server-clusters.yml` through TAL `findServerClusterName` in the pre-compiled `otlp-general` rule: an OTel Python confluent-kafka producer (`kafka:9092`) and consumer (`kafka-node:9092`) meet at one `OTLP_VIRTUAL_MQ` broker |
| OTLP Traces Cluster | `otlp-traces-cluster/` | kind, two OAP replicas on the Kubernetes coordinator: TAL span pairing across nodes (each call's CLIENT and SERVER halves reach different replicas; its alias needs the `PairingFact` to cross to the trace's owner) |
| VM OTel Hostmetrics | `vm-otel-hostmetrics/` | OTel Collector hostmetrics + replayed Windows OTLP fixtures → `vm`, `windows`, `process-hostmetrics-{linux,windows}` OTel rules |
| OTLP Virtual GenAI | `otlp-virtual-genai/` | GenAI metrics + LLM-as-judge evaluation from OTLP spans converted to Zipkin (`otlpTraceStorage: zipkin`) |
| OTLP Virtual GenAI Native | `otlp-virtual-genai-native/` | GenAI metrics + evaluation from natively stored OTLP spans (`traceRef.type: OTLP`) |
| Zipkin Virtual GenAI | `zipkin-virtual-genai/` | GenAI metrics + evaluation from Zipkin spans (`receiver-zipkin`) |
| Mixed Virtual GenAI | `mixed-virtual-genai/` | Evaluation `traceRef` per trace store (SkyWalking, OTLP, Zipkin) and `relatedTrace` lookup on one OAP |
| iOS | `ios/` | OTLP traces/logs from iOS: `ios-analyzer` span listeners (HTTP + MetricKit), `ios/*` OTel rules, `lal/ios-metrickit.yaml` |
| WeChat Mini Program | `miniprogram-wechat/` | `miniprogram/wechat-*` OTel rules, `lal/miniprogram.yaml`, `log-mal-rules/miniprogram-wechat.yaml` (published SkyAPM simulator) |
| Alipay Mini Program | `miniprogram-alipay/` | `miniprogram/alipay-*` OTel rules, `lal/miniprogram.yaml`, `log-mal-rules/miniprogram-alipay.yaml` (published SkyAPM simulator) |
| UI Management | `ui-management/` | `ui-management` dashboard-template CRUD over admin-server via `swctl admin ui-template` |

`envoy-ai-gateway/` is implemented but **not in the CI matrix**: it downloads a ~400 MB Ollama model at runtime
(upstream's CI runs it). Run it manually.

---

## Tier 1 — Core (no external deps beyond OAP + BanyanDB + Java test services)

| Case | Upstream Path | Cluster | Description |
|------|---------------|---------|-------------|
| Basic Java tracing | `simple/jdk/` | Standalone | Java agent + OAP + BanyanDB, traces, metrics, topology |
| Storage validation | `storage/banyandb/` | Standalone | BanyanDB CRUD, auth, topN queries |
| Alarm | `alarm/banyandb/` | Standalone | Alarm rule evaluation, searchable alarm tags |
| Trace profiling | `profiling/trace/banyandb/` | Standalone | Method-level trace profiling |
| Async profiling | `profiling/async-profiler/banyandb/` | Standalone | Async-profiler CPU/allocation profiling |
| Event | `event/banyandb/` | Standalone | Event storage and retrieval |
| Log analysis | `log/banyandb/` | Standalone | LAL log ingestion, filtering, trace correlation |
| Meter analysis | `meter/` | Standalone | MAL custom metrics (spring-micrometer, java-agent) |
| MQE | `mqe/` | Standalone | Metrics Query Engine expressions |
| PromQL | `promql/` | Standalone | Prometheus-compatible query language |
| Browser | `browser/` | Standalone | Browser/JS agent tracing |
| BanyanDB TLS | `storage/banyandb/tls/` | Standalone | TLS-encrypted OAP-to-BanyanDB communication |
| BanyanDB stages | `storage/banyandb/stages/` | Standalone | Hot/warm/cold data tiering, a BanyanDB liaison with three data nodes |

## Tier 2 — Auth and TLS variants (Java agent, no extra infra)

| Case | Upstream Path | Cluster | Description |
|------|---------------|---------|-------------|
| gRPC auth | `simple/auth/` | Standalone | Token-based gRPC authentication |
| gRPC SSL | `simple/ssl/` | Standalone | SSL/TLS gRPC channel |
| gRPC mTLS | `simple/mtls/` | Standalone | Mutual TLS gRPC channel |
| Query port | `simple/query-port/` | Standalone | Query APIs on the `query-server` port, receivers on the sharing server |

## Tier 3 — OTEL and monitoring integrations (OAP + BanyanDB + monitored system + OTEL Collector)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| OTLP traces | `otlp-traces/` | Standalone | OTEL Collector | OpenTelemetry traces, metrics, logs |
| Nginx monitoring | `nginx/` | Standalone | Nginx, Fluent Bit, OTEL Collector | Nginx metrics and error logs |
| ActiveMQ monitoring | `activemq/` | Standalone | ActiveMQ (x3), JMX Exporter, OTEL Collector | Broker/destination metrics |
| Elasticsearch monitoring | `elasticsearch/` | Standalone | Elasticsearch, ES Exporter, OTEL Collector | Cluster/node/index metrics |
| Flink monitoring | `flink/` | Standalone | Flink JobManager + TaskManagers, OTEL Collector | Job/TaskManager metrics |
| Kong monitoring | `kong/` | Standalone | Kong (x2), PostgreSQL, OTEL Collector | API Gateway metrics |
| MongoDB monitoring | `mongodb/` | Standalone | MongoDB (x2), JMX Exporter, OTEL Collector | Cluster/node metrics |
| Pulsar monitoring | `pulsar/` | Standalone | Pulsar (x4), Zookeeper, OTEL Collector | Broker/cluster metrics |
| RabbitMQ monitoring | `rabbitmq/` | Standalone | RabbitMQ, Perf Test (x8), OTEL Collector | Cluster/node metrics |
| RocketMQ monitoring | `rocketmq/` | Standalone | RocketMQ NameServer + Brokers, OTEL Collector | Broker/topic metrics |
| VM telegraf | `vm/telegraf/` | Standalone | Telegraf | VM metrics via Telegraf |
| VM node-exporter | `vm/prometheus-node-exporter/` | Standalone | Node Exporter, OTEL Collector | VM metrics via Prometheus |
| VM zabbix | `vm/zabbix/` | Standalone | Zabbix agent | VM metrics via Zabbix |
| Windows | `win/` | Standalone | Replayed metrics, OTEL Collector | Windows metrics; `vm-otel-hostmetrics` replays them over OTLP |
| APISIX monitoring | `apisix/otel-collector/` | Standalone | APISIX, OTEL Collector | API Gateway metrics |
| ClickHouse monitoring | `clickhouse/clickhouse-prometheus-endpoint/` | Standalone | ClickHouse (x2), Zookeeper, OTEL Collector | Cluster/node metrics |
| MariaDB monitoring | `mariadb/mariadb-slowsql/` | Standalone | MariaDB, exporter, OTEL Collector, Fluent Bit | Metrics and slow SQL |

## Tier 4 — Multi-language agents (OAP + BanyanDB + language-specific agent)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| Go agent | `go/` | Standalone | Go agent | Go service tracing |
| Node.js agent | `nodejs/` | Standalone | Node.js agent | Node.js service tracing |
| PHP agent | `php/` | Standalone | PHP agent | PHP service tracing |
| Lua agent | `lua/` | Standalone | Lua agent | Lua/Nginx tracing |
| Go pprof profiling | `profiling/pprof/banyandb/` | Standalone | Go agent | Go pprof profiling |

## Tier 5 — Kafka integration (OAP + BanyanDB + Kafka)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| Kafka monitoring | `kafka/kafka-monitoring/` | Standalone | Kafka, Zookeeper, JMX Exporter, OTEL Collector | Broker/cluster metrics |
| Kafka log pipeline | `kafka/log/` | Standalone | Kafka, Zookeeper | Log ingestion via Kafka |
| Kafka meter pipeline | `kafka/meter/` | Standalone | Kafka, Zookeeper | Meter data via Kafka |
| Kafka profiling | `kafka/profile/` | Standalone | Kafka, Zookeeper | Profiling data via Kafka |
| Kafka SO11Y | `kafka/simple-so11y/` | Standalone | Kafka, Zookeeper | Self-observability via Kafka |
| Kafka exporter | `exporter/kafka/` | Standalone | Kafka, Zookeeper | Export traces/logs to Kafka |
| Virtual MQ | `virtual-mq/` | Standalone | Kafka, Zookeeper | Virtual message queue tracing |
| Server Clusters | `server-clusters/native/` | Standalone | Kafka, Zookeeper | One broker reached at two addresses, named as one cluster |
| Server Clusters OTLP | `server-clusters/otlp/` | Standalone | Kafka, Zookeeper, OTel Python | The same through TAL `findServerClusterName` |

## Tier 6 — Kubernetes-based (OAP + BanyanDB via Helm on Kind)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| eBPF access log | `profiling/ebpf/access_log/banyandb/` | K8s | Rover, Istio, bookinfo | Envoy access log profiling |
| eBPF continuous profiling | `profiling/ebpf/continuous/banyandb/` | K8s | Rover | Continuous CPU profiling |
| eBPF network profiling | `profiling/ebpf/network/banyandb/` | K8s | Rover, Nginx | Network socket profiling |
| eBPF on-CPU profiling | `profiling/ebpf/oncpu/banyandb/` | K8s | Rover | On-CPU flame graph |
| eBPF off-CPU profiling | `profiling/ebpf/offcpu/` | K8s | Rover | Off-CPU flame graph |
| On-demand Pod logs | `on-demand-pod-log/` | K8s | — | Pod logs, also as a stream (`/query/stream/pod-logs`) |
| Istio metrics | `istio/metrics/banyandb/` | K8s | Istio, bookinfo | Envoy metrics service |
| Envoy Gateway | `envoy-gateway/` | K8s | Envoy Gateway, OTEL Collector | Control plane and data plane metrics and access logs (`ENVOY_GATEWAY_CP`, `ENVOY_GATEWAY`); its rules are pre-compiled and compared in the unit tests |

## Tier 7 — Zipkin protocol (OAP + BanyanDB + Zipkin services)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| Zipkin tracing | `zipkin/banyandb/` | Standalone | Brave-instrumented services | Zipkin trace ingestion and query |

## Tier 8 — Baseline / AI (OAP + BanyanDB + baseline predictor)

| Case | Upstream Path | Cluster | External Deps | Description |
|------|---------------|---------|---------------|-------------|
| Baseline prediction | `baseline/banyandb/` | Standalone | baseline-predictor service | ML-based anomaly detection |

---

## Excluded — wrong storage backend

These upstream cases use MySQL or PostgreSQL, which the image does not ship, or are the Elasticsearch variant of a
case adopted on BanyanDB:

- `storage/mysql/`, `storage/postgres/`
- `alarm/es/`, `alarm/mysql/`, `alarm/postgres/`
- `event/es/`, `event/mysql/`
- `log/es/`, `log/mysql/`, `log/postgres/`
- `profiling/trace/es/`, `profiling/trace/mysql/`, `profiling/trace/postgres/`
- `profiling/async-profiler/es/`, `profiling/async-profiler/mysql/`
- `baseline/es/`
- `mysql/`, `postgresql/` (monitoring of the two, stored in the same kind of database)
- `zipkin/es/`, `zipkin/mysql/`, `zipkin/postgres/`
- `ttl/es/`
- `otlp-traces/native/es/`, `otlp-traces/native/mysql/`, `ai-agent/{es,mysql,postgres}/` (the BanyanDB variants are adopted)
- `logql/` (Elasticsearch)
- `cilium/`, `rover/process/istio/` (Elasticsearch + K8s)
- the Elasticsearch variants of `istio/metrics/` and `istio/als/`, and `istio/ambient-als/` (Elasticsearch + K8s)

## Excluded — wrong cluster mode

- `cluster/zk/banyandb/` (Zookeeper clustering, not supported in this distro)
- `runtime-rule/*`, `dsl-debugging/{mal,lal-block,lal-statement}` (seed rules through runtime-rule hot-update, unsupported here); `inspect/*` (mounts a rule YAML at runtime)
- `gateway/` (Zookeeper-based 2-node OAP cluster)
- `satellite/native-protocols/` (etcd-based clustering)

## Excluded — other reasons

- `python/` (requires Kafka for agent reporting)
- `so11y/` upstream variant (it selects rules at boot, `SW_METER_ANALYZER_ACTIVE_FILES`, which this distro refuses; the distro has a `so11y/` case of its own)
- `airflow/cluster/` (a real Airflow cluster; the distro runs the `airflow/mock` replay instead)
