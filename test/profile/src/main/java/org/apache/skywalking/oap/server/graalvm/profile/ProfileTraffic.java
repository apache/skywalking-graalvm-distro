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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * The load of one scenario: the kinds of traffic it selects, data first, then queries while the data keeps coming. It
 * prints what was sent and what failed, and exits with 1 when a kind mostly failed, as its part of the profile would be
 * missing.
 *
 * <p>Environment: {@code TRAFFIC} (names separated by spaces, {@code name*2} for twice the rate and {@code name*0.1} for a
 * tenth), {@code OAP_HOST}, {@code DURATION} and {@code QUERIES_AFTER} in seconds, {@code SKYWALKING} (the submodule),
 * {@code RULES} (the rule files of the image), {@code CASES} and {@code KAFKA} (the broker of the Kafka traffic).
 */
public final class ProfileTraffic {
    private static final class Counter {
        private final Traffic traffic;
        private final long periodNanos;
        private final LongAdder sent = new LongAdder();
        private final LongAdder rounds = new LongAdder();
        private final LongAdder failed = new LongAdder();
        private final LongAdder millis = new LongAdder();
        private volatile String error = "";

        private Counter(final Traffic traffic, final double rate) {
            this.traffic = traffic;
            periodNanos = (long) (TimeUnit.MILLISECONDS.toNanos(traffic.periodMillis()) / rate);
        }
    }

    private final Oap oap = new Oap(env("OAP_HOST", "localhost"));
    private final Path skywalking = Path.of(env("SKYWALKING", "skywalking"));
    // The rule files the image was compiled with, as it carries them
    private final Path rules = Path.of(env("RULES", "build-tools/precompiler/target/rule-overlay/compiled-rules"));
    private final Path cases = Path.of(env("CASES", "test/profile/cases"));
    private final Names names = new Names(oap);

    private ProfileTraffic() {
    }

    public static void main(final String[] args) throws Exception {
        System.exit(new ProfileTraffic().run() ? 0 : 1);
    }

    private Map<String, Callable<Traffic>> data() {
        final Map<String, Callable<Traffic>> data = new TreeMap<>();
        data.put("agents", () -> new NativeAgents(oap));
        data.put("agent-polls", () -> new AgentPolls(oap));
        data.put("agent-reporters", () -> new AgentReporters(
            oap, traces("", OtlpTraces.Form.ANALYZED), metrics("", "otel-rules"), skywalking));
        data.put("kafka-agents", () -> new KafkaAgents(env("KAFKA", "kafka:9092"), oap, traces("", OtlpTraces.Form.ZIPKIN)));
        data.put("ebpf-agents", () -> new EbpfAgents(oap));
        data.put("browsers", () -> new BrowsersAndEvents(oap));
        data.put("envoy-logs", () -> new AccessLogs(oap));
        data.put("kubernetes-logs", () -> new KubernetesAccessLogs(oap));
        data.put("logs", () -> new LogSamples(oap, skywalking, rules, cases));
        data.put("analyzed-traces", () -> traces("analyzed-traces", OtlpTraces.Form.ANALYZED));
        data.put("stored-traces", () -> traces("stored-traces", OtlpTraces.Form.STORED));
        data.put("zipkin-traces", () -> traces("zipkin-traces", OtlpTraces.Form.ZIPKIN));
        Map.of("otlp-metrics", "otel-rules", "agent-meters", "meter-analyzer-config", "envoy-metrics", "envoy-metrics-rules",
               "telegraf-metrics", "telegraf-rules", "zabbix-metrics", "zabbix-rules")
           .forEach((name, catalog) -> data.put(name, () -> metrics(name, catalog)));
        ServiceLoader.load(Traffic.class).forEach(traffic -> data.put(traffic.name(), () -> traffic));
        return data;
    }

    private Map<String, Callable<Traffic>> queries() throws Exception {
        final Map<String, Callable<Traffic>> queries = new TreeMap<>();
        queries.put("graphql", () -> new GraphqlQueries(oap, names));
        for (final Path file : Samples.files(cases.resolve("queries"), ".yaml")) {
            queries.put(file.getFileName().toString().replace(".yaml", ""), () -> new HttpQueries(oap, names, file));
        }
        return queries;
    }

