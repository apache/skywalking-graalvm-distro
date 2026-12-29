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
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Every query of the shipped GraphQL schema, read from the OAP itself: a query upstream adds is asked without a change
 * here. Arguments are filled by their type and name from {@link Names}; the answer is selected {@link #DEPTH} deep.
 */
final class GraphqlQueries implements Queries {
    private static final int DEPTH = 5;
    private static final int PER_ROUND = 10;
    /**
     * Queries that cannot answer here: the log test tool is off, and pod logs need a Kubernetes API.
     */
    private static final Set<String> SKIPPED = Set.of("test", "listContainers", "ondemandPodLogs");
    /**
     * Upstream never fills the {@code type} of a database, which the schema requires.
     */
    private static final Set<String> NEVER_ANSWER = Set.of("getAllDatabases");
    /**
     * What an alarm is searched by, each now and then, as the storage puts the condition together from what there is.
     */
    private static final Map<String, Object> ALARM_FILTERS = Map.of(
        "tags", List.of(Map.of("key", "level", "value", "WARNING")), "ruleNames", List.of("service_resp_time_rule"),
        "layer", "GENERAL", "keyword", "Response");
    private static final String INTROSPECTION = "{__schema {queryType {name} types {name kind enumValues {name} "
        + "fields(includeDeprecated: true) {name args {name type {...T}} type {...T}} inputFields {name type {...T}}}}} "
        + "fragment T on __Type {kind name ofType {kind name ofType {kind name ofType {kind name ofType {kind name "
        + "ofType {kind name}}}}}}";

    private final Oap oap;
    private final Names names;
    private final Map<String, JsonObject> types = new HashMap<>();
    private final List<JsonObject> queries = new ArrayList<>();
    // Asked in every round: a storage serves only some of them, so no other one adds to their calls
    private final List<JsonObject> traceSearches = new ArrayList<>();
    private final Answers answers;

    GraphqlQueries(final Oap oap, final Names names) {
        this.oap = oap;
        this.names = names;
        answers = new Answers(oap, NEVER_ANSWER);
    }

    @Override
    public String name() {
        return "graphql";
    }

    @Override
    public long periodMillis() {
        return 500;
    }

    @Override
    public Answers answers() {
        return answers;
    }

    @Override
    public int send(final int round) throws Exception {
        if (queries.isEmpty()) {
            introspect();
        }
        final List<JsonObject> asked = new ArrayList<>(traceSearches);
        for (int i = 0; i < PER_ROUND; i++) {
            asked.add(queries.get((round * PER_ROUND + i) % queries.size()));
        }
        int sent = 0;
        for (int i = 0; i < asked.size(); i++) {
            sent += ask(asked.get(i), names.entity((round + i) % 2 == 0 ? "GENERAL" : null)) ? 1 : 0;
        }
        return sent;
    }

    private void introspect() throws Exception {
        final JsonObject schema = Oap.parse(post(INTROSPECTION, new JsonObject()).body())
                                     .getAsJsonObject().getAsJsonObject("data").getAsJsonObject("__schema");
        schema.getAsJsonArray("types").forEach(
            type -> types.put(type.getAsJsonObject().get("name").getAsString(), type.getAsJsonObject()));
        final JsonElement tracesV2 = Oap.parse(post("{r: hasQueryTracesV2Support}", new JsonObject()).body())
                                        .getAsJsonObject().getAsJsonObject("data").get("r");
        types.get(schema.getAsJsonObject("queryType").get("name").getAsString()).getAsJsonArray("fields").forEach(field -> {
            final String name = field.getAsJsonObject().get("name").getAsString();
            if (name.startsWith("queryBasicTraces") || name.equals("queryTraces")) {
                if (name.equals("queryTraces") == tracesV2.getAsBoolean()) {
                    traceSearches.add(field.getAsJsonObject());
                }
            } else if (!SKIPPED.contains(name)) {
                queries.add(field.getAsJsonObject());
            }
        });
    }

    private HttpResponse<String> post(final String query, final JsonElement variables) throws Exception {
        return oap.post(12800, "/graphql", "application/json",
                        Oap.GSON.toJson(Map.of("query", query, "variables", variables)));
    }

    private boolean ask(final JsonObject query, final Names.Entity entity) throws Exception {
        final String name = query.get("name").getAsString();
        final StringBuilder declared = new StringBuilder();
        final StringBuilder passed = new StringBuilder();
        final Map<String, Object> variables = new LinkedHashMap<>();
        for (final JsonElement argument : query.getAsJsonArray("args")) {
            final String argumentName = argument.getAsJsonObject().get("name").getAsString();
            final JsonObject type = argument.getAsJsonObject().getAsJsonObject("type");
            final Object value = value(argumentName, type, entity, name);
            if (value == null && "NON_NULL".equals(type.get("kind").getAsString())) {
                answers.notAsked(name, "nothing known for " + argumentName);
                return false;
            }
            if (value != null) {
                declared.append(declared.length() == 0 ? "" : ", ").append('$').append(argumentName).append(": ")
                        .append(written(type));
                passed.append(passed.length() == 0 ? "" : ", ").append(argumentName).append(": $").append(argumentName);
                variables.put(argumentName, value);
            }
        }
        final String text = "query" + (declared.length() == 0 ? "" : "(" + declared + ")") + " {r: " + name
            + (passed.length() == 0 ? "" : "(" + passed + ")") + selection(query.getAsJsonObject("type"), DEPTH) + "}";
        String error;
        try {
            final HttpResponse<String> response = post(text, Oap.GSON.toJsonTree(variables));
            error = response.statusCode() == 200 ? Oap.error(response.body()) : "HTTP " + response.statusCode();
        } catch (IOException e) {
            error = e.toString();
        }
        return answers.asked(name, error);
    }

    private static JsonObject named(final JsonObject type) {
        JsonObject named = type;
        while (named.get("ofType") instanceof JsonObject) {
            named = named.getAsJsonObject("ofType");
        }
        return named;
    }

    private static String written(final JsonObject type) {
        switch (type.get("kind").getAsString()) {
            case "NON_NULL":
                return written(type.getAsJsonObject("ofType")) + "!";
            case "LIST":
                return "[" + written(type.getAsJsonObject("ofType")) + "]";
            default:
                return type.get("name").getAsString();
        }
    }

    private String selection(final JsonObject type, final int depth) {
        final JsonObject object = types.get(named(type).get("name").getAsString());
        if (!(object.get("fields") instanceof JsonArray)) {
            return "";
        }
        final StringBuilder fields = new StringBuilder();
        for (final JsonElement one : object.getAsJsonArray("fields")) {
            final JsonObject field = one.getAsJsonObject();
            final String name = field.get("name").getAsString();
            if (!field.getAsJsonArray("args").isEmpty() || "debuggingTrace".equals(name)) {
                continue;
            }
            final boolean leaf =
                !(types.get(named(field.getAsJsonObject("type")).get("name").getAsString()).get("fields") instanceof JsonArray);
            if (leaf) {
                fields.append(' ').append(name);
            } else if (depth > 1) {
                fields.append(' ').append(name).append(selection(field.getAsJsonObject("type"), depth - 1));
            }
        }
        return fields.length() == 0 ? " {__typename}" : " {" + fields.substring(1) + "}";
    }

    /**
     * @return a value for the argument or input field, null to leave an optional one out
     */
    private Object value(final String name, final JsonObject type, final Names.Entity entity, final String query) {
        final boolean required = "NON_NULL".equals(type.get("kind").getAsString());
        if (List.of("getAlarm", "queryAlarms").contains(query) && ALARM_FILTERS.containsKey(name)) {
            return ThreadLocalRandom.current().nextInt(3) == 0 ? ALARM_FILTERS.get(name) : null;
        }
        final JsonObject bare = required ? type.getAsJsonObject("ofType") : type;
        if ("LIST".equals(bare.get("kind").getAsString())) {
            final Object element = required ? value(name, required(bare.getAsJsonObject("ofType")), entity, query) : null;
            return element == null ? null : List.of(element);
        }
        final String typeName = bare.get("name").getAsString();
        final JsonObject definition = types.get(typeName);
        switch (typeName) {
            case "Duration":
                return Names.duration();
            case "Pagination":
                return Map.of("pageNum", 1, "pageSize", 20);
            case "ServiceCondition":
                return required || !query.contains("Traces")
                    ? Map.of("serviceName", query.contains("Conversation") ? "profile-ai-agent" : entity.service) : null;
            case "InstanceCondition":
                return required ? Map.of("serviceName", entity.service, "instanceName", entity.instance) : null;
            case "EndpointCondition":
                return required ? Map.of("serviceName", entity.service, "endpointName", entity.endpoint) : null;
            case "Entity":
                return Map.of("serviceName", entity.service, "normal", entity.normal);
            default:
                break;
        }
        if (definition.get("inputFields") instanceof JsonArray && !definition.getAsJsonArray("inputFields").isEmpty()) {
            if (!required && !"condition".equals(name)) {
                return null;
            }
            final Map<String, Object> input = new LinkedHashMap<>();
            for (final JsonElement one : definition.getAsJsonArray("inputFields")) {
                final JsonObject field = one.getAsJsonObject();
                final String fieldName = field.get("name").getAsString();
                final Object value = value(fieldName, field.getAsJsonObject("type"), entity, query);
                if (value != null) {
                    input.put(fieldName, value);
                }
            }
            return input;
        }
        if (definition.get("enumValues") instanceof JsonArray) {
            if (!required) {
                return null;
            }
            final JsonArray values = definition.getAsJsonArray("enumValues");
            return values.get(ThreadLocalRandom.current().nextInt(values.size())).getAsJsonObject().get("name").getAsString();
        }
        return scalar(name, typeName, required, entity, query);
    }

    private static JsonObject required(final JsonObject type) {
        if ("NON_NULL".equals(type.get("kind").getAsString())) {
            return type;
        }
        final JsonObject required = new JsonObject();
        required.addProperty("kind", "NON_NULL");
        required.add("ofType", type);
        return required;
    }

    private Object scalar(final String name, final String type, final boolean required, final Names.Entity entity,
                          final String query) {
        switch (name) {
            case "serviceId":
            case "serviceIds":
            case "clientServiceId":
            case "serverServiceId":
            case "ids":
            case "id":
                return entity.serviceId;
            case "serviceName":
            case "serviceCode":
                return entity.service;
            case "layer":
                return required || query.startsWith("list") ? entity.layer : null;
            case "serviceInstanceId":
                if ("getProcessTopology".equals(query)) {
                    return MetricSamples.meterInstanceId();
                }
                // Falls through: any instance will do for the others
            case "instanceId":
            case "instanceIds":
                return required && !entity.instanceId.isEmpty() ? entity.instanceId : required ? entity.serviceId + "_aQ==" : null;
            case "endpointId":
                return required ? entity.endpointId.isEmpty() ? entity.serviceId + "_aQ==" : entity.endpointId : null;
            case "traceId":
                return required ? names.id("skywalkingTraceId") : null;
            case "taskID":
                return names.id("profileTask");
            case "tagKey":
                return query.contains("Trace") ? "http.method" : "level";
            case "name":
            case "metricName":
                return metric(query, required);
            case "keyword":
                return required ? "" : null;
            case "expression":
                return "service_cpm";
            // Optional in the schema, but the server fails without them
            case "parentService":
                return "readSampledRecords".equals(query) ? entity.service : null;
            case "normal":
                return "readSampledRecords".equals(query) ? entity.normal : null;
            default:
                break;
        }
        if (!required) {
            return null;
        }
        switch (type) {
            case "Int":
            case "Long":
                return 10;
            case "Boolean":
                return false;
            default:
                return "unknown";
        }
    }

    private static String metric(final String query, final boolean required) {
        if (!required) {
            return null;
        }
        if (query.contains("Record")) {
            return "top_n_database_statement";
        }
        if (query.contains("Labeled") || query.contains("MultipleLinear")) {
            return "service_percentile";
        }
        if (query.contains("HeatMap") || query.contains("Thermodynamic")) {
            return "all_heatmap";
        }
        return query.contains("Instance") ? "service_instance_cpm" : query.contains("Endpoint") ? "endpoint_cpm" : "service_cpm";
    }
}
