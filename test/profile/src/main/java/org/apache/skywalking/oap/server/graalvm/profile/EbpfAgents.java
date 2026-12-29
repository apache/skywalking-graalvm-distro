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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.skywalking.apm.network.common.v3.Instant;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFHostProcessMetadata;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessEntityMetadata;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessPingPkg;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessPingPkgList;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessProperties;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessReportList;
import org.apache.skywalking.apm.network.ebpf.profiling.process.v3.EBPFProcessServiceGrpc;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousNetworkProfilingTask;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingCause;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingPolicyQuery;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingReport;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingServiceGrpc;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingServicePolicyQuery;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingTriggeredMonitorType;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.ContinuousProfilingURICause;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFOnCPUProfiling;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingData;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingServiceGrpc;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingStackMetadata;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingStackType;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingTaskMetadata;
import org.apache.skywalking.apm.network.ebpf.profiling.v3.EBPFProfilingTaskQuery;
import org.apache.skywalking.apm.network.language.agent.v3.SpanAttachedEvent;
import org.apache.skywalking.apm.network.language.agent.v3.SpanAttachedEventReportServiceGrpc;

/**
 * A Rover on one host: the process it watches, its polls for policies and tasks, the stacks it uploads and the kernel
 * events it attaches to spans; and once, what a person does in the UI: a policy, a CPU and a network profiling task.
 */
final class EbpfAgents implements Traffic {
    private static final String AGENT = "profile-rover";
    private static final String SERVICE = "rover-host";
    private static final String SERVICE_ID = "cm92ZXItaG9zdA==.1";
    private static final EBPFProcessEntityMetadata PROCESS = EBPFProcessEntityMetadata.newBuilder().setLayer("OS_LINUX")
        .setServiceName(SERVICE).setInstanceName("host-1").setProcessName("nginx").addLabels("web").build();

    private final Oap oap;
    private String process;

    EbpfAgents(final Oap oap) {
        this.oap = oap;
    }

    @Override
    public String name() {
        return "ebpf-agents";
    }

    @Override
    public long periodMillis() {
        return 1_000;
    }

    @Override
    public int send(final int round) throws Exception {
        if (round % 20 == 0) {
            process = EBPFProcessServiceGrpc.newBlockingStub(oap.channel).withDeadlineAfter(30, TimeUnit.SECONDS)
                .reportProcesses(EBPFProcessReportList.newBuilder().setEbpfAgentID(AGENT).addProcesses(
                    EBPFProcessProperties.newBuilder().setHostProcess(EBPFHostProcessMetadata.newBuilder().setEntity(PROCESS)
                        .setPid(7).addProperties(NativeAgents.tag("support_ebpf_profiling", "true")))).build())
                .getProcesses(0).getProcessId();
        }
        EBPFProcessServiceGrpc.newStub(oap.channel).keepAlive(EBPFProcessPingPkgList.newBuilder().setEbpfAgentID(AGENT)
            .addProcesses(EBPFProcessPingPkg.newBuilder().setEntityMetadata(PROCESS)).build(), oap.ignore());
        ContinuousProfilingServiceGrpc.newStub(oap.channel).queryPolicies(ContinuousProfilingPolicyQuery.newBuilder()
            .addPolicies(ContinuousProfilingServicePolicyQuery.newBuilder().setServiceName(SERVICE)).build(), oap.ignore());
        EBPFProfilingServiceGrpc.newStub(oap.channel).queryTasks(
            EBPFProfilingTaskQuery.newBuilder().setRoverInstanceId(AGENT).build(), oap.ignore());
        // The process has to be stored before a task can name it
        if (round == 60) {
            tasks();
        }
        stacks(round);
        attachedEvent(round);
        return 5;
    }

