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

import com.google.gson.JsonObject;
import io.grpc.stub.StreamObserver;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;
import org.apache.skywalking.apm.network.language.agent.v3.SpanObject;
import org.apache.skywalking.apm.network.language.agent.v3.TraceSegmentReportServiceGrpc;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilerData;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilerMetaData;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilerTaskGrpc;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilingStatus;
import org.apache.skywalking.apm.network.language.profile.v3.ProfileTaskFinishReport;
import org.apache.skywalking.apm.network.language.profile.v3.ProfileTaskGrpc;
import org.apache.skywalking.apm.network.language.profile.v3.ThreadSnapshot;
import org.apache.skywalking.apm.network.language.profile.v3.ThreadStack;
import org.apache.skywalking.apm.network.pprof.v10.PprofData;
import org.apache.skywalking.apm.network.pprof.v10.PprofMetaData;
import org.apache.skywalking.apm.network.pprof.v10.PprofProfilingStatus;
import org.apache.skywalking.apm.network.pprof.v10.PprofTaskGrpc;

/**
 * Trace profiling tasks a person creates, with the segment and the snapshots the agent sends for each, and some rounds
 * later what the UI shows of it. Now and then a task of async-profiler and one of pprof too, whose agents only report that
 * they could not run it: the files of a real agent come with the e2e cases, on one of the storages.
 */
final class ProfilingTasks implements Traffic {
    private static final int SNAPSHOTS = 20;
    private static final int DUMP_PERIOD = 10;
    /**
     * Rounds until a task is shown: Elasticsearch finds a record 30 seconds after it was written.
     */
    private static final int STORED_AFTER = 3;

    private static final class Task {
        private String id;
        private SegmentObject segment;
    }

    private final Oap oap;
    private final NativeAgents agents;
    private final Deque<Task> toShow = new ArrayDeque<>();
    private String asyncProfilerTask;
    private String pprofTask;

    ProfilingTasks(final Oap oap) {
        this.oap = oap;
        agents = new NativeAgents(oap, 19);
    }

    @Override
    public String name() {
        return "profiling-tasks";
    }

    @Override
    public long periodMillis() {
        return 15_000;
    }

    @Override
    public int send(final int round) throws Exception {
        // A service has one task at a time, and one lasts a minute
        final int instance = round * NativeAgents.INSTANCES % (NativeAgents.SERVICES * NativeAgents.INSTANCES);
        final String serviceId = id(NativeAgents.service(instance)) + ".1";
        toShow.add(trace(instance, serviceId));
        if (round % 10 == 0) {
            asyncProfilerTask = null;
            pprofTask = null;
            final Map<String, Object> of = Map.of("s", serviceId, "i", serviceId + "_" + id(NativeAgents.instance(instance)));
            asyncProfilerTask = created("mutation($s: ID!, $i: String!) {r: createAsyncProfilerTask(asyncProfilerTaskCreationRequest: "
                + "{serviceId: $s, serviceInstanceIds: [$i], duration: 60, events: [CPU]}) {errorReason id}}", of);
            pprofTask = created("mutation($s: ID!, $i: String!) {r: createPprofTask(pprofTaskCreationRequest: "
                + "{serviceId: $s, serviceInstanceIds: [$i], duration: 1, events: CPU}) {errorReason id}}", of);
        } else if (round % 10 == 1 && pprofTask != null) {
            failed(instance - NativeAgents.INSTANCES);
        }
        if (toShow.size() > STORED_AFTER) {
            show(toShow.remove());
        }
        return 1;
    }

