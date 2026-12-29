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

import io.envoyproxy.envoy.service.metrics.v3.MetricsServiceGrpc;
import io.envoyproxy.envoy.service.metrics.v3.StreamMetricsMessage;
import io.prometheus.client.Metrics;
import java.util.ArrayList;
import java.util.List;

/**
 * What the sidecars of a mesh push to the metrics service: every five seconds, as Envoy does by default, all statistics of
 * a sidecar in one message, a family each. They are of the pods {@link AccessLogs} is of.
 *
 * <p>Envoy leaves out what it never counted. A sidecar knows every service of the mesh and calls a few, so of most
 * clusters there is only the number of healthy endpoints, while a gateway calls them all. Three pods in four send what
 * upstream's guide selects, which is what the rules read, and the fourth everything.
 */
final class EnvoyMetrics implements Traffic {
    private static final int SIDECARS = AccessLogs.SERVICES * AccessLogs.PODS;
    private static final int SIDECARS_PER_ROUND = 4;
    private static final int CALLED = 12;

    private static final List<String> COUNTERS = List.of("upstream_cx_total", "upstream_rq_total");
    private static final List<String> LOADS =
        List.of("upstream_cx_active", "upstream_rq_active", "upstream_rq_pending_active");
    private static final List<String> OUTAGE_COUNTERS = List.of("lb_healthy_panic", "upstream_cx_none_healthy");
    private static final List<String> OTHER_COUNTERS = List.of(
        "membership_change", "update_attempt", "update_success", "upstream_cx_rx_bytes_total", "upstream_cx_tx_bytes_total",
        "upstream_rq_200", "upstream_rq_2xx", "upstream_rq_completed");
    private static final List<String> OTHER_HISTOGRAMS = List.of("upstream_cx_connect_ms", "upstream_rq_time");

    private final List<KeptStream<StreamMetricsMessage>> streams = new ArrayList<>();

    EnvoyMetrics(final Oap oap) {
        for (int pod = 0; pod < SIDECARS; pod++) {
            streams.add(new KeptStream<>(oap, 20, MetricsServiceGrpc.newStub(oap.channel)::streamMetrics));
        }
    }

    @Override
    public String name() {
        return "sidecar-metrics";
    }

    @Override
    public long periodMillis() {
        return 5_000L * SIDECARS_PER_ROUND / SIDECARS;
    }

    @Override
    public int send(final int round) {
        int sent = 0;
        for (int i = 0; i < SIDECARS_PER_ROUND; i++) {
            final int pod = (round * SIDECARS_PER_ROUND + i) % SIDECARS;
            final StreamMetricsMessage.Builder message = StreamMetricsMessage.newBuilder();
            new Statistics(message, pod, 1 + round * SIDECARS_PER_ROUND / SIDECARS).all();
            streams.get(pod).send(first -> (first ? message.setIdentifier(
                StreamMetricsMessage.Identifier.newBuilder().setNode(AccessLogs.node(pod))) : message).build());
            sent += message.getEnvoyMetricsCount();
        }
        return sent;
    }

    @Override
    public void finish() {
        streams.forEach(KeptStream::finish);
    }

    /**
     * The statistics of one sidecar.
     */
    private static final class Statistics {
        private final StreamMetricsMessage.Builder message;
        private final int pod;
        private final int flush;
        private final boolean everything;
        private final long now = System.currentTimeMillis();

        /**
         * @param flush how often the sidecar has sent them, which its counters grow with
         */
        private Statistics(final StreamMetricsMessage.Builder message, final int pod, final int flush) {
            this.message = message;
            this.pod = pod;
            this.flush = flush;
            // Of every service with an even number one pod, half of the gateways among them
            everything = pod % 4 == 0;
        }

        private void all() {
            final int own = pod / AccessLogs.PODS;
            for (int service = 0; service < AccessLogs.SERVICES; service++) {
                final boolean called = AccessLogs.isGateway(pod)
                    || Math.floorMod(service - own, AccessLogs.SERVICES) <= CALLED && service != own;
                outbound(8080, "", AccessLogs.service(service * AccessLogs.PODS) + ".mesh", called);
                // As a DestinationRule splits one
                if (service % 4 == 0) {
                    outbound(8080, "v1", AccessLogs.service(service * AccessLogs.PODS) + ".mesh", called);
                    outbound(8080, "v2", AccessLogs.service(service * AccessLogs.PODS) + ".mesh", false);
                }
            }
            outbound(53, "", "kube-dns.kube-system", false);
            outbound(443, "", "kubernetes.default", false);
            cluster("inbound|8080||", !AccessLogs.isGateway(pod));
            cluster("PassthroughCluster", false);
            cluster("xds-grpc", true);
            counter("cluster_manager.cluster_added", 70);
            gauge("cluster_manager.active_clusters", 70);
            counter("listener_manager.lds.update_success", 1);
            gauge("listener_manager.total_listeners_active", 40);
            server();
            if (everything) {
                for (final String listener : List.of("0.0.0.0_15001", "0.0.0.0_15006", "0.0.0.0_15021")) {
                    counter("listener." + listener + ".downstream_cx_total", 3);
                    load("listener." + listener + ".downstream_cx_active", 5);
                    histogram("listener." + listener + ".downstream_cx_length_ms");
                }
                counter("http.inbound_0.0.0.0_8080.downstream_rq_2xx", 100);
                load("http.inbound_0.0.0.0_8080.downstream_rq_active", 2);
                histogram("http.inbound_0.0.0.0_8080.downstream_rq_time");
            }
        }

