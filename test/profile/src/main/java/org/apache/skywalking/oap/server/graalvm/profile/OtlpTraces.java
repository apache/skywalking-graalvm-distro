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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.ByteString;
import com.google.protobuf.util.JsonFormat;
import io.opentelemetry.proto.collector.trace.v1.ExportTracePartialSuccess;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.ArrayValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.TracesData;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.UnaryOperator;
import zipkin2.codec.SpanBytesDecoder;
import zipkin2.codec.SpanBytesEncoder;

/**
 * The traces under {@code cases/otlp} and the one upstream recorded from the OpenTelemetry Demo, each round with new ids
 * and times. With {@code service.layer=OTLP_GENERAL} the OTLP trace rules analyze them; without, as the traces of a
 * service that does not set it, they are only stored. The third form is Zipkin's.
 *
 * <p>A case is OTLP JSON like the recording, with times counted from any start.
 */
final class OtlpTraces implements Traffic {
    private static final int COPIES = 4;

    enum Form { ANALYZED, STORED, ZIPKIN }

    private final String name;
    private final Form form;
    private final Oap oap;
    private final List<TracesData> traces = new ArrayList<>();

    OtlpTraces(final String name, final Form form, final Oap oap, final Path skywalking, final Path cases) throws IOException {
        this.name = name;
        this.form = form;
        this.oap = oap;
        final List<Path> files = new ArrayList<>(Samples.files(skywalking.resolve(
            "oap-server/server-receiver-plugin/otel-receiver-plugin/src/test/resources/tal"), ".json"));
        files.addAll(Samples.files(cases.resolve("otlp"), ".json"));
        for (final Path file : files) {
            final JsonElement json = JsonParser.parseString(Files.readString(file));
            hexIdsToBase64(json);
            final TracesData.Builder trace = TracesData.newBuilder();
            JsonFormat.parser().ignoringUnknownFields().merge(json.toString(), trace);
            traces.add(trace.build());
        }
    }

    private static void hexIdsToBase64(final JsonElement json) {
        ids(json, id -> Base64.getEncoder().encodeToString(HexFormat.of().parseHex(id)));
    }

    /**
     * OTLP writes ids in hex, where protobuf's JSON form has bytes as base64.
     */
    static void base64IdsToHex(final JsonElement json) {
        ids(json, id -> HexFormat.of().formatHex(Base64.getDecoder().decode(id)));
    }

