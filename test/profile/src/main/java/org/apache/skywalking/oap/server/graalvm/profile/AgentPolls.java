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

import io.grpc.health.v1.HealthCheckRequest;
import io.grpc.health.v1.HealthGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.ConfigurationDiscoveryServiceGrpc;
import org.apache.skywalking.apm.network.language.agent.v3.ConfigurationSyncRequest;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilerTaskCommandQuery;
import org.apache.skywalking.apm.network.language.asyncprofiler.v10.AsyncProfilerTaskGrpc;
import org.apache.skywalking.apm.network.language.profile.v3.ProfileTaskCommandQuery;
import org.apache.skywalking.apm.network.language.profile.v3.ProfileTaskGrpc;
import org.apache.skywalking.apm.network.pprof.v10.PprofTaskCommandQuery;
import org.apache.skywalking.apm.network.pprof.v10.PprofTaskGrpc;

/**
 * What every agent asks all the time, though the answer is mostly "nothing": its configuration and the profiling tasks.
 */
final class AgentPolls implements Traffic {
    private final Oap oap;

    AgentPolls(final Oap oap) {
        this.oap = oap;
    }

    @Override
    public String name() {
        return "agent-polls";
    }

    @Override
    public long periodMillis() {
        return 1_000;
    }

    @Override
    public int send(final int round) {
        final int instances = NativeAgents.SERVICES * NativeAgents.INSTANCES;
        // Each instance asks every 20 s, as the Java agent does by default
        for (int i = round % 20; i < instances; i += 20) {
            final String service = NativeAgents.service(i);
            final String instance = NativeAgents.instance(i);
            ConfigurationDiscoveryServiceGrpc.newStub(oap.channel).fetchConfigurations(
                ConfigurationSyncRequest.newBuilder().setService(service).build(), oap.ignore());
            ProfileTaskGrpc.newStub(oap.channel).getProfileTaskCommands(
                ProfileTaskCommandQuery.newBuilder().setService(service).setServiceInstance(instance).build(), oap.ignore());
            AsyncProfilerTaskGrpc.newStub(oap.channel).getAsyncProfilerTaskCommands(
                AsyncProfilerTaskCommandQuery.newBuilder().setService(service).setServiceInstance(instance).build(),
                oap.ignore());
            PprofTaskGrpc.newStub(oap.channel).getPprofTaskCommands(
                PprofTaskCommandQuery.newBuilder().setService(service).setServiceInstance(instance).build(), oap.ignore());
        }
        HealthGrpc.newStub(oap.channel).check(HealthCheckRequest.newBuilder().build(), oap.ignore());
        return instances / 20 * 4 + 1;
    }
}
