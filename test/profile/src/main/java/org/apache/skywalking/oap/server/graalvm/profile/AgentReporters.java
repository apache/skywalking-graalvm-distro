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

import com.google.gson.JsonElement;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.MessageOrBuilder;
import com.google.protobuf.util.JsonFormat;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.metrics.firehose.v0_7.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.apache.skywalking.apm.network.common.v3.DetectPoint;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentCollection;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;
import org.apache.skywalking.apm.network.language.agent.v3.TraceSegmentReportServiceGrpc;
import org.apache.skywalking.apm.network.servicemesh.v3.HTTPServiceMeshMetric;
import org.apache.skywalking.apm.network.servicemesh.v3.HTTPServiceMeshMetrics;
import org.apache.skywalking.apm.network.servicemesh.v3.Protocol;
import org.apache.skywalking.apm.network.servicemesh.v3.ServiceMeshMetricServiceGrpc;
import org.apache.skywalking.apm.network.servicemesh.v3.ServiceMeshMetrics;
import org.apache.skywalking.apm.network.servicemesh.v3.TCPServiceMeshMetric;
import org.apache.skywalking.apm.network.servicemesh.v3.TCPServiceMeshMetrics;

/**
 * The same data through the other door of each receiver: HTTP, as the agents of scripting languages, browsers and an
 * OpenTelemetry collector may send it, the one-call form of the segment report, mesh probes and Amazon Data Firehose.
 */
final class AgentReporters implements Traffic {
    private final Oap oap;
    private final NativeAgents agents;
    private final BrowsersAndEvents browsers;
    private final OtlpTraces traces;
    private final MetricSamples metrics;
    private final List<String> firehose = new ArrayList<>();

    AgentReporters(final Oap oap, final OtlpTraces traces, final MetricSamples metrics, final Path skywalking)
        throws IOException {
        this.oap = oap;
        this.traces = traces;
        this.metrics = metrics;
        agents = new NativeAgents(oap, 29);
        browsers = new BrowsersAndEvents(oap);
        for (final Path file : Samples.files(skywalking.resolve("oap-server/server-receiver-plugin/aws-firehose-receiver/"
            + "src/test/resources/convertor-test-data"), "source.json")) {
            final ExportMetricsServiceRequest.Builder request = ExportMetricsServiceRequest.newBuilder();
            JsonFormat.parser().ignoringUnknownFields().merge(Files.readString(file), request);
            final ByteArrayOutputStream delimited = new ByteArrayOutputStream();
            request.build().writeDelimitedTo(delimited);
            firehose.add(Base64.getEncoder().encodeToString(delimited.toByteArray()));
        }
    }

    @Override
    public String name() {
        return "agent-reporters";
    }

    @Override
    public long periodMillis() {
        return 1_000;
    }

    @Override
    public int send(final int round) throws Exception {
        final List<SegmentObject> segments = agents.trace(round);
        json("/v3/segment", json(segments.get(0)));
        json("/v3/segments", "[" + json(segments.get(1)) + "]");
        json("/v3/logs", "[" + json(agents.log(segments.get(0))) + "," + json(agents.log(segments.get(1))) + "]");
        final int instance = round % (NativeAgents.SERVICES * NativeAgents.INSTANCES);
        json("/v3/management/reportProperties", json(NativeAgents.properties(instance)));
        json("/v3/management/keepAlive", json(NativeAgents.ping(instance)));
        json("/v3/events", "[" + json(BrowsersAndEvents.event(round)) + "]");

        json("/browser/perfData", json(browsers.load(round)));
        json("/browser/perfData/webVitals", json(browsers.vitals(round)));
        json("/browser/perfData/resources", "[" + json(browsers.resource(round)) + "]");
        json("/browser/perfData/webInteractions", "[" + json(browsers.interaction(round)) + "]");
        json("/browser/errorLog", json(BrowsersAndEvents.error(round)));
        json("/browser/errorLogs", "[" + json(BrowsersAndEvents.error(round)) + "]");

        final ExportTraceServiceRequest trace = traces.request(round);
        final JsonElement hexIds = Oap.parse(json(trace));
        OtlpTraces.base64IdsToHex(hexIds);
        otlp("/v1/traces", trace.toByteArray(), hexIds.toString());
        final var metric = metrics.otlp(round);
        otlp("/v1/metrics", metric.toByteArray(), json(metric));
        final ExportLogsServiceRequest log = log(round);
        otlp("/v1/logs", log.toByteArray(), json(log));

        TraceSegmentReportServiceGrpc.newStub(oap.channel).collectInSync(
            SegmentCollection.newBuilder().addAllSegments(agents.trace(round)).build(), oap.ignore());
        mesh(round);
        oap.send(12801, "/aws/firehose/metrics", "application/json", Oap.GSON.toJson(Map.of(
            "requestId", String.valueOf(round), "timestamp", System.currentTimeMillis(),
            "records", List.of(Map.of("data", firehose.get(round % firehose.size()))))).getBytes(StandardCharsets.UTF_8));
        return 21;
    }

    private void mesh(final int round) {
        final StreamObserver<ServiceMeshMetrics> stream =
            ServiceMeshMetricServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        final long now = System.currentTimeMillis();
        stream.onNext(ServiceMeshMetrics.newBuilder().setHttpMetrics(HTTPServiceMeshMetrics.newBuilder().addMetrics(
            HTTPServiceMeshMetric.newBuilder().setStartTime(now - 50).setEndTime(now).setLatency(50)
                .setSourceServiceName("probe-client").setSourceServiceInstance("probe-client-0")
                .setDestServiceName("probe-server").setDestServiceInstance("probe-server-0")
                .setEndpoint("/api/v1/op" + round % 5).setResponseCode(200).setStatus(true).setProtocol(Protocol.HTTP)
                .setDetectPoint(DetectPoint.server).setTlsMode("mTLS"))).build());
        stream.onNext(ServiceMeshMetrics.newBuilder().setTcpMetrics(TCPServiceMeshMetrics.newBuilder().addMetrics(
            TCPServiceMeshMetric.newBuilder().setStartTime(now - 50).setEndTime(now)
                .setSourceServiceName("probe-client").setSourceServiceInstance("probe-client-0")
                .setDestServiceName("probe-db").setDestServiceInstance("probe-db-0")
                .setDetectPoint(DetectPoint.server).setTlsMode("NONE"))).build());
        stream.onCompleted();
    }

    private static ExportLogsServiceRequest log(final int round) {
        return ExportLogsServiceRequest.newBuilder().addResourceLogs(ResourceLogs.newBuilder()
            .setResource(io.opentelemetry.proto.resource.v1.Resource.newBuilder()
                             .addAttributes(MetricSamples.attribute("service.name", "otlp-http-" + round % 4)))
            .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(LogRecord.newBuilder()
                .setTimeUnixNano(System.currentTimeMillis() * 1_000_000).setSeverityText("INFO")
                .setBody(AnyValue.newBuilder().setStringValue("handled item " + round))))).build();
    }

    private void otlp(final String path, final byte[] protobuf, final String json) throws Exception {
        // What was rejected is told with a 200, in an answer that is empty otherwise
        oap.send(12800, path, "application/x-protobuf", protobuf, String::isEmpty);
        oap.send(12800, path, "application/json", json.getBytes(StandardCharsets.UTF_8), "{}"::equals);
    }

    private void json(final String path, final String body) throws Exception {
        oap.send(12800, path, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }

    private static String json(final MessageOrBuilder message) throws InvalidProtocolBufferException {
        return JsonFormat.printer().omittingInsignificantWhitespace().print(message);
    }
}
