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

import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The load of one scenario: the kinds of traffic it selects, data first, then queries while the data keeps coming. It
 * prints what was sent and what failed, and exits with 1 when a kind never ran, or half of its rounds or calls did not
 * succeed, or none of its queries answered: its part of the profile would be missing.
 *
 * <p>Environment: {@code TRAFFIC} (names separated by spaces, {@code name*2} for twice the rate and {@code name*0.1} for a
 * tenth), {@code RATE} (of all data, on top of these), {@code OAP_HOST}, {@code DURATION} and {@code QUERIES_AFTER} in
 * seconds, {@code SKYWALKING} (the submodule), {@code RULES} (the rule files of the image), {@code CASES}, {@code KAFKA}
 * (the broker of the Kafka traffic) and {@code ALL_ANSWER} ({@code true} to exit with 1 when a single query never answered
 * too).
 */
public final class ProfileTraffic {
    /**
     * What the OAP counts when it gets more than it can take. The ways it goes then would be the hot ones of the profile.
     * Neither spans that were not sampled nor data it could not read: some of the traffic is malformed on purpose.
     */
    private static final Pattern LOST = Pattern.compile(
        "^(metrics_aggregator_abandon|persistence_timer_bulk_error_count|remote_(?:in|out)_error_count"
            + "|watermark_circuit_breaker_break_count|spans_dropped_count(?=\\{.*reason=\"(?!sampled)))"
            + "(?:_total)?(?:\\{.*})? (\\S+)$", Pattern.MULTILINE);

    /**
     * Makes one kind of traffic for the OAP that counts its calls.
     */
    private interface Kind {
        Traffic of(Oap oap) throws Exception;
    }

    private static final class Counter {
        private final Traffic traffic;
        private final Oap oap;
        private final long periodNanos;
        private final LongAdder sent = new LongAdder();
        private final LongAdder rounds = new LongAdder();
        private volatile long planned;
        private final LongAdder failed = new LongAdder();
        private final LongAdder millis = new LongAdder();
        private volatile String error = "";

        private Counter(final Traffic traffic, final Oap oap, final double rate) {
            this.traffic = traffic;
            this.oap = oap;
            final double period = TimeUnit.MILLISECONDS.toNanos(traffic.periodMillis()) / rate;
            // So that no rate is one that sends nothing, or without a pause, nor one that is not a number
            if (!(period >= 1 && period <= TimeUnit.DAYS.toNanos(1))) {
                throw new IllegalArgumentException("cannot send " + traffic.name() + " at " + rate + " times its rate");
            }
            periodNanos = (long) period;
        }

