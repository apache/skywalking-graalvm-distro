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
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.apache.skywalking.apm.network.common.v3.CPU;
import org.apache.skywalking.apm.network.common.v3.KeyStringValuePair;
import org.apache.skywalking.apm.network.language.agent.v3.CLRMetric;
import org.apache.skywalking.apm.network.language.agent.v3.CLRMetricCollection;
import org.apache.skywalking.apm.network.language.agent.v3.CLRMetricReportServiceGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.Class;
import org.apache.skywalking.apm.network.language.agent.v3.ClrGC;
import org.apache.skywalking.apm.network.language.agent.v3.ClrThread;
import org.apache.skywalking.apm.network.language.agent.v3.GC;
import org.apache.skywalking.apm.network.language.agent.v3.GCPhase;
import org.apache.skywalking.apm.network.language.agent.v3.JVMMetric;
import org.apache.skywalking.apm.network.language.agent.v3.JVMMetricCollection;
import org.apache.skywalking.apm.network.language.agent.v3.JVMMetricReportServiceGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.Memory;
import org.apache.skywalking.apm.network.language.agent.v3.MemoryPool;
import org.apache.skywalking.apm.network.language.agent.v3.PoolType;
import org.apache.skywalking.apm.network.language.agent.v3.RefType;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentReference;
import org.apache.skywalking.apm.network.language.agent.v3.SpanLayer;
import org.apache.skywalking.apm.network.language.agent.v3.SpanObject;
import org.apache.skywalking.apm.network.language.agent.v3.SpanType;
import org.apache.skywalking.apm.network.language.agent.v3.Thread;
import org.apache.skywalking.apm.network.language.agent.v3.TraceSegmentReportServiceGrpc;
import org.apache.skywalking.apm.network.logging.v3.LogData;
import org.apache.skywalking.apm.network.logging.v3.LogDataBody;
import org.apache.skywalking.apm.network.logging.v3.LogReportServiceGrpc;
import org.apache.skywalking.apm.network.logging.v3.LogTags;
import org.apache.skywalking.apm.network.logging.v3.TextLog;
import org.apache.skywalking.apm.network.logging.v3.TraceContext;
import org.apache.skywalking.apm.network.management.v3.InstancePingPkg;
import org.apache.skywalking.apm.network.management.v3.InstanceProperties;
import org.apache.skywalking.apm.network.management.v3.ManagementServiceGrpc;
import org.apache.skywalking.oap.trace.analysis.checker.CheckerSegments;

/**
 * What SkyWalking agents send: the main flow is a trace of two linked segments (an HTTP entry, MySQL, Redis and an HTTP
 * exit; then an HTTP entry and MySQL) with a log each, and the JVM metrics and heartbeats of every instance. Upstream's
 * checker segments, one per rule branch, come with it at a few percent of its rate: enough to be in the profile, too
 * few to bend the weights of the branches real traffic takes.
 */
final class NativeAgents implements Traffic {
    static final int SERVICES = 20;
    static final int INSTANCES = 2;
    private static final int TRACES = 25;
    static final String[] RESOURCES = {"carts", "orders", "users", "items", "prices", "stocks", "search", "pay"};

    private final Oap oap;
    private final SplittableRandom random;
    private final List<SegmentObject> branches = CheckerSegments.all();

    NativeAgents(final Oap oap) {
        this(oap, 7);
    }

    /**
     * The seed is for each user its own: with the same one, two would send the same trace ids.
     */
    NativeAgents(final Oap oap, final long seed) {
        this.oap = oap;
        random = new SplittableRandom(seed);
    }

    @Override
    public String name() {
        return "agents";
    }

    @Override
    public long periodMillis() {
        return 100;
    }

    @Override
    public int send(final int round) {
        final StreamObserver<SegmentObject> segments =
            TraceSegmentReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        final StreamObserver<LogData> logs = LogReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        for (int i = 0; i < TRACES; i++) {
            for (final SegmentObject segment : trace(round * TRACES + i)) {
                segments.onNext(segment);
                logs.onNext(log(segment));
            }
        }
        segments.onNext(branch(branches.get(round % branches.size()), round));
        segments.onCompleted();
        logs.onCompleted();
        if (round % 10 == 0) {
            instances(round / 10);
        }
        return TRACES * 2 + 1;
    }

