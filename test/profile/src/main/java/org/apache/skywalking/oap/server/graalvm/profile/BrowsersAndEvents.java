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
import java.util.UUID;
import org.apache.skywalking.apm.network.event.v3.Event;
import org.apache.skywalking.apm.network.event.v3.EventServiceGrpc;
import org.apache.skywalking.apm.network.event.v3.Source;
import org.apache.skywalking.apm.network.event.v3.Type;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserErrorLog;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserPerfData;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserPerfServiceGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserResourcePerfData;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserWebInteractionsPerfData;
import org.apache.skywalking.apm.network.language.agent.v3.BrowserWebVitalsPerfData;
import org.apache.skywalking.apm.network.language.agent.v3.ErrorCategory;

/**
 * Page loads as the browser agent reports them, and events of the services {@link NativeAgents} reports.
 */
final class BrowsersAndEvents implements Traffic {
    private static final int PAGES = 20;

    private final Oap oap;
    private final SplittableRandom random = new SplittableRandom(13);

    BrowsersAndEvents(final Oap oap) {
        this.oap = oap;
    }

    @Override
    public String name() {
        return "browsers and events";
    }

    @Override
    public long periodMillis() {
        return 1_000;
    }

    @Override
    public int send(final int round) {
        final BrowserPerfServiceGrpc.BrowserPerfServiceStub stub = BrowserPerfServiceGrpc.newStub(oap.channel);
        final StreamObserver<BrowserErrorLog> errors = stub.collectErrorLogs(oap.ignore());
        for (int i = 0; i < PAGES; i++) {
            final long now = System.currentTimeMillis();
            final String app = "web-" + i % 4;
            final String version = "v1." + i % 3;
            final String page = "/page-" + i % 5;
            stub.collectPerfData(BrowserPerfData.newBuilder().setService(app).setServiceVersion(version).setTime(now)
                .setPagePath(page).setRedirectTime(time(10)).setDnsTime(time(20)).setTtfbTime(time(90)).setTcpTime(time(30))
                .setTransTime(time(60)).setDomAnalysisTime(time(200)).setFptTime(time(400)).setDomReadyTime(time(700))
                .setLoadPageTime(time(1500)).setResTime(time(300)).setSslTime(time(30)).setTtlTime(time(800))
                .setFirstPackTime(time(100)).setFmpTime(time(600)).build(), oap.ignore());
            stub.collectWebVitalsPerfData(BrowserWebVitalsPerfData.newBuilder().setService(app).setServiceVersion(version)
                .setTime(now).setPagePath(page).setFmpTime(time(600)).setLcpTime(time(2500))
                .setCls(random.nextDouble() / 4).build(), oap.ignore());
            stub.collectResourcePerfData(BrowserResourcePerfData.newBuilder().setService(app).setServiceVersion(version)
                .setTime(now).setPagePath(page).setName("/static/app-" + i % 5 + ".js").setDuration(time(200))
                .setSize(time(90_000)).setProtocol("h2").setResourceType("script").build(), oap.ignore());
            stub.collectWebInteractionsPerfData(BrowserWebInteractionsPerfData.newBuilder().setService(app)
                .setServiceVersion(version).setTime(now).setPagePath(page).setInpTime(time(200)).build(), oap.ignore());
            errors.onNext(BrowserErrorLog.newBuilder().setUniqueId(UUID.randomUUID().toString()).setService(app)
                .setServiceVersion(version).setTime(now).setPagePath(page).setCategory(ErrorCategory.forNumber(i % 6))
                .setGrade("Error").setMessage("x is undefined").setLine(12).setCol(7).setStack("TypeError: x is undefined")
                .setErrorUrl("http://shop.example.com/static/app.js").setFirstReportedError(i % 2 == 0).build());
        }
        errors.onCompleted();
        event(round);
        return PAGES * 5 + 1;
    }

    private void event(final int round) {
        final StreamObserver<Event> events = EventServiceGrpc.newStub(oap.channel).collect(oap.ignore());
        final int instance = round % NativeAgents.SERVICES;
        events.onNext(Event.newBuilder().setUuid(UUID.randomUUID().toString()).setLayer("GENERAL")
            .setSource(Source.newBuilder().setService(NativeAgents.service(instance))
                             .setServiceInstance(NativeAgents.instance(instance)))
            .setName(round % 3 == 0 ? "Restart" : "Deploy").setType(round % 3 == 0 ? Type.Error : Type.Normal)
            .setMessage("round " + round).putParameters("revision", String.valueOf(round))
            .setStartTime(System.currentTimeMillis() - 1000).setEndTime(System.currentTimeMillis()).build());
        events.onCompleted();
    }

    private int time(final int typical) {
        return 1 + random.nextInt(typical);
    }
}