        private boolean failed() {
            final long calls = oap.calls.sum();
            return rounds.sum() == 0 || failed.sum() * 2 >= rounds.sum() || calls > 0 && oap.succeeded.sum() * 2 <= calls
                || traffic instanceof Queries && ((Queries) traffic).answers().none();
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

    private Map<String, Kind> data() {
        final Map<String, Kind> data = new TreeMap<>();
        data.put("agents", NativeAgents::new);
        data.put("agent-polls", AgentPolls::new);
        data.put("agent-reporters", to -> new AgentReporters(
            to, traces("", OtlpTraces.Form.ANALYZED, to), metrics("", "otel-rules", to), skywalking));
        data.put("kafka-agents", to -> new KafkaAgents(
            env("KAFKA", "kafka:9092"), to, traces("", OtlpTraces.Form.ZIPKIN, to)));
        data.put("ebpf-agents", EbpfAgents::new);
        data.put("profiling-tasks", ProfilingTasks::new);
        data.put("browsers", BrowsersAndEvents::new);
        data.put("envoy-logs", AccessLogs::new);
        data.put("sidecar-metrics", EnvoyMetrics::new);
        data.put("kubernetes-logs", KubernetesAccessLogs::new);
        data.put("logs", to -> new LogSamples(to, skywalking, rules, cases));
        Map.of("analyzed-traces", OtlpTraces.Form.ANALYZED, "stored-traces", OtlpTraces.Form.STORED,
               "zipkin-traces", OtlpTraces.Form.ZIPKIN)
           .forEach((name, form) -> data.put(name, to -> traces(name, form, to)));
        Map.of("otlp-metrics", "otel-rules", "agent-meters", "meter-analyzer-config", "envoy-metrics", "envoy-metrics-rules",
               "telegraf-metrics", "telegraf-rules", "zabbix-metrics", "zabbix-rules")
           .forEach((name, catalog) -> data.put(name, to -> metrics(name, catalog, to)));
        ServiceLoader.load(Traffic.class).forEach(traffic -> data.put(traffic.name(), to -> traffic));
        return data;
    }

    private Map<String, Kind> queries() throws Exception {
        final Map<String, Kind> queries = new TreeMap<>();
        queries.put("graphql", to -> new GraphqlQueries(to, names));
        for (final Path file : Samples.files(cases.resolve("queries"), ".yaml")) {
            queries.put(file.getFileName().toString().replace(".yaml", ""), to -> new HttpQueries(to, names, file));
        }
        return queries;
    }

    private OtlpTraces traces(final String name, final OtlpTraces.Form form, final Oap to) throws Exception {
        return new OtlpTraces(name, form, to, skywalking, cases);
    }

    private MetricSamples metrics(final String name, final String catalog, final Oap to) throws Exception {
        return new MetricSamples(name, catalog, to, skywalking, rules, cases);
    }

    private boolean run() throws Exception {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(Long.parseLong(env("DURATION", "300")));
        final Map<String, Kind> data = data();
        final Map<String, Kind> queries = queries();
        final List<Counter> senders = new ArrayList<>();
        final List<Counter> askers = new ArrayList<>();
        for (final String selected : env("TRAFFIC", "").trim().split("\\s+")) {
            final String[] nameAndRate = selected.split("\\*", 2);
            final Kind traffic = data.getOrDefault(nameAndRate[0], queries.get(nameAndRate[0]));
            if (traffic == null) {
                System.err.println("TRAFFIC names \"" + nameAndRate[0] + "\", there are " + data.keySet() + " and the queries "
                                       + queries.keySet());
                return false;
            }
            final Oap counted = oap.counted();
            final Traffic one = traffic.of(counted);
            one.connect(counted);
            final double rate = nameAndRate.length > 1 ? Double.parseDouble(nameAndRate[1]) : 1;
            if (data.containsKey(nameAndRate[0])) {
                senders.add(new Counter(one, counted, rate * Double.parseDouble(env("RATE", "1"))));
            } else {
                askers.add(new Counter(one, counted, rate));
            }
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
            askers.add(0, new Counter(names, oap, 1));
        }
        for (final Counter asker : askers) {
            threads.add(start(asker, end));
        }
        for (final Thread thread : threads) {
            // Reads the OAP's own metrics as often as a Prometheus does
            while (!thread.join(Duration.ofSeconds(15))) {
                lost();
            }
        }
        // The last calls are still on their way
        oap.channel.shutdown().awaitTermination(10, TimeUnit.SECONDS);
        senders.addAll(askers);
        final boolean complete = report(senders);
        System.out.printf("%s%n", lost());
        return complete;
    }

    private String lost() {
        final Map<String, Double> lost = new TreeMap<>();
        try {
            final HttpResponse<String> metrics = oap.get(1234, "/metrics", Map.of());
            // The label that all of the OAP's own metrics have. A count that is zero may be missing
            if (metrics.statusCode() != 200 || !metrics.body().contains("sw_backend_instance=")) {
                return "the OAP does not tell what it lost: port 1234 answers HTTP " + metrics.statusCode() + " "
                    + Oap.cut(metrics.body());
            }
            final Matcher counts = LOST.matcher(metrics.body());
            while (counts.find()) {
                lost.merge(counts.group(1), Double.parseDouble(counts.group(2)), Double::sum);
            }
        } catch (Exception e) {
            return "the OAP does not tell what it lost: no telemetry on port 1234, " + e;
        }
        lost.values().removeIf(count -> count == 0);
        return lost.isEmpty() ? "the OAP lost nothing"
            : "the OAP lost data, the load is too high for it: " + lost.entrySet().stream().map(
                one -> String.format("%s %.0f", one.getKey(), one.getValue())).collect(Collectors.joining(", "));
    }

    /**
     * Prints what became of every kind.
     *
     * @return whether the profile has all of them
     */
    private static boolean report(final List<Counter> counters) {
        final List<String> failed = new ArrayList<>();
        System.out.printf("%-24s %10s %8s %8s %9s %8s %10s %8s  %s%n", "traffic", "sent", "rounds", "planned", "ms/round",
                          "failed", "calls", "failed", "last error");
        for (final Counter counter : counters) {
            final long calls = counter.oap.calls.sum();
            System.out.printf("%-24s %10d %8d %8d %9d %8d %10d %8d  %s%n", counter.traffic.name(), counter.sent.sum(),
                              counter.rounds.sum(), counter.planned, counter.millis.sum() / Math.max(1, counter.rounds.sum()),
                              counter.failed.sum(), calls, calls - counter.oap.succeeded.sum(),
                              counter.error.isEmpty() ? counter.oap.error : counter.error);
            if (counter.failed()) {
                failed.add(counter.traffic.name());
            }
        }
        final boolean allAnswer = Boolean.parseBoolean(env("ALL_ANSWER", "false"));
        for (final Counter counter : counters) {
            if (counter.traffic instanceof Queries
                && ((Queries) counter.traffic).answers().report(counter.traffic.name()) && allAnswer) {
                failed.add("a query of " + counter.traffic.name());
            }
        }
        if (!failed.isEmpty()) {
            System.out.printf("failed: %s%n", String.join(", ", failed));
        }
        return failed.isEmpty();
    }

    private static String env(final String name, final String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static Thread start(final Counter counter, final long end) throws Exception {
        final Thread thread = new Thread(() -> run(counter, end), counter.traffic.name());
        thread.start();
        return thread;
    }

    private static void run(final Counter counter, final long end) {
        counter.planned = 1 + Math.max(0, end - System.nanoTime()) / counter.periodNanos;
        for (int round = 0; ; round++) {
            final long started = System.nanoTime();
            if (started > end) {
                break;
            }
            counter.rounds.increment();
            try {
                counter.sent.add(counter.traffic.send(round));
            } catch (Throwable e) {
                // An Error too, such as a class that a jar of a scenario lacks: the thread would end without a word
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
        try {
            counter.traffic.finish();
        } catch (Throwable e) {
            counter.failed.increment();
            counter.error = String.valueOf(e);
        }
    }
}