    static String service(final int instance) {
        return "agent::shop-" + instance / INSTANCES;
    }

    static String instance(final int instance) {
        return "shop-" + instance / INSTANCES + "-" + instance % INSTANCES + "@10.0.0." + (instance + 1);
    }

    static KeyStringValuePair tag(final String key, final String value) {
        return KeyStringValuePair.newBuilder().setKey(key).setValue(value).build();
    }

    static String endpoint(final int resource) {
        return "GET:/api/v1/" + RESOURCES[resource] + "/{id}";
    }

    List<SegmentObject> trace(final int sequence) {
        return trace(sequence, 20 + random.nextInt(80), random.nextInt(RESOURCES.length));
    }

    /**
     * A request that is just over.
     *
     * @param least   how long it takes, or longer when a call in it does
     * @param entered which of the endpoints it calls
     */
    List<SegmentObject> trace(final int sequence, final int least, final int entered) {
        final int all = SERVICES * INSTANCES;
        final int caller = sequence % all;
        final int callee = (caller * 7 + 3 + random.nextInt(3)) % all;
        final String traceId = Long.toHexString(random.nextLong()) + ".1." + sequence;
        final String peer = "10.0.0." + (callee + 1) + ":8080";
        final boolean error = random.nextInt(50) == 0;
        final int called = random.nextInt(RESOURCES.length);
        final boolean cacheWrite = random.nextInt(4) == 0;
        final int cached = 1 + random.nextInt(random.nextInt(50) == 0 ? 200 : 4);
        final int[] queried = {query(), query()};
        final int millis = Math.max(least, 30 + Math.max(cached, Math.max(queried[0], queried[1])));
        final long start = System.currentTimeMillis() - millis;

        final SegmentObject first = segment(traceId, ".a", caller)
            .addSpans(span(3, 0, start + 12, millis - 14, "/api/v1/" + RESOURCES[called] + "/{id}", SpanType.Exit,
                           SpanLayer.Http, 2)
                          .setPeer(peer).setIsError(error)
                          .addTags(tag("url", "http://" + peer + "/api/v1/" + RESOURCES[called] + "/17"))
                          .addTags(tag("http.method", "GET")))
            .addSpans(span(2, 0, start + 6, cached, cacheWrite ? "Redis/SET" : "Redis/GET", SpanType.Exit, SpanLayer.Cache, 57)
                          .setPeer("redis-" + caller % 5 + ".cache:6379")
                          .addTags(tag("cache.type", "Redis")).addTags(tag("cache.op", cacheWrite ? "write" : "read"))
                          .addTags(tag("cache.cmd", cacheWrite ? "SET" : "GET"))
                          .addTags(tag("cache.key", "session:" + random.nextInt(1 << 20))))
            .addSpans(sql(start + 2, queried[0]))
            .addSpans(entry(start, millis, entered, error)).build();
        final SegmentObject second = segment(traceId, ".b", callee)
            .addSpans(sql(start + 18, queried[1]))
            .addSpans(entry(start + 14, millis - 18, called, error).addRefs(
                SegmentReference.newBuilder().setRefType(RefType.CrossProcess).setTraceId(traceId)
                                .setParentTraceSegmentId(first.getTraceSegmentId()).setParentSpanId(3)
                                .setParentService(service(caller)).setParentServiceInstance(instance(caller))
                                .setParentEndpoint(endpoint(entered)).setNetworkAddressUsedAtPeer(peer))).build();
        return List.of(first, second);
    }

    private static SegmentObject.Builder segment(final String traceId, final String suffix, final int instance) {
        return SegmentObject.newBuilder().setTraceId(traceId).setTraceSegmentId(traceId + suffix)
                            .setService(service(instance)).setServiceInstance(instance(instance));
    }