    private void stacks(final int round) throws Exception {
        final long now = System.currentTimeMillis();
        final StreamObserver<EBPFProfilingData> upload =
            EBPFProfilingServiceGrpc.newStub(oap.channel).collectProfilingData(oap.ignore());
        final EBPFOnCPUProfiling.Builder onCpu = EBPFOnCPUProfiling.newBuilder().setDumpCount(3);
        for (int stack = 0; stack < 5; stack++) {
            onCpu.addStacks(EBPFProfilingStackMetadata.newBuilder().setStackType(EBPFProfilingStackType.PROCESS_USER_SPACE)
                .setStackId(stack).addStackSymbols("main").addStackSymbols("serve").addStackSymbols("handler_" + stack));
        }
        upload.onNext(EBPFProfilingData.newBuilder().setTask(EBPFProfilingTaskMetadata.newBuilder().setTaskId("cpu-task")
            .setProcessId(process).setProfilingStartTime(now - 9000).setCurrentTime(now)).setOnCPU(onCpu).build());
        upload.onCompleted();
        if (round % 10 != 9) {
            return;
        }
        // What the UI shows of them
        final var schedules = graphql("query {r: queryEBPFProfilingSchedules(taskId: \"cpu-task\") {scheduleId startTime endTime "
            + "process {id name}}}", Map.of()).getAsJsonArray("r");
        if (!schedules.isEmpty()) {
            final JsonObject schedule = schedules.get(0).getAsJsonObject();
            graphql("query($id: ID!, $s: Long!, $e: Long!) {r: analysisEBPFProfilingResult(scheduleIdList: [$id], timeRanges: "
                + "[{start: $s, end: $e}], aggregateType: COUNT) {tip trees {elements {id parentId symbol dumpCount}}}}",
                Map.of("id", schedule.get("scheduleId"), "s", now - 60_000, "e", now));
        }
    }

    private void tasks() throws Exception {
        graphql("mutation($s: ID!) {r: setContinuousProfilingPolicy(request: {serviceId: $s, targets: [{targetType: NETWORK, "
            + "checkItems: [{type: HTTP_ERROR_RATE, threshold: \"30\", period: 10, count: 3, uriRegex: \"/a.*\"}]}]}) "
            + "{status errorReason}}", Map.of("s", SERVICE_ID));
        graphql("mutation($s: String!, $t: Long!) {r: createEBPFProfilingFixedTimeTask(request: {serviceId: $s, processLabels: "
            + "[\"web\"], startTime: $t, duration: 600, targetType: ON_CPU}) {status errorReason id}}",
            Map.of("s", SERVICE_ID, "t", System.currentTimeMillis()));
        final JsonObject network = graphql("mutation($i: String!) {r: createEBPFNetworkProfiling(request: {instanceId: $i, "
            + "samplings: [{uriRegex: \"/b.*\", minDuration: 100, when4xx: true, when5xx: true, settings: "
            + "{requireCompleteRequest: true, requireCompleteResponse: false}}]}) {status errorReason id}}",
            Map.of("i", SERVICE_ID + "_aG9zdC0x")).getAsJsonObject("r");
        graphql("mutation($t: ID!) {r: keepEBPFNetworkProfiling(taskId: $t) {status errorReason}}",
                Map.of("t", network.get("id").isJsonNull() ? "none" : network.get("id").getAsString()));
        for (int i = 0; i < 10; i++) {
            ContinuousProfilingServiceGrpc.newStub(oap.channel).reportProfilingTask(ContinuousProfilingReport.newBuilder()
                .setLayer("OS_LINUX").setServiceName(SERVICE).setInstanceName("host-1").setProcessName("nginx").setDuration(60)
                .addCauses(ContinuousProfilingCause.newBuilder().setType(ContinuousProfilingTriggeredMonitorType.HTTPErrorRate)
                    .setUri(ContinuousProfilingURICause.newBuilder().setRegex("/a.*").setThreshold(30).setCurrent(50)))
                .setNetwork(ContinuousNetworkProfilingTask.newBuilder().addSamplingURIRegexes("/a.*")).build(), oap.ignore());
        }
    }

    private void attachedEvent(final int round) {
        final long now = System.currentTimeMillis();
        final StreamObserver<SpanAttachedEvent> events =
            SpanAttachedEventReportServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        events.onNext(SpanAttachedEvent.newBuilder().setEvent("HTTP Request Sampling").setStartTime(instant(now - 20))
            .setEndTime(instant(now)).addTags(NativeAgents.tag("net_device", "eth0"))
            .setTraceContext(SpanAttachedEvent.SpanReference.newBuilder().setTraceId("rover-" + round)
                .setTraceSegmentId("rover-" + round + ".a").setSpanId("0")).build());
        events.onCompleted();
    }

    private static Instant instant(final long millis) {
        return Instant.newBuilder().setSeconds(millis / 1000).setNanos((int) (millis % 1000) * 1_000_000).build();
    }

    private JsonObject graphql(final String query, final Map<String, ?> variables) throws Exception {
        final String body = oap.post(12800, "/graphql", "application/json",
                                     Oap.GSON.toJson(Map.of("query", query, "variables", variables))).body();
        final JsonObject answer = Oap.parse(body).getAsJsonObject();
        if (answer.has("errors")) {
            throw new IllegalStateException(body);
        }
        return answer.getAsJsonObject("data");
    }
}
