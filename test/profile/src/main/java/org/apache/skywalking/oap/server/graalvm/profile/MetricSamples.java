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

import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import io.envoyproxy.envoy.config.core.v3.Node;
import io.envoyproxy.envoy.service.metrics.v3.MetricsServiceGrpc;
import io.envoyproxy.envoy.service.metrics.v3.StreamMetricsMessage;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.MetricsServiceGrpc.MetricsServiceBlockingStub;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.AggregationTemporality;
import io.opentelemetry.proto.metrics.v1.ExponentialHistogram;
import io.opentelemetry.proto.metrics.v1.ExponentialHistogramDataPoint;
import io.opentelemetry.proto.metrics.v1.Gauge;
import io.opentelemetry.proto.metrics.v1.Histogram;
import io.opentelemetry.proto.metrics.v1.HistogramDataPoint;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.metrics.v1.Sum;
import io.prometheus.client.Metrics;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.skywalking.apm.network.language.agent.v3.Label;
import org.apache.skywalking.apm.network.language.agent.v3.MeterData;
import org.apache.skywalking.apm.network.language.agent.v3.MeterDataCollection;
import org.apache.skywalking.apm.network.language.agent.v3.MeterReportServiceGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.MeterSingleValue;

/**
 * The samples of upstream's MAL tests ({@code *.data.yaml}, one per rule file) of one rule directory, through the protocol
 * its rules listen to, as far as the image carries the rule file. A case under {@code cases/mal} replaces upstream's sample of
 * the same rule file, for the rules that one does not reach.
 *
 * <p>Every value grows by itself each round, so {@code rate} and {@code increase} have something to compute, except
 * those a rule compares with {@code valueEqual}. Every file is sent for {@link #ENTITIES} services: the labels its
 * {@code service([..])} names get a suffix, unless a rule selects by their value.
 */
final class MetricSamples implements Traffic {
    static final int ENTITIES = 8;
    /**
     * What no rule reads, on every point of a sample or on none, as a rule may join its metrics by their labels.
     */
    private static final List<KeyValue> TYPED_ATTRIBUTES = List.of(attribute("cpu.logical_number", 3),
        KeyValue.newBuilder().setKey("jvm.thread.daemon").setValue(AnyValue.newBuilder().setBoolValue(true)).build());
    private static final String METER_SERVICE = "agent::meter-";
    private static final String METER_INSTANCE = "instance-";
    private static final Pattern FILTER_LABEL =
        Pattern.compile("tags\\.(\\w+)\\s*(?:==|in\\s*\\[)\\s*'([^']*)'");
    private static final Pattern SERVICE_LABELS =
        Pattern.compile("(?:service|instance|endpoint|serviceRelation|processRelation)\\s*\\([^\\[)]*\\[([^\\]]*)\\]");

    private static final Pattern MATCHED_LABEL = Pattern.compile("tag(?:Equal|Match)\\s*\\(\\s*['\"](\\w+)['\"]");
    private static final Pattern COUNTER = Pattern.compile(".*_(total|count|sum)");
    private static final Pattern BOUND = Pattern.compile("\\d+(\\.\\d+)?|\\+?Inf(inity)?");

    /**
     * One sample file: the metrics by name, and what its rule filters on and names services by.
     */
    private static final class Sample {
        private final String file;
        private final Map<String, List<Point>> metrics = new LinkedHashMap<>();
        private final Map<String, String> filterLabels = new LinkedHashMap<>();
        private final Set<String> serviceLabels = new HashSet<>();
        private final Set<String> states = new HashSet<>();
        /**
         * Every second sample brings attributes that are no strings.
         */
        private final boolean typed;

        private Sample(final String file) {
            this.file = file;
            typed = file.hashCode() % 2 == 0;
        }
    }

    private static final class Point {
        private final Map<String, String> labels = new LinkedHashMap<>();
        private double value;
    }

    private final Oap oap;
    private final MetricsServiceBlockingStub otlp;
    private final List<KeptStream<StreamMetricsMessage>> envoys = new ArrayList<>();
    private final String name;
    private final String catalog;
    private final List<Sample> samples = new ArrayList<>();
    private final List<String> zabbixKeys;

