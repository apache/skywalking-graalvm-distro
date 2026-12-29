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

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The requests under {@code cases/queries}: MQE, PromQL, LogQL, TraceQL, Zipkin, the streaming queries and the AI agent
 * conversation routes. Each is a port, a path, its parameters or body, and variables ({@code ${service}}) that
 * {@link Names} fills; a request whose variable has no value yet waits for a later round.
 */
final class HttpQueries implements Traffic {
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^}]+)}");
    private static final int PER_ROUND = 15;

    private final Oap oap;
    private final Names names;
    private final List<Map<String, Object>> requests = new ArrayList<>();
    private final Map<String, String> failures = new TreeMap<>();

    HttpQueries(final Oap oap, final Names names, final Path cases) throws IOException {
        this.oap = oap;
        this.names = names;
        for (final Path file : Samples.files(cases.resolve("queries"), ".yaml")) {
            final Map<String, Object> yaml = Samples.yaml(file);
            for (final Object request : Samples.list(yaml.get("requests"))) {
                final Map<String, Object> one = new LinkedHashMap<>(Samples.map(yaml.get("defaults")));
                one.putAll(Samples.map(request));
                requests.add(one);
            }
        }
    }

    @Override
    public String name() {
        return "http queries";
    }

    @Override
    public long periodMillis() {
        return 500;
    }

    /**
     * @return the last error of each request that never answered as expected
     */
    Map<String, String> failures() {
        return failures;
    }

    @Override
    public int send(final int round) throws Exception {
        int sent = 0;
        for (int i = 0; i < PER_ROUND; i++) {
            final Map<String, Object> request = requests.get((round * PER_ROUND + i) % requests.size());
            final String title = request.get("port") + Samples.text(request.get("path"))
                + (request.containsKey("body") ? " " + request.get("body") : " " + request.getOrDefault("params", ""));
            final String error = ask(request);
            if (error == null) {
                failures.put(title, "");
                sent++;
            } else if (!"".equals(failures.get(title))) {
                failures.put(title, error);
            }
        }
        return sent;
    }

    private String ask(final Map<String, Object> request) throws Exception {
        String error = null;
        // Not every service has an instance or an endpoint: look for one that has what the request names
        for (int i = 0; i < 20; i++) {
            try {
                return ask(request, names.entity(Samples.text(request.getOrDefault("layer", "GENERAL"))));
            } catch (UnknownValueException e) {
                error = e.getMessage();
            }
        }
        return error;
    }

    private String ask(final Map<String, Object> request, final Names.Entity entity) throws Exception {
        final int port = Integer.parseInt(Samples.text(request.get("port")));
        final HttpResponse<String> response;
        // A path takes a value as one segment
        final String path = fill(Samples.text(request.get("path")), entity, Escape.URL);
        if (request.containsKey("body")) {
            response = oap.post(port, path, "application/json", fill(Samples.text(request.get("body")), entity, Escape.JSON));
        } else {
            final Map<String, String> params = new LinkedHashMap<>();
            for (final Map.Entry<String, Object> param : Samples.map(request.get("params")).entrySet()) {
                params.put(param.getKey(), fill(Samples.text(param.getValue()), entity, Escape.NONE));
            }
            response = oap.get(port, path, params);
        }
        final List<Object> expected = request.containsKey("status") ? Samples.list(request.get("status")) : List.of(200);
        if (!expected.contains(response.statusCode())) {
            return "HTTP " + response.statusCode() + " " + cut(response.body());
        }
        final String body = response.body();
        // GraphQL and the Prometheus style APIs answer an error with 200
        return body.contains("\"errors\":[") || body.contains("\"status\":\"error\"") ? cut(body) : null;
    }

    private static String cut(final String body) {
        return body.substring(0, Math.min(200, body.length())).replace('\n', ' ');
    }

    private enum Escape { NONE, URL, JSON }

    private static final class UnknownValueException extends Exception {
        private static final long serialVersionUID = 1L;

        private UnknownValueException(final String variable) {
            super("nothing known for ${" + variable + "}");
        }
    }

    private String fill(final String text, final Names.Entity entity, final Escape escape) throws UnknownValueException {
        final Matcher variable = VARIABLE.matcher(text);
        final StringBuilder filled = new StringBuilder();
        while (variable.find()) {
            String value = value(variable.group(1), entity);
            if (value == null || value.isEmpty()) {
                throw new UnknownValueException(variable.group(1));
            }
            if (escape == Escape.URL) {
                value = Oap.encode(value);
            } else if (escape == Escape.JSON) {
                final String quoted = Oap.GSON.toJson(value);
                value = quoted.substring(1, quoted.length() - 1);
            }
            variable.appendReplacement(filled, Matcher.quoteReplacement(value));
        }
        return variable.appendTail(filled).toString();
    }

    private String value(final String variable, final Names.Entity entity) {
        final long now = System.currentTimeMillis();
        final long before = now - 900_000;
        switch (variable) {
            case "layer":
                return entity.layer;
            case "service":
                return entity.service;
            case "serviceId":
                return entity.serviceId;
            case "normal":
                return String.valueOf(entity.normal);
            case "instance":
                return entity.instance;
            case "instanceId":
                return entity.instanceId;
            case "endpoint":
                return entity.endpoint;
            case "endpointId":
                return entity.endpointId;
            case "start":
                return String.valueOf(before / 1000);
            case "end":
                return String.valueOf(now / 1000);
            case "startMillis":
                return String.valueOf(before);
            case "endMillis":
                return String.valueOf(now);
            case "startNanos":
                return before + "000000";
            case "endNanos":
                return now + "000000";
            case "startMinute":
                return Names.minute(before);
            case "endMinute":
                return Names.minute(now);
            default:
                return variable.startsWith("metric:") ? names.metric(variable.substring(7)) : names.id(variable);
        }
    }
}
