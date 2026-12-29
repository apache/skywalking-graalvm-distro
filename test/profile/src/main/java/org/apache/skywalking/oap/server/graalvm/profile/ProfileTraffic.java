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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * The load a native profile is recorded with: every kind of data the OAP analyzes, at a medium rate, then queries over
 * all its APIs while the data keeps coming. It prints what was sent and what failed, and exits with 1 when a kind mostly
 * failed, as its part of the profile would be missing.
 *
 * <p>Environment: {@code OAP_HOST}, {@code DURATION} and {@code QUERIES_AFTER} in seconds, {@code SKYWALKING} (the
 * submodule) and {@code CASES} (the directory with this module's own cases).
 */
public final class ProfileTraffic {
    private static final class Counter {
        private final Traffic traffic;
        private final LongAdder sent = new LongAdder();
        private final LongAdder rounds = new LongAdder();
        private final LongAdder failed = new LongAdder();
        private volatile String error = "";

        private Counter(final Traffic traffic) {
            this.traffic = traffic;
        }
    }

    private ProfileTraffic() {
    }

    public static void main(final String[] args) throws Exception {
        final Oap oap = new Oap(env("OAP_HOST", "localhost"));
        final long seconds = Long.parseLong(env("DURATION", "300"));
        final long queriesAfter = Long.parseLong(env("QUERIES_AFTER", "75"));
        final Path skywalking = Path.of(env("SKYWALKING", "skywalking"));
        // The rule files the image was compiled with, as it carries them
        final Path rules = Path.of(env("RULES", "build-tools/precompiler/target/rule-overlay/compiled-rules"));
        final Path cases = Path.of(env("CASES", "test/profile/cases"));

        final Names names = new Names(oap);
        final GraphqlQueries graphql = new GraphqlQueries(oap, names);
        final HttpQueries http = new HttpQueries(oap, names, cases);
        final List<Traffic> data = List.of(
            new NativeAgents(oap), new AccessLogs(oap), new KubernetesAccessLogs(oap),
            new OtlpTraces(oap, skywalking, cases),
            new LogSamples(oap, skywalking, rules, cases), new MetricSamples(oap, skywalking, rules, cases),
            new BrowsersAndEvents(oap));

        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        final List<Counter> counters = new ArrayList<>();
        final List<Thread> threads = new ArrayList<>();
        data.forEach(traffic -> threads.add(start(traffic, counters, end)));
        TimeUnit.SECONDS.sleep(queriesAfter);
        names.refresh();
        if (names.isEmpty()) {
            System.err.println("The OAP lists no service after " + queriesAfter + " s of data");
            System.exit(1);
        }
        final Traffic refresh = new Traffic() {
            @Override
            public String name() {
                return "names";
            }

            @Override
            public long periodMillis() {
                return 60_000;
            }

            @Override
            public int send(final int round) throws Exception {
                names.refresh();
                return 1;
            }
        };
        List.of(refresh, graphql, http).forEach(traffic -> threads.add(start(traffic, counters, end)));
        for (final Thread thread : threads) {
            thread.join();
        }

        boolean mostlyFailed = false;
        System.out.printf("%-24s %10s %8s %8s  %s%n", "traffic", "sent", "rounds", "failed", "last error");
        for (final Counter counter : counters) {
            System.out.printf("%-24s %10d %8d %8d  %s%n", counter.traffic.name(), counter.sent.sum(), counter.rounds.sum(),
                              counter.failed.sum(), counter.error);
            mostlyFailed |= counter.failed.sum() * 2 > counter.rounds.sum();
        }
        System.out.printf("gRPC calls that failed: %d%n", oap.grpcErrors.sum());
        report("GraphQL queries", graphql.failures());
        report("HTTP queries", http.failures());
        System.exit(mostlyFailed ? 1 : 0);
    }

    private static String env(final String name, final String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static void report(final String kind, final Map<String, String> failures) {
        System.out.printf("%s answered: %d of %d%n", kind,
                          failures.values().stream().filter(String::isEmpty).count(), failures.size());
        failures.forEach((query, error) -> {
            if (!error.isEmpty()) {
                System.out.printf("  never answered: %s -> %s%n", query, error);
            }
        });
    }

    private static Thread start(final Traffic traffic, final List<Counter> counters, final long end) {
        final Counter counter = new Counter(traffic);
        counters.add(counter);
        final Thread thread = new Thread(() -> run(counter, end), traffic.name());
        thread.start();
        return thread;
    }

    private static void run(final Counter counter, final long end) {
        final long period = TimeUnit.MILLISECONDS.toNanos(counter.traffic.periodMillis());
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
            // A round that took longer than the period is not made up for: the rate stays a medium one
            final long rest = Math.min(started + period, end) - System.nanoTime();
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
