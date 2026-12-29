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

import com.google.protobuf.util.JsonFormat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.skywalking.apm.network.language.agent.v3.Label;
import org.apache.skywalking.apm.network.language.agent.v3.MeterData;
import org.apache.skywalking.apm.network.language.agent.v3.MeterDataCollection;
import org.apache.skywalking.apm.network.language.agent.v3.MeterSingleValue;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;
import org.apache.skywalking.apm.network.language.profile.v3.ThreadSnapshot;
import org.apache.skywalking.apm.network.language.profile.v3.ThreadStack;

/**
 * Agents that report through Kafka, and the topic of the Zipkin collector.
 */
final class KafkaAgents implements Traffic {
    private static final int TRACES = 10;

    private final KafkaProducer<String, byte[]> producer;
    private final NativeAgents agents;
    private final OtlpTraces zipkin;
    private final List<Future<RecordMetadata>> sent = new ArrayList<>();

    KafkaAgents(final String servers, final Oap oap, final OtlpTraces zipkin) {
        final Map<String, Object> config = new HashMap<>();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, servers);
        config.put(ProducerConfig.LINGER_MS_CONFIG, 50);
        producer = new KafkaProducer<>(config, new StringSerializer(), new ByteArraySerializer());
        agents = new NativeAgents(oap, 23);
        this.zipkin = zipkin;
    }

    @Override
    public String name() {
        return "kafka-agents";
    }

    @Override
    public long periodMillis() {
        return 200;
    }

    @Override
    public int send(final int round) throws Exception {
        for (int i = 0; i < TRACES; i++) {
            final List<SegmentObject> trace = agents.trace(round * TRACES + i);
            for (final SegmentObject segment : trace) {
                send("skywalking-segments", segment.getTraceSegmentId(), segment.toByteArray());
                send("skywalking-logs", segment.getService(), agents.log(segment).toByteArray());
            }
            send("skywalking-logs-json", trace.get(0).getService(),
                 JsonFormat.printer().print(agents.log(trace.get(0))).getBytes(StandardCharsets.UTF_8));
        }
        final int i = round % (NativeAgents.SERVICES * NativeAgents.INSTANCES);
        final String instance = NativeAgents.instance(i);
        send("skywalking-metrics", instance, agents.jvm(i).toByteArray());
        send("skywalking-managements", "register-" + instance, NativeAgents.properties(i).toByteArray());
        send("skywalking-managements", instance, NativeAgents.ping(i).toByteArray());
        send("skywalking-meters", instance, MeterDataCollection.newBuilder().addMeterData(MeterData.newBuilder()
            .setService(NativeAgents.service(i)).setServiceInstance(instance).setTimestamp(System.currentTimeMillis())
            .setSingleValue(MeterSingleValue.newBuilder().setName("created_tracing_context_counter")
                .addLabels(Label.newBuilder().setName("created_by").setValue("sampler")).setValue(round))).build().toByteArray());
        send("skywalking-profilings", "snapshot", ThreadSnapshot.newBuilder().setTaskId("kafka-task")
            .setTraceSegmentId("kafka-segment").setSequence(round).setTime(System.currentTimeMillis())
            .setStack(ThreadStack.newBuilder().addCodeSignatures("com.example.api.ItemController.get:42")).build()
            .toByteArray());
        send("zipkin", "spans", zipkin.zipkinJson(round));
        producer.flush();
        final int records = sent.size();
        try {
            for (final Future<RecordMetadata> record : sent) {
                // Fails the round when the broker did not take it: flush() only waits
                record.get();
            }
        } finally {
            sent.clear();
        }
        return records;
    }

    private void send(final String topic, final String key, final byte[] value) {
        sent.add(producer.send(new ProducerRecord<>(topic, key, value)));
    }
}