    static String id(final String name) {
        return Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8));
    }

    private String created(final String mutation, final Map<String, ?> variables) throws Exception {
        final JsonObject task = oap.graphql(mutation, variables).getAsJsonObject("r");
        final String id = Oap.text(task, "id");
        if (id.isEmpty()) {
            throw new IllegalStateException("no task created: " + Oap.text(task, "errorReason"));
        }
        return id;
    }

    private Task trace(final int instance, final String serviceId) throws Exception {
        final int resource = instance % NativeAgents.RESOURCES.length;
        final Task task = new Task();
        task.id = created("mutation($s: ID!, $e: String!) {r: createProfileTask(creationRequest: {serviceId: $s, "
            + "endpointName: $e, duration: 1, minDurationThreshold: 0, dumpPeriod: " + DUMP_PERIOD + ", maxSamplingCount: 5}) "
            + "{errorReason id}}", Map.of("s", serviceId, "e", NativeAgents.endpoint(resource)));
        // The agent has the task, and a request that lasts as long as its snapshots
        final int millis = SNAPSHOTS * DUMP_PERIOD + 50;
        TimeUnit.MILLISECONDS.sleep(millis + 100);
        final List<SegmentObject> trace = agents.trace(instance, System.currentTimeMillis() - millis, millis, resource);
        final SegmentObject profiled = trace.get(0);
        task.segment = profiled;
        final StreamObserver<SegmentObject> segments =
            TraceSegmentReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        trace.forEach(segments::onNext);
        segments.onCompleted();
        final StreamObserver<ThreadSnapshot> snapshots =
            ProfileTaskGrpc.newStub(oap.channel).collectSnapshot(oap.ignore());
        for (int i = 0; i < SNAPSHOTS; i++) {
            snapshots.onNext(ThreadSnapshot.newBuilder().setTaskId(task.id).setTraceSegmentId(profiled.getTraceSegmentId())
                .setTime(entry(profiled).getStartTime() + i * DUMP_PERIOD).setSequence(i)
                .setStack(ThreadStack.newBuilder().addCodeSignatures("java.lang.Thread.run:1583")
                    .addCodeSignatures("com.example.api.ItemController.get:42")
                    .addCodeSignatures("com.example.api.ItemStore.find:" + (17 + i / 5))).build());
        }
        snapshots.onCompleted();
        ProfileTaskGrpc.newStub(oap.channel).reportTaskFinish(ProfileTaskFinishReport.newBuilder()
            .setService(profiled.getService()).setServiceInstance(profiled.getServiceInstance()).setTaskId(task.id).build(),
            oap.ignore());
        return task;
    }

    private static SpanObject entry(final SegmentObject segment) {
        return segment.getSpans(segment.getSpansCount() - 1);
    }

    private void show(final Task task) throws Exception {
        final JsonObject segments = oap.graphql("query($t: ID!) {r: getProfileTaskSegments(taskID: $t) {traceId instanceId "
            + "endpointNames duration start spans {spanId segmentId endpointName startTime endTime profiled}}}",
            Map.of("t", task.id));
        if (segments.getAsJsonArray("r").isEmpty()) {
            throw new IllegalStateException("task " + task.id + " has no segment");
        }
        final long start = entry(task.segment).getStartTime();
        oap.graphql("query($i: String!, $s: Long!, $e: Long!) {r: getSegmentsProfileAnalyze(queries: [{segmentId: $i, "
            + "timeRange: {start: $s, end: $e}}]) {tip trees {elements {id parentId codeSignature duration count}}}}",
            Map.of("i", task.segment.getTraceSegmentId(), "s", start, "e", start + SNAPSHOTS * DUMP_PERIOD));
    }

    private void failed(final int instance) {
        final StreamObserver<AsyncProfilerData> jfr = AsyncProfilerTaskGrpc.newStub(oap.channel).collect(oap.ignore());
        jfr.onNext(AsyncProfilerData.newBuilder().setMetaData(AsyncProfilerMetaData.newBuilder()
            .setService(NativeAgents.service(instance)).setServiceInstance(NativeAgents.instance(instance))
            .setTaskId(asyncProfilerTask).setType(AsyncProfilingStatus.EXECUTION_TASK_ERROR)).build());
        jfr.onCompleted();
        final StreamObserver<PprofData> pprof = PprofTaskGrpc.newStub(oap.channel).collect(oap.ignore());
        pprof.onNext(PprofData.newBuilder().setMetadata(PprofMetaData.newBuilder()
            .setService(NativeAgents.service(instance)).setServiceInstance(NativeAgents.instance(instance))
            .setTaskId(pprofTask).setType(PprofProfilingStatus.PPROF_EXECUTION_TASK_ERROR)).build());
        pprof.onCompleted();
    }
}