    private static void ids(final JsonElement json, final UnaryOperator<String> change) {
        if (json instanceof JsonArray) {
            json.getAsJsonArray().forEach(element -> ids(element, change));
        } else if (json instanceof JsonObject) {
            final JsonObject object = json.getAsJsonObject();
            for (final String key : List.copyOf(object.keySet())) {
                if (List.of("traceId", "spanId", "parentSpanId").contains(key)) {
                    object.addProperty(key, change.apply(object.get(key).getAsString()));
                } else {
                    ids(object.get(key), change);
                }
            }
        }
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public long periodMillis() {
        return 200;
    }

    @Override
    public int send(final int round) throws Exception {
        final TraceServiceGrpc.TraceServiceBlockingStub stub =
            TraceServiceGrpc.newBlockingStub(oap.channel).withDeadlineAfter(60, TimeUnit.SECONDS);
        if (form == Form.ZIPKIN) {
            zipkin(round);
            return 1;
        }
        for (final TracesData trace : traces) {
            for (int copy = 0; copy < COPIES; copy++) {
                final ExportTracePartialSuccess partial = stub.export(request(trace)).getPartialSuccess();
                if (partial.getRejectedSpans() > 0) {
                    throw new IOException(partial.getRejectedSpans() + " spans rejected: " + partial.getErrorMessage());
                }
            }
        }
        return traces.size() * COPIES;
    }

    /**
     * One of the traces as a request of its own.
     */
    ExportTraceServiceRequest request(final int round) {
        return request(traces.get(round % traces.size()));
    }

    private ExportTraceServiceRequest request(final TracesData trace) {
        return ExportTraceServiceRequest.newBuilder()
            .addAllResourceSpans(renew(trace, form == Form.ANALYZED ? "OTLP_GENERAL" : null)).build();
    }

    byte[] zipkinJson(final int round) {
        return zipkin(renew(traces.get(round % traces.size()), null)).toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Mostly the JSON of version 2, now and then each other encoding the collector takes.
     */
    private void zipkin(final int round) throws Exception {
        final byte[] json = zipkinJson(round);
        final List<zipkin2.Span> spans = SpanBytesDecoder.JSON_V2.decodeList(json);
        oap.send(9411, "/api/v2/spans", "application/json", json);
        switch (round % 20) {
            case 0:
                oap.send(9411, "/api/v2/spans", "text/plain", json);
                break;
            case 1:
                oap.send(9411, "/api/v2/spans", "application/protobuf", SpanBytesEncoder.PROTO3.encodeList(spans));
                break;
            case 2:
                oap.send(9411, "/api/v2/spans", "application/x-protobuf", SpanBytesEncoder.PROTO3.encodeList(spans));
                break;
            case 3:
                oap.send(9411, "/api/v1/spans", "application/json", SpanBytesEncoder.JSON_V1.encodeList(spans));
                break;
            case 4:
                oap.send(9411, "/api/v1/spans", "text/plain", SpanBytesEncoder.JSON_V1.encodeList(spans));
                break;
            case 5:
                oap.send(9411, "/api/v1/spans", "application/x-thrift", SpanBytesEncoder.THRIFT.encodeList(spans));
                break;
            default:
        }
    }

    private static List<ResourceSpans> renew(final TracesData trace, final String layer) {
        long last = 0;
        for (final ResourceSpans resource : trace.getResourceSpansList()) {
            for (final ScopeSpans scope : resource.getScopeSpansList()) {
                for (final Span span : scope.getSpansList()) {
                    last = Math.max(last, span.getEndTimeUnixNano());
                }
            }
        }
        // It has just ended
        final long shift = (System.currentTimeMillis() - 100) * 1_000_000 - last;
        final long mask = ThreadLocalRandom.current().nextLong();
        final List<ResourceSpans> renewed = new ArrayList<>();
        for (final ResourceSpans original : trace.getResourceSpansList()) {
            final ResourceSpans.Builder resource = original.toBuilder();
            if (layer != null) {
                resource.getResourceBuilder().addAttributes(MetricSamples.attribute("service.layer", layer));
            }
            if (sometimes()) {
                resource.getResourceBuilder().addAttributes(array("process.command_args", "java", "-jar", "app.jar"));
            }
            for (final ScopeSpans.Builder scope : resource.getScopeSpansBuilderList()) {
                for (final Span.Builder span : scope.getSpansBuilderList()) {
                    span.setTraceId(mix(span.getTraceId(), mask)).setSpanId(mix(span.getSpanId(), mask))
                        .setParentSpanId(mix(span.getParentSpanId(), mask))
                        .setStartTimeUnixNano(span.getStartTimeUnixNano() + shift)
                        .setEndTimeUnixNano(span.getEndTimeUnixNano() + shift);
                    if (span.getKind() == Span.SpanKind.SPAN_KIND_CLIENT && sometimes()) {
                        // Named by hand, as some configure their SDK
                        span.addAttributes(MetricSamples.attribute("peer.service", "payments"));
                    } else if (span.getKind() == Span.SpanKind.SPAN_KIND_SERVER && sometimes()) {
                        span.addAttributes(array("http.request.header.x-forwarded-for", "203.0.113.7", "10.2.0.1"));
                    }
                    span.getEventsBuilderList().forEach(event -> event.setTimeUnixNano(event.getTimeUnixNano() + shift));
                }
            }
            renewed.add(resource.build());
        }
        return renewed;
    }

    /**
     * What some senders are set up to add.
     */
    private static boolean sometimes() {
        return ThreadLocalRandom.current().nextInt(20) == 0;
    }

    private static KeyValue array(final String key, final String... values) {
        final ArrayValue.Builder array = ArrayValue.newBuilder();
        for (final String value : values) {
            array.addValues(AnyValue.newBuilder().setStringValue(value));
        }
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setArrayValue(array)).build();
    }

    private static ByteString mix(final ByteString id, final long mask) {
        if (id.size() < Long.BYTES) {
            return id;
        }
        final ByteBuffer bytes = ByteBuffer.wrap(id.toByteArray());
        bytes.putLong(0, bytes.getLong(0) ^ mask);
        return ByteString.copyFrom(bytes.array());
    }

    private static JsonArray zipkin(final List<ResourceSpans> trace) {
        final JsonArray spans = new JsonArray();
        for (final ResourceSpans resource : trace) {
            final JsonObject endpoint = new JsonObject();
            endpoint.addProperty("ipv4", "10.2.0." + (1 + spans.size() % 250));
            endpoint.addProperty("port", 8080);
            for (final KeyValue attribute : resource.getResource().getAttributesList()) {
                if ("service.name".equals(attribute.getKey())) {
                    endpoint.addProperty("serviceName", attribute.getValue().getStringValue());
                }
            }
            for (final ScopeSpans scope : resource.getScopeSpansList()) {
                for (final Span span : scope.getSpansList()) {
                    spans.add(zipkin(span, endpoint));
                }
            }
        }
        return spans;
    }

    private static JsonObject zipkin(final Span span, final JsonObject endpoint) {
        final JsonObject zipkin = new JsonObject();
        zipkin.addProperty("traceId", hex(span.getTraceId()));
        zipkin.addProperty("id", hex(span.getSpanId()));
        if (!span.getParentSpanId().isEmpty()) {
            zipkin.addProperty("parentId", hex(span.getParentSpanId()));
        }
        zipkin.addProperty("name", span.getName());
        zipkin.addProperty("timestamp", span.getStartTimeUnixNano() / 1000);
        zipkin.addProperty("duration", Math.max(1, (span.getEndTimeUnixNano() - span.getStartTimeUnixNano()) / 1000));
        final String kind = span.getKind().name().replace("SPAN_KIND_", "");
        if (List.of("CLIENT", "SERVER", "PRODUCER", "CONSUMER").contains(kind)) {
            zipkin.addProperty("kind", kind);
        }
        zipkin.add("localEndpoint", endpoint);
        // Half of the spans say whom they called, or were called by, and when a message went over the wire
        if (ThreadLocalRandom.current().nextBoolean()) {
            final JsonObject remote = new JsonObject();
            for (final KeyValue attribute : span.getAttributesList()) {
                if ("server.address".equals(attribute.getKey())) {
                    remote.addProperty("serviceName", text(attribute));
                }
            }
            remote.addProperty("ipv4", "10.2.1.7");
            remote.addProperty("port", 41000);
            zipkin.add("remoteEndpoint", remote);
            final JsonArray annotations = new JsonArray();
            annotations.add(annotation(span.getStartTimeUnixNano(), "wr"));
            annotations.add(annotation(span.getEndTimeUnixNano(), "ws"));
            zipkin.add("annotations", annotations);
        }
        final JsonObject tags = new JsonObject();
        for (final KeyValue attribute : span.getAttributesList()) {
            tags.addProperty(attribute.getKey(), text(attribute));
        }
        zipkin.add("tags", tags);
        return zipkin;
    }

    private static JsonObject annotation(final long nanos, final String value) {
        final JsonObject annotation = new JsonObject();
        annotation.addProperty("timestamp", nanos / 1000);
        annotation.addProperty("value", value);
        return annotation;
    }

    private static String text(final KeyValue attribute) {
        switch (attribute.getValue().getValueCase()) {
            case STRING_VALUE:
                return attribute.getValue().getStringValue();
            case INT_VALUE:
                return String.valueOf(attribute.getValue().getIntValue());
            case BOOL_VALUE:
                return String.valueOf(attribute.getValue().getBoolValue());
            case DOUBLE_VALUE:
                return String.valueOf(attribute.getValue().getDoubleValue());
            default:
                return attribute.getValue().toString().replaceAll("\\s+", " ");
        }
    }

    private static String hex(final ByteString id) {
        return HexFormat.of().formatHex(id.toByteArray());
    }
}
