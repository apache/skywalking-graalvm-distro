# Configuration

The SkyWalking GraalVM Distro uses a simplified `application.yml` covering the modules and providers it ships.
Every setting written with an `SW_*` placeholder is configurable via **system environment variables** at runtime,
following the same `${SW_ENV_VAR:default}` pattern as upstream SkyWalking; a setting without one (`downsampling`, for
one) is set in `application.yml`, and the rule-selecting settings are filled from the rules compiled into the image
(see below).

For the full upstream configuration reference, see the
[SkyWalking Configuration Vocabulary](https://skywalking.apache.org/docs/main/next/en/setup/backend/configuration-vocabulary/).

## Differences from Upstream

This distro ships a subset of the upstream modules/providers, chosen at build time. Modules and providers **not listed
below are not available** — they are not compiled into the distro binary.

Which of the shipped modules run is decided by `application.yml`, as upstream: the OAP loads the modules it names, a
module whose selector is `-` (for example `SW_RECEIVER_PPROF=-`) is not loaded at all, and the selector picks the
provider. A module another loaded module requires (`receiver-sharing-server` for most receivers, `admin-server` for
the admin modules) cannot be removed while that module is loaded: the boot fails, naming both.

The native image reads `application.yml` and the other configuration files from the `config/` directory next to its
executable, whatever the working directory, and from nothing else: without that directory the boot fails at once. The
JVM distribution reads them from its class path, as upstream (`bin/oapService.sh` puts `config/` on it).

### Removed Providers (vs upstream)

| Module | Removed Providers | Reason |
|--------|-------------------|--------|
| **cluster** | zookeeper, consul, etcd, nacos | Only `standalone` and `kubernetes` are included |
| **storage** | mysql, postgresql | Only `banyandb` and `elasticsearch` (which also serves OpenSearch) are included |
| **configuration** | apollo, consul, etcd, nacos, zookeeper, grpc | Only `k8s-configmap` (and `none`) are included |
| **receiver-runtime-rule** | default | Rules cannot change at runtime: [`graalvm-unsupported-admin`](#graalvm-unsupported-admin) takes its place |

All other modules (receivers, analyzers, query, alarm, exporter, etc.) retain their default providers
with the same configuration options as upstream. One default differs: `SW_CONFIGURATION` is `k8s-configmap` here and
`none` upstream, so set `SW_CONFIGURATION=none` outside Kubernetes.

### Optional Modules

Several modules are **disabled by default** (their selector is `-`). Enable them by setting the
corresponding environment variable:

| Module | Enable Via | Default |
|--------|-----------|---------|
| `receiver-zabbix` | `SW_RECEIVER_ZABBIX=default` | disabled |
| `receiver-zipkin` | `SW_RECEIVER_ZIPKIN=default` | disabled |
| `query-zipkin` | `SW_QUERY_ZIPKIN=default` | disabled |
| `kafka-fetcher` | `SW_KAFKA_FETCHER=default` | disabled |
| `cilium-fetcher` | `SW_CILIUM_FETCHER=default` | disabled |
| `exporter` | `SW_EXPORTER=default` | disabled |
| `ai-evaluation` | `SW_AI_EVALUATION=default` | disabled |
| `traceQL` | `SW_TRACEQL=default` | disabled |

`ai-agent-conversation` is on by default. The GraphQL query module requires it, so `-` removes it only together with
`query`; `SW_AI_AGENT_CONVERSATION=none` turns the conversations off while GraphQL stays available.

`trace-analyzer` (TAL) is on by default; `SW_TRACE_ANALYZER=-` removes it, and the OTLP trace
receiver then stores spans without analysis. The modules that require it (the native trace receiver, the Kafka
fetcher and `trace-pairing-debugging`) must be removed with it.

### Rules are compiled in

Every rule (OAL, MAL, LAL, TAL, the hierarchy) is compiled into the image when it is built, and **every compiled rule
file is active**. The settings upstream picks rule files with are filled at boot with all the files compiled for them,
and are not in this `application.yml`:

| Module | Setting | Upstream environment variable |
|--------|---------|-------------------------------|
| `receiver-otel` | `enabledOtelMetricsRules` | `SW_OTEL_RECEIVER_ENABLED_OTEL_METRICS_RULES` |
| `agent-analyzer` | `meterAnalyzerActiveFiles` | `SW_METER_ANALYZER_ACTIVE_FILES` |
| `log-analyzer` | `malFiles`, `lalFiles` | `SW_LOG_MAL_FILES`, `SW_LOG_LAL_FILES` |
| `trace-analyzer` | `talFiles`, `nativeTalFiles` | `SW_TRACE_TAL_FILES`, `SW_TRACE_NATIVE_TAL_FILES` |
| `envoy-metric` | `enabledEnvoyMetricsRules` | `SW_ENVOY_METRIC_ENABLED_RULES` |
| `receiver-telegraf` | `activeFiles` | `SW_RECEIVER_TELEGRAF_ACTIVE_FILES` |
| `receiver-zabbix` | `activeFiles` | `SW_RECEIVER_ZABBIX_ACTIVE_FILES` |

Setting one of them, in `application.yml` (under any provider), by environment variable or by system property
(`-DSW_OTEL_RECEIVER_ENABLED_OTEL_METRICS_RULES=…` or `-Dreceiver-otel.default.enabledOtelMetricsRules=…`), fails the
boot instead of being ignored, as does a setting that locates rule files or carries rules (`log-analyzer` `lalPath`,
`malPath`, `meterConfigs`; `trace-analyzer` `talPath`). A rule file under
`config/` (`otel-rules/`, `lal/`, `tal/`, `oal/`, `hierarchy-definition.yml`, `layer-extensions.yml`, …) fails the boot
too. The image built from this repository compiles every rule file upstream bundles; to add, override or exclude rule
files, build the image with a rules overlay ([Compiling Your Own Rules](rules-overlay.md)). Which modules run stays a
runtime choice: a disabled module's rules stay compiled and unused.

## Module Configuration Reference

Below is the complete list of modules, their providers, and available settings.
Each setting shows its environment variable and default value.

---

### cluster

**Selector**: `SW_CLUSTER` (default: `standalone`)

Available providers: `standalone`, `kubernetes`

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| *(selector)* | `SW_CLUSTER` | `standalone` |

**kubernetes** provider:

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| namespace | `SW_CLUSTER_K8S_NAMESPACE` | `default` |
| labelSelector | `SW_CLUSTER_K8S_LABEL` | `app=collector,release=skywalking` |
| uidEnvName | `SW_CLUSTER_K8S_UID` | `SKYWALKING_COLLECTOR_UID` |

---

### core

**Selector**: `SW_CORE` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| role | `SW_CORE_ROLE` | `Mixed` |
| restHost | `SW_CORE_REST_HOST` | `0.0.0.0` |
| restPort | `SW_CORE_REST_PORT` | `12800` |
| restContextPath | `SW_CORE_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_CORE_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_CORE_REST_QUEUE_SIZE` | `0` |
| httpMaxRequestHeaderSize | `SW_CORE_HTTP_MAX_REQUEST_HEADER_SIZE` | `8192` |
| restSSLEnabled | `SW_CORE_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_CORE_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_CORE_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| gRPCHost | `SW_CORE_GRPC_HOST` | `0.0.0.0` |
| gRPCPort | `SW_CORE_GRPC_PORT` | `11800` |
| maxConcurrentCallsPerConnection | `SW_CORE_GRPC_MAX_CONCURRENT_CALL` | `0` |
| maxMessageSize | `SW_CORE_GRPC_MAX_MESSAGE_SIZE` | `52428800` |
| gRPCThreadPoolSize | `SW_CORE_GRPC_THREAD_POOL_SIZE` | `-1` |
| gRPCSslEnabled | `SW_CORE_GRPC_SSL_ENABLED` | `false` |
| gRPCSslKeyPath | `SW_CORE_GRPC_SSL_KEY_PATH` | `""` |
| gRPCSslCertChainPath | `SW_CORE_GRPC_SSL_CERT_CHAIN_PATH` | `""` |
| gRPCSslTrustedCAPath | `SW_CORE_GRPC_SSL_TRUSTED_CA_PATH` | `""` |
| downsampling | *(no dedicated environment variable; set it in `application.yml`)* | `Hour, Day` |
| enableDataKeeperExecutor | `SW_CORE_ENABLE_DATA_KEEPER_EXECUTOR` | `true` |
| dataKeeperExecutePeriod | `SW_CORE_DATA_KEEPER_EXECUTE_PERIOD` | `5` |
| recordDataTTL | `SW_CORE_RECORD_DATA_TTL` | `3` |
| metricsDataTTL | `SW_CORE_METRICS_DATA_TTL` | `7` |
| l1FlushPeriod | `SW_CORE_L1_AGGREGATION_FLUSH_PERIOD` | `500` |
| storageSessionTimeout | `SW_CORE_STORAGE_SESSION_TIMEOUT` | `70000` |
| persistentPeriod | `SW_CORE_PERSISTENT_PERIOD` | `25` |
| topNReportPeriod | `SW_CORE_TOPN_REPORT_PERIOD` | `10` |
| activeExtraModelColumns | `SW_CORE_ACTIVE_EXTRA_MODEL_COLUMNS` | `false` |
| serviceNameMaxLength | `SW_SERVICE_NAME_MAX_LENGTH` | `70` |
| serviceCacheRefreshInterval | `SW_SERVICE_CACHE_REFRESH_INTERVAL` | `10` |
| instanceNameMaxLength | `SW_INSTANCE_NAME_MAX_LENGTH` | `70` |
| endpointNameMaxLength | `SW_ENDPOINT_NAME_MAX_LENGTH` | `150` |
| searchableTracesTags | `SW_SEARCHABLE_TAG_KEYS` | `http.method,http.status_code,rpc.status_code,db.type,db.instance,mq.queue,mq.topic,mq.broker` |
| searchableLogsTags | `SW_SEARCHABLE_LOGS_TAG_KEYS` | `level,http.status_code` |
| searchableAlarmTags | `SW_SEARCHABLE_ALARM_TAG_KEYS` | `level` |
| autocompleteTagKeysQueryMaxSize | `SW_AUTOCOMPLETE_TAG_KEYS_QUERY_MAX_SIZE` | `100` |
| autocompleteTagValuesQueryMaxSize | `SW_AUTOCOMPLETE_TAG_VALUES_QUERY_MAX_SIZE` | `100` |
| prepareThreads | `SW_CORE_PREPARE_THREADS` | `2` |
| enableEndpointNameGroupingByOpenapi | `SW_CORE_ENABLE_ENDPOINT_NAME_GROUPING_BY_OPENAPI` | `true` |
| syncPeriodHttpUriRecognitionPattern | `SW_CORE_SYNC_PERIOD_HTTP_URI_RECOGNITION_PATTERN` | `10` |
| trainingPeriodHttpUriRecognitionPattern | `SW_CORE_TRAINING_PERIOD_HTTP_URI_RECOGNITION_PATTERN` | `60` |
| maxHttpUrisNumberPerService | `SW_CORE_MAX_HTTP_URIS_NUMBER_PER_SVR` | `3000` |
| enableHierarchy | `SW_CORE_ENABLE_HIERARCHY` | `true` |
| maxHeapMemoryUsagePercent | `SW_CORE_MAX_HEAP_MEMORY_USAGE_PERCENT` | `96` |
| maxDirectMemoryUsage | `SW_CORE_MAX_DIRECT_MEMORY_USAGE` | `-1` |
| malMetadataReadTimeout | `SW_CORE_MAL_METADATA_READ_TIMEOUT` | `2000` |
| k8sMetadataCacheTime | `SW_CORE_K8S_METADATA_CACHE_TIME` | `als=21,mal=21` |
| k8sMetadataRefreshPeriod | `SW_CORE_K8S_METADATA_REFRESH_PERIOD` | `3` |
| k8sMetadataNotFoundRetryPeriod | `SW_CORE_K8S_METADATA_NOT_FOUND_RETRY_PERIOD` | `1` |
| k8sMetadataReadQueueSize | `SW_CORE_K8S_METADATA_READ_QUEUE_SIZE` | *(empty, no limit)* |

---

### storage

**Selector**: `SW_STORAGE` (default: `banyandb`)

**banyandb provider**: its configuration is loaded from `bydb.yml` and `bydb-topn.yml` at runtime. See the
[upstream BanyanDB storage documentation](https://skywalking.apache.org/docs/main/next/en/setup/backend/storages/banyandb/)
for details on those files.

**elasticsearch provider**, for Elasticsearch and OpenSearch, with upstream's settings. See the
[upstream Elasticsearch storage documentation](https://skywalking.apache.org/docs/main/next/en/setup/backend/storages/elasticsearch/)
for what each one does:

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| namespace | `SW_NAMESPACE` | *(empty)* |
| clusterNodes | `SW_STORAGE_ES_CLUSTER_NODES` | `localhost:9200` |
| protocol | `SW_STORAGE_ES_HTTP_PROTOCOL` | `http` |
| connectTimeout | `SW_STORAGE_ES_CONNECT_TIMEOUT` | `3000` |
| socketTimeout | `SW_STORAGE_ES_SOCKET_TIMEOUT` | `30000` |
| responseTimeout | `SW_STORAGE_ES_RESPONSE_TIMEOUT` | `15000` |
| numHttpClientThread | `SW_STORAGE_ES_NUM_HTTP_CLIENT_THREAD` | `0` |
| user | `SW_ES_USER` | *(empty)* |
| password | `SW_ES_PASSWORD` | *(empty)* |
| trustStorePath | `SW_STORAGE_ES_SSL_JKS_PATH` | *(empty)* |
| trustStorePass | `SW_STORAGE_ES_SSL_JKS_PASS` | *(empty)* |
| keyStorePath | `SW_STORAGE_ES_SSL_KEY_STORE_PATH` | *(empty)* |
| keyStorePass | `SW_STORAGE_ES_SSL_KEY_STORE_PASS` | *(empty)* |
| secretsManagementFile | `SW_ES_SECRETS_MANAGEMENT_FILE` | *(empty)* |
| dayStep | `SW_STORAGE_DAY_STEP` | `1` |
| indexShardsNumber | `SW_STORAGE_ES_INDEX_SHARDS_NUMBER` | `1` |
| indexReplicasNumber | `SW_STORAGE_ES_INDEX_REPLICAS_NUMBER` | `1` |
| specificIndexSettings | `SW_STORAGE_ES_SPECIFIC_INDEX_SETTINGS` | *(empty)* |
| superDatasetDayStep | `SW_STORAGE_ES_SUPER_DATASET_DAY_STEP` | `-1` |
| superDatasetIndexShardsFactor | `SW_STORAGE_ES_SUPER_DATASET_INDEX_SHARDS_FACTOR` | `5` |
| superDatasetIndexReplicasNumber | `SW_STORAGE_ES_SUPER_DATASET_INDEX_REPLICAS_NUMBER` | `0` |
| indexTemplateOrder | `SW_STORAGE_ES_INDEX_TEMPLATE_ORDER` | `0` |
| bulkActions | `SW_STORAGE_ES_BULK_ACTIONS` | `5000` |
| batchOfBytes | `SW_STORAGE_ES_BATCH_OF_BYTES` | `10485760` |
| flushInterval | `SW_STORAGE_ES_FLUSH_INTERVAL` | `5` |
| concurrentRequests | `SW_STORAGE_ES_CONCURRENT_REQUESTS` | `2` |
| resultWindowMaxSize | `SW_STORAGE_ES_QUERY_MAX_WINDOW_SIZE` | `10000` |
| metadataQueryMaxSize | `SW_STORAGE_ES_QUERY_MAX_SIZE` | `10000` |
| scrollingBatchSize | `SW_STORAGE_ES_SCROLLING_BATCH_SIZE` | `5000` |
| segmentQueryMaxSize | `SW_STORAGE_ES_QUERY_SEGMENT_SIZE` | `200` |
| profileTaskQueryMaxSize | `SW_STORAGE_ES_QUERY_PROFILE_TASK_SIZE` | `200` |
| asyncProfilerTaskQueryMaxSize | `SW_STORAGE_ES_QUERY_ASYNC_PROFILER_TASK_SIZE` | `200` |
| pprofTaskQueryMaxSize | `SW_STORAGE_ES_QUERY_PPROF_TASK_SIZE` | `200` |
| profileDataQueryBatchSize | `SW_STORAGE_ES_QUERY_PROFILE_DATA_BATCH_SIZE` | `100` |
| oapAnalyzer | `SW_STORAGE_ES_OAP_ANALYZER` | `{"analyzer":{"oap_analyzer":{"type":"stop"}}}` |
| oapLogAnalyzer | `SW_STORAGE_ES_OAP_LOG_ANALYZER` | `{"analyzer":{"oap_log_analyzer":{"type":"standard"}}}` |
| advanced | `SW_STORAGE_ES_ADVANCED` | *(empty)* |
| logicSharding | `SW_STORAGE_ES_LOGIC_SHARDING` | `false` |
| enableCustomRouting | `SW_STORAGE_ES_ENABLE_CUSTOM_ROUTING` | `false` |
| enableMetricsTimeSeries | `SW_STORAGE_ES_ENABLE_METRICS_TIME_SERIES` | `auto` (time series indices for the metrics of a new environment on Elasticsearch 8.5 and later; `true` always, `false` never) |
| enableTimeSeriesSyntheticId | `SW_STORAGE_ES_ENABLE_TIME_SERIES_SYNTHETIC_ID` | `false` (OAP sets `index.mapping.synthetic_id: false` on Elasticsearch 9.4+) |

As upstream, the queries of whole traces need BanyanDB and are not available on this storage: GraphQL's `queryTraces`
(`queryBasicTraces` and `queryTrace` work, and `hasQueryTracesV2Support` tells which one to use), the search of TraceQL's
SkyWalking datasource, and the streaming queries (`/query/stream/traces` and `/query/stream/otlp-traces` answer 501).

---

### agent-analyzer

**Selector**: `SW_AGENT_ANALYZER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| traceSamplingPolicySettingsFile | `SW_TRACE_SAMPLING_POLICY_SETTINGS_FILE` | `trace-sampling-policy-settings.yml` |
| slowDBAccessThreshold | `SW_SLOW_DB_THRESHOLD` | `default:200,mongodb:100` |
| forceSampleErrorSegment | `SW_FORCE_SAMPLE_ERROR_SEGMENT` | `true` |
| segmentStatusAnalysisStrategy | `SW_SEGMENT_STATUS_ANALYSIS_STRATEGY` | `FROM_SPAN_STATUS` |
| noUpstreamRealAddressAgents | `SW_NO_UPSTREAM_REAL_ADDRESS` | `6000,9000` |
| slowCacheReadThreshold | `SW_SLOW_CACHE_SLOW_READ_THRESHOLD` | `default:20,redis:10` |
| slowCacheWriteThreshold | `SW_SLOW_CACHE_SLOW_WRITE_THRESHOLD` | `default:20,redis:10` |

---

### log-analyzer

**Selector**: `SW_LOG_ANALYZER` (default: `default`)

Its rule files (`malFiles`, `lalFiles`) are every compiled `log-mal-rules/` and `lal/` file; it has no other setting.

---

### trace-analyzer

**Selector**: `SW_TRACE_ANALYZER` (default: `default`; `-` removes the module, which fails the boot while the native
trace receiver, the Kafka fetcher or `trace-pairing-debugging` is loaded, as they require it)

TAL (Trace Analysis Language) rules over OTLP spans and over the segments SkyWalking agents send (the `sw-native`
rules, since SWIP-17 the whole agent trace analysis: RPC and endpoint traffic, segments, virtual database / cache / MQ /
GenAI services, network aliases, AI evaluation samples). An OTLP span is analyzed only by the rules of the layer its
resource declares in `service.layer`; the bundled `otlp-general` rules serve `OTLP_GENERAL`, so a service must send
`service.layer=OTLP_GENERAL` to get its metrics, topology and slow statements, and a span without a registered layer is
stored but not analyzed. A file whose `requiredModules` are not all loaded (`ai-evaluation`, `gen-ai-analyzer`) is
skipped, as upstream skips it.

Every compiled TAL file is active (see [Rules are compiled in](#rules-are-compiled-in)): the files over OTLP spans fill
`talFiles`, and the `sw-native` files fill `nativeTalFiles`, in upstream's listed order and then any others by name, as
that order decides the order sources reach OAL. The precompiler compiles every file, whatever it contains, as long as
it requires no module this image does not ship (such a file is never loaded at boot, so none of it is compiled) and
the [TAL grammar](https://skywalking.apache.org/docs/main/next/en/concepts-and-designs/tal/) accepts it, and fails the
build on a rule upstream would refuse at boot (an unknown layer or input type, a construct or function of another
input, or conflicting metric shapes). The scripts in upstream's TAL reference and its trace-analyzer practice pages
(nginx as a one-span proxy, gateway peers, canaries, server clusters by kind) are compiled and run by the distro's own
pipeline in `TALDocScriptsTest`. Setting `talPath` fails the boot.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| dedupWindow | `SW_TRACE_TAL_DEDUP_WINDOW` | `0` |
| dedupCapacity | `SW_TRACE_TAL_DEDUP_CAPACITY` | `1000000` |
| pairingSamplePercent | `SW_TRACE_TAL_PAIRING_SAMPLE_PERCENT` | `25` |

---

### event-analyzer

**Selector**: `SW_EVENT_ANALYZER` (default: `default`)

No additional settings.

---

### gen-ai-analyzer

**Selector**: `SW_GENAI_ANALYZER` (default: `default`)

No additional settings.

---

### ai-evaluation (disabled by default)

**Selector**: `SW_AI_EVALUATION` (default: `-`)

LLM-as-judge evaluation of sampled GenAI spans (SWIP-16). The judge endpoint, model, API key, system
prompt and tasks come from `config/ai-evaluation.yml`; with an incomplete judge section the module
stays inactive.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| sampleRate | `SW_AI_EVALUATION_SAMPLE_RATE` | `1000000` |
| bufferSize | `SW_AI_EVALUATION_BUFFER_SIZE` | `100` |
| consumerThreads | `SW_AI_EVALUATION_CONSUMER_THREADS` | `8` |
| maxContentLength | `SW_AI_EVALUATION_MAX_CONTENT_LENGTH` | `16384` |

---

### ai-agent-conversation

**Selector**: `SW_AI_AGENT_CONVERSATION` (default: `default`; `none` turns it off)

AI agent conversations landed by the AI Sessionizer as OTLP logs under the `AI_AGENT` layer
(`lal/ai-agent.yaml`), folded into `asz.view` documents on read.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| conversationListMaxLimit | `SW_AI_AGENT_CONVERSATION_LIST_MAX_LIMIT` | `10000` |
| viewRequestTimeout | `SW_AI_AGENT_CONVERSATION_VIEW_REQUEST_TIMEOUT` | `120` |
| readWindow | `SW_AI_AGENT_CONVERSATION_READ_WINDOW` | `16` |
| maxResponseBytes | `SW_AI_AGENT_CONVERSATION_MAX_RESPONSE_BYTES` | `104857600` |
| maxFileBytes | `SW_AI_AGENT_CONVERSATION_MAX_FILE_BYTES` | `15728640` |
| hide | `SW_AI_AGENT_CONVERSATION_HIDE` | *(empty)* |

---

### receiver-sharing-server

**Selector**: `SW_RECEIVER_SHARING_SERVER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_RECEIVER_SHARING_REST_HOST` | `0.0.0.0` |
| restPort | `SW_RECEIVER_SHARING_REST_PORT` | `0` |
| restContextPath | `SW_RECEIVER_SHARING_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_RECEIVER_SHARING_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_RECEIVER_SHARING_REST_QUEUE_SIZE` | `0` |
| httpMaxRequestHeaderSize | `SW_RECEIVER_SHARING_HTTP_MAX_REQUEST_HEADER_SIZE` | `8192` |
| restSSLEnabled | `SW_RECEIVER_SHARING_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_RECEIVER_SHARING_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_RECEIVER_SHARING_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| gRPCHost | `SW_RECEIVER_GRPC_HOST` | `0.0.0.0` |
| gRPCPort | `SW_RECEIVER_GRPC_PORT` | `0` |
| maxConcurrentCallsPerConnection | `SW_RECEIVER_GRPC_MAX_CONCURRENT_CALL` | `0` |
| maxMessageSize | `SW_RECEIVER_GRPC_MAX_MESSAGE_SIZE` | `52428800` |
| gRPCThreadPoolSize | `SW_RECEIVER_GRPC_THREAD_POOL_SIZE` | `0` |
| gRPCSslEnabled | `SW_RECEIVER_GRPC_SSL_ENABLED` | `false` |
| gRPCSslKeyPath | `SW_RECEIVER_GRPC_SSL_KEY_PATH` | `""` |
| gRPCSslCertChainPath | `SW_RECEIVER_GRPC_SSL_CERT_CHAIN_PATH` | `""` |
| gRPCSslTrustedCAsPath | `SW_RECEIVER_GRPC_SSL_TRUSTED_CAS_PATH` | `""` |
| authentication | `SW_AUTHENTICATION` | `""` |

---

### receiver-register

**Selector**: `SW_RECEIVER_REGISTER` (default: `default`)

No additional settings.

---

### receiver-trace

**Selector**: `SW_RECEIVER_TRACE` (default: `default`)

No additional settings.

---

### receiver-jvm

**Selector**: `SW_RECEIVER_JVM` (default: `default`)

No additional settings.

---

### receiver-clr

**Selector**: `SW_RECEIVER_CLR` (default: `default`)

No additional settings.

---

### receiver-profile

**Selector**: `SW_RECEIVER_PROFILE` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| profileMaxSize | `SW_RECEIVER_PROFILE_MAX_SIZE` | `31457280` (bytes; a Go profile larger than this, as received or after gzip decompression, is dropped) |

---

### receiver-async-profiler

**Selector**: `SW_RECEIVER_ASYNC_PROFILER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| jfrMaxSize | `SW_RECEIVER_ASYNC_PROFILER_JFR_MAX_SIZE` | `31457280` |
| memoryParserEnabled | `SW_RECEIVER_ASYNC_PROFILER_MEMORY_PARSER_ENABLED` | `true` |

---

### receiver-pprof

**Selector**: `SW_RECEIVER_PPROF` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| pprofMaxSize | `SW_RECEIVER_PPROF_MAX_SIZE` | `31457280` |
| memoryParserEnabled | `SW_RECEIVER_PPROF_MEMORY_PARSER_ENABLED` | `true` |

---

### receiver-zabbix (disabled by default)

**Selector**: `SW_RECEIVER_ZABBIX` (default: disabled)

Set `SW_RECEIVER_ZABBIX=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| port | `SW_RECEIVER_ZABBIX_PORT` | `10051` |
| host | `SW_RECEIVER_ZABBIX_HOST` | `0.0.0.0` |
| maxFrameLength | `SW_RECEIVER_ZABBIX_MAX_FRAME_LENGTH` | `4194304` (bytes; a larger Zabbix payload is refused) |

---

### service-mesh

**Selector**: `SW_SERVICE_MESH` (default: `default`)

No additional settings.

---

### envoy-metric

**Selector**: `SW_ENVOY_METRIC` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| acceptMetricsService | `SW_ENVOY_METRIC_SERVICE` | `true` |
| alsHTTPAnalysis | `SW_ENVOY_METRIC_ALS_HTTP_ANALYSIS` | `""` |
| alsTCPAnalysis | `SW_ENVOY_METRIC_ALS_TCP_ANALYSIS` | `""` |
| k8sServiceNameRule | `K8S_SERVICE_NAME_RULE` | `${pod.metadata.labels.(service.istio.io/canonical-name)}.${pod.metadata.namespace}` |
| istioServiceNameRule | `ISTIO_SERVICE_NAME_RULE` | `${serviceEntry.metadata.name}.${serviceEntry.metadata.namespace}` |
| istioServiceEntryIgnoredNamespaces | `SW_ISTIO_SERVICE_ENTRY_IGNORED_NAMESPACES` | `""` |
| gRPCHost | `SW_ALS_GRPC_HOST` | `0.0.0.0` |
| gRPCPort | `SW_ALS_GRPC_PORT` | `0` |
| maxConcurrentCallsPerConnection | `SW_ALS_GRPC_MAX_CONCURRENT_CALL` | `0` |
| maxMessageSize | `SW_ALS_GRPC_MAX_MESSAGE_SIZE` | `0` |
| gRPCThreadPoolSize | `SW_ALS_GRPC_THREAD_POOL_SIZE` | `0` |
| gRPCSslEnabled | `SW_ALS_GRPC_SSL_ENABLED` | `false` |
| gRPCSslKeyPath | `SW_ALS_GRPC_SSL_KEY_PATH` | `""` |
| gRPCSslCertChainPath | `SW_ALS_GRPC_SSL_CERT_CHAIN_PATH` | `""` |
| gRPCSslTrustedCAsPath | `SW_ALS_GRPC_SSL_TRUSTED_CAS_PATH` | `""` |

---

### kafka-fetcher (disabled by default)

**Selector**: `SW_KAFKA_FETCHER` (default: disabled)

Set `SW_KAFKA_FETCHER=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| bootstrapServers | `SW_KAFKA_FETCHER_SERVERS` | `localhost:9092` |
| namespace | `SW_NAMESPACE` | `""` |
| partitions | `SW_KAFKA_FETCHER_PARTITIONS` | `3` |
| replicationFactor | `SW_KAFKA_FETCHER_PARTITIONS_FACTOR` | `2` |
| enableNativeProtoLog | `SW_KAFKA_FETCHER_ENABLE_NATIVE_PROTO_LOG` | `true` |
| enableNativeJsonLog | `SW_KAFKA_FETCHER_ENABLE_NATIVE_JSON_LOG` | `true` |
| consumers | `SW_KAFKA_FETCHER_CONSUMERS` | `1` |
| kafkaHandlerThreadPoolSize | `SW_KAFKA_HANDLER_THREAD_POOL_SIZE` | `-1` |
| kafkaHandlerThreadPoolQueueSize | `SW_KAFKA_HANDLER_THREAD_POOL_QUEUE_SIZE` | `-1` |

The Kafka client is 4.2 (as upstream's), so the fetcher and the Kafka exporters need Kafka brokers 2.1 or newer, and a
custom client setting Kafka 4 rejects fails the boot.

---

### cilium-fetcher (disabled by default)

**Selector**: `SW_CILIUM_FETCHER` (default: disabled)

Set `SW_CILIUM_FETCHER=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| peerHost | `SW_CILIUM_FETCHER_PEER_HOST` | `hubble-peer.kube-system.svc.cluster.local` |
| peerPort | `SW_CILIUM_FETCHER_PEER_PORT` | `80` |
| fetchFailureRetrySecond | `SW_CILIUM_FETCHER_FETCH_FAILURE_RETRY_SECOND` | `10` |
| sslConnection | `SW_CILIUM_FETCHER_SSL_CONNECTION` | `false` |
| sslPrivateKeyFile | `SW_CILIUM_FETCHER_PRIVATE_KEY_FILE_PATH` | *(empty)* |
| sslCertChainFile | `SW_CILIUM_FETCHER_CERT_CHAIN_FILE_PATH` | *(empty)* |
| sslCaFile | `SW_CILIUM_FETCHER_CA_FILE_PATH` | *(empty)* |
| convertClientAsServerTraffic | `SW_CILIUM_FETCHER_CONVERT_CLIENT_AS_SERVER_TRAFFIC` | `true` |

---

### receiver-meter

**Selector**: `SW_RECEIVER_METER` (default: `default`)

No additional settings.

---

### receiver-otel

**Selector**: `SW_OTEL_RECEIVER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| enabledHandlers | `SW_OTEL_RECEIVER_ENABLED_HANDLERS` | `otlp-traces,otlp-metrics,otlp-logs` |
| otlpTraceStorage | `SW_OTEL_TRACE_STORAGE` | `otlp` (native `otlp_span`, served by the TraceQL `/otlp` datasource); `zipkin` converts spans for `receiver-zipkin` |
| otlpServiceGroupKeys | `SW_OTEL_RECEIVER_OTLP_SERVICE_GROUP` | *(empty)* |
| otlpLogSearchableTags | `SW_OTEL_LOG_SEARCHABLE_TAG_KEYS` | `level,severity,ai_route_type` (OTLP logs; empty uses core `searchableLogsTags`) |
| otlpTraceSearchableTags | `SW_OTEL_TRACE_SEARCHABLE_TAG_KEYS` | `resource.deployment.environment.name,...,span.peer.service` (see `application.yml`) |
| otlpTracesListResultTags | `SW_TRACEQL_OTLP_TRACES_LIST_RESULT_TAGS` | `span.http.request.method,span.http.response.status_code` (scoped keys the span's compact copy keeps for the TraceQL trace list, besides `otlpTraceSearchableTags`) |
| otlpTraceSampleRate | `SW_OTEL_TRACE_SAMPLE_RATE` | `10000` |
| otlpTraceMaxSpansPerSecond | `SW_OTEL_TRACE_MAX_SPANS_PER_SECOND` | `0` |

---

### receiver-zipkin (disabled by default)

**Selector**: `SW_RECEIVER_ZIPKIN` (default: disabled)

Set `SW_RECEIVER_ZIPKIN=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| searchableTracesTags | `SW_ZIPKIN_SEARCHABLE_TAG_KEYS` | `http.method` |
| sampleRate | `SW_ZIPKIN_SAMPLE_RATE` | `10000` |
| maxSpansPerSecond | `SW_ZIPKIN_MAX_SPANS_PER_SECOND` | `0` |
| enableHttpCollector | `SW_ZIPKIN_HTTP_COLLECTOR_ENABLED` | `true` |
| restHost | `SW_RECEIVER_ZIPKIN_REST_HOST` | `0.0.0.0` |
| restPort | `SW_RECEIVER_ZIPKIN_REST_PORT` | `9411` |
| restContextPath | `SW_RECEIVER_ZIPKIN_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_RECEIVER_ZIPKIN_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_RECEIVER_ZIPKIN_REST_QUEUE_SIZE` | `0` |
| restSSLEnabled | `SW_RECEIVER_ZIPKIN_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_RECEIVER_ZIPKIN_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_RECEIVER_ZIPKIN_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| enableKafkaCollector | `SW_ZIPKIN_KAFKA_COLLECTOR_ENABLED` | `false` |
| kafkaBootstrapServers | `SW_ZIPKIN_KAFKA_SERVERS` | `localhost:9092` |
| kafkaGroupId | `SW_ZIPKIN_KAFKA_GROUP_ID` | `zipkin` |
| kafkaTopic | `SW_ZIPKIN_KAFKA_TOPIC` | `zipkin` |
| kafkaConsumerConfig | `SW_ZIPKIN_KAFKA_CONSUMER_CONFIG` | `{"auto.offset.reset":"earliest","enable.auto.commit":true}` |
| kafkaConsumers | `SW_ZIPKIN_KAFKA_CONSUMERS` | `1` |
| kafkaHandlerThreadPoolSize | `SW_ZIPKIN_KAFKA_HANDLER_THREAD_POOL_SIZE` | `-1` |
| kafkaHandlerThreadPoolQueueSize | `SW_ZIPKIN_KAFKA_HANDLER_THREAD_POOL_QUEUE_SIZE` | `-1` |

---

### receiver-browser

**Selector**: `SW_RECEIVER_BROWSER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| sampleRate | `SW_RECEIVER_BROWSER_SAMPLE_RATE` | `10000` |

---

### receiver-log

**Selector**: `SW_RECEIVER_LOG` (default: `default`)

No additional settings.

---

### query-server

**Selector**: `SW_QUERY_SERVER` (default: `default`)

The HTTP server of the native query APIs: GraphQL (`/graphql`), the AI agent conversation view and files
(`/ai-agent/conversations/*`) and `/status/config/ttl`. With `restPort` 0 they stay on the core REST server
(`core/restPort`, 12800); a port above 0 moves them to a server of their own, so the query APIs can be bound,
firewalled and given TLS apart from the ports agents report to.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_QUERY_SERVER_REST_HOST` | `0.0.0.0` |
| restPort | `SW_QUERY_SERVER_REST_PORT` | `0` (the core REST server) |
| restContextPath | `SW_QUERY_SERVER_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_QUERY_SERVER_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_QUERY_SERVER_REST_QUEUE_SIZE` | `0` |
| httpMaxRequestHeaderSize | `SW_QUERY_SERVER_HTTP_MAX_REQUEST_HEADER_SIZE` | `8192` |
| restSSLEnabled | `SW_QUERY_SERVER_REST_SSL_ENABLED` | `false` (cert and key reloaded on rotation) |
| restSSLKeyPath | `SW_QUERY_SERVER_REST_SSL_KEY_PATH` | `""` |
| restSSLCertChainPath | `SW_QUERY_SERVER_REST_SSL_CERT_CHAIN_PATH` | `""` |

---

### query-stream

**Selector**: `SW_QUERY_STREAM` (default: `default`)

The streaming query API (`/query/stream/traces`, `/query/stream/otlp-traces`, `/query/stream/pod-logs`): rows as a
stream of JSON lines over HTTP, on the server `query-server` names.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| maxConcurrentStreams | `SW_QUERY_STREAM_MAX_CONCURRENT_STREAMS` | `50` |
| timeout | `SW_QUERY_STREAM_TIMEOUT` | `60` (seconds) |
| progressInterval | `SW_QUERY_STREAM_PROGRESS_INTERVAL` | `10` (seconds) |
| maxFollowStreams | `SW_QUERY_STREAM_MAX_FOLLOW_STREAMS` | `50` |
| maxFollowTime | `SW_QUERY_STREAM_MAX_FOLLOW_TIME` | `1800` (seconds) |
| enableOnDemandPodLog | `SW_ENABLE_ON_DEMAND_POD_LOG` | `false` (the switch of the GraphQL on-demand Pod logs) |

---

### query

**Selector**: `SW_QUERY` (default: `graphql`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| enableLogTestTool | `SW_QUERY_GRAPHQL_ENABLE_LOG_TEST_TOOL` | `false` (not supported here, see below) |
| maxQueryComplexity | `SW_QUERY_MAX_QUERY_COMPLEXITY` | `3000` |
| enableOnDemandPodLog | `SW_ENABLE_ON_DEMAND_POD_LOG` | `false` |
| queryTimeout | `SW_QUERY_GRAPHQL_QUERY_TIMEOUT` | `-1` (milliseconds from the start of the request; `0` no limit, `-1` the server's request timeout) |

The LAL log test tool (`enableLogTestTool`) is not supported in the native image: it compiles the rule it is given at
runtime, which the image cannot, so its API answers an error saying so. The image runs only the LAL rules compiled into
it; see [rules-overlay.md](rules-overlay.md) to compile your own.

---

### query-zipkin (disabled by default)

**Selector**: `SW_QUERY_ZIPKIN` (default: disabled)

Set `SW_QUERY_ZIPKIN=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_QUERY_ZIPKIN_REST_HOST` | `0.0.0.0` |
| restPort | `SW_QUERY_ZIPKIN_REST_PORT` | `9412` |
| restContextPath | `SW_QUERY_ZIPKIN_REST_CONTEXT_PATH` | `/zipkin` |
| restIdleTimeOut | `SW_QUERY_ZIPKIN_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_QUERY_ZIPKIN_REST_QUEUE_SIZE` | `0` |
| restSSLEnabled | `SW_QUERY_ZIPKIN_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_QUERY_ZIPKIN_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_QUERY_ZIPKIN_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| lookback | `SW_QUERY_ZIPKIN_LOOKBACK` | `86400000` |
| namesMaxAge | `SW_QUERY_ZIPKIN_NAMES_MAX_AGE` | `300` |
| uiQueryLimit | `SW_QUERY_ZIPKIN_UI_QUERY_LIMIT` | `10` |
| uiDefaultLookback | `SW_QUERY_ZIPKIN_UI_DEFAULT_LOOKBACK` | `900000` |

---

### promql

**Selector**: `SW_PROMQL` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_PROMQL_REST_HOST` | `0.0.0.0` |
| restPort | `SW_PROMQL_REST_PORT` | `9090` |
| restContextPath | `SW_PROMQL_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_PROMQL_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_PROMQL_REST_QUEUE_SIZE` | `0` |
| restSSLEnabled | `SW_PROMQL_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_PROMQL_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_PROMQL_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| buildInfoVersion | `SW_PROMQL_BUILD_INFO_VERSION` | `2.45.0` |
| buildInfoRevision | `SW_PROMQL_BUILD_INFO_REVISION` | `""` |
| buildInfoBranch | `SW_PROMQL_BUILD_INFO_BRANCH` | `""` |
| buildInfoBuildUser | `SW_PROMQL_BUILD_INFO_BUILD_USER` | `""` |
| buildInfoBuildDate | `SW_PROMQL_BUILD_INFO_BUILD_DATE` | `""` |
| buildInfoGoVersion | `SW_PROMQL_BUILD_INFO_GO_VERSION` | `""` |

---

### traceQL (disabled by default)

**Selector**: `SW_TRACEQL` (default: `-`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_TRACEQL_REST_HOST` | `0.0.0.0` |
| restPort | `SW_TRACEQL_REST_PORT` | `3200` |
| enableDatasourceZipkin | `SW_TRACEQL_ENABLE_DATASOURCE_ZIPKIN` | `false` |
| enableDatasourceSkywalking | `SW_TRACEQL_ENABLE_DATASOURCE_SKYWALKING` | `false` |
| enableDatasourceOTLP | `SW_TRACEQL_ENABLE_DATASOURCE_OTLP` | `false` |
| restContextPathZipkin | `SW_TRACEQL_REST_CONTEXT_PATH_ZIPKIN` | `/zipkin` |
| restContextPathSkywalking | `SW_TRACEQL_REST_CONTEXT_PATH_SKYWALKING` | `/skywalking` |
| restContextPathOTLP | `SW_TRACEQL_REST_CONTEXT_PATH_OTLP` | `/otlp` |
| restIdleTimeOut | `SW_TRACEQL_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_TRACEQL_REST_QUEUE_SIZE` | `0` |
| restSSLEnabled | `SW_TRACEQL_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_TRACEQL_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_TRACEQL_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| lookback | `SW_TRACEQL_LOOKBACK` | `86400000` |
| zipkinTracesListResultTags | `SW_TRACEQL_ZIPKIN_TRACES_LIST_RESULT_TAGS` | `http.method,error` |
| skywalkingTracesListResultTags | `SW_TRACEQL_SKYWALKING_TRACES_LIST_RESULT_TAGS` | `http.method,http.status_code,rpc.status_code,db.type,db.instance,mq.queue,mq.topic,mq.broker` |

---

### logql

**Selector**: `SW_LOGQL` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| restHost | `SW_LOGQL_REST_HOST` | `0.0.0.0` |
| restPort | `SW_LOGQL_REST_PORT` | `3100` |
| restContextPath | `SW_LOGQL_REST_CONTEXT_PATH` | `/` |
| restIdleTimeOut | `SW_LOGQL_REST_IDLE_TIMEOUT` | `30000` |
| restAcceptQueueSize | `SW_LOGQL_REST_QUEUE_SIZE` | `0` |
| restSSLEnabled | `SW_LOGQL_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_LOGQL_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_LOGQL_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |

---

### alarm

**Selector**: `SW_ALARM` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| httpTimeout | `SW_ALARM_HTTP_TIMEOUT` | `12` (seconds per HTTP hook request; `<= 0` falls back to 12) |
| grpcTimeout | `SW_ALARM_GRPC_TIMEOUT` | `10` (seconds per gRPC alarm/recovery stream; `<= 0` falls back to 10) |

Alarm rules are configured via `alarm-settings.yml`.

---

### telemetry

**Selector**: `SW_TELEMETRY` (default: `prometheus`)

Available providers: `none`, `prometheus`

**prometheus** provider:

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| host | `SW_TELEMETRY_PROMETHEUS_HOST` | `0.0.0.0` |
| port | `SW_TELEMETRY_PROMETHEUS_PORT` | `1234` |
| sslEnabled | `SW_TELEMETRY_PROMETHEUS_SSL_ENABLED` | `false` |
| sslKeyPath | `SW_TELEMETRY_PROMETHEUS_SSL_KEY_PATH` | `""` |
| sslCertChainPath | `SW_TELEMETRY_PROMETHEUS_SSL_CERT_CHAIN_PATH` | `""` |

---

### configuration

**Selector**: `SW_CONFIGURATION` (default: `k8s-configmap`)

Available providers: `none`, `k8s-configmap`

**k8s-configmap** provider:

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| period | `SW_CONFIG_CONFIGMAP_PERIOD` | `60` |
| namespace | `SW_CLUSTER_K8S_NAMESPACE` | `default` |
| labelSelector | `SW_CLUSTER_K8S_LABEL` | `app=collector,release=skywalking` |

---

### exporter (disabled by default)

**Selector**: `SW_EXPORTER` (default: disabled)

Set `SW_EXPORTER=default` to enable.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| enableGRPCMetrics | `SW_EXPORTER_ENABLE_GRPC_METRICS` | `false` |
| gRPCTargetHost | `SW_EXPORTER_GRPC_HOST` | `127.0.0.1` |
| gRPCTargetPort | `SW_EXPORTER_GRPC_PORT` | `9870` |
| enableKafkaTrace | `SW_EXPORTER_ENABLE_KAFKA_TRACE` | `false` |
| enableKafkaLog | `SW_EXPORTER_ENABLE_KAFKA_LOG` | `false` |
| kafkaBootstrapServers | `SW_EXPORTER_KAFKA_SERVERS` | `localhost:9092` |
| kafkaProducerConfig | `SW_EXPORTER_KAFKA_PRODUCER_CONFIG` | `""` |
| kafkaTopicTrace | `SW_EXPORTER_KAFKA_TOPIC_TRACE` | `skywalking-export-trace` |
| kafkaTopicLog | `SW_EXPORTER_KAFKA_TOPIC_LOG` | `skywalking-export-log` |
| exportErrorStatusTraceOnly | `SW_EXPORTER_KAFKA_TRACE_FILTER_ERROR` | `false` |

---

### health-checker

**Selector**: `SW_HEALTH_CHECKER` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| checkIntervalSeconds | `SW_HEALTH_CHECKER_INTERVAL_SECONDS` | `30` |

---

### admin-server

**Selector**: `SW_ADMIN_SERVER` (default: `default`)

Hosts the admin HTTP API (status, inspect, ui-management, dsl-debugging, trace-pairing-debugging, and the read-only rule
catalog of [graalvm-unsupported-admin](#graalvm-unsupported-admin)) on its own port.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| host | `SW_ADMIN_SERVER_HOST` | `0.0.0.0` |
| port | `SW_ADMIN_SERVER_PORT` | `17128` |
| contextPath | `SW_ADMIN_SERVER_CONTEXT_PATH` | `/` |
| idleTimeOut | `SW_ADMIN_SERVER_IDLE_TIMEOUT` | `30000` |
| acceptQueueSize | `SW_ADMIN_SERVER_QUEUE_SIZE` | `0` |
| httpMaxRequestHeaderSize | `SW_ADMIN_SERVER_HTTP_MAX_REQUEST_HEADER_SIZE` | `8192` |
| restSSLEnabled | `SW_ADMIN_SERVER_REST_SSL_ENABLED` | `false` |
| restSSLKeyPath | `SW_ADMIN_SERVER_REST_SSL_KEY_PATH` | *(empty)* |
| restSSLCertChainPath | `SW_ADMIN_SERVER_REST_SSL_CERT_CHAIN_PATH` | *(empty)* |
| gRPCHost | `SW_ADMIN_SERVER_GRPC_HOST` | `0.0.0.0` |
| gRPCPort | `SW_ADMIN_SERVER_GRPC_PORT` | `17129` |
| gRPCMaxConcurrentCallsPerConnection | `SW_ADMIN_SERVER_GRPC_MAX_CONCURRENT_CALL` | `0` |
| gRPCMaxMessageSize | `SW_ADMIN_SERVER_GRPC_MAX_MSG_SIZE` | `52428800` |
| gRPCThreadPoolSize | `SW_ADMIN_SERVER_GRPC_THREAD_POOL_SIZE` | `0` |
| gRPCSslEnabled | `SW_ADMIN_SERVER_GRPC_SSL_ENABLED` | `false` |
| gRPCSslKeyPath | `SW_ADMIN_SERVER_GRPC_SSL_KEY_PATH` | *(empty)* |
| gRPCSslCertChainPath | `SW_ADMIN_SERVER_GRPC_SSL_CERT_CHAIN_PATH` | *(empty)* |
| gRPCSslTrustedCAsPath | `SW_ADMIN_SERVER_GRPC_SSL_TRUSTED_CAS_PATH` | *(empty)* |
| internalCommunicationTimeout | `SW_ADMIN_SERVER_INTERNAL_COMM_TIMEOUT` | `5000` |

---

### status

**Selector**: `SW_STATUS` (default: `default`)

Cluster nodes, alarm runtime status, TTL config and debugging query-trace endpoints, mounted on
admin-server. Relocated from the 10.x `status-query` module; URIs and payloads are unchanged.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| keywords4MaskingSecretsOfConfig | `SW_DEBUGGING_QUERY_KEYWORDS_FOR_MASKING_SECRETS` | `user,password,trustStorePass,keyStorePass,token,accessKey,secretKey,authentication` |

---

### dsl-debugging

**Selector**: `SW_DSL_DEBUGGING` (default: `default`)

SWIP-13 DSL live debugger (`/dsl-debugging/*`) over the MAL, LAL, OAL and TAL rules, and the read-only OAL and TAL
listings (`/runtime/oal/*`, `/runtime/tal/*`), mounted on admin-server. The debug probes are compiled into every rule
class at build time, so the flag below only gates the debug API.

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| injectionEnabled | `SW_DSL_DEBUGGING_INJECTION_ENABLED` | `true` |

---

### trace-pairing-debugging

**Selector**: `SW_TRACE_PAIRING_DEBUGGING` (default: `default`)

An on-demand capture of the network-alias pairing of OTLP calls (`/trace-pairing-debugging/*`), mounted on
admin-server: the peers the node that owns a trace matched to a server, and the peers and servers whose halves went
unmatched. Requires the trace-analyzer module; set it to `-` when trace-analyzer is removed. No settings.

---

### graalvm-unsupported-admin

**Selector**: `SW_RECEIVER_RUNTIME_RULE` (default: `default`), upstream's variable for the module this one stands in for

This distro only, in place of upstream's `receiver-runtime-rule`: serves the read-only MAL/LAL rule catalog
(`/runtime/rule/list|bundled|status`, `GET /runtime/rule`), answering as upstream does on a node with no runtime rule
(every rule it lists is `BUNDLED`), and answers every runtime-rule mutation with HTTP 501, mounted on admin-server. No settings.

---

### inspect

**Selector**: `SW_INSPECT` (default: `default`)

Admin-only metric catalog and per-metric entity enumeration under `/inspect/*` (SWIP-14). No settings.

---

### ui-management

**Selector**: `SW_UI_MANAGEMENT` (default: `default`)

Dashboard template add / change / disable / list REST surface under `/ui-management/*`, used by the
Horizon UI. No settings.

---

### configuration-discovery

**Selector**: `SW_CONFIGURATION_DISCOVERY` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| disableMessageDigest | `SW_DISABLE_MESSAGE_DIGEST` | `false` |

---

### receiver-event

**Selector**: `SW_RECEIVER_EVENT` (default: `default`)

No additional settings.

---

### receiver-ebpf

**Selector**: `SW_RECEIVER_EBPF` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| continuousPolicyCacheTimeout | `SW_CONTINUOUS_POLICY_CACHE_TIMEOUT` | `60` |
| gRPCHost | `SW_EBPF_GRPC_HOST` | `0.0.0.0` |
| gRPCPort | `SW_EBPF_GRPC_PORT` | `0` |
| maxConcurrentCallsPerConnection | `SW_EBPF_GRPC_MAX_CONCURRENT_CALL` | `0` |
| maxMessageSize | `SW_EBPF_ALS_GRPC_MAX_MESSAGE_SIZE` | `0` |
| gRPCThreadPoolSize | `SW_EBPF_GRPC_THREAD_POOL_SIZE` | `0` |
| gRPCSslEnabled | `SW_EBPF_GRPC_SSL_ENABLED` | `false` |
| gRPCSslKeyPath | `SW_EBPF_GRPC_SSL_KEY_PATH` | `""` |
| gRPCSslCertChainPath | `SW_EBPF_GRPC_SSL_CERT_CHAIN_PATH` | `""` |
| gRPCSslTrustedCAsPath | `SW_EBPF_GRPC_SSL_TRUSTED_CAS_PATH` | `""` |

---

### receiver-telegraf

**Selector**: `SW_RECEIVER_TELEGRAF` (default: `default`)

Its rule files (`activeFiles`) are every compiled `telegraf-rules/` file; it has no other setting.

---

### aws-firehose

**Selector**: `SW_RECEIVER_AWS_FIREHOSE` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| host | `SW_RECEIVER_AWS_FIREHOSE_HTTP_HOST` | `0.0.0.0` |
| port | `SW_RECEIVER_AWS_FIREHOSE_HTTP_PORT` | `12801` |
| contextPath | `SW_RECEIVER_AWS_FIREHOSE_HTTP_CONTEXT_PATH` | `/` |
| idleTimeOut | `SW_RECEIVER_AWS_FIREHOSE_HTTP_IDLE_TIME_OUT` | `30000` |
| acceptQueueSize | `SW_RECEIVER_AWS_FIREHOSE_HTTP_ACCEPT_QUEUE_SIZE` | `0` |
| maxRequestHeaderSize | `SW_RECEIVER_AWS_FIREHOSE_HTTP_MAX_REQUEST_HEADER_SIZE` | `8192` |
| firehoseAccessKey | `SW_RECEIVER_AWS_FIREHOSE_ACCESS_KEY` | *(empty)* |
| enableTLS | `SW_RECEIVER_AWS_FIREHOSE_HTTP_ENABLE_TLS` | `false` |
| tlsKeyPath | `SW_RECEIVER_AWS_FIREHOSE_HTTP_TLS_KEY_PATH` | *(empty)* |
| tlsCertChainPath | `SW_RECEIVER_AWS_FIREHOSE_HTTP_TLS_CERT_CHAIN_PATH` | *(empty)* |

---

### ai-pipeline

**Selector**: `SW_AI_PIPELINE` (default: `default`)

| Setting | Environment Variable | Default |
|---------|---------------------|---------|
| uriRecognitionServerAddr | `SW_AI_PIPELINE_URI_RECOGNITION_SERVER_ADDR` | *(empty)* |
| uriRecognitionServerPort | `SW_AI_PIPELINE_URI_RECOGNITION_SERVER_PORT` | `17128` |
| baselineServerAddr | `SW_API_PIPELINE_BASELINE_SERVICE_HOST` | *(empty)* |
| baselineServerPort | `SW_API_PIPELINE_BASELINE_SERVICE_PORT` | `18080` |
