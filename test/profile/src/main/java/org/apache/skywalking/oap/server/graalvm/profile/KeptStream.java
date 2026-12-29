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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * A gRPC stream that stays open from round to round, as Envoy and others keep theirs: opened for every message, its setup
 * would be recorded as a part of each. It is opened anew when it failed, and after a number of messages: opened only once, its
 * handler would run too few times for the coverage gate.
 *
 * @param <M> the message sent
 */
public final class KeptStream<M> {
    private final Function<StreamObserver<Object>, StreamObserver<M>> method;
    private final Oap oap;
    private final int messages;
    private StreamObserver<M> stream;
    private AtomicBoolean failed;
    private int sent;

    /**
     * @param messages after how many of them it is opened anew
     * @param method   opens the stream, a method of the service's stub
     */
    @SuppressWarnings("unchecked")
    public <R> KeptStream(final Oap oap, final int messages,
                          final Function<StreamObserver<R>, StreamObserver<M>> method) {
        this.oap = oap;
        this.messages = messages;
        this.method = answers -> method.apply((StreamObserver<R>) (StreamObserver<?>) answers);
    }

    /**
     * @param message builds the message, given whether it is the first of a stream, as only that one names its sender
     */
    public void send(final Function<Boolean, M> message) {
        if (stream != null && (sent == messages || failed.get())) {
            finish();
        }
        // Built first: a stream whose first message is missing would have no sender
        final M built = message.apply(stream == null);
        if (stream == null) {
            open();
        }
        try {
            stream.onNext(built);
        } catch (RuntimeException e) {
            stream.onError(e);
            stream = null;
            throw e;
        }
        sent++;
    }

    private void open() {
        final AtomicBoolean failure = new AtomicBoolean();
        final StreamObserver<Object> counted = oap.ignore();
        stream = method.apply(new StreamObserver<>() {
            @Override
            public void onNext(final Object value) {
            }

            @Override
            public void onError(final Throwable t) {
                failure.set(true);
                counted.onError(t);
            }

            @Override
            public void onCompleted() {
                counted.onCompleted();
            }
        });
        failed = failure;
        sent = 0;
    }

    /**
     * Completes the stream that is open.
     */
    public void finish() {
        if (stream != null && !failed.get()) {
            stream.onCompleted();
        }
        stream = null;
    }
}
