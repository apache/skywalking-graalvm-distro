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
import java.util.SplittableRandom;
import org.apache.skywalking.apm.network.common.v3.DetectPoint;
import org.apache.skywalking.apm.network.common.v3.Instant;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogConnection;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogHTTPProtocol;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogHTTPProtocolRequest;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogHTTPProtocolRequestMethod;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogHTTPProtocolResponse;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelAcceptOperation;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelCloseOperation;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelConnectOperation;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelLog;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelReadL2Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelReadL3Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelReadL4Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelReadOperation;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelWriteL2Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelWriteL3Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelWriteL4Metrics;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogKernelWriteOperation;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogProtocolLogs;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.AccessLogProtocolType;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.ConnectionAddress;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFAccessLogMessage;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFAccessLogNodeInfo;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFAccessLogNodeNetInterface;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFAccessLogServiceGrpc;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFOffsetTimestamp;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.EBPFTimestamp;
import org.apache.skywalking.apm.network.ebpf.accesslog.v3.KubernetesProcessAddress;

/**
 * The access logs Rover reads from the kernel of a Kubernetes node: HTTP calls between pods it knows, so the OAP looks
 * none up at a Kubernetes API.
 */
final class KubernetesAccessLogs implements Traffic {
    private static final int SERVICES = 10;
    private static final int CALLS = 20;
    /**
     * One call in fifty each has another status than 200, for the OAL metrics that count one kind.
     */
    private static final int[] OTHER_STATUS = {500, 101, 302, 404};

    private final Oap oap;
    private final SplittableRandom random = new SplittableRandom(17);
    private final long bootMillis = System.currentTimeMillis();

    KubernetesAccessLogs(final Oap oap) {
        this.oap = oap;
    }

    @Override
    public String name() {
        return "kubernetes-logs";
    }

    @Override
    public long periodMillis() {
        return 500;
    }

    @Override
    public int send(final int round) {
        final StreamObserver<EBPFAccessLogMessage> stream =
            EBPFAccessLogServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        for (int i = 0; i < CALLS; i++) {
            // Each kind from the client's side and from the server's: these take turns
            final int kind = (round * CALLS + i) / 2 % 50;
            final int status = kind < OTHER_STATUS.length ? OTHER_STATUS[kind] : 200;
            final int client = random.nextInt(SERVICES);
            final int server = (client + 1 + random.nextInt(3)) % SERVICES;
            final boolean fromClient = i % 2 == 0;
            final EBPFAccessLogMessage.Builder message = EBPFAccessLogMessage.newBuilder();
            if (i == 0) {
                message.setNode(EBPFAccessLogNodeInfo.newBuilder().setName("node-" + round % 3)
                    .setClusterName("k8s-cluster")
                    .setBootTime(Instant.newBuilder().setSeconds(bootMillis / 1000)
                                        .setNanos((int) (bootMillis % 1000) * 1_000_000))
                    .addNetInterfaces(EBPFAccessLogNodeNetInterface.newBuilder().setIndex(1).setMtu(1500).setName("eth0")));
            }
            message.setConnection(AccessLogConnection.newBuilder().setProtocol(AccessLogProtocolType.HTTP_1)
                .setRole(fromClient ? DetectPoint.client : DetectPoint.server)
                .setLocal(address(fromClient ? client : server)).setRemote(address(fromClient ? server : client)));
            final EBPFTimestamp start = time(50);
            final EBPFTimestamp end = time(random.nextInt(40));
            message.addKernelLogs(fromClient
                ? AccessLogKernelLog.newBuilder().setConnect(
                    AccessLogKernelConnectOperation.newBuilder().setStartTime(start).setEndTime(end).setSuccess(true))
                : AccessLogKernelLog.newBuilder().setAccept(
                    AccessLogKernelAcceptOperation.newBuilder().setStartTime(start).setEndTime(end)));
            message.addKernelLogs(AccessLogKernelLog.newBuilder().setWrite(AccessLogKernelWriteOperation.newBuilder()
                .setStartTime(start).setEndTime(end)
                .setL4Metrics(AccessLogKernelWriteL4Metrics.newBuilder().setTotalDuration(9000)
                    .setTotalTransmitPackageCount(3).setTotalRetransmitPackageCount(random.nextInt(20) == 0 ? 1 : 0)
                    .setTotalPackageSize(1800))
                .setL3Metrics(AccessLogKernelWriteL3Metrics.newBuilder().setTotalDuration(6000).setTotalLocalDuration(2000)
                    .setTotalOutputDuration(3000).setTotalResolveMACCount(1).setTotalResolveMACDuration(500)
                    .setTotalNetFilterCount(2).setTotalNetFilterDuration(700))
                .setL2Metrics(AccessLogKernelWriteL2Metrics.newBuilder().setTotalDuration(3000).setIfindex(1)
                    .setTotalEnterQueueBufferCount(3).setTotalReadySendDuration(900).setTotalNetDeviceSendDuration(1500))));
            message.addKernelLogs(AccessLogKernelLog.newBuilder().setRead(AccessLogKernelReadOperation.newBuilder()
                .setStartTime(start).setEndTime(end)
                .setL2Metrics(AccessLogKernelReadL2Metrics.newBuilder().setIfindex(1).setTotalPackageCount(4)
                    .setTotalPackageSize(5200).setTotalPackageToQueueDuration(800).setTotalRcvPackageFromQueueDuration(600))
                .setL3Metrics(AccessLogKernelReadL3Metrics.newBuilder().setTotalDuration(4000).setTotalRecvDuration(2500)
                    .setTotalLocalDuration(900).setTotalNetFilterCount(2).setTotalNetFilterDuration(300))
                .setL4Metrics(AccessLogKernelReadL4Metrics.newBuilder().setTotalDuration(5000))));
            message.addKernelLogs(AccessLogKernelLog.newBuilder().setClose(
                AccessLogKernelCloseOperation.newBuilder().setStartTime(end).setEndTime(end).setSuccess(true)));
            message.setProtocolLog(AccessLogProtocolLogs.newBuilder().setHttp(AccessLogHTTPProtocol.newBuilder()
                .setStartTime(start).setEndTime(end)
                .setRequest(AccessLogHTTPProtocolRequest.newBuilder().setMethod(AccessLogHTTPProtocolRequestMethod.Get)
                    .setPath("/api/v1/op" + random.nextInt(5)).setSizeOfHeadersBytes(400).setSizeOfBodyBytes(0)
                    .setHost("k8s-service-" + server))
                .setResponse(AccessLogHTTPProtocolResponse.newBuilder().setStatusCode(status)
                    .setSizeOfHeadersBytes(180).setSizeOfBodyBytes(random.nextInt(8192)))));
            stream.onNext(message.build());
        }
        stream.onCompleted();
        return CALLS;
    }

    private static ConnectionAddress address(final int service) {
        return ConnectionAddress.newBuilder().setKubernetes(KubernetesProcessAddress.newBuilder()
            .setServiceName("k8s-service-" + service + ".default").setPodName("k8s-service-" + service + "-0")
            .setContainerName("app").setProcessName("java").setPort(8080)).build();
    }

    /**
     * Kernel times count from the boot of the node.
     */
    private EBPFTimestamp time(final int millisAgo) {
        final long offset = Math.max(1, System.currentTimeMillis() - bootMillis - millisAgo);
        return EBPFTimestamp.newBuilder().setOffset(EBPFOffsetTimestamp.newBuilder().setOffset(offset * 1_000_000)).build();
    }
}