    /**
     * @param catalog the directory of the rules to send the metrics of
     */
    MetricSamples(final String name, final String catalog, final Oap oap, final Path skywalking, final Path rules,
                  final Path cases) throws IOException {
        this.name = name;
        this.catalog = catalog;
        this.oap = oap;
        otlp = io.opentelemetry.proto.collector.metrics.v1.MetricsServiceGrpc.newBlockingStub(oap.channel);
        for (int entity = 0; entity < ENTITIES; entity++) {
            envoys.add(new KeptStream<>(oap, 10, MetricsServiceGrpc.newStub(oap.channel)::streamMetrics));
        }
        final Path upstream = skywalking.resolve(
            "oap-server/analyzer/meter-analyzer-scripts-test/src/test/resources/scripts/mal");
        final List<Path> files = new ArrayList<>(Samples.files(cases.resolve("mal"), ".data.yaml"));
        files.addAll(Samples.files(upstream, ".data.yaml"));
        final Set<String> sampled = new HashSet<>();
        for (final Path file : files) {
            final Map<String, Object> yaml = Samples.yaml(file);
            // Upstream names the rule file from its root, a case may name it as the image does
            final String script = Samples.text(yaml.get("script")).replaceAll(".*/resources/", "");
            // A sample without the rule it is for tests a feature on a rule of its own, which the OAP does not load
            // A case of this directory comes first and stands in for upstream's
            if (!script.startsWith(catalog + "/") || !Files.exists(rules.resolve(script)) || !sampled.add(script)) {
                continue;
            }
            samples.add(read(script, yaml, Files.readString(rules.resolve(script))));
        }
        zabbixKeys = zabbixKeys(rules);
    }

    private static Sample read(final String script, final Map<String, Object> yaml, final String rule) {
        final Sample sample = new Sample(script);
        Samples.map(yaml.get("input")).forEach((name, value) -> {
            final Object points = value instanceof Map ? Samples.map(value).get("samples") : value;
            final List<Point> parsed = new ArrayList<>();
            for (final Object one : Samples.list(points)) {
                final Point point = new Point();
                new LinkedHashMap<Object, Object>(Samples.map(Samples.map(one).get("labels")))
                    .forEach((k, v) -> point.labels.put(String.valueOf(k), Samples.text(v)));
                point.value = Double.parseDouble(Samples.text(Samples.map(one).get("value")));
                parsed.add(point);
            }
            sample.metrics.put(name, parsed);
        });
        rule.lines().filter(line -> line.startsWith("filter:")).forEach(line -> {
            final Matcher label = FILTER_LABEL.matcher(line);
            while (label.find()) {
                sample.filterLabels.putIfAbsent(label.group(1), label.group(2));
            }
        });
        rule.lines().filter(line -> line.contains("valueEqual")).forEach(
            line -> sample.states.addAll(Stream.of(line.split("\\W+")).filter(sample.metrics::containsKey).toList()));
        final Matcher service = SERVICE_LABELS.matcher(rule);
        while (service.find()) {
            for (final String label : service.group(1).split(",")) {
                sample.serviceLabels.add(label.trim().replaceAll("['\"]", ""));
            }
        }
        sample.serviceLabels.removeAll(sample.filterLabels.keySet());
        final Matcher matched = MATCHED_LABEL.matcher(rule);
        while (matched.find()) {
            sample.serviceLabels.remove(matched.group(1));
        }
        return sample;
    }

    /**
     * An instance the meter samples are of: the only ones with a network profile, and so with a topology of processes.
     */
    static String meterInstanceId() {
        final int entity = ThreadLocalRandom.current().nextInt(ENTITIES);
        return ProfilingTasks.id(METER_SERVICE + entity) + ".1_" + ProfilingTasks.id(METER_INSTANCE + entity);
    }