    private static SpanObject.Builder span(final int id, final int parent, final long start, final int millis,
                                           final String operation, final SpanType type, final SpanLayer layer,
                                           final int component) {
        return SpanObject.newBuilder().setSpanId(id).setParentSpanId(parent).setStartTime(start)
                         .setEndTime(start + Math.max(1, millis)).setOperationName(operation).setSpanType(type)
                         .setSpanLayer(layer).setComponentId(component);
    }

    private static SpanObject.Builder entry(final long start, final int millis, final int resource, final boolean error) {
        return span(0, -1, start, millis, endpoint(resource), SpanType.Entry, SpanLayer.Http, 14)
            .addTags(tag("url", "http://shop.example.com/api/v1/" + RESOURCES[resource] + "/9"))
            .addTags(tag("http.method", "GET")).addTags(tag("http.status_code", error ? "500" : "200")).setIsError(error);
    }

    private int query() {
        // Every 50th statement is past the slow threshold
        return random.nextInt(50) == 0 ? 300 + random.nextInt(300) : 1 + random.nextInt(6);
    }

    private SpanObject.Builder sql(final long start, final int millis) {
        return span(1, 0, start, millis, "Mysql/JDBI/PreparedStatement/executeQuery", SpanType.Exit, SpanLayer.Database, 33)
            .setPeer("mysql-" + random.nextInt(5) + ".db:3306").addTags(tag("db.type", "Mysql"))
            .addTags(tag("db.instance", "shop"))
            .addTags(tag("db.statement", "SELECT id, name FROM t_" + random.nextInt(50) + " WHERE id = ?"));
    }

    LogData log(final SegmentObject segment) {
        return LogData.newBuilder().setTimestamp(System.currentTimeMillis()).setService(segment.getService())
            .setServiceInstance(segment.getServiceInstance())
            .setEndpoint(segment.getSpans(segment.getSpansCount() - 1).getOperationName())
            .setTraceContext(TraceContext.newBuilder().setTraceId(segment.getTraceId())
                                         .setTraceSegmentId(segment.getTraceSegmentId()))
            .setTags(LogTags.newBuilder().addData(tag("level", random.nextInt(20) == 0 ? "ERROR" : "INFO"))
                            .addData(tag("logger", "com.example.api.ItemController")))
            .setBody(LogDataBody.newBuilder().setType("TEXT").setText(TextLog.newBuilder().setText(
                "handled item " + random.nextInt(1 << 20) + " in " + random.nextInt(80) + " ms"))).build();
    }

    /**
     * The fixture as if it happened now, under ids of its own. Two of them have an empty trace id or address of a caller,
     * which no agent sends and no rule asks for: BanyanDB fails every list of traces with such an id in it, and
     * Elasticsearch a batch with an alias of no address.
     */
    private static SegmentObject branch(final SegmentObject fixture, final int round) {
        final long shift = System.currentTimeMillis() - 1000 - CheckerSegments.START;
        final String suffix = "." + round;
        final SegmentObject.Builder segment = fixture.toBuilder();
        segment.setTraceId(segment.getTraceId() + suffix).setTraceSegmentId(segment.getTraceSegmentId() + suffix);
        for (final SpanObject.Builder span : segment.getSpansBuilderList()) {
            span.setStartTime(span.getStartTime() + shift).setEndTime(span.getEndTime() + shift);
            for (final SegmentReference.Builder ref : span.getRefsBuilderList()) {
                if (ref.getRefType() == RefType.CrossProcess && span.getSpanLayer() != SpanLayer.MQ
                    && ref.getNetworkAddressUsedAtPeer().isEmpty()) {
                    ref.setNetworkAddressUsedAtPeer("10.1.0.1:8080");
                }
            }
        }
        return segment.build();
    }

    private void instances(final int second) {
        for (int i = 0; i < SERVICES * INSTANCES; i++) {
            JVMMetricReportServiceGrpc.newStub(oap.channel).collect(jvm(i), oap.ignore());
            // Half of them report as .NET processes do
            if (i % 2 == 0) {
                CLRMetricReportServiceGrpc.newStub(oap.channel).collect(clr(i), oap.ignore());
            }
            if (second % 60 == 0) {
                ManagementServiceGrpc.newStub(oap.channel).reportInstanceProperties(properties(i), oap.ignore());
            } else if (second % 10 == 0) {
                ManagementServiceGrpc.newStub(oap.channel).keepAlive(ping(i), oap.ignore());
            }
        }
    }

