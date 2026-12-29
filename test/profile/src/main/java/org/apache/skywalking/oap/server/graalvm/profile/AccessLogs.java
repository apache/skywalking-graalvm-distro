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

import com.google.protobuf.Any;
import com.google.protobuf.Duration;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.UInt32Value;
import com.google.protobuf.Value;
import io.envoyproxy.envoy.config.core.v3.Address;
import io.envoyproxy.envoy.config.core.v3.Node;
import io.envoyproxy.envoy.config.core.v3.RequestMethod;
import io.envoyproxy.envoy.config.core.v3.SocketAddress;
import io.envoyproxy.envoy.data.accesslog.v3.AccessLogCommon;
import io.envoyproxy.envoy.data.accesslog.v3.ConnectionProperties;
import io.envoyproxy.envoy.data.accesslog.v3.HTTPAccessLogEntry;
import io.envoyproxy.envoy.data.accesslog.v3.HTTPRequestProperties;
import io.envoyproxy.envoy.data.accesslog.v3.HTTPResponseProperties;
import io.envoyproxy.envoy.data.accesslog.v3.ResponseFlags;
import io.envoyproxy.envoy.data.accesslog.v3.TCPAccessLogEntry;
import io.envoyproxy.envoy.data.accesslog.v3.TLSProperties;
import io.envoyproxy.envoy.service.accesslog.v3.AccessLogServiceGrpc;
import io.envoyproxy.envoy.service.accesslog.v3.StreamAccessLogsMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.apache.skywalking.satellite.envoy.accesslog.v3.SatelliteAccessLogServiceGrpc;

/**
 * The access logs of a mesh's sidecars, with the peer metadata Istio puts in the filter state. Every call is logged
 * twice, by the caller's sidecar and by the callee's. A few sidecars log TCP connections instead. One service in ten is an
 * ingress gateway: its callers are outside of the mesh and use HTTPS, so its logs name no downstream peer, and only its own
 * certificate.
 */
final class AccessLogs implements Traffic {
    static final int SERVICES = 40;
    static final int PODS = 2;
    private static final int BATCH = 10;
    private static final int SIDECARS_PER_ROUND = 20;

    private final SplittableRandom random = new SplittableRandom(11);
    private final List<KeptStream<StreamAccessLogsMessage>> streams = new ArrayList<>();
    private final KeptStream<StreamAccessLogsMessage> satellite;

    AccessLogs(final Oap oap) {
        for (int node = 0; node < SERVICES * PODS; node++) {
            streams.add(new KeptStream<>(oap, 100, AccessLogServiceGrpc.newStub(oap.channel)::streamAccessLogs));
        }
        satellite = new KeptStream<>(oap, 100, SatelliteAccessLogServiceGrpc.newStub(oap.channel)::streamAccessLogs);
    }

    @Override
    public String name() {
        return "envoy-logs";
    }

    @Override
    public long periodMillis() {
        return 100;
    }

    @Override
    public int send(final int round) {
        for (int i = 0; i < SIDECARS_PER_ROUND; i++) {
            final int self = (round * SIDECARS_PER_ROUND + i) % (SERVICES * PODS);
            final StreamAccessLogsMessage.Builder message = StreamAccessLogsMessage.newBuilder();
            final boolean gateway = isGateway(self);
            // Of the gateways only one pod logs TCP
            final boolean tcp = self % 10 == 9 && (!gateway || self == 9);
            // One sidecar in twenty logs through a Satellite, which has one stream for all and names the node in each message
            final boolean throughSatellite = self % 20 == 1;
            final KeptStream<StreamAccessLogsMessage> stream = throughSatellite ? satellite : streams.get(self);
            if (stream.isNew() || throughSatellite) {
                message.setIdentifier(StreamAccessLogsMessage.Identifier.newBuilder()
                    .setLogName(tcp ? "tcp_envoy_accesslog" : "http_envoy_accesslog")
                    .setNode(node(self)));
            }
            for (int entry = 0; entry < BATCH; entry++) {
                final int other = (self + 1 + random.nextInt(3) * PODS * 5 + PODS) % (SERVICES * PODS);
                final boolean client = gateway || entry % 2 == 0;
                if (tcp) {
                    message.getTcpLogsBuilder().addLogEntry(
                        TCPAccessLogEntry.newBuilder().setCommonProperties(common(self, other, client, gateway, false, 5_000_000))
                            .setConnectionProperties(ConnectionProperties.newBuilder()
                                .setReceivedBytes(random.nextInt(8192)).setSentBytes(random.nextInt(8192))));
                } else {
                    message.getHttpLogsBuilder().addLogEntry(http(self, other, client, gateway));
                }
            }
            stream.send(message.build());
        }
        return SIDECARS_PER_ROUND * BATCH;
    }

    @Override
    public void finish() {
        streams.forEach(KeptStream::finish);
        satellite.finish();
    }

    static boolean isGateway(final int pod) {
        return pod / PODS % 10 == 4;
    }

    /**
     * What the first message of a sidecar's stream names it by.
     */
    static Node node(final int pod) {
        return Node.newBuilder().setId((isGateway(pod) ? "router~" : "sidecar~") + ip(pod) + "~" + pod(pod)
                                           + ".mesh~mesh.svc.cluster.local")
                   .setCluster(service(pod) + ".mesh").setMetadata(metadata(pod)).build();
    }

    static String service(final int pod) {
        return "mesh-service-" + pod / PODS;
    }

    private static String pod(final int pod) {
        return service(pod) + "-6d5f7c-" + pod % PODS;
    }