    private static List<String> zabbixKeys(final Path rules) throws IOException {
        final List<String> keys = new ArrayList<>();
        for (final Path rule : Samples.files(rules.resolve("zabbix-rules"), "")) {
            Samples.list(Samples.yaml(rule).get("requiredZabbixItemKeys")).forEach(key -> keys.add(Samples.text(key)));
        }
        return keys;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public long periodMillis() {
        return 10_000;
    }

    @Override
    public int send(final int round) throws Exception {
        if ("zabbix-rules".equals(catalog)) {
            return zabbix(round);
        }
        for (final Sample sample : samples) {
            switch (catalog) {
                case "otel-rules":
                    otlp.withDeadlineAfter(60, TimeUnit.SECONDS).export(otlp(sample, round));
                    break;
                case "meter-analyzer-config":
                    meters(sample, round);
                    break;
                case "envoy-metrics-rules":
                    envoy(sample, round);
                    break;
                default:
                    telegraf(sample, round);
            }
        }
        return samples.size() * ENTITIES;
    }

    /**
     * What one of the OTLP samples is sent as, or a gauge no rule reads when the image has a rule of none of them.
     */
    ExportMetricsServiceRequest otlp(final int round) {
        if (samples.isEmpty()) {
            return ExportMetricsServiceRequest.newBuilder().addResourceMetrics(ResourceMetrics.newBuilder().addScopeMetrics(
                ScopeMetrics.newBuilder().addMetrics(Metric.newBuilder().setName("requests").setGauge(Gauge.newBuilder()
                    .addDataPoints(NumberDataPoint.newBuilder().setTimeUnixNano(System.currentTimeMillis() * 1_000_000)
                                                  .setAsDouble(round)))))).build();
        }
        return otlp(samples.get(round % samples.size()), round);
    }

    private static double value(final Sample sample, final String metric, final Point point, final int round) {
        return sample.states.contains(metric) ? point.value : point.value * (round + 1);
    }

    private static Map<String, String> labels(final Sample sample, final Point point, final int entity) {
        final Map<String, String> labels = new LinkedHashMap<>(sample.filterLabels);
        point.labels.forEach((key, value) -> labels.put(
            key, sample.serviceLabels.contains(key) && !value.isEmpty() ? value + "-" + entity : value));
        return labels;
    }

    private static ExportMetricsServiceRequest otlp(final Sample sample, final int round) {
        final long now = System.currentTimeMillis() * 1_000_000;
        final ExportMetricsServiceRequest.Builder request = ExportMetricsServiceRequest.newBuilder();
        for (int entity = 0; entity < ENTITIES; entity++) {
            final int e = entity;
            final ScopeMetrics.Builder scope = ScopeMetrics.newBuilder();
            sample.metrics.forEach((name, points) -> {
                final Metric.Builder metric = Metric.newBuilder().setName(name);
                if (isHistogram(sample, name, points)) {
                    final Histogram histogram = histogram(sample, name, points, e, round, now);
                    // By the name, here and below: a metric keeps its form
                    if (name.hashCode() % 5 == 0) {
                        metric.setExponentialHistogram(exponential(histogram));
                    } else {
                        metric.setHistogram(histogram);
                    }
                } else {
                    final List<NumberDataPoint> data = new ArrayList<>();
                    points.forEach(point -> data.add(number(name, value(sample, name, point, round)).setTimeUnixNano(now)
                                       .addAllAttributes(attributes(labels(sample, point, e)))
                                       .addAllAttributes(sample.typed ? TYPED_ATTRIBUTES : List.of()).build()));
                    final boolean counter = COUNTER.matcher(name).matches();
                    // What goes up and down comes from an UpDownCounter too, not only from a gauge
                    if (counter || name.hashCode() % 3 == 0) {
                        metric.setSum(Sum.newBuilder().setIsMonotonic(counter).setAggregationTemporality(
                            AggregationTemporality.AGGREGATION_TEMPORALITY_CUMULATIVE).addAllDataPoints(data));
                    } else {
                        metric.setGauge(Gauge.newBuilder().addAllDataPoints(data));
                    }
                }
                scope.addMetrics(metric);
            });
            final ResourceMetrics.Builder resource = ResourceMetrics.newBuilder().addScopeMetrics(scope);
            sample.filterLabels.forEach((k, v) -> resource.getResourceBuilder().addAttributes(attribute(k, v)));
            if (sample.typed) {
                resource.getResourceBuilder().addAttributes(attribute("process.pid", 4000 + entity));
            }
            request.addResourceMetrics(resource);
        }
        return request.build();
    }

    /**
     * Most counters and sizes are integers, some come as doubles all the same.
     */
    private static NumberDataPoint.Builder number(final String metric, final double value) {
        final NumberDataPoint.Builder point = NumberDataPoint.newBuilder();
        return value == Math.rint(value) && metric.hashCode() % 2 != 0 ? point.setAsInt((long) value)
                                                                       : point.setAsDouble(value);
    }

    /**
     * As the collector sends one. The receiver makes a {@code _count} and a {@code _sum} of it, so not one whose sample
     * brings those itself.
     */
    private static boolean isHistogram(final Sample sample, final String name, final List<Point> points) {
        return points.stream().allMatch(point -> BOUND.matcher(point.labels.getOrDefault("le", "")).matches())
            && !sample.metrics.containsKey(name + "_count") && !sample.metrics.containsKey(name + "_sum");
    }

    private static Histogram histogram(final Sample sample, final String name, final List<Point> points,
                                       final int entity, final int round, final long now) {
        final Map<Map<String, String>, TreeMap<Double, Long>> series = new LinkedHashMap<>();
        points.forEach(point -> {
            final Map<String, String> labels = labels(sample, point, entity);
            final String le = labels.remove("le");
            series.computeIfAbsent(labels, k -> new TreeMap<>())
                  .put(le.contains("Inf") ? Double.POSITIVE_INFINITY : Double.parseDouble(le),
                       Math.round(value(sample, name, point, round)));
        });
        final Histogram.Builder histogram = Histogram.newBuilder().setAggregationTemporality(
            AggregationTemporality.AGGREGATION_TEMPORALITY_CUMULATIVE);
        series.forEach((labels, buckets) -> {
            buckets.putIfAbsent(Double.POSITIVE_INFINITY, 0L);
            final long count = buckets.values().stream().mapToLong(Long::longValue).sum();
            histogram.addDataPoints(HistogramDataPoint.newBuilder().setTimeUnixNano(now)
                .addAllAttributes(attributes(labels)).setCount(count).setSum(count)
                .addAllExplicitBounds(buckets.headMap(Double.POSITIVE_INFINITY).keySet())
                .addAllBucketCounts(buckets.values()));
        });
        return histogram.build();
    }

    /**
     * The same counts in buckets that double in width.
     */
    private static ExponentialHistogram exponential(final Histogram histogram) {
        final ExponentialHistogram.Builder exponential =
            ExponentialHistogram.newBuilder().setAggregationTemporality(histogram.getAggregationTemporality());
        histogram.getDataPointsList().forEach(point -> exponential.addDataPoints(ExponentialHistogramDataPoint.newBuilder()
            .setTimeUnixNano(point.getTimeUnixNano()).addAllAttributes(point.getAttributesList())
            .setCount(point.getCount()).setSum(point.getSum())
            .setPositive(ExponentialHistogramDataPoint.Buckets.newBuilder().addAllBucketCounts(point.getBucketCountsList()))));
        return exponential.build();
    }

    private static List<KeyValue> attributes(final Map<String, String> labels) {
        return labels.entrySet().stream().map(label -> attribute(label.getKey(), label.getValue())).toList();
    }

    static KeyValue attribute(final String key, final String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }

    private static KeyValue attribute(final String key, final long value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setIntValue(value)).build();
    }