        private void outbound(final int port, final String subset, final String service, final boolean called) {
            cluster("outbound|" + port + "|" + subset + "|" + service + ".svc.cluster.local", called);
        }

        private void cluster(final String cluster, final boolean called) {
            final String prefix = "cluster." + cluster + ".";
            gauge(prefix + "membership_healthy", 2);
            if (called) {
                COUNTERS.forEach(name -> counter(prefix + name, 40));
                LOADS.forEach(name -> load(prefix + name, 4));
                if ((cluster.hashCode() + pod) % 20 == 0) {
                    OUTAGE_COUNTERS.forEach(name -> counter(prefix + name, 1));
                }
            }
            if (everything) {
                gauge(prefix + "circuit_breakers.default.cx_open", 0);
                gauge(prefix + "membership_total", 2);
                load(prefix + "upstream_cx_rx_bytes_buffered", 2);
                if (called) {
                    OTHER_COUNTERS.forEach(name -> counter(prefix + name, 60));
                    OTHER_HISTOGRAMS.forEach(name -> histogram(prefix + name));
                }
            }
        }

        private void server() {
            gauge("server.concurrency", 2);
            gauge("server.live", 1);
            load("server.memory_allocated", 21_000_000);
            load("server.memory_heap_size", 34_000_000);
            load("server.memory_physical_size", 52_000_000);
            gauge("server.parent_connections", 0);
            load("server.total_connections", 18);
            gauge("server.uptime", flush * 5);
            if (pod % 20 == 0) {
                counter("server.envoy_bug_failures", 1);
            }
        }

        private void counter(final String name, final int perFlush) {
            add(name, Metrics.MetricType.COUNTER, Metrics.Metric.newBuilder().setCounter(
                Metrics.Counter.newBuilder().setValue((double) perFlush * flush)));
        }

        private void gauge(final String name, final long value) {
            add(name, Metrics.MetricType.GAUGE, Metrics.Metric.newBuilder().setGauge(
                Metrics.Gauge.newBuilder().setValue(value)));
        }

        /**
         * A gauge that goes up and down with the traffic. What is in flight is often none.
         */
        private void load(final String name, final long around) {
            gauge(name, around < 10 ? around * (flush % 3) : around + flush % 7);
        }

        /**
         * Envoy sends each in both forms.
         */
        private void histogram(final String name) {
            final Metrics.Summary.Builder summary = Metrics.Summary.newBuilder().setSampleCount(10).setSampleSum(120);
            for (final double quantile : new double[] {0, 0.25, 0.5, 0.75, 0.9, 0.95, 0.99, 0.995, 0.999, 1}) {
                summary.addQuantile(Metrics.Quantile.newBuilder().setQuantile(quantile).setValue(5 + 50 * quantile));
            }
            add(name, Metrics.MetricType.SUMMARY, Metrics.Metric.newBuilder().setSummary(summary));
            final Metrics.Histogram.Builder histogram =
                Metrics.Histogram.newBuilder().setSampleCount(10L * flush).setSampleSum(120.0 * flush);
            for (final double bound : new double[] {0.5, 1, 5, 10, 25, 50, 100, 250, 500, 1000}) {
                histogram.addBucket(Metrics.Bucket.newBuilder().setUpperBound(bound)
                                                               .setCumulativeCount((long) Math.min(10, bound / 5) * flush));
            }
            add(name, Metrics.MetricType.HISTOGRAM, Metrics.Metric.newBuilder().setHistogram(histogram));
        }

        private void add(final String name, final Metrics.MetricType type, final Metrics.Metric.Builder metric) {
            message.addEnvoyMetrics(Metrics.MetricFamily.newBuilder().setName(name).setType(type)
                                                        .addMetric(metric.setTimestampMs(now)));
        }
    }
}