    JVMMetricCollection jvm(final int instance) {
        final long used = 200_000_000L + random.nextInt(800_000_000);
        // One service in four runs on ZGC, which has one pool and no generations
        final boolean zgc = instance / INSTANCES % 4 == 3;
        final Map<PoolType, Long> pools = new EnumMap<>(Map.of(
            PoolType.METASPACE_USAGE, 90_000_000L, PoolType.COMPRESSED_CLASS_SPACE_USAGE, 11_000_000L,
            PoolType.CODEHEAP_NON_NMETHODS_USAGE, 1_500_000L, PoolType.CODEHEAP_PROFILED_NMETHODS_USAGE, 25_000_000L,
            PoolType.CODEHEAP_NON_PROFILED_NMETHODS_USAGE, 14_000_000L));
        pools.putAll(zgc ? Map.of(PoolType.ZHEAP_USAGE, used)
                         : Map.of(PoolType.NEWGEN_USAGE, used / 2, PoolType.OLDGEN_USAGE, used / 2));
        final List<MemoryPool> memoryPools = new ArrayList<>();
        pools.forEach((type, bytes) -> memoryPools.add(
            MemoryPool.newBuilder().setType(type).setMax(1L << 31).setUsed(bytes).build()));
        final GC.Builder gc = GC.newBuilder().setCount(random.nextInt(3)).setTime(random.nextInt(40));
        return JVMMetricCollection.newBuilder().setService(service(instance)).setServiceInstance(instance(instance))
            .addMetrics(JVMMetric.newBuilder().setTime(System.currentTimeMillis())
                .setCpu(CPU.newBuilder().setUsagePercent(random.nextDouble() * 60))
                .addMemory(Memory.newBuilder().setIsHeap(true).setMax(2L << 30).setUsed(used).setCommitted(2L << 30))
                .addMemory(Memory.newBuilder().setMax(-1).setUsed(120_000_000).setCommitted(150_000_000))
                .addAllMemoryPool(memoryPools)
                .addAllGc(zgc ? List.of(gc.setPhase(GCPhase.NORMAL).build())
                              : List.of(gc.setPhase(GCPhase.NEW).build(), GC.newBuilder().setPhase(GCPhase.OLD).build()))
                .setThread(Thread.newBuilder().setLiveCount(200).setDaemonCount(180).setPeakCount(240)
                                 .setRunnableStateThreadCount(20).setWaitingStateThreadCount(120)
                                 .setTimedWaitingStateThreadCount(60))
                .setClazz(Class.newBuilder().setLoadedClassCount(18000).setTotalLoadedClassCount(18100))).build();
    }

    private CLRMetricCollection clr(final int instance) {
        return CLRMetricCollection.newBuilder().setService(service(instance)).setServiceInstance(instance(instance))
            .addMetrics(CLRMetric.newBuilder().setTime(System.currentTimeMillis())
                .setCpu(CPU.newBuilder().setUsagePercent(random.nextDouble() * 60))
                .setGc(ClrGC.newBuilder().setGen0CollectCount(3).setGen1CollectCount(1)
                            .setHeapMemory(200_000_000L + random.nextInt(800_000_000)))
                .setThread(ClrThread.newBuilder().setAvailableWorkerThreads(100).setMaxWorkerThreads(200)
                    .setAvailableCompletionPortThreads(80).setMaxCompletionPortThreads(100))).build();
    }

    static InstanceProperties properties(final int instance) {
        return InstanceProperties.newBuilder().setService(service(instance)).setServiceInstance(instance(instance))
            .addProperties(tag("OS Name", "Linux")).addProperties(tag("language", "java"))
            .addProperties(tag("ipv4", "10.0.0." + (instance + 1))).build();
    }

    static InstancePingPkg ping(final int instance) {
        return InstancePingPkg.newBuilder().setService(service(instance)).setServiceInstance(instance(instance)).build();
    }
}
