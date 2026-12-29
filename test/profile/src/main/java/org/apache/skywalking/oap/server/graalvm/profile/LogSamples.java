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
 *
 */

package org.apache.skywalking.oap.server.graalvm.profile;

import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.logs.v1.LogsServiceGrpc;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.skywalking.apm.network.common.v3.KeyStringValuePair;
import org.apache.skywalking.apm.network.logging.v3.JSONLog;
import org.apache.skywalking.apm.network.logging.v3.LogData;
import org.apache.skywalking.apm.network.logging.v3.LogDataBody;
import org.apache.skywalking.apm.network.logging.v3.LogReportServiceGrpc;
import org.apache.skywalking.apm.network.logging.v3.LogTags;
import org.apache.skywalking.apm.network.logging.v3.TextLog;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;

/**
 * The log samples of upstream's LAL tests, and those under {@code cases/lal} for the rules upstream has no sample of,
 * in the same format: {@code <file>.data.yaml} has those of the rules in {@code lal/<file>.yaml}, by the rule's name. They
 * are sent as far as the image has the rule, with the layer it was compiled with. A sample with {@code source-attributes}
 * is of a rule over OTLP logs and goes through that receiver, the others through the log report service. Samples with an
 * {@code extra-log} are access logs, which {@link AccessLogs} sends.
 */
final class LogSamples implements Traffic {
    private static final int ENTITIES = 5;

    private static final class Sample {
        private String layer;
        private String service;
        private String instance;
        private String bodyType;
        private String body;
        private String traceId;
        private final Map<String, String> tags = new LinkedHashMap<>();
        private final Map<String, String> resource = new LinkedHashMap<>();
    }

    private final Oap oap;
    private final List<Sample> samples = new ArrayList<>();

    LogSamples(final Oap oap, final Path skywalking, final Path rules, final Path cases) throws IOException {
        this.oap = oap;
        final List<Path> files = new ArrayList<>(Samples.files(skywalking.resolve(
            "oap-server/analyzer/log-analyzer/src/test/resources/scripts/lal/test-lal/oap-cases"), ".data.yaml"));
        files.addAll(Samples.files(cases.resolve("lal"), ".data.yaml"));
        for (final Path file : files) {
            final String name = file.getFileName().toString().replace(".data.yaml", "");
            final String rulesFile = name + (Files.exists(rules.resolve("lal").resolve(name + ".yml")) ? ".yml" : ".yaml");
            final Map<String, String> layers = layers(rules.resolve("lal").resolve(rulesFile));
            for (final Map.Entry<String, Object> byRule : Samples.yaml(file).entrySet()) {
                if (!layers.containsKey(byRule.getKey())) {
                    System.out.printf("no sample sent for %s of lal/%s: the image has no such rule%n", byRule.getKey(), rulesFile);
                    continue;
                }
                for (final Object input : Samples.list(byRule.getValue())) {
                    final Map<String, Object> one = Samples.map(input);
                    if (!one.containsKey("extra-log")) {
                        samples.add(read(byRule.getKey(), layers.get(byRule.getKey()), one));
                    }
                }
            }
        }
    }

    /**
     * @return the layer of every rule in the file, none without the file
     */
    private static Map<String, String> layers(final Path rules) throws IOException {
        final Map<String, String> layers = new LinkedHashMap<>();
        if (!Files.exists(rules)) {
            return layers;
        }
        for (final Object rule : Samples.list(Samples.yaml(rules).get("rules"))) {
            final Map<String, Object> one = Samples.map(rule);
            layers.put(Samples.text(one.get("name")), Samples.text(one.get("layer")));
        }
        return layers;
    }

    private static Sample read(final String rule, final String layer, final Map<String, Object> yaml) {
        final Sample sample = new Sample();
        sample.layer = "auto".equals(layer) ? "" : layer;
        sample.service = yaml.containsKey("service") ? Samples.text(yaml.get("service")) : rule;
        sample.instance = Samples.text(yaml.get("instance"));
        sample.bodyType = Samples.text(yaml.get("body-type"));
        sample.body = Samples.text(yaml.get("body"));
        sample.traceId = Samples.text(yaml.get("trace-id"));
        Samples.map(yaml.get("tags")).forEach((k, v) -> sample.tags.put(k, Samples.text(v)));
        Samples.map(yaml.get("source-attributes")).forEach((k, v) -> sample.resource.put(k, Samples.text(v)));
        return sample;
    }

    @Override
    public String name() {
        return "logs";
    }

    @Override
    public long periodMillis() {
        return 1_000;
    }

    @Override
    public int send(final int round) {
        final StreamObserver<LogData> stream = LogReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        final ExportLogsServiceRequest.Builder otlp = ExportLogsServiceRequest.newBuilder();
        int sent = 0;
        for (final Sample sample : samples) {
            for (int entity = 0; entity < ENTITIES; entity++) {
                if (sample.resource.isEmpty()) {
                    stream.onNext(log(sample, round, entity));
                } else {
                    otlp.addResourceLogs(otlp(sample, entity));
                }
                sent++;
            }
        }
        stream.onCompleted();
        LogsServiceGrpc.newBlockingStub(oap.channel).withDeadlineAfter(60, TimeUnit.SECONDS).export(otlp.build());
        return sent;
    }

    private static LogData log(final Sample sample, final int round, final int entity) {
        final long now = System.currentTimeMillis();
        final LogData.Builder log = LogData.newBuilder().setTimestamp(now).setService(sample.service + "-" + entity)
                                           .setServiceInstance(sample.instance).setLayer(sample.layer);
        if (!sample.traceId.isEmpty()) {
            log.setTraceContext(TraceContext.newBuilder().setTraceId(sample.traceId + round));
        }
        // A slow statement carries its own time and id: one of 2021 is past the TTL, and one id is one record
        final String body = sample.body.replaceAll("\"time\":\\s*\"\\d{13}\"", "\"time\":\"" + now + "\"")
                                       .replaceAll("\"id\":\\s*\"([^\"]*)\"", "\"id\":\"$1-" + round + "-" + entity + "\"");
        if ("json".equals(sample.bodyType)) {
            log.setBody(LogDataBody.newBuilder().setType("json").setJson(JSONLog.newBuilder().setJson(body)));
        } else if ("text".equals(sample.bodyType)) {
            log.setBody(LogDataBody.newBuilder().setType("text").setText(TextLog.newBuilder().setText(body)));
        }
        final LogTags.Builder tags = LogTags.newBuilder();
        sample.tags.forEach((k, v) -> tags.addData(KeyStringValuePair.newBuilder().setKey(k).setValue(v)));
        return log.setTags(tags).build();
    }

    private static ResourceLogs otlp(final Sample sample, final int entity) {
        final ResourceLogs.Builder logs = ResourceLogs.newBuilder();
        logs.getResourceBuilder().addAttributes(MetricSamples.attribute("service.name", sample.service + "-" + entity));
        sample.resource.forEach((k, v) -> logs.getResourceBuilder().addAttributes(MetricSamples.attribute(k, v)));
        final LogRecord.Builder record = LogRecord.newBuilder()
            .setTimeUnixNano(System.currentTimeMillis() * 1_000_000)
            .setBody(AnyValue.newBuilder().setStringValue(sample.body));
        sample.tags.forEach((k, v) -> record.addAttributes(MetricSamples.attribute(k, v)));
        return logs.addScopeLogs(ScopeLogs.newBuilder().addLogRecords(record)).build();
    }
}