    private void meters(final Sample sample, final int round) {
        for (int entity = 0; entity < ENTITIES; entity++) {
            final MeterDataCollection.Builder batch = MeterDataCollection.newBuilder();
            for (final Map.Entry<String, List<Point>> metric : sample.metrics.entrySet()) {
                for (final Point point : metric.getValue()) {
                    final MeterSingleValue.Builder value =
                        MeterSingleValue.newBuilder().setName(metric.getKey())
                                        .setValue(value(sample, metric.getKey(), point, round));
                    // The receiver adds these two from the message, and refuses a label that comes twice
                    point.labels.forEach((k, v) -> {
                        if (!"service".equals(k) && !"instance".equals(k)) {
                            value.addLabels(Label.newBuilder().setName(k).setValue(v));
                        }
                    });
                    batch.addMeterData(MeterData.newBuilder().setSingleValue(value)
                                                .setService(METER_SERVICE + entity)
                                                .setServiceInstance(METER_INSTANCE + entity)
                                                .setTimestamp(System.currentTimeMillis()));
                }
            }
            // Agents send either form
            if (entity % 4 == 0) {
                final StreamObserver<MeterData> stream =
                    MeterReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
                batch.getMeterDataList().forEach(stream::onNext);
                stream.onCompleted();
            } else {
                final StreamObserver<MeterDataCollection> stream =
                    MeterReportServiceGrpc.newStub(oap.channel).collectBatch(oap.ignore());
                stream.onNext(batch.build());
                stream.onCompleted();
            }
        }
    }