    private static String ip(final int pod) {
        return "10.1.0." + (pod + 1);
    }

    private static Struct metadata(final int pod) {
        final Value service = MetricSamples.string(service(pod));
        return Struct.newBuilder().putFields("NAME", MetricSamples.string(pod(pod)))
            .putFields("NAMESPACE", MetricSamples.string("mesh")).putFields("CLUSTER_ID", MetricSamples.string("Kubernetes"))
            .putFields("WORKLOAD_NAME", service)
            .putFields("OWNER", MetricSamples.string("kubernetes://apis/apps/v1/namespaces/mesh/deployments/" + service(pod)))
            .putFields("LABELS", Value.newBuilder().setStructValue(Struct.newBuilder().putFields("app", service)
                .putFields("version", MetricSamples.string("v1")).putFields("service.istio.io/canonical-name", service)
                .putFields("service.istio.io/canonical-revision", MetricSamples.string("v1"))).build()).build();
    }

    private AccessLogCommon common(final int self, final int other, final boolean client, final boolean gateway,
                                   final boolean refused, final long nanos) {
        final int callee = client ? other : self;
        final long start = System.currentTimeMillis() - nanos / 1_000_000;
        final AccessLogCommon.Builder common = AccessLogCommon.newBuilder().setSampleRate(1.0)
            .setStartTime(Timestamp.newBuilder().setSeconds(start / 1000).setNanos((int) (start % 1000) * 1_000_000))
            .setTimeToLastRxByte(duration(90_000)).setTimeToFirstUpstreamTxByte(duration(700_000))
            .setTimeToLastUpstreamTxByte(duration(1_700_000)).setTimeToFirstUpstreamRxByte(duration(nanos - 600_000))
            .setTimeToLastUpstreamRxByte(duration(nanos - 400_000))
            .setTimeToFirstDownstreamTxByte(duration(nanos - 300_000)).setTimeToLastDownstreamTxByte(duration(nanos))
            .setUpstreamRemoteAddress(address(ip(callee), 8080)).setDownstreamLocalAddress(address(ip(callee), 8080))
            .setDownstreamRemoteAddress(address(ip(client ? self : other), 32768 + random.nextInt(28000)))
            .setUpstreamCluster(client ? "outbound|8080||" + service(callee) + ".mesh.svc.cluster.local" : "inbound|8080||")
            .setRouteName("default")
            .putFilterStateObjects(client ? "upstream_peer" : "downstream_peer", Any.pack(metadata(other)));
        if (refused) {
            common.setResponseFlags(ResponseFlags.newBuilder().setUpstreamConnectionFailure(true));
        }
        if (gateway) {
            common.setTlsProperties(TLSProperties.newBuilder().setTlsVersion(TLSProperties.TLSVersion.TLSv1_3)
                .setLocalCertificateProperties(TLSProperties.CertificateProperties.newBuilder()
                    .setSubject("CN=shop.example.com")));
        } else if (!client) {
            common.setTlsProperties(TLSProperties.newBuilder().setTlsVersion(TLSProperties.TLSVersion.TLSv1_3)
                .setLocalCertificateProperties(certificate(self)).setPeerCertificateProperties(certificate(other)));
        }
        return common.build();
    }

    private HTTPAccessLogEntry http(final int self, final int other, final boolean client, final boolean gateway) {
        final int percent = random.nextInt(100);
        final int code = percent == 0 ? 503 : percent == 1 ? 500 : percent < 4 ? 404 : 200;
        final long nanos = (5 + random.nextInt(random.nextInt(20) == 0 ? 2000 : 100)) * 1_000_000L;
        final int endpoint = random.nextInt(5);
        return HTTPAccessLogEntry.newBuilder().setCommonProperties(common(self, other, client, gateway, code == 503, nanos))
            .setProtocolVersion(HTTPAccessLogEntry.HTTPVersion.HTTP11)
            .setRequest(HTTPRequestProperties.newBuilder()
                .setRequestMethod(endpoint == 0 ? RequestMethod.POST : RequestMethod.GET).setScheme(gateway ? "https" : "http")
                .setAuthority(service(client ? other : self) + ".mesh:8080").setPath("/api/v1/op" + endpoint + "?id=" + percent)
                .setUserAgent("okhttp/4.12.0").setRequestId(Long.toHexString(random.nextLong()))
                .setRequestHeadersBytes(620).setRequestBodyBytes(endpoint * 100))
            .setResponse(HTTPResponseProperties.newBuilder().setResponseCode(UInt32Value.of(code))
                .setResponseHeadersBytes(180).setResponseBodyBytes(random.nextInt(8192))
                .setResponseCodeDetails(code == 503 ? "upstream_reset_before_response_started" : "via_upstream")).build();
    }

    private static Duration duration(final long nanos) {
        final long positive = Math.max(1000, nanos);
        return Duration.newBuilder().setSeconds(positive / 1_000_000_000).setNanos((int) (positive % 1_000_000_000)).build();
    }

    private static Address address(final String ip, final int port) {
        return Address.newBuilder().setSocketAddress(SocketAddress.newBuilder().setAddress(ip).setPortValue(port)).build();
    }

    private static TLSProperties.CertificateProperties certificate(final int pod) {
        return TLSProperties.CertificateProperties.newBuilder().addSubjectAltName(
            TLSProperties.CertificateProperties.SubjectAltName.newBuilder().setUri(
                "spiffe://cluster.local/ns/mesh/sa/" + service(pod))).build();
    }
}
