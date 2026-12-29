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

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;

/**
 * The OAP under recording: its gRPC channel and its HTTP ports. Every kind of traffic has one of its own, which counts what
 * became of its calls.
 */
public final class Oap {
    static final Gson GSON = new Gson();

    public final String host;
    public final ManagedChannel channel;
    final LongAdder calls = new LongAdder();
    final LongAdder succeeded = new LongAdder();
    volatile String error = "";
    private final HttpClient http;

    Oap(final String host) {
        // A stream that is never answered would keep every message in the retry buffer
        this(host, ManagedChannelBuilder.forAddress(host, 11800).usePlaintext().disableRetry()
                                        .maxInboundMessageSize(1 << 26).build(),
             HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build());
    }

    private Oap(final String host, final ManagedChannel channel, final HttpClient http) {
        this.host = host;
        this.channel = channel;
        this.http = http;
    }

    /**
     * The same OAP, for one kind of traffic.
     */
    Oap counted() {
        return new Oap(host, channel, http);
    }

    /**
     * An observer that only counts whether the call succeeded.
     */
    public <T> StreamObserver<T> ignore() {
        calls.increment();
        return new StreamObserver<>() {
            @Override
            public void onNext(final T value) {
            }

            @Override
            public void onError(final Throwable t) {
                error = String.valueOf(t);
            }

            @Override
            public void onCompleted() {
                succeeded.increment();
            }
        };
    }

    /**
     * What a body tells of an error: GraphQL and the Prometheus style APIs answer one with 200, and so do MQE and the log
     * query, in their result. A stream has begun with 200 when it fails, and ends with another event than the trailer.
     *
     * @return null without an error
     */
    static String error(final String body) {
        if (body.startsWith("{\"header\":")) {
            final String last = body.strip().substring(body.strip().lastIndexOf('\n') + 1);
            return object(parse(last)).has("trailer") ? null : "the stream ended with " + cut(last);
        }
        final JsonObject answer = object(parse(body));
        final boolean failed = answer.has("errors") || "error".equals(text(answer, "status"))
            || object(answer.get("data")).entrySet().stream().map(field -> object(field.getValue()))
                                         .anyMatch(r -> !(text(r, "error") + text(r, "errorReason")).isEmpty());
        return failed ? cut(body) : null;
    }

    static String cut(final String body) {
        return body.substring(0, Math.min(200, body.length())).replace('\n', ' ');
    }

    /**
     * @return the text of the field, empty without one
     */
    static String text(final JsonObject object, final String field) {
        return object.get(field) instanceof JsonPrimitive ? object.get(field).getAsString() : "";
    }

    private static JsonObject object(final JsonElement element) {
        return element instanceof JsonObject ? element.getAsJsonObject() : new JsonObject();
    }

    /**
     * Asks a GraphQL query or mutation that has to succeed.
     *
     * @return the data of the answer
     */
    public JsonObject graphql(final String query, final Map<String, ?> variables) throws Exception {
        final String body = post(12800, "/graphql", "application/json",
                                 GSON.toJson(Map.of("query", query, "variables", variables))).body();
        final JsonObject answer = object(parse(body));
        if (error(body) != null || !answer.has("data")) {
            throw new IOException(query + ": " + cut(body));
        }
        return answer.getAsJsonObject("data");
    }

    /**
     * Sends a body a receiver has to accept.
     */
    public void send(final int port, final String path, final String contentType, final byte[] body) throws Exception {
        send(port, path, contentType, body, answer -> true);
    }

    /**
     * @param accepted whether the body of an answer with a 2xx status says so too
     */
    void send(final int port, final String path, final String contentType, final byte[] body,
              final Predicate<String> accepted) throws Exception {
        calls.increment();
        final HttpResponse<String> response = send(HttpRequest.newBuilder(uri(port, path)).header("Content-Type", contentType)
                                                              .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
        if (response.statusCode() / 100 != 2 || !accepted.test(response.body())) {
            throw new IOException(path + " as " + contentType + ": HTTP " + response.statusCode() + " " + response.body());
        }
        succeeded.increment();
    }

    HttpResponse<String> post(final int port, final String path, final String contentType, final String body)
        throws Exception {
        return send(HttpRequest.newBuilder(uri(port, path)).header("Content-Type", contentType)
                               .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    HttpResponse<String> get(final int port, final String path, final Map<String, String> params) throws Exception {
        final StringBuilder query = new StringBuilder();
        params.forEach((k, v) -> query.append(query.length() == 0 ? '?' : '&').append(encode(k)).append('=').append(encode(v)));
        return send(HttpRequest.newBuilder(uri(port, path + query)).header("Accept", "application/json").GET());
    }

    /**
     * @return the parsed answer, or null when it is not JSON or not a success
     */
    JsonElement getJson(final int port, final String path, final Map<String, String> params) throws Exception {
        final HttpResponse<String> response = get(port, path, params);
        return response.statusCode() == 200 ? parse(response.body()) : null;
    }

    static JsonElement parse(final String body) {
        try {
            return JsonParser.parseString(body);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String encode(final String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private HttpResponse<String> send(final HttpRequest.Builder request) throws Exception {
        return http.send(request.timeout(Duration.ofSeconds(60)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(final int port, final String path) {
        return URI.create("http://" + host + ":" + port + path);
    }
}