    private void envoy(final Sample sample, final int round) {
        for (int entity = 0; entity < ENTITIES; entity++) {
            final Struct.Builder node = Struct.newBuilder();
            final String service = "envoy-metrics-" + entity;
            node.putFields("LABELS", Value.newBuilder().setStructValue(
                Struct.newBuilder().putFields("app", string(service))
                      .putFields("service.istio.io/canonical-name", string(service))).build());
            node.putFields("NAME", string(service + "-0")).putFields("NAMESPACE", string("default"))
                .putFields("WORKLOAD_NAME", string(service));
            final StreamMetricsMessage.Builder message = StreamMetricsMessage.newBuilder();
            if (envoys.get(entity).isNew()) {
                message.setIdentifier(StreamMetricsMessage.Identifier.newBuilder().setNode(
                    Node.newBuilder().setId(service).setMetadata(node)));
            }
            sample.metrics.forEach((name, points) -> points.forEach(point -> {
                // The receiver makes metrics_name out of the names Envoy gives its cluster and listener metrics
                final String wireName = point.labels.getOrDefault("metrics_name", name);
                final Metrics.Metric.Builder metric = Metrics.Metric.newBuilder().setTimestampMs(System.currentTimeMillis())
                    .setGauge(Metrics.Gauge.newBuilder().setValue(value(sample, name, point, round)));
                point.labels.forEach((k, v) -> {
                    if (!Set.of("app", "instance", "metrics_name").contains(k)) {
                        metric.addLabel(Metrics.LabelPair.newBuilder().setName(k).setValue(v));
                    }
                });
                message.addEnvoyMetrics(Metrics.MetricFamily.newBuilder().setName(wireName)
                                                            .setType(Metrics.MetricType.GAUGE).addMetric(metric));
            }));
            envoys.get(entity).send(message.build());
        }
    }

    @Override
    public void finish() {
        envoys.forEach(KeptStream::finish);
    }

    static Value string(final String text) {
        return Value.newBuilder().setStringValue(text).build();
    }

    private void telegraf(final Sample sample, final int round) throws Exception {
        for (int entity = 0; entity < ENTITIES; entity++) {
            final List<Map<String, Object>> data = new ArrayList<>();
            for (final Map.Entry<String, List<Point>> metric : sample.metrics.entrySet()) {
                // The receiver joins the name and the field again
                final String[] name = metric.getKey().split("_", 2);
                for (final Point point : metric.getValue()) {
                    data.add(Map.of(
                        "name", name[0], "fields", Map.of(name[1], value(sample, metric.getKey(), point, round)),
                        "tags", labels(sample, point, entity), "timestamp", System.currentTimeMillis() / 1000));
                }
            }
            oap.send(12800, "/telegraf", "application/json",
                     Oap.GSON.toJson(Map.of("metrics", data)).getBytes(StandardCharsets.UTF_8));
        }
    }

    private int zabbix(final int round) throws IOException {
        for (int entity = 0; entity < ENTITIES; entity++) {
            final String host = "zabbix-host-" + entity;
            zabbix(Map.of("request", "active checks", "host", host));
            final List<Map<String, Object>> data = new ArrayList<>();
            for (int i = 0; i < zabbixKeys.size(); i++) {
                data.add(Map.of("host", host, "key", zabbixKeys.get(i), "value", String.valueOf(10.5 + round + i), "id", i,
                                "clock", System.currentTimeMillis() / 1000, "ns", 1));
            }
            zabbix(Map.of("request", "agent data", "session", "0", "data", data));
        }
        return ENTITIES;
    }

    private void zabbix(final Object request) throws IOException {
        final byte[] body = Oap.GSON.toJson(request).getBytes(StandardCharsets.UTF_8);
        final ByteBuffer header = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN);
        header.put("ZBXD".getBytes(StandardCharsets.UTF_8)).put((byte) 1).putInt(body.length).putInt(0);
        try (Socket socket = new Socket(oap.host, 10051)) {
            socket.setSoTimeout(10_000);
            final OutputStream out = socket.getOutputStream();
            out.write(header.array());
            out.write(body);
            out.flush();
            final DataInputStream in = new DataInputStream(socket.getInputStream());
            in.readFully(header.array());
            final byte[] answer = new byte[header.getInt(5)];
            in.readFully(answer);
            final String text = new String(answer, StandardCharsets.UTF_8);
            // How many metrics it made of agent data, and how many it could not
            if (text.contains("processed: 0;") || text.contains("failed: ") && !text.contains("failed: 0;")) {
                throw new IOException("Zabbix data not taken: " + text);
            }
        }
    }
}
