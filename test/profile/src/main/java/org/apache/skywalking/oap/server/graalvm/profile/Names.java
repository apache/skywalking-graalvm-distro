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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.ConnectException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * What the OAP has data of, asked from it as the UI does, so the queries name services, instances, endpoints and traces
 * that exist. Read once a minute.
 */
final class Names implements Traffic {
    private static final int PER_LAYER = 6;
    private static final DateTimeFormatter MINUTE =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm").withZone(ZoneOffset.UTC);

    /**
     * A service with one of its instances and endpoints; either is empty where the service has none.
     */
    static final class Entity {
        String layer;
        String serviceId;
        String service;
        boolean normal;
        String instanceId = "";
        String instance = "";
        String endpointId = "";
        String endpoint = "";
    }

    private final Oap oap;
    private volatile List<Entity> entities = List.of();
    private final Map<String, List<String>> ids = new ConcurrentHashMap<>();
    private final Map<String, List<String>> metrics = new ConcurrentHashMap<>();

    Names(final Oap oap) {
        this.oap = oap;
    }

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
        refresh();
        return 1;
    }

    void refresh() throws Exception {
        final List<Entity> found = new ArrayList<>();
        final String duration = Oap.GSON.toJson(duration());
        for (final JsonElement layer : array(query("{r: listLayers}", null))) {
            final List<JsonElement> services = new ArrayList<>();
            array(query("query($l: String) {r: listServices(layer: $l) {id name normal}}", "{\"l\":" + layer + "}"))
                .forEach(services::add);
            Collections.shuffle(services);
            for (int i = 0; i < Math.min(PER_LAYER, services.size()); i++) {
                final JsonObject service = services.get(i).getAsJsonObject();
                final String variables = "{\"s\":" + service.get("id") + ",\"d\":" + duration + "}";
                final JsonArray instances = array(query(
                    "query($s: ID!, $d: Duration!) {r: listInstances(serviceId: $s, duration: $d) {id name}}", variables));
                final JsonArray endpoints = array(query(
                    "query($s: ID!, $d: Duration!) {r: findEndpoint(serviceId: $s, duration: $d, limit: 10) {id name}}",
                    variables));
                for (int n = 0; n < 2; n++) {
                    final Entity entity = new Entity();
                    entity.layer = layer.getAsString();
                    entity.serviceId = service.get("id").getAsString();
                    entity.service = service.get("name").getAsString();
                    entity.normal = service.get("normal").isJsonNull() || service.get("normal").getAsBoolean();
                    if (instances.size() > n) {
                        entity.instanceId = instances.get(n).getAsJsonObject().get("id").getAsString();
                        entity.instance = instances.get(n).getAsJsonObject().get("name").getAsString();
                    }
                    if (endpoints.size() > n) {
                        entity.endpointId = endpoints.get(n).getAsJsonObject().get("id").getAsString();
                        entity.endpoint = endpoints.get(n).getAsJsonObject().get("name").getAsString();
                    }
                    found.add(entity);
                }
            }
        }
        entities = found;
        for (final JsonElement metric : array(query("{r: listMetrics {name type catalog}}", null))) {
            final JsonObject one = metric.getAsJsonObject();
            final String key = Oap.text(one, "type") + "/" + Oap.text(one, "catalog");
            final List<String> names = metrics.computeIfAbsent(key, k -> new ArrayList<>());
            synchronized (names) {
                if (!names.contains(Oap.text(one, "name"))) {
                    names.add(Oap.text(one, "name"));
                }
            }
        }
        final String now = String.valueOf(System.currentTimeMillis() / 1000);
        final String before = String.valueOf(System.currentTimeMillis() / 1000 - 900);
        nativeTraces(duration);
        final List<String> tasks = new ArrayList<>();
        array(query("{r: getProfileTaskList {id}}", null)).forEach(task -> tasks.add(Oap.text(task.getAsJsonObject(), "id")));
        put("profileTask", tasks);
        try {
            for (final String source : List.of("zipkin", "otlp")) {
                put(source + "TraceId", oap.getJson(3200, "/" + source + "/api/search", Map.of(
                    "q", "{duration>1ms}", "start", before, "end", now, "limit", "20")), "traces", "traceID");
            }
        } catch (ConnectException e) {
            // The scenario runs without TraceQL, and so without a query that needs one of these
        }
        put("conversation", query(
            "query($d: Duration!) {r: listConversations(condition: {service: {serviceName: \"profile-ai-agent\"}}, "
                + "duration: $d) {conversations {conversation}}}", "{\"d\":" + duration + "}"), "conversations", "conversation");
    }

    private void nativeTraces(final String duration) throws Exception {
        // A storage answers trace searches through one of the two
        final boolean v2 = Boolean.parseBoolean(String.valueOf(query("{r: hasQueryTracesV2Support}", null)));
        final JsonElement answer = query(
            "query($d: Duration!) {r: " + (v2 ? "queryTraces" : "queryBasicTraces") + "(condition: {queryDuration: $d, "
                + "traceState: ALL, queryOrder: BY_START_TIME, paging: {pageNum: 1, pageSize: 20}}) "
                + (v2 ? "{traces {spans {traceId}}}" : "{traces {traceIds}}") + "}", "{\"d\":" + duration + "}");
        if (!(answer instanceof JsonObject)) {
            return;
        }
        final List<String> found = new ArrayList<>();
        for (final JsonElement trace : array(answer.getAsJsonObject().get("traces"))) {
            if (v2) {
                final JsonArray spans = array(trace.getAsJsonObject().get("spans"));
                if (!spans.isEmpty()) {
                    found.add(Oap.text(spans.get(0).getAsJsonObject(), "traceId"));
                }
            } else {
                array(trace.getAsJsonObject().get("traceIds")).forEach(id -> found.add(id.getAsString()));
            }
        }
        put("skywalkingTraceId", found);
        // Tempo's ids are hex, so the TraceQL API takes a native trace id as the hex of its text
        put("skywalkingTraceHex", found.stream()
            .map(id -> HexFormat.of().formatHex(id.getBytes(StandardCharsets.UTF_8))).collect(Collectors.toList()));
    }

    private void put(final String kind, final JsonElement answer, final String list, final String field) {
        if (!(answer instanceof JsonObject) || !(answer.getAsJsonObject().get(list) instanceof JsonArray)) {
            return;
        }
        final List<String> found = new ArrayList<>();
        answer.getAsJsonObject().getAsJsonArray(list).forEach(one -> found.add(Oap.text(one.getAsJsonObject(), field)));
        put(kind, found);
    }

    private void put(final String kind, final List<String> found) {
        if (!found.isEmpty()) {
            ids.put(kind, found);
        }
    }

    private static JsonArray array(final JsonElement element) {
        return element instanceof JsonArray ? element.getAsJsonArray() : new JsonArray();
    }

    /**
     * @return the field aliased r, or null when the query failed
     */
    private JsonElement query(final String query, final String variables) throws Exception {
        final HttpResponse<String> response = oap.post(12800, "/graphql", "application/json", Oap.GSON.toJson(
            Map.of("query", query, "variables", variables == null ? new JsonObject() : Oap.parse(variables))));
        final JsonElement body = Oap.parse(response.body());
        if (!(body instanceof JsonObject) || !(body.getAsJsonObject().get("data") instanceof JsonObject)) {
            return null;
        }
        return body.getAsJsonObject().getAsJsonObject("data").get("r");
    }

    boolean isEmpty() {
        return entities.isEmpty();
    }

    /**
     * @return an entity of the layer, of any layer without one
     */
    Entity entity(final String layer) {
        final List<Entity> all = entities;
        if (layer != null) {
            final List<Entity> of = new ArrayList<>();
            all.stream().filter(entity -> layer.equals(entity.layer)).forEach(of::add);
            if (!of.isEmpty()) {
                return pick(of);
            }
        }
        return pick(all);
    }

    /**
     * @return an id of the kind ({@code skywalkingTraceId}, {@code conversation}, ...), or null while none is known
     */
    String id(final String kind) {
        return pick(ids.get(kind));
    }

    /**
     * @param kind {@code <type>/<catalog>}, as listMetrics tells them
     */
    String metric(final String kind) {
        return pick(metrics.get(kind));
    }

    private static <T> T pick(final List<T> from) {
        return from == null || from.isEmpty() ? null : from.get(ThreadLocalRandom.current().nextInt(from.size()));
    }

    static String minute(final long millis) {
        return MINUTE.format(Instant.ofEpochMilli(millis));
    }

    /**
     * The last quarter of an hour, for one query in ten the last day by the hour, for one in twenty the last week by the
     * day: each step has tables of its own.
     */
    static Map<String, String> duration() {
        switch (ThreadLocalRandom.current().nextInt(20)) {
            case 0:
                return duration(7 * 86400, "yyyy-MM-dd".length(), "DAY");
            case 1:
            case 2:
                return duration(86400, "yyyy-MM-dd HH".length(), "HOUR");
            default:
                return duration(900, "yyyy-MM-dd HHmm".length(), "MINUTE");
        }
    }

    private static Map<String, String> duration(final long seconds, final int written, final String step) {
        final Instant now = Instant.now();
        return Map.of("start", MINUTE.format(now.minusSeconds(seconds)).substring(0, written),
                      "end", MINUTE.format(now).substring(0, written), "step", step);
    }
}