    private OtlpTraces traces(final String name, final OtlpTraces.Form form) throws Exception {
        return new OtlpTraces(name, form, oap, skywalking, cases);
    }

    private MetricSamples metrics(final String name, final String catalog) throws Exception {
        return new MetricSamples(name, catalog, oap, skywalking, rules, cases);
    }

    private boolean run() throws Exception {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(Long.parseLong(env("DURATION", "300")));
        final Map<String, Callable<Traffic>> data = data();
        final Map<String, Callable<Traffic>> queries = queries();
        final List<Counter> senders = new ArrayList<>();
        final List<Counter> askers = new ArrayList<>();
        for (final String selected : env("TRAFFIC", "").trim().split("\\s+")) {
            final String[] nameAndRate = selected.split("\\*", 2);
            final Callable<Traffic> traffic = data.getOrDefault(nameAndRate[0], queries.get(nameAndRate[0]));
            if (traffic == null) {
                System.err.println("TRAFFIC names \"" + nameAndRate[0] + "\", there are " + data.keySet() + " and the queries "
                                       + queries.keySet());
                return false;
            }
            final Traffic one = traffic.call();
            one.connect(oap);
            (data.containsKey(nameAndRate[0]) ? senders : askers)
                .add(new Counter(one, nameAndRate.length > 1 ? Double.parseDouble(nameAndRate[1]) : 1));
        }

        final List<Thread> threads = new ArrayList<>();
        for (final Counter sender : senders) {
            threads.add(start(sender, end));
        }
        if (!askers.isEmpty()) {
            // Metrics are stored by the minute
            TimeUnit.SECONDS.sleep(Long.parseLong(env("QUERIES_AFTER", "75")));
            names.refresh();
            if (names.isEmpty()) {
                System.err.println("The OAP lists no service to ask for");
                return false;
            }
            askers.add(0, new Counter(names, 1));
        }
        for (final Counter asker : askers) {
            threads.add(start(asker, end));
        }
        for (final Thread thread : threads) {
            thread.join();
        }

        boolean mostlyFailed = false;
        System.out.printf("%-24s %10s %8s %9s %8s  %s%n", "traffic", "sent", "rounds", "ms/round", "failed", "last error");
        senders.addAll(askers);
        for (final Counter counter : senders) {
            System.out.printf("%-24s %10d %8d %9d %8d  %s%n", counter.traffic.name(), counter.sent.sum(),
                              counter.rounds.sum(), counter.millis.sum() / Math.max(1, counter.rounds.sum()),
                              counter.failed.sum(), counter.error);
            mostlyFailed |= counter.failed.sum() * 2 > counter.rounds.sum();
        }
        System.out.printf("gRPC calls that failed: %d%n", oap.grpcErrors.sum());
        for (final Counter asker : askers) {
            if (asker.traffic instanceof Queries) {
                report(asker.traffic.name(), ((Queries) asker.traffic).failures());
            }
        }
        return !mostlyFailed;
    }

    private static String env(final String name, final String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static void report(final String kind, final Map<String, String> failures) {
        System.out.printf("%s: %d of %d queries answered%n", kind,
                          failures.values().stream().filter(String::isEmpty).count(), failures.size());
        failures.forEach((query, error) -> {
            if (!error.isEmpty()) {
                System.out.printf("  never answered: %s -> %s%n", query, error);
            }
        });
    }

    private static Thread start(final Counter counter, final long end) throws Exception {
        final Thread thread = new Thread(() -> run(counter, end), counter.traffic.name());
        thread.start();
        return thread;
    }

    private static void run(final Counter counter, final long end) {
        for (int round = 0; ; round++) {
            final long started = System.nanoTime();
            if (started > end) {
                return;
            }
            counter.rounds.increment();
            try {
                counter.sent.add(counter.traffic.send(round));
            } catch (Exception e) {
                counter.failed.increment();
                counter.error = String.valueOf(e).lines().findFirst().orElse("");
            }
            counter.millis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            // A round that took longer than the period is not made up for: the rate stays a medium one
            final long rest = Math.min(started + counter.periodNanos, end) - System.nanoTime();
            if (rest > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(rest);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }
}
