/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.skywalking.oap.server.library.util;

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import lombok.extern.slf4j.Slf4j;
import org.apache.skywalking.oap.server.graalvm.ConfigFieldValues;
import org.yaml.snakeyaml.Yaml;

import java.util.Set;
import org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig;
import org.apache.skywalking.oap.log.analyzer.v2.provider.LogAnalyzerModuleConfig;
import org.apache.skywalking.oap.query.graphql.GraphQLQueryConfig;
import org.apache.skywalking.oap.query.logql.LogQLConfig;
import org.apache.skywalking.oap.query.promql.PromQLConfig;
import org.apache.skywalking.oap.query.server.QueryServerConfig;
import org.apache.skywalking.oap.query.stream.QueryStreamConfig;
import org.apache.skywalking.oap.query.traceql.TraceQLConfig;
import org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig;
import org.apache.skywalking.oap.server.admin.dsl.debugging.module.DSLDebuggingModuleConfig;
import org.apache.skywalking.oap.server.admin.inspect.InspectModuleConfig;
import org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig;
import org.apache.skywalking.oap.server.admin.status.StatusModuleConfig;
import org.apache.skywalking.oap.server.admin.trace.pairing.TracePairingDebuggingModuleConfig;
import org.apache.skywalking.oap.server.admin.uimanagement.UIManagementModuleConfig;
import org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig;
import org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig;
import org.apache.skywalking.oap.server.ai.evaluation.level.EvaluationLevelConfig;
import org.apache.skywalking.oap.server.ai.pipeline.AIPipelineConfig;
import org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig;
import org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig;
import org.apache.skywalking.oap.server.analyzer.provider.trace.CacheReadLatencyThresholdsAndWatcher;
import org.apache.skywalking.oap.server.analyzer.provider.trace.CacheWriteLatencyThresholdsAndWatcher;
import org.apache.skywalking.oap.server.analyzer.provider.trace.DBLatencyThresholdsAndWatcher;
import org.apache.skywalking.oap.server.analyzer.provider.trace.TraceSamplingPolicyWatcher;
import org.apache.skywalking.oap.server.analyzer.provider.trace.UninstrumentedGatewaysConfig;
import org.apache.skywalking.oap.server.cluster.plugin.kubernetes.ClusterModuleKubernetesConfig;
import org.apache.skywalking.oap.server.configuration.configmap.ConfigmapConfigurationSettings;
import org.apache.skywalking.oap.server.core.CoreModuleConfig;
import org.apache.skywalking.oap.server.core.alarm.provider.AlarmModuleConfig;
import org.apache.skywalking.oap.server.core.config.SearchableTracesTagsWatcher;
import org.apache.skywalking.oap.server.exporter.provider.ExporterSetting;
import org.apache.skywalking.oap.server.fetcher.cilium.CiliumFetcherConfig;
import org.apache.skywalking.oap.server.health.checker.provider.HealthCheckerConfig;
import org.apache.skywalking.oap.server.receiver.asyncprofiler.module.AsyncProfilerModuleConfig;
import org.apache.skywalking.oap.server.receiver.aws.firehose.AWSFirehoseReceiverModuleConfig;
import org.apache.skywalking.oap.server.receiver.browser.provider.BrowserServiceModuleConfig;
import org.apache.skywalking.oap.server.receiver.configuration.discovery.ConfigurationDiscoveryModuleConfig;
import org.apache.skywalking.oap.server.receiver.ebpf.provider.EBPFReceiverModuleConfig;
import org.apache.skywalking.oap.server.receiver.envoy.EnvoyMetricReceiverConfig;
import org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig;
import org.apache.skywalking.oap.server.receiver.pprof.module.PprofModuleConfig;
import org.apache.skywalking.oap.server.receiver.profile.module.ProfileModuleConfig;
import org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig;
import org.apache.skywalking.oap.server.receiver.telegraf.provider.TelegrafModuleConfig;
import org.apache.skywalking.oap.server.receiver.zabbix.provider.ZabbixModuleConfig;
import org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig;
import org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig;
import org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig;
import org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig;
import org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig;

/**
 * GraalVM replacement for upstream YamlConfigLoaderUtils.
 * Original: skywalking/oap-server/server-library/library-util/src/main/java/.../util/YamlConfigLoaderUtils.java
 * Lives in oap-graalvm-server (not in library-util-for-graalvm) because it imports config types from
 * 30+ upstream modules. The original .class is excluded from library-util-for-graalvm via shade filter.
 *
 * <p>Change: Complete rewrite. Dispatches by config type and sets a field through its class's setter,
 * converting each value as Field.set does (a primitive widening to the field's type, nothing narrowing).
 * A field no setter writes (a final or static one among them) is written through Field.set as upstream,
 * registered in reflect-config.json (a final instance field writable). Reports error for unknown config
 * types.
 * <p>Why: a setter call needs no reflection at run time and is checked when the image compiles.
 *
 * <p>Generated by: build-tools/config-generator
 */
@Slf4j
public class YamlConfigLoaderUtils {

    public static void replacePropertyAndLog(final String propertyName,
                                             final Object propertyValue,
                                             final Properties target,
                                             final Object providerName,
                                             final Yaml yaml) {
        final String valueString = PropertyPlaceholderHelper.INSTANCE.replacePlaceholders(
            String.valueOf(propertyValue), target);
        if (valueString.trim().length() == 0) {
            target.replace(propertyName, valueString);
            log.info("Provider={} config={} has been set as an empty string", providerName, propertyName);
        } else {
            final Object replaceValue = convertValueString(
                valueString, yaml, "Provider=" + providerName + " config=" + propertyName);
            if (replaceValue != null) {
                target.replace(propertyName, replaceValue);
            }
        }
    }

    public static Object convertValueString(final String valueString, final Yaml yaml) {
        return convertValueString(valueString, yaml, "A config value");
    }

    private static Object convertValueString(final String valueString, final Yaml yaml, final String owner) {
        try {
            Object replaceValue = yaml.load(valueString);
            if (replaceValue instanceof String || replaceValue instanceof Integer || replaceValue instanceof Long || replaceValue instanceof Boolean || replaceValue instanceof ArrayList) {
                return replaceValue;
            } else {
                return valueString;
            }
        } catch (Exception e) {
            // Neither the value nor the exception, which quotes it: the value can be a password or a token.
            log.warn("{} is not valid YAML, use it as a plain string", owner);
            return valueString;
        }
    }

    /**
     * Writes one setting into a config object; false when its class has no field of that name.
     */
    private interface SettingWriter {
        boolean write(String key, Object value) throws IllegalAccessException;
    }

    /**
     * Every setting given, in upstream's order, through the config class's writer; a setting the class does
     * not have is reported as upstream reports it.
     */
    private static void copySettings(final Properties src, final String moduleName, final String providerName,
                                     final SettingWriter writer) throws IllegalAccessException {
        final Enumeration<?> propertyNames = src.propertyNames();
        while (propertyNames.hasMoreElements()) {
            final String key = (String) propertyNames.nextElement();
            if (!writer.write(key, src.get(key))) {
                log.warn("{} setting is not supported in {} provider of {} module", key, providerName, moduleName);
            }
        }
    }

    public static void copyProperties(final Object dest,
                                      final Properties src,
                                      final String moduleName,
                                      final String providerName) throws IllegalAccessException {
        if (dest == null) {
            return;
        }
        if (dest instanceof GenAIConfig) {
            copyToGenAIConfig((GenAIConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof LogAnalyzerModuleConfig) {
            copyToLogAnalyzerModuleConfig((LogAnalyzerModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof GraphQLQueryConfig) {
            copyToGraphQLQueryConfig((GraphQLQueryConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof LogQLConfig) {
            copyToLogQLConfig((LogQLConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof PromQLConfig) {
            copyToPromQLConfig((PromQLConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof QueryServerConfig) {
            copyToQueryServerConfig((QueryServerConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof QueryStreamConfig) {
            copyToQueryStreamConfig((QueryStreamConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof TraceQLConfig) {
            copyToTraceQLConfig((TraceQLConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ZipkinQueryConfig) {
            copyToZipkinQueryConfig((ZipkinQueryConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof DSLDebuggingModuleConfig) {
            copyToDSLDebuggingModuleConfig((DSLDebuggingModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof InspectModuleConfig) {
            // InspectModuleConfig has no configurable fields.
            copySettings(src, moduleName, providerName, (key, value) -> false);
        } else if (dest instanceof AdminServerModuleConfig) {
            copyToAdminServerModuleConfig((AdminServerModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof StatusModuleConfig) {
            copyToStatusModuleConfig((StatusModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof TracePairingDebuggingModuleConfig) {
            // TracePairingDebuggingModuleConfig has no configurable fields.
            copySettings(src, moduleName, providerName, (key, value) -> false);
        } else if (dest instanceof UIManagementModuleConfig) {
            // UIManagementModuleConfig has no configurable fields.
            copySettings(src, moduleName, providerName, (key, value) -> false);
        } else if (dest instanceof AIAgentConversationConfig) {
            copyToAIAgentConversationConfig((AIAgentConversationConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AIEvaluationConfig) {
            copyToAIEvaluationConfig((AIEvaluationConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AIPipelineConfig) {
            copyToAIPipelineConfig((AIPipelineConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof KafkaFetcherConfig) {
            copyToKafkaFetcherConfig((KafkaFetcherConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AnalyzerModuleConfig) {
            copyToAnalyzerModuleConfig((AnalyzerModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ClusterModuleKubernetesConfig) {
            copyToClusterModuleKubernetesConfig((ClusterModuleKubernetesConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ConfigmapConfigurationSettings) {
            copyToConfigmapConfigurationSettings((ConfigmapConfigurationSettings) dest, src, moduleName, providerName);
        } else if (dest instanceof CoreModuleConfig) {
            copyToCoreModuleConfig((CoreModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AlarmModuleConfig) {
            copyToAlarmModuleConfig((AlarmModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ExporterSetting) {
            copyToExporterSetting((ExporterSetting) dest, src, moduleName, providerName);
        } else if (dest instanceof CiliumFetcherConfig) {
            copyToCiliumFetcherConfig((CiliumFetcherConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof HealthCheckerConfig) {
            copyToHealthCheckerConfig((HealthCheckerConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AsyncProfilerModuleConfig) {
            copyToAsyncProfilerModuleConfig((AsyncProfilerModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof AWSFirehoseReceiverModuleConfig) {
            copyToAWSFirehoseReceiverModuleConfig((AWSFirehoseReceiverModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof BrowserServiceModuleConfig) {
            copyToBrowserServiceModuleConfig((BrowserServiceModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ConfigurationDiscoveryModuleConfig) {
            copyToConfigurationDiscoveryModuleConfig((ConfigurationDiscoveryModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof EBPFReceiverModuleConfig) {
            copyToEBPFReceiverModuleConfig((EBPFReceiverModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof EnvoyMetricReceiverConfig) {
            copyToEnvoyMetricReceiverConfig((EnvoyMetricReceiverConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof OtelMetricReceiverConfig) {
            copyToOtelMetricReceiverConfig((OtelMetricReceiverConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof PprofModuleConfig) {
            copyToPprofModuleConfig((PprofModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ProfileModuleConfig) {
            copyToProfileModuleConfig((ProfileModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof SharingServerConfig) {
            copyToSharingServerConfig((SharingServerConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof TelegrafModuleConfig) {
            copyToTelegrafModuleConfig((TelegrafModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ZabbixModuleConfig) {
            copyToZabbixModuleConfig((ZabbixModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof ZipkinReceiverConfig) {
            copyToZipkinReceiverConfig((ZipkinReceiverConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig) {
            copyToBanyanDBStorageConfig((BanyanDBStorageConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.Metadata) {
            copyToMetadata((BanyanDBStorageConfig.Metadata) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.MetricsDay) {
            copyToMetricsDay((BanyanDBStorageConfig.MetricsDay) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.MetricsHour) {
            copyToMetricsHour((BanyanDBStorageConfig.MetricsHour) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.MetricsMin) {
            copyToMetricsMin((BanyanDBStorageConfig.MetricsMin) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.OtlpTrace) {
            copyToOtlpTrace((BanyanDBStorageConfig.OtlpTrace) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.Property) {
            copyToProperty((BanyanDBStorageConfig.Property) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsAIAgent) {
            copyToRecordsAIAgent((BanyanDBStorageConfig.RecordsAIAgent) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsBrowserErrorLog) {
            copyToRecordsBrowserErrorLog((BanyanDBStorageConfig.RecordsBrowserErrorLog) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsLog) {
            copyToRecordsLog((BanyanDBStorageConfig.RecordsLog) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsNormal) {
            copyToRecordsNormal((BanyanDBStorageConfig.RecordsNormal) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsTrace) {
            copyToRecordsTrace((BanyanDBStorageConfig.RecordsTrace) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.RecordsZipkinTrace) {
            copyToRecordsZipkinTrace((BanyanDBStorageConfig.RecordsZipkinTrace) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.Trace) {
            copyToTrace((BanyanDBStorageConfig.Trace) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.ZipkinTrace) {
            copyToZipkinTrace((BanyanDBStorageConfig.ZipkinTrace) dest, src, moduleName, providerName);
        } else if (dest instanceof StorageModuleElasticsearchConfig) {
            copyToStorageModuleElasticsearchConfig((StorageModuleElasticsearchConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof PrometheusConfig) {
            copyToPrometheusConfig((PrometheusConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof TraceAnalyzerModuleConfig) {
            copyToTraceAnalyzerModuleConfig((TraceAnalyzerModuleConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof GenAIConfig.Model) {
            copyToModel((GenAIConfig.Model) dest, src, moduleName, providerName);
        } else if (dest instanceof GenAIConfig.Provider) {
            copyToProvider((GenAIConfig.Provider) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.Global) {
            copyToGlobal((BanyanDBStorageConfig.Global) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.GroupResource) {
            copyToGroupResource((BanyanDBStorageConfig.GroupResource) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.SamplerPluginConfig) {
            copyToSamplerPluginConfig((BanyanDBStorageConfig.SamplerPluginConfig) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.Stage) {
            copyToStage((BanyanDBStorageConfig.Stage) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.TopN) {
            copyToTopN((BanyanDBStorageConfig.TopN) dest, src, moduleName, providerName);
        } else if (dest instanceof BanyanDBStorageConfig.TracePipeline) {
            copyToTracePipeline((BanyanDBStorageConfig.TracePipeline) dest, src, moduleName, providerName);
        } else {
            throw new IllegalArgumentException("Unknown config type: "
                + dest.getClass().getName()
                + " in " + providerName + " provider of " + moduleName + " module."
                + " Add its provider to AcceptedModules and regenerate this class.");
        }
    }

    @SuppressWarnings("unchecked")
    private static void copyToGenAIConfig(
            final GenAIConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "providers":
                    cfg.setProviders(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig.providers"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToLogAnalyzerModuleConfig(
            final LogAnalyzerModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "lalFiles":
                    cfg.setLalFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.log.analyzer.v2.provider.LogAnalyzerModuleConfig.lalFiles"));
                    return true;
                case "lalPath":
                    cfg.setLalPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.log.analyzer.v2.provider.LogAnalyzerModuleConfig.lalPath"));
                    return true;
                case "malFiles":
                    cfg.setMalFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.log.analyzer.v2.provider.LogAnalyzerModuleConfig.malFiles"));
                    return true;
                case "malPath":
                    cfg.setMalPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.log.analyzer.v2.provider.LogAnalyzerModuleConfig.malPath"));
                    return true;
                case "meterConfigs":
                    ConfigFieldValues.setByField(cfg, "meterConfigs", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToGraphQLQueryConfig(
            final GraphQLQueryConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "enableLogTestTool":
                    cfg.setEnableLogTestTool(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.graphql.GraphQLQueryConfig.enableLogTestTool"));
                    return true;
                case "enableOnDemandPodLog":
                    cfg.setEnableOnDemandPodLog(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.graphql.GraphQLQueryConfig.enableOnDemandPodLog"));
                    return true;
                case "maxQueryComplexity":
                    cfg.setMaxQueryComplexity(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.graphql.GraphQLQueryConfig.maxQueryComplexity"));
                    return true;
                case "queryTimeout":
                    cfg.setQueryTimeout(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.graphql.GraphQLQueryConfig.queryTimeout"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToLogQLConfig(
            final LogQLConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.logql.LogQLConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.logql.LogQLConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.logql.LogQLConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.logql.LogQLConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.logql.LogQLConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.logql.LogQLConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.logql.LogQLConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.logql.LogQLConfig.restSSLKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToPromQLConfig(
            final PromQLConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "buildInfoBranch":
                    cfg.setBuildInfoBranch(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoBranch"));
                    return true;
                case "buildInfoBuildDate":
                    cfg.setBuildInfoBuildDate(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoBuildDate"));
                    return true;
                case "buildInfoBuildUser":
                    cfg.setBuildInfoBuildUser(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoBuildUser"));
                    return true;
                case "buildInfoGoVersion":
                    cfg.setBuildInfoGoVersion(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoGoVersion"));
                    return true;
                case "buildInfoRevision":
                    cfg.setBuildInfoRevision(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoRevision"));
                    return true;
                case "buildInfoVersion":
                    cfg.setBuildInfoVersion(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.buildInfoVersion"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.promql.PromQLConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.promql.PromQLConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.promql.PromQLConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.promql.PromQLConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.promql.PromQLConfig.restSSLKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToQueryServerConfig(
            final QueryServerConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "httpMaxRequestHeaderSize":
                    cfg.setHttpMaxRequestHeaderSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.server.QueryServerConfig.httpMaxRequestHeaderSize"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.server.QueryServerConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.server.QueryServerConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.server.QueryServerConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.server.QueryServerConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.server.QueryServerConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.server.QueryServerConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.server.QueryServerConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.server.QueryServerConfig.restSSLKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToQueryStreamConfig(
            final QueryStreamConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "enableOnDemandPodLog":
                    cfg.setEnableOnDemandPodLog(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.enableOnDemandPodLog"));
                    return true;
                case "maxConcurrentStreams":
                    cfg.setMaxConcurrentStreams(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.maxConcurrentStreams"));
                    return true;
                case "maxFollowStreams":
                    cfg.setMaxFollowStreams(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.maxFollowStreams"));
                    return true;
                case "maxFollowTime":
                    cfg.setMaxFollowTime(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.maxFollowTime"));
                    return true;
                case "progressInterval":
                    cfg.setProgressInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.progressInterval"));
                    return true;
                case "timeout":
                    cfg.setTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.stream.QueryStreamConfig.timeout"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTraceQLConfig(
            final TraceQLConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "SKYWALKING_TRACES_LIST_RESULT_TAGS":
                    ConfigFieldValues.setByField(cfg, "SKYWALKING_TRACES_LIST_RESULT_TAGS", value);
                    return true;
                case "ZIPKIN_TRACES_LIST_RESULT_TAGS":
                    ConfigFieldValues.setByField(cfg, "ZIPKIN_TRACES_LIST_RESULT_TAGS", value);
                    return true;
                case "enableDatasourceOTLP":
                    cfg.setEnableDatasourceOTLP(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.enableDatasourceOTLP"));
                    return true;
                case "enableDatasourceSkywalking":
                    cfg.setEnableDatasourceSkywalking(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.enableDatasourceSkywalking"));
                    return true;
                case "enableDatasourceZipkin":
                    cfg.setEnableDatasourceZipkin(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.enableDatasourceZipkin"));
                    return true;
                case "lookback":
                    cfg.setLookback(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.lookback"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPathOTLP":
                    cfg.setRestContextPathOTLP(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restContextPathOTLP"));
                    return true;
                case "restContextPathSkywalking":
                    cfg.setRestContextPathSkywalking(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restContextPathSkywalking"));
                    return true;
                case "restContextPathZipkin":
                    cfg.setRestContextPathZipkin(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restContextPathZipkin"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.restSSLKeyPath"));
                    return true;
                case "skywalkingTracesListResultTags":
                    cfg.setSkywalkingTracesListResultTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.skywalkingTracesListResultTags"));
                    return true;
                case "zipkinTracesListResultTags":
                    cfg.setZipkinTracesListResultTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.traceql.TraceQLConfig.zipkinTracesListResultTags"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToZipkinQueryConfig(
            final ZipkinQueryConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "lookback":
                    cfg.setLookback(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.lookback"));
                    return true;
                case "namesMaxAge":
                    cfg.setNamesMaxAge(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.namesMaxAge"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.restSSLKeyPath"));
                    return true;
                case "uiDefaultLookback":
                    cfg.setUiDefaultLookback(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.uiDefaultLookback"));
                    return true;
                case "uiEnvironment":
                    cfg.setUiEnvironment(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.uiEnvironment"));
                    return true;
                case "uiQueryLimit":
                    cfg.setUiQueryLimit(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.uiQueryLimit"));
                    return true;
                case "uiSearchEnabled":
                    cfg.setUiSearchEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.query.zipkin.ZipkinQueryConfig.uiSearchEnabled"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToDSLDebuggingModuleConfig(
            final DSLDebuggingModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "injectionEnabled":
                    cfg.setInjectionEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.admin.dsl.debugging.module.DSLDebuggingModuleConfig.injectionEnabled"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAdminServerModuleConfig(
            final AdminServerModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "acceptQueueSize":
                    cfg.setAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.acceptQueueSize"));
                    return true;
                case "contextPath":
                    cfg.setContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.contextPath"));
                    return true;
                case "gRPCHost":
                    cfg.setGRPCHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCHost"));
                    return true;
                case "gRPCMaxConcurrentCallsPerConnection":
                    cfg.setGRPCMaxConcurrentCallsPerConnection(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCMaxConcurrentCallsPerConnection"));
                    return true;
                case "gRPCMaxMessageSize":
                    cfg.setGRPCMaxMessageSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCMaxMessageSize"));
                    return true;
                case "gRPCPort":
                    cfg.setGRPCPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCPort"));
                    return true;
                case "gRPCSslCertChainPath":
                    cfg.setGRPCSslCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCSslCertChainPath"));
                    return true;
                case "gRPCSslEnabled":
                    cfg.setGRPCSslEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCSslEnabled"));
                    return true;
                case "gRPCSslKeyPath":
                    cfg.setGRPCSslKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCSslKeyPath"));
                    return true;
                case "gRPCSslTrustedCAsPath":
                    cfg.setGRPCSslTrustedCAsPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCSslTrustedCAsPath"));
                    return true;
                case "gRPCThreadPoolQueueSize":
                    cfg.setGRPCThreadPoolQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCThreadPoolQueueSize"));
                    return true;
                case "gRPCThreadPoolSize":
                    cfg.setGRPCThreadPoolSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.gRPCThreadPoolSize"));
                    return true;
                case "host":
                    cfg.setHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.host"));
                    return true;
                case "httpMaxRequestHeaderSize":
                    cfg.setHttpMaxRequestHeaderSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.httpMaxRequestHeaderSize"));
                    return true;
                case "idleTimeOut":
                    cfg.setIdleTimeOut(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.idleTimeOut"));
                    return true;
                case "internalCommunicationTimeout":
                    cfg.setInternalCommunicationTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.internalCommunicationTimeout"));
                    return true;
                case "port":
                    cfg.setPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.port"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.server.module.AdminServerModuleConfig.restSSLKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToStatusModuleConfig(
            final StatusModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "keywords4MaskingSecretsOfConfig":
                    cfg.setKeywords4MaskingSecretsOfConfig(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.admin.status.StatusModuleConfig.keywords4MaskingSecretsOfConfig"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAIAgentConversationConfig(
            final AIAgentConversationConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "conversationListMaxLimit":
                    cfg.setConversationListMaxLimit(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.conversationListMaxLimit"));
                    return true;
                case "hide":
                    cfg.setHide(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.hide"));
                    return true;
                case "maxFileBytes":
                    cfg.setMaxFileBytes(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.maxFileBytes"));
                    return true;
                case "maxResponseBytes":
                    cfg.setMaxResponseBytes(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.maxResponseBytes"));
                    return true;
                case "readWindow":
                    cfg.setReadWindow(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.readWindow"));
                    return true;
                case "viewRequestTimeout":
                    cfg.setViewRequestTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.agent.conversation.AIAgentConversationConfig.viewRequestTimeout"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAIEvaluationConfig(
            final AIEvaluationConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "bufferSize":
                    cfg.setBufferSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.bufferSize"));
                    return true;
                case "consumerThreads":
                    cfg.setConsumerThreads(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.consumerThreads"));
                    return true;
                case "judge":
                    cfg.setJudge(ConfigFieldValues.referenceValue(value, Properties.class, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.judge"));
                    return true;
                case "level":
                    cfg.setLevel(ConfigFieldValues.referenceValue(value, EvaluationLevelConfig.class, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.level"));
                    return true;
                case "maxContentLength":
                    cfg.setMaxContentLength(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.maxContentLength"));
                    return true;
                case "sampleRate":
                    cfg.setSampleRate(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.sampleRate"));
                    return true;
                case "systemPrompt":
                    cfg.setSystemPrompt(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.systemPrompt"));
                    return true;
                case "tasks":
                    cfg.setTasks(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.ai.evaluation.AIEvaluationConfig.tasks"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAIPipelineConfig(
            final AIPipelineConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "baselineServerAddr":
                    cfg.setBaselineServerAddr(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.ai.pipeline.AIPipelineConfig.baselineServerAddr"));
                    return true;
                case "baselineServerPort":
                    cfg.setBaselineServerPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.pipeline.AIPipelineConfig.baselineServerPort"));
                    return true;
                case "uriRecognitionServerAddr":
                    cfg.setUriRecognitionServerAddr(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.ai.pipeline.AIPipelineConfig.uriRecognitionServerAddr"));
                    return true;
                case "uriRecognitionServerPort":
                    cfg.setUriRecognitionServerPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.ai.pipeline.AIPipelineConfig.uriRecognitionServerPort"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToKafkaFetcherConfig(
            final KafkaFetcherConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "bootstrapServers":
                    cfg.setBootstrapServers(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.bootstrapServers"));
                    return true;
                case "configPath":
                    cfg.setConfigPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.configPath"));
                    return true;
                case "consumers":
                    cfg.setConsumers(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.consumers"));
                    return true;
                case "enableNativeJsonLog":
                    cfg.setEnableNativeJsonLog(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.enableNativeJsonLog"));
                    return true;
                case "enableNativeProtoLog":
                    cfg.setEnableNativeProtoLog(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.enableNativeProtoLog"));
                    return true;
                case "groupId":
                    cfg.setGroupId(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.groupId"));
                    return true;
                case "kafkaConsumerConfig":
                    cfg.setKafkaConsumerConfig(ConfigFieldValues.referenceValue(value, Properties.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.kafkaConsumerConfig"));
                    return true;
                case "kafkaHandlerThreadPoolQueueSize":
                    cfg.setKafkaHandlerThreadPoolQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.kafkaHandlerThreadPoolQueueSize"));
                    return true;
                case "kafkaHandlerThreadPoolSize":
                    cfg.setKafkaHandlerThreadPoolSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.kafkaHandlerThreadPoolSize"));
                    return true;
                case "mm2SourceAlias":
                    cfg.setMm2SourceAlias(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.mm2SourceAlias"));
                    return true;
                case "mm2SourceSeparator":
                    cfg.setMm2SourceSeparator(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.mm2SourceSeparator"));
                    return true;
                case "namespace":
                    cfg.setNamespace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.namespace"));
                    return true;
                case "partitions":
                    cfg.setPartitions(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.partitions"));
                    return true;
                case "replicationFactor":
                    cfg.setReplicationFactor(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.replicationFactor"));
                    return true;
                case "topicNameOfJsonLogs":
                    cfg.setTopicNameOfJsonLogs(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfJsonLogs"));
                    return true;
                case "topicNameOfLogs":
                    cfg.setTopicNameOfLogs(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfLogs"));
                    return true;
                case "topicNameOfManagements":
                    cfg.setTopicNameOfManagements(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfManagements"));
                    return true;
                case "topicNameOfMeters":
                    cfg.setTopicNameOfMeters(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfMeters"));
                    return true;
                case "topicNameOfMetrics":
                    cfg.setTopicNameOfMetrics(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfMetrics"));
                    return true;
                case "topicNameOfProfiling":
                    cfg.setTopicNameOfProfiling(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfProfiling"));
                    return true;
                case "topicNameOfTracingSegments":
                    cfg.setTopicNameOfTracingSegments(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.agent.kafka.module.KafkaFetcherConfig.topicNameOfTracingSegments"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAnalyzerModuleConfig(
            final AnalyzerModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "cacheReadLatencyThresholdsAndWatcher":
                    cfg.setCacheReadLatencyThresholdsAndWatcher(ConfigFieldValues.referenceValue(value, CacheReadLatencyThresholdsAndWatcher.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.cacheReadLatencyThresholdsAndWatcher"));
                    return true;
                case "cacheWriteLatencyThresholdsAndWatcher":
                    cfg.setCacheWriteLatencyThresholdsAndWatcher(ConfigFieldValues.referenceValue(value, CacheWriteLatencyThresholdsAndWatcher.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.cacheWriteLatencyThresholdsAndWatcher"));
                    return true;
                case "configPath":
                    ConfigFieldValues.setByField(cfg, "configPath", value);
                    return true;
                case "dbLatencyThresholdsAndWatcher":
                    cfg.setDbLatencyThresholdsAndWatcher(ConfigFieldValues.referenceValue(value, DBLatencyThresholdsAndWatcher.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.dbLatencyThresholdsAndWatcher"));
                    return true;
                case "forceSampleErrorSegment":
                    cfg.setForceSampleErrorSegment(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.forceSampleErrorSegment"));
                    return true;
                case "log":
                    ConfigFieldValues.setByField(cfg, "log", value);
                    return true;
                case "maxSlowSQLLength":
                    cfg.setMaxSlowSQLLength(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.maxSlowSQLLength"));
                    return true;
                case "meterAnalyzerActiveFiles":
                    cfg.setMeterAnalyzerActiveFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.meterAnalyzerActiveFiles"));
                    return true;
                case "noUpstreamRealAddressAgents":
                    ConfigFieldValues.setByField(cfg, "noUpstreamRealAddressAgents", value);
                    return true;
                case "segmentStatusAnalysisStrategy":
                    cfg.setSegmentStatusAnalysisStrategy(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.segmentStatusAnalysisStrategy"));
                    return true;
                case "slowCacheReadThreshold":
                    cfg.setSlowCacheReadThreshold(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.slowCacheReadThreshold"));
                    return true;
                case "slowCacheWriteThreshold":
                    cfg.setSlowCacheWriteThreshold(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.slowCacheWriteThreshold"));
                    return true;
                case "slowDBAccessThreshold":
                    cfg.setSlowDBAccessThreshold(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.slowDBAccessThreshold"));
                    return true;
                case "traceAnalysis":
                    cfg.setTraceAnalysis(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.traceAnalysis"));
                    return true;
                case "traceSamplingPolicySettingsFile":
                    cfg.setTraceSamplingPolicySettingsFile(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.traceSamplingPolicySettingsFile"));
                    return true;
                case "traceSamplingPolicyWatcher":
                    cfg.setTraceSamplingPolicyWatcher(ConfigFieldValues.referenceValue(value, TraceSamplingPolicyWatcher.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.traceSamplingPolicyWatcher"));
                    return true;
                case "uninstrumentedGatewaysConfig":
                    cfg.setUninstrumentedGatewaysConfig(ConfigFieldValues.referenceValue(value, UninstrumentedGatewaysConfig.class, "org.apache.skywalking.oap.server.analyzer.provider.AnalyzerModuleConfig.uninstrumentedGatewaysConfig"));
                    return true;
                case "virtualPeers":
                    ConfigFieldValues.setByField(cfg, "virtualPeers", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToClusterModuleKubernetesConfig(
            final ClusterModuleKubernetesConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "labelSelector":
                    cfg.setLabelSelector(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.cluster.plugin.kubernetes.ClusterModuleKubernetesConfig.labelSelector"));
                    return true;
                case "namespace":
                    cfg.setNamespace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.cluster.plugin.kubernetes.ClusterModuleKubernetesConfig.namespace"));
                    return true;
                case "uidEnvName":
                    cfg.setUidEnvName(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.cluster.plugin.kubernetes.ClusterModuleKubernetesConfig.uidEnvName"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToConfigmapConfigurationSettings(
            final ConfigmapConfigurationSettings cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "labelSelector":
                    cfg.setLabelSelector(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.configuration.configmap.ConfigmapConfigurationSettings.labelSelector"));
                    return true;
                case "namespace":
                    cfg.setNamespace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.configuration.configmap.ConfigmapConfigurationSettings.namespace"));
                    return true;
                case "period":
                    cfg.setPeriod(ConfigFieldValues.referenceValue(value, Integer.class, "org.apache.skywalking.oap.server.configuration.configmap.ConfigmapConfigurationSettings.period"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToCoreModuleConfig(
            final CoreModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "DEFAULT_SEARCHABLE_TAG_KEYS":
                    ConfigFieldValues.setByField(cfg, "DEFAULT_SEARCHABLE_TAG_KEYS", value);
                    return true;
                case "activeExtraModelColumns":
                    ConfigFieldValues.setByField(cfg, "activeExtraModelColumns", value);
                    return true;
                case "autocompleteTagKeysQueryMaxSize":
                    cfg.setAutocompleteTagKeysQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.autocompleteTagKeysQueryMaxSize"));
                    return true;
                case "autocompleteTagValuesQueryMaxSize":
                    cfg.setAutocompleteTagValuesQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.autocompleteTagValuesQueryMaxSize"));
                    return true;
                case "dataKeeperExecutePeriod":
                    ConfigFieldValues.setByField(cfg, "dataKeeperExecutePeriod", value);
                    return true;
                case "downsampling":
                    ConfigFieldValues.setByField(cfg, "downsampling", value);
                    return true;
                case "enableDataKeeperExecutor":
                    ConfigFieldValues.setByField(cfg, "enableDataKeeperExecutor", value);
                    return true;
                case "enableEndpointNameGroupingByOpenapi":
                    cfg.setEnableEndpointNameGroupingByOpenapi(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.enableEndpointNameGroupingByOpenapi"));
                    return true;
                case "enableHierarchy":
                    cfg.setEnableHierarchy(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.enableHierarchy"));
                    return true;
                case "endpointNameMaxLength":
                    ConfigFieldValues.setByField(cfg, "endpointNameMaxLength", value);
                    return true;
                case "gRPCHost":
                    ConfigFieldValues.setByField(cfg, "gRPCHost", value);
                    return true;
                case "gRPCPort":
                    ConfigFieldValues.setByField(cfg, "gRPCPort", value);
                    return true;
                case "gRPCSslCertChainPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslCertChainPath", value);
                    return true;
                case "gRPCSslEnabled":
                    ConfigFieldValues.setByField(cfg, "gRPCSslEnabled", value);
                    return true;
                case "gRPCSslKeyPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslKeyPath", value);
                    return true;
                case "gRPCSslTrustedCAPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslTrustedCAPath", value);
                    return true;
                case "gRPCThreadPoolSize":
                    ConfigFieldValues.setByField(cfg, "gRPCThreadPoolSize", value);
                    return true;
                case "httpMaxRequestHeaderSize":
                    ConfigFieldValues.setByField(cfg, "httpMaxRequestHeaderSize", value);
                    return true;
                case "instanceNameMaxLength":
                    ConfigFieldValues.setByField(cfg, "instanceNameMaxLength", value);
                    return true;
                case "k8sMetadataCacheTime":
                    ConfigFieldValues.setByField(cfg, "k8sMetadataCacheTime", value);
                    return true;
                case "k8sMetadataNotFoundRetryPeriod":
                    ConfigFieldValues.setByField(cfg, "k8sMetadataNotFoundRetryPeriod", value);
                    return true;
                case "k8sMetadataReadQueueSize":
                    ConfigFieldValues.setByField(cfg, "k8sMetadataReadQueueSize", value);
                    return true;
                case "k8sMetadataRefreshPeriod":
                    ConfigFieldValues.setByField(cfg, "k8sMetadataRefreshPeriod", value);
                    return true;
                case "l1FlushPeriod":
                    ConfigFieldValues.setByField(cfg, "l1FlushPeriod", value);
                    return true;
                case "malMetadataReadTimeout":
                    ConfigFieldValues.setByField(cfg, "malMetadataReadTimeout", value);
                    return true;
                case "maxConcurrentCallsPerConnection":
                    ConfigFieldValues.setByField(cfg, "maxConcurrentCallsPerConnection", value);
                    return true;
                case "maxDirectMemoryUsage":
                    ConfigFieldValues.setByField(cfg, "maxDirectMemoryUsage", value);
                    return true;
                case "maxDurationOfQueryEBPFProfilingData":
                    ConfigFieldValues.setByField(cfg, "maxDurationOfQueryEBPFProfilingData", value);
                    return true;
                case "maxHeapMemoryUsagePercent":
                    ConfigFieldValues.setByField(cfg, "maxHeapMemoryUsagePercent", value);
                    return true;
                case "maxHttpUrisNumberPerService":
                    ConfigFieldValues.setByField(cfg, "maxHttpUrisNumberPerService", value);
                    return true;
                case "maxMessageSize":
                    ConfigFieldValues.setByField(cfg, "maxMessageSize", value);
                    return true;
                case "maxPageSizeOfQueryProfileSnapshot":
                    ConfigFieldValues.setByField(cfg, "maxPageSizeOfQueryProfileSnapshot", value);
                    return true;
                case "maxSizeOfAnalyzeProfileSnapshot":
                    ConfigFieldValues.setByField(cfg, "maxSizeOfAnalyzeProfileSnapshot", value);
                    return true;
                case "maxSizeOfNetworkAddressAlias":
                    ConfigFieldValues.setByField(cfg, "maxSizeOfNetworkAddressAlias", value);
                    return true;
                case "maxSizeOfPprofTask":
                    ConfigFieldValues.setByField(cfg, "maxSizeOfPprofTask", value);
                    return true;
                case "maxSizeOfProfileTask":
                    ConfigFieldValues.setByField(cfg, "maxSizeOfProfileTask", value);
                    return true;
                case "maxThreadCountOfQueryEBPFProfilingData":
                    ConfigFieldValues.setByField(cfg, "maxThreadCountOfQueryEBPFProfilingData", value);
                    return true;
                case "metricsDataTTL":
                    ConfigFieldValues.setByField(cfg, "metricsDataTTL", value);
                    return true;
                case "namespace":
                    ConfigFieldValues.setByField(cfg, "namespace", value);
                    return true;
                case "persistentPeriod":
                    cfg.setPersistentPeriod(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.persistentPeriod"));
                    return true;
                case "prepareThreads":
                    cfg.setPrepareThreads(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.prepareThreads"));
                    return true;
                case "recordDataTTL":
                    ConfigFieldValues.setByField(cfg, "recordDataTTL", value);
                    return true;
                case "remoteTimeout":
                    ConfigFieldValues.setByField(cfg, "remoteTimeout", value);
                    return true;
                case "restAcceptQueueSize":
                    ConfigFieldValues.setByField(cfg, "restAcceptQueueSize", value);
                    return true;
                case "restContextPath":
                    ConfigFieldValues.setByField(cfg, "restContextPath", value);
                    return true;
                case "restHost":
                    ConfigFieldValues.setByField(cfg, "restHost", value);
                    return true;
                case "restIdleTimeOut":
                    ConfigFieldValues.setByField(cfg, "restIdleTimeOut", value);
                    return true;
                case "restMaxThreads":
                    ConfigFieldValues.setByField(cfg, "restMaxThreads", value);
                    return true;
                case "restPort":
                    ConfigFieldValues.setByField(cfg, "restPort", value);
                    return true;
                case "restSSLCertChainPath":
                    ConfigFieldValues.setByField(cfg, "restSSLCertChainPath", value);
                    return true;
                case "restSSLEnabled":
                    ConfigFieldValues.setByField(cfg, "restSSLEnabled", value);
                    return true;
                case "restSSLKeyPath":
                    ConfigFieldValues.setByField(cfg, "restSSLKeyPath", value);
                    return true;
                case "role":
                    ConfigFieldValues.setByField(cfg, "role", value);
                    return true;
                case "searchableAlarmTags":
                    cfg.setSearchableAlarmTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.core.CoreModuleConfig.searchableAlarmTags"));
                    return true;
                case "searchableLogsTags":
                    cfg.setSearchableLogsTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.core.CoreModuleConfig.searchableLogsTags"));
                    return true;
                case "searchableTracesTags":
                    cfg.setSearchableTracesTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.core.CoreModuleConfig.searchableTracesTags"));
                    return true;
                case "searchableTracesTagsWatcher":
                    cfg.setSearchableTracesTagsWatcher(ConfigFieldValues.referenceValue(value, SearchableTracesTagsWatcher.class, "org.apache.skywalking.oap.server.core.CoreModuleConfig.searchableTracesTagsWatcher"));
                    return true;
                case "serviceCacheRefreshInterval":
                    cfg.setServiceCacheRefreshInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.core.CoreModuleConfig.serviceCacheRefreshInterval"));
                    return true;
                case "serviceNameMaxLength":
                    ConfigFieldValues.setByField(cfg, "serviceNameMaxLength", value);
                    return true;
                case "storageSessionTimeout":
                    ConfigFieldValues.setByField(cfg, "storageSessionTimeout", value);
                    return true;
                case "syncPeriodHttpUriRecognitionPattern":
                    ConfigFieldValues.setByField(cfg, "syncPeriodHttpUriRecognitionPattern", value);
                    return true;
                case "topNReportPeriod":
                    ConfigFieldValues.setByField(cfg, "topNReportPeriod", value);
                    return true;
                case "trainingPeriodHttpUriRecognitionPattern":
                    ConfigFieldValues.setByField(cfg, "trainingPeriodHttpUriRecognitionPattern", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAlarmModuleConfig(
            final AlarmModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "DEFAULT_GRPC_TIMEOUT_SECONDS":
                    ConfigFieldValues.setByField(cfg, "DEFAULT_GRPC_TIMEOUT_SECONDS", value);
                    return true;
                case "DEFAULT_HTTP_TIMEOUT_SECONDS":
                    ConfigFieldValues.setByField(cfg, "DEFAULT_HTTP_TIMEOUT_SECONDS", value);
                    return true;
                case "grpcTimeout":
                    cfg.setGrpcTimeout(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.server.core.alarm.provider.AlarmModuleConfig.grpcTimeout"));
                    return true;
                case "httpTimeout":
                    cfg.setHttpTimeout(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.server.core.alarm.provider.AlarmModuleConfig.httpTimeout"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToExporterSetting(
            final ExporterSetting cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "bufferSize":
                    cfg.setBufferSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.bufferSize"));
                    return true;
                case "enableGRPCMetrics":
                    cfg.setEnableGRPCMetrics(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.enableGRPCMetrics"));
                    return true;
                case "enableKafkaLog":
                    cfg.setEnableKafkaLog(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.enableKafkaLog"));
                    return true;
                case "enableKafkaTrace":
                    cfg.setEnableKafkaTrace(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.enableKafkaTrace"));
                    return true;
                case "exportErrorStatusTraceOnly":
                    cfg.setExportErrorStatusTraceOnly(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.exportErrorStatusTraceOnly"));
                    return true;
                case "gRPCTargetHost":
                    cfg.setGRPCTargetHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.gRPCTargetHost"));
                    return true;
                case "gRPCTargetPort":
                    cfg.setGRPCTargetPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.gRPCTargetPort"));
                    return true;
                case "kafkaBootstrapServers":
                    cfg.setKafkaBootstrapServers(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.kafkaBootstrapServers"));
                    return true;
                case "kafkaProducerConfig":
                    cfg.setKafkaProducerConfig(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.kafkaProducerConfig"));
                    return true;
                case "kafkaTopicLog":
                    cfg.setKafkaTopicLog(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.kafkaTopicLog"));
                    return true;
                case "kafkaTopicTrace":
                    cfg.setKafkaTopicTrace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.exporter.provider.ExporterSetting.kafkaTopicTrace"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToCiliumFetcherConfig(
            final CiliumFetcherConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "convertClientAsServerTraffic":
                    ConfigFieldValues.setByField(cfg, "convertClientAsServerTraffic", value);
                    return true;
                case "fetchFailureRetrySecond":
                    ConfigFieldValues.setByField(cfg, "fetchFailureRetrySecond", value);
                    return true;
                case "peerHost":
                    ConfigFieldValues.setByField(cfg, "peerHost", value);
                    return true;
                case "peerPort":
                    ConfigFieldValues.setByField(cfg, "peerPort", value);
                    return true;
                case "sslCaFile":
                    ConfigFieldValues.setByField(cfg, "sslCaFile", value);
                    return true;
                case "sslCertChainFile":
                    ConfigFieldValues.setByField(cfg, "sslCertChainFile", value);
                    return true;
                case "sslConnection":
                    ConfigFieldValues.setByField(cfg, "sslConnection", value);
                    return true;
                case "sslPrivateKeyFile":
                    ConfigFieldValues.setByField(cfg, "sslPrivateKeyFile", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToHealthCheckerConfig(
            final HealthCheckerConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "checkIntervalSeconds":
                    ConfigFieldValues.setByField(cfg, "checkIntervalSeconds", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAsyncProfilerModuleConfig(
            final AsyncProfilerModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "jfrMaxSize":
                    cfg.setJfrMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.asyncprofiler.module.AsyncProfilerModuleConfig.jfrMaxSize"));
                    return true;
                case "memoryParserEnabled":
                    cfg.setMemoryParserEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.asyncprofiler.module.AsyncProfilerModuleConfig.memoryParserEnabled"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToAWSFirehoseReceiverModuleConfig(
            final AWSFirehoseReceiverModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "acceptQueueSize":
                    ConfigFieldValues.setByField(cfg, "acceptQueueSize", value);
                    return true;
                case "contextPath":
                    ConfigFieldValues.setByField(cfg, "contextPath", value);
                    return true;
                case "enableTLS":
                    ConfigFieldValues.setByField(cfg, "enableTLS", value);
                    return true;
                case "firehoseAccessKey":
                    ConfigFieldValues.setByField(cfg, "firehoseAccessKey", value);
                    return true;
                case "host":
                    ConfigFieldValues.setByField(cfg, "host", value);
                    return true;
                case "idleTimeOut":
                    ConfigFieldValues.setByField(cfg, "idleTimeOut", value);
                    return true;
                case "maxRequestHeaderSize":
                    ConfigFieldValues.setByField(cfg, "maxRequestHeaderSize", value);
                    return true;
                case "port":
                    ConfigFieldValues.setByField(cfg, "port", value);
                    return true;
                case "tlsCertChainPath":
                    ConfigFieldValues.setByField(cfg, "tlsCertChainPath", value);
                    return true;
                case "tlsKeyPath":
                    ConfigFieldValues.setByField(cfg, "tlsKeyPath", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToBrowserServiceModuleConfig(
            final BrowserServiceModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "sampleRate":
                    cfg.setSampleRate(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.browser.provider.BrowserServiceModuleConfig.sampleRate"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToConfigurationDiscoveryModuleConfig(
            final ConfigurationDiscoveryModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "disableMessageDigest":
                    cfg.setDisableMessageDigest(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.configuration.discovery.ConfigurationDiscoveryModuleConfig.disableMessageDigest"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToEBPFReceiverModuleConfig(
            final EBPFReceiverModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "continuousPolicyCacheTimeout":
                    cfg.setContinuousPolicyCacheTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.ebpf.provider.EBPFReceiverModuleConfig.continuousPolicyCacheTimeout"));
                    return true;
                case "gRPCHost":
                    ConfigFieldValues.setByField(cfg, "gRPCHost", value);
                    return true;
                case "gRPCPort":
                    ConfigFieldValues.setByField(cfg, "gRPCPort", value);
                    return true;
                case "gRPCSslCertChainPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslCertChainPath", value);
                    return true;
                case "gRPCSslEnabled":
                    ConfigFieldValues.setByField(cfg, "gRPCSslEnabled", value);
                    return true;
                case "gRPCSslKeyPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslKeyPath", value);
                    return true;
                case "gRPCSslTrustedCAsPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslTrustedCAsPath", value);
                    return true;
                case "gRPCThreadPoolSize":
                    ConfigFieldValues.setByField(cfg, "gRPCThreadPoolSize", value);
                    return true;
                case "maxConcurrentCallsPerConnection":
                    ConfigFieldValues.setByField(cfg, "maxConcurrentCallsPerConnection", value);
                    return true;
                case "maxMessageSize":
                    ConfigFieldValues.setByField(cfg, "maxMessageSize", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToEnvoyMetricReceiverConfig(
            final EnvoyMetricReceiverConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "acceptMetricsService":
                    ConfigFieldValues.setByField(cfg, "acceptMetricsService", value);
                    return true;
                case "alsHTTPAnalysis":
                    ConfigFieldValues.setByField(cfg, "alsHTTPAnalysis", value);
                    return true;
                case "alsTCPAnalysis":
                    ConfigFieldValues.setByField(cfg, "alsTCPAnalysis", value);
                    return true;
                case "clusterManagerMetricsAdapter":
                    ConfigFieldValues.setByField(cfg, "clusterManagerMetricsAdapter", value);
                    return true;
                case "enabledEnvoyMetricsRules":
                    ConfigFieldValues.setByField(cfg, "enabledEnvoyMetricsRules", value);
                    return true;
                case "gRPCHost":
                    ConfigFieldValues.setByField(cfg, "gRPCHost", value);
                    return true;
                case "gRPCPort":
                    ConfigFieldValues.setByField(cfg, "gRPCPort", value);
                    return true;
                case "gRPCSslCertChainPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslCertChainPath", value);
                    return true;
                case "gRPCSslEnabled":
                    ConfigFieldValues.setByField(cfg, "gRPCSslEnabled", value);
                    return true;
                case "gRPCSslKeyPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslKeyPath", value);
                    return true;
                case "gRPCSslTrustedCAsPath":
                    ConfigFieldValues.setByField(cfg, "gRPCSslTrustedCAsPath", value);
                    return true;
                case "gRPCThreadPoolSize":
                    ConfigFieldValues.setByField(cfg, "gRPCThreadPoolSize", value);
                    return true;
                case "istioServiceEntryIgnoredNamespaces":
                    ConfigFieldValues.setByField(cfg, "istioServiceEntryIgnoredNamespaces", value);
                    return true;
                case "istioServiceNameRule":
                    ConfigFieldValues.setByField(cfg, "istioServiceNameRule", value);
                    return true;
                case "k8sServiceNameRule":
                    ConfigFieldValues.setByField(cfg, "k8sServiceNameRule", value);
                    return true;
                case "listenerMetricsAdapter":
                    ConfigFieldValues.setByField(cfg, "listenerMetricsAdapter", value);
                    return true;
                case "maxConcurrentCallsPerConnection":
                    ConfigFieldValues.setByField(cfg, "maxConcurrentCallsPerConnection", value);
                    return true;
                case "maxMessageSize":
                    ConfigFieldValues.setByField(cfg, "maxMessageSize", value);
                    return true;
                case "serviceMetaInfoFactory":
                    ConfigFieldValues.setByField(cfg, "serviceMetaInfoFactory", value);
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToOtelMetricReceiverConfig(
            final OtelMetricReceiverConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "OTLP_TRACE_STORAGE_OTLP":
                    ConfigFieldValues.setByField(cfg, "OTLP_TRACE_STORAGE_OTLP", value);
                    return true;
                case "OTLP_TRACE_STORAGE_ZIPKIN":
                    ConfigFieldValues.setByField(cfg, "OTLP_TRACE_STORAGE_ZIPKIN", value);
                    return true;
                case "enabledHandlers":
                    cfg.setEnabledHandlers(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.enabledHandlers"));
                    return true;
                case "enabledOtelMetricsRules":
                    ConfigFieldValues.setByField(cfg, "enabledOtelMetricsRules", value);
                    return true;
                case "log":
                    ConfigFieldValues.setByField(cfg, "log", value);
                    return true;
                case "otlpLogSearchableTags":
                    cfg.setOtlpLogSearchableTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpLogSearchableTags"));
                    return true;
                case "otlpServiceGroupKeys":
                    cfg.setOtlpServiceGroupKeys(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpServiceGroupKeys"));
                    return true;
                case "otlpTraceMaxSpansPerSecond":
                    cfg.setOtlpTraceMaxSpansPerSecond(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpTraceMaxSpansPerSecond"));
                    return true;
                case "otlpTraceSampleRate":
                    cfg.setOtlpTraceSampleRate(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpTraceSampleRate"));
                    return true;
                case "otlpTraceSearchableTags":
                    cfg.setOtlpTraceSearchableTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpTraceSearchableTags"));
                    return true;
                case "otlpTraceStorage":
                    cfg.setOtlpTraceStorage(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpTraceStorage"));
                    return true;
                case "otlpTracesListResultTags":
                    cfg.setOtlpTracesListResultTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.otel.OtelMetricReceiverConfig.otlpTracesListResultTags"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToPprofModuleConfig(
            final PprofModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "memoryParserEnabled":
                    cfg.setMemoryParserEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.pprof.module.PprofModuleConfig.memoryParserEnabled"));
                    return true;
                case "pprofMaxSize":
                    cfg.setPprofMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.pprof.module.PprofModuleConfig.pprofMaxSize"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToProfileModuleConfig(
            final ProfileModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "profileMaxSize":
                    cfg.setProfileMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.profile.module.ProfileModuleConfig.profileMaxSize"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToSharingServerConfig(
            final SharingServerConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "authentication":
                    cfg.setAuthentication(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.authentication"));
                    return true;
                case "gRPCHost":
                    cfg.setGRPCHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCHost"));
                    return true;
                case "gRPCPort":
                    cfg.setGRPCPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCPort"));
                    return true;
                case "gRPCSslCertChainPath":
                    cfg.setGRPCSslCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCSslCertChainPath"));
                    return true;
                case "gRPCSslEnabled":
                    cfg.setGRPCSslEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCSslEnabled"));
                    return true;
                case "gRPCSslKeyPath":
                    cfg.setGRPCSslKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCSslKeyPath"));
                    return true;
                case "gRPCSslTrustedCAsPath":
                    cfg.setGRPCSslTrustedCAsPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCSslTrustedCAsPath"));
                    return true;
                case "gRPCThreadPoolSize":
                    cfg.setGRPCThreadPoolSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.gRPCThreadPoolSize"));
                    return true;
                case "httpMaxRequestHeaderSize":
                    cfg.setHttpMaxRequestHeaderSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.httpMaxRequestHeaderSize"));
                    return true;
                case "maxConcurrentCallsPerConnection":
                    cfg.setMaxConcurrentCallsPerConnection(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.maxConcurrentCallsPerConnection"));
                    return true;
                case "maxMessageSize":
                    cfg.setMaxMessageSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.maxMessageSize"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.sharing.server.SharingServerConfig.restSSLKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTelegrafModuleConfig(
            final TelegrafModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "CONFIG_PATH":
                    ConfigFieldValues.setByField(cfg, "CONFIG_PATH", value);
                    return true;
                case "activeFiles":
                    cfg.setActiveFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.telegraf.provider.TelegrafModuleConfig.activeFiles"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToZabbixModuleConfig(
            final ZabbixModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "CONFIG_PATH":
                    ConfigFieldValues.setByField(cfg, "CONFIG_PATH", value);
                    return true;
                case "activeFiles":
                    cfg.setActiveFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zabbix.provider.ZabbixModuleConfig.activeFiles"));
                    return true;
                case "host":
                    cfg.setHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zabbix.provider.ZabbixModuleConfig.host"));
                    return true;
                case "maxFrameLength":
                    cfg.setMaxFrameLength(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zabbix.provider.ZabbixModuleConfig.maxFrameLength"));
                    return true;
                case "port":
                    cfg.setPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zabbix.provider.ZabbixModuleConfig.port"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToZipkinReceiverConfig(
            final ZipkinReceiverConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "DEFAULT_SEARCHABLE_TAG_KEYS":
                    ConfigFieldValues.setByField(cfg, "DEFAULT_SEARCHABLE_TAG_KEYS", value);
                    return true;
                case "enableHttpCollector":
                    cfg.setEnableHttpCollector(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.enableHttpCollector"));
                    return true;
                case "enableKafkaCollector":
                    cfg.setEnableKafkaCollector(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.enableKafkaCollector"));
                    return true;
                case "kafkaBootstrapServers":
                    cfg.setKafkaBootstrapServers(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaBootstrapServers"));
                    return true;
                case "kafkaConsumerConfig":
                    cfg.setKafkaConsumerConfig(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaConsumerConfig"));
                    return true;
                case "kafkaConsumers":
                    cfg.setKafkaConsumers(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaConsumers"));
                    return true;
                case "kafkaGroupId":
                    cfg.setKafkaGroupId(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaGroupId"));
                    return true;
                case "kafkaHandlerThreadPoolQueueSize":
                    cfg.setKafkaHandlerThreadPoolQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaHandlerThreadPoolQueueSize"));
                    return true;
                case "kafkaHandlerThreadPoolSize":
                    cfg.setKafkaHandlerThreadPoolSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaHandlerThreadPoolSize"));
                    return true;
                case "kafkaTopic":
                    cfg.setKafkaTopic(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.kafkaTopic"));
                    return true;
                case "maxSpansPerSecond":
                    cfg.setMaxSpansPerSecond(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.maxSpansPerSecond"));
                    return true;
                case "restAcceptQueueSize":
                    cfg.setRestAcceptQueueSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restAcceptQueueSize"));
                    return true;
                case "restContextPath":
                    cfg.setRestContextPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restContextPath"));
                    return true;
                case "restHost":
                    cfg.setRestHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restHost"));
                    return true;
                case "restIdleTimeOut":
                    cfg.setRestIdleTimeOut(ConfigFieldValues.longValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restIdleTimeOut"));
                    return true;
                case "restPort":
                    cfg.setRestPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restPort"));
                    return true;
                case "restSSLCertChainPath":
                    cfg.setRestSSLCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restSSLCertChainPath"));
                    return true;
                case "restSSLEnabled":
                    cfg.setRestSSLEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restSSLEnabled"));
                    return true;
                case "restSSLKeyPath":
                    cfg.setRestSSLKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.restSSLKeyPath"));
                    return true;
                case "sampleRate":
                    cfg.setSampleRate(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.sampleRate"));
                    return true;
                case "searchableTracesTags":
                    cfg.setSearchableTracesTags(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.receiver.zipkin.ZipkinReceiverConfig.searchableTracesTags"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToBanyanDBStorageConfig(
            final BanyanDBStorageConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "global":
                    cfg.setGlobal(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.Global.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.global"));
                    return true;
                case "metadata":
                    cfg.setMetadata(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.Metadata.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.metadata"));
                    return true;
                case "metricsDay":
                    cfg.setMetricsDay(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.MetricsDay.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.metricsDay"));
                    return true;
                case "metricsHour":
                    cfg.setMetricsHour(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.MetricsHour.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.metricsHour"));
                    return true;
                case "metricsMin":
                    cfg.setMetricsMin(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.MetricsMin.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.metricsMin"));
                    return true;
                case "otlpTrace":
                    cfg.setOtlpTrace(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.OtlpTrace.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.otlpTrace"));
                    return true;
                case "property":
                    cfg.setProperty(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.Property.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.property"));
                    return true;
                case "recordsAIAgent":
                    cfg.setRecordsAIAgent(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsAIAgent.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsAIAgent"));
                    return true;
                case "recordsBrowserErrorLog":
                    cfg.setRecordsBrowserErrorLog(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsBrowserErrorLog.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsBrowserErrorLog"));
                    return true;
                case "recordsLog":
                    cfg.setRecordsLog(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsLog.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsLog"));
                    return true;
                case "recordsNormal":
                    cfg.setRecordsNormal(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsNormal.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsNormal"));
                    return true;
                case "recordsTrace":
                    cfg.setRecordsTrace(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsTrace.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsTrace"));
                    return true;
                case "recordsZipkinTrace":
                    cfg.setRecordsZipkinTrace(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.RecordsZipkinTrace.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.recordsZipkinTrace"));
                    return true;
                case "topNConfigs":
                    cfg.setTopNConfigs(ConfigFieldValues.referenceValue(value, Map.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.topNConfigs"));
                    return true;
                case "trace":
                    cfg.setTrace(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.Trace.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.trace"));
                    return true;
                case "zipkinTrace":
                    cfg.setZipkinTrace(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.ZipkinTrace.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig.zipkinTrace"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToMetadata(
            final BanyanDBStorageConfig.Metadata cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToMetricsDay(
            final BanyanDBStorageConfig.MetricsDay cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToMetricsHour(
            final BanyanDBStorageConfig.MetricsHour cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToMetricsMin(
            final BanyanDBStorageConfig.MetricsMin cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToOtlpTrace(
            final BanyanDBStorageConfig.OtlpTrace cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToProperty(
            final BanyanDBStorageConfig.Property cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsAIAgent(
            final BanyanDBStorageConfig.RecordsAIAgent cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsBrowserErrorLog(
            final BanyanDBStorageConfig.RecordsBrowserErrorLog cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsLog(
            final BanyanDBStorageConfig.RecordsLog cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsNormal(
            final BanyanDBStorageConfig.RecordsNormal cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsTrace(
            final BanyanDBStorageConfig.RecordsTrace cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToRecordsZipkinTrace(
            final BanyanDBStorageConfig.RecordsZipkinTrace cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTrace(
            final BanyanDBStorageConfig.Trace cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToZipkinTrace(
            final BanyanDBStorageConfig.ZipkinTrace cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToStorageModuleElasticsearchConfig(
            final StorageModuleElasticsearchConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "advanced":
                    cfg.setAdvanced(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.advanced"));
                    return true;
                case "asyncProfilerTaskQueryMaxSize":
                    cfg.setAsyncProfilerTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.asyncProfilerTaskQueryMaxSize"));
                    return true;
                case "batchOfBytes":
                    cfg.setBatchOfBytes(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.batchOfBytes"));
                    return true;
                case "bulkActions":
                    cfg.setBulkActions(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.bulkActions"));
                    return true;
                case "clusterNodes":
                    cfg.setClusterNodes(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.clusterNodes"));
                    return true;
                case "concurrentRequests":
                    cfg.setConcurrentRequests(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.concurrentRequests"));
                    return true;
                case "connectTimeout":
                    cfg.setConnectTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.connectTimeout"));
                    return true;
                case "dayStep":
                    cfg.setDayStep(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.dayStep"));
                    return true;
                case "enableCustomRouting":
                    cfg.setEnableCustomRouting(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.enableCustomRouting"));
                    return true;
                case "enableMetricsTimeSeries":
                    cfg.setEnableMetricsTimeSeries(ConfigFieldValues.referenceValue(value, Object.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.enableMetricsTimeSeries"));
                    return true;
                case "enableTimeSeriesSyntheticId":
                    cfg.setEnableTimeSeriesSyntheticId(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.enableTimeSeriesSyntheticId"));
                    return true;
                case "flushInterval":
                    cfg.setFlushInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.flushInterval"));
                    return true;
                case "indexRefreshInterval":
                    cfg.setIndexRefreshInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.indexRefreshInterval"));
                    return true;
                case "indexReplicasNumber":
                    cfg.setIndexReplicasNumber(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.indexReplicasNumber"));
                    return true;
                case "indexShardsNumber":
                    cfg.setIndexShardsNumber(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.indexShardsNumber"));
                    return true;
                case "indexTemplateOrder":
                    cfg.setIndexTemplateOrder(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.indexTemplateOrder"));
                    return true;
                case "keyStorePass":
                    cfg.setKeyStorePass(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.keyStorePass"));
                    return true;
                case "keyStorePath":
                    cfg.setKeyStorePath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.keyStorePath"));
                    return true;
                case "logicSharding":
                    cfg.setLogicSharding(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.logicSharding"));
                    return true;
                case "metadataQueryMaxSize":
                    cfg.setMetadataQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.metadataQueryMaxSize"));
                    return true;
                case "namespace":
                    cfg.setNamespace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.namespace"));
                    return true;
                case "numHttpClientThread":
                    cfg.setNumHttpClientThread(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.numHttpClientThread"));
                    return true;
                case "oapAnalyzer":
                    cfg.setOapAnalyzer(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.oapAnalyzer"));
                    return true;
                case "oapLogAnalyzer":
                    cfg.setOapLogAnalyzer(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.oapLogAnalyzer"));
                    return true;
                case "password":
                    cfg.setPassword(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.password"));
                    return true;
                case "pprofTaskQueryMaxSize":
                    cfg.setPprofTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.pprofTaskQueryMaxSize"));
                    return true;
                case "profileDataQueryBatchSize":
                    cfg.setProfileDataQueryBatchSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.profileDataQueryBatchSize"));
                    return true;
                case "profileTaskQueryMaxSize":
                    cfg.setProfileTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.profileTaskQueryMaxSize"));
                    return true;
                case "protocol":
                    cfg.setProtocol(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.protocol"));
                    return true;
                case "responseTimeout":
                    cfg.setResponseTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.responseTimeout"));
                    return true;
                case "resultWindowMaxSize":
                    cfg.setResultWindowMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.resultWindowMaxSize"));
                    return true;
                case "scrollingBatchSize":
                    cfg.setScrollingBatchSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.scrollingBatchSize"));
                    return true;
                case "secretsManagementFile":
                    cfg.setSecretsManagementFile(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.secretsManagementFile"));
                    return true;
                case "segmentQueryMaxSize":
                    cfg.setSegmentQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.segmentQueryMaxSize"));
                    return true;
                case "socketTimeout":
                    cfg.setSocketTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.socketTimeout"));
                    return true;
                case "specificIndexSettings":
                    cfg.setSpecificIndexSettings(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.specificIndexSettings"));
                    return true;
                case "superDatasetDayStep":
                    cfg.setSuperDatasetDayStep(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.superDatasetDayStep"));
                    return true;
                case "superDatasetIndexReplicasNumber":
                    cfg.setSuperDatasetIndexReplicasNumber(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.superDatasetIndexReplicasNumber"));
                    return true;
                case "superDatasetIndexShardsFactor":
                    cfg.setSuperDatasetIndexShardsFactor(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.superDatasetIndexShardsFactor"));
                    return true;
                case "trustStorePass":
                    cfg.setTrustStorePass(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.trustStorePass"));
                    return true;
                case "trustStorePath":
                    cfg.setTrustStorePath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.trustStorePath"));
                    return true;
                case "user":
                    cfg.setUser(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.elasticsearch.StorageModuleElasticsearchConfig.user"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToPrometheusConfig(
            final PrometheusConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "host":
                    cfg.setHost(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig.host"));
                    return true;
                case "port":
                    cfg.setPort(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig.port"));
                    return true;
                case "sslCertChainPath":
                    cfg.setSslCertChainPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig.sslCertChainPath"));
                    return true;
                case "sslEnabled":
                    cfg.setSslEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig.sslEnabled"));
                    return true;
                case "sslKeyPath":
                    cfg.setSslKeyPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.telemetry.prometheus.PrometheusConfig.sslKeyPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTraceAnalyzerModuleConfig(
            final TraceAnalyzerModuleConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "dedupCapacity":
                    cfg.setDedupCapacity(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.dedupCapacity"));
                    return true;
                case "dedupWindow":
                    cfg.setDedupWindow(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.dedupWindow"));
                    return true;
                case "nativeTalFiles":
                    cfg.setNativeTalFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.nativeTalFiles"));
                    return true;
                case "pairingSamplePercent":
                    cfg.setPairingSamplePercent(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.pairingSamplePercent"));
                    return true;
                case "talFiles":
                    cfg.setTalFiles(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.talFiles"));
                    return true;
                case "talPath":
                    cfg.setTalPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.trace.analyzer.v2.provider.TraceAnalyzerModuleConfig.talPath"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToModel(
            final GenAIConfig.Model cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "aliases":
                    cfg.setAliases(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Model.aliases"));
                    return true;
                case "inputEstimatedCostPerM":
                    cfg.setInputEstimatedCostPerM(ConfigFieldValues.doubleValue(value, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Model.inputEstimatedCostPerM"));
                    return true;
                case "name":
                    cfg.setName(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Model.name"));
                    return true;
                case "outputEstimatedCostPerM":
                    cfg.setOutputEstimatedCostPerM(ConfigFieldValues.doubleValue(value, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Model.outputEstimatedCostPerM"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToProvider(
            final GenAIConfig.Provider cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "baseUrl":
                    cfg.setBaseUrl(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Provider.baseUrl"));
                    return true;
                case "models":
                    cfg.setModels(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Provider.models"));
                    return true;
                case "prefixMatch":
                    cfg.setPrefixMatch(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Provider.prefixMatch"));
                    return true;
                case "provider":
                    cfg.setProvider(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.analyzer.genai.config.GenAIConfig$Provider.provider"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToGlobal(
            final BanyanDBStorageConfig.Global cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "asyncProfilerTaskQueryMaxSize":
                    cfg.setAsyncProfilerTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.asyncProfilerTaskQueryMaxSize"));
                    return true;
                case "cleanupUnusedTopNRules":
                    cfg.setCleanupUnusedTopNRules(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.cleanupUnusedTopNRules"));
                    return true;
                case "concurrentWriteThreads":
                    cfg.setConcurrentWriteThreads(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.concurrentWriteThreads"));
                    return true;
                case "flushInterval":
                    cfg.setFlushInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.flushInterval"));
                    return true;
                case "flushTimeout":
                    cfg.setFlushTimeout(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.flushTimeout"));
                    return true;
                case "maxBulkSize":
                    cfg.setMaxBulkSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.maxBulkSize"));
                    return true;
                case "metadataQueryMaxSize":
                    cfg.setMetadataQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.metadataQueryMaxSize"));
                    return true;
                case "namespace":
                    cfg.setNamespace(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.namespace"));
                    return true;
                case "password":
                    cfg.setPassword(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.password"));
                    return true;
                case "pprofTaskQueryMaxSize":
                    cfg.setPprofTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.pprofTaskQueryMaxSize"));
                    return true;
                case "profileDataQueryBatchSize":
                    cfg.setProfileDataQueryBatchSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.profileDataQueryBatchSize"));
                    return true;
                case "profileTaskQueryMaxSize":
                    cfg.setProfileTaskQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.profileTaskQueryMaxSize"));
                    return true;
                case "resultWindowMaxSize":
                    cfg.setResultWindowMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.resultWindowMaxSize"));
                    return true;
                case "secretsManagementFile":
                    cfg.setSecretsManagementFile(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.secretsManagementFile"));
                    return true;
                case "segmentQueryMaxSize":
                    cfg.setSegmentQueryMaxSize(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.segmentQueryMaxSize"));
                    return true;
                case "sslTrustCAPath":
                    cfg.setSslTrustCAPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.sslTrustCAPath"));
                    return true;
                case "targets":
                    cfg.setTargets(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.targets"));
                    return true;
                case "user":
                    cfg.setUser(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Global.user"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToGroupResource(
            final BanyanDBStorageConfig.GroupResource cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "additionalLifecycleStages":
                    cfg.setAdditionalLifecycleStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.additionalLifecycleStages"));
                    return true;
                case "defaultQueryStages":
                    cfg.setDefaultQueryStages(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.defaultQueryStages"));
                    return true;
                case "enableColdStage":
                    cfg.setEnableColdStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableColdStage"));
                    return true;
                case "enableWarmStage":
                    cfg.setEnableWarmStage(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.enableWarmStage"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.shardNum"));
                    return true;
                case "tracePipeline":
                    cfg.setTracePipeline(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TracePipeline.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.tracePipeline"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$GroupResource.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToSamplerPluginConfig(
            final BanyanDBStorageConfig.SamplerPluginConfig cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "abiVersion":
                    cfg.setAbiVersion(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$SamplerPluginConfig.abiVersion"));
                    return true;
                case "config":
                    cfg.setConfig(ConfigFieldValues.referenceValue(value, Map.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$SamplerPluginConfig.config"));
                    return true;
                case "name":
                    cfg.setName(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$SamplerPluginConfig.name"));
                    return true;
                case "path":
                    cfg.setPath(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$SamplerPluginConfig.path"));
                    return true;
                case "symbol":
                    cfg.setSymbol(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$SamplerPluginConfig.symbol"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToStage(
            final BanyanDBStorageConfig.Stage cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "close":
                    cfg.setClose(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.close"));
                    return true;
                case "name":
                    cfg.setName(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.StageName.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.name"));
                    return true;
                case "nodeSelector":
                    cfg.setNodeSelector(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.nodeSelector"));
                    return true;
                case "replicas":
                    cfg.setReplicas(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.replicas"));
                    return true;
                case "segmentInterval":
                    cfg.setSegmentInterval(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.segmentInterval"));
                    return true;
                case "shardNum":
                    cfg.setShardNum(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.shardNum"));
                    return true;
                case "ttl":
                    cfg.setTtl(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$Stage.ttl"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTopN(
            final BanyanDBStorageConfig.TopN cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "countersNumber":
                    cfg.setCountersNumber(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.countersNumber"));
                    return true;
                case "excludes":
                    cfg.setExcludes(ConfigFieldValues.referenceValue(value, Set.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.excludes"));
                    return true;
                case "groupByTagNames":
                    cfg.setGroupByTagNames(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.groupByTagNames"));
                    return true;
                case "lruSizeHourDay":
                    cfg.setLruSizeHourDay(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.lruSizeHourDay"));
                    return true;
                case "lruSizeMinute":
                    cfg.setLruSizeMinute(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.lruSizeMinute"));
                    return true;
                case "name":
                    cfg.setName(ConfigFieldValues.referenceValue(value, String.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.name"));
                    return true;
                case "sort":
                    cfg.setSort(ConfigFieldValues.referenceValue(value, BanyanDBStorageConfig.TopN.Sort.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TopN.sort"));
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void copyToTracePipeline(
            final BanyanDBStorageConfig.TracePipeline cfg, final Properties src,
            final String moduleName, final String providerName) throws IllegalAccessException {
        copySettings(src, moduleName, providerName, (key, value) -> {
            switch (key) {
                case "enabled":
                    cfg.setEnabled(ConfigFieldValues.booleanValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TracePipeline.enabled"));
                    return true;
                case "enabledEvents":
                    cfg.setEnabledEvents(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TracePipeline.enabledEvents"));
                    return true;
                case "finalizeGraceSeconds":
                    cfg.setFinalizeGraceSeconds(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TracePipeline.finalizeGraceSeconds"));
                    return true;
                case "mergeGraceSeconds":
                    cfg.setMergeGraceSeconds(ConfigFieldValues.intValue(value, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TracePipeline.mergeGraceSeconds"));
                    return true;
                case "plugins":
                    cfg.setPlugins(ConfigFieldValues.referenceValue(value, List.class, "org.apache.skywalking.oap.server.storage.plugin.banyandb.BanyanDBStorageConfig$TracePipeline.plugins"));
                    return true;
                default:
                    return false;
            }
        });
    }

}
