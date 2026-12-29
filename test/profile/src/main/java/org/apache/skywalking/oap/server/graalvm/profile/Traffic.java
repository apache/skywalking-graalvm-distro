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

/**
 * One kind of traffic, sent over and over at its own rate until the run ends. A scenario selects it by its name.
 *
 * <p>Traffic of another project is a public class with a public constructor without arguments, named in a jar's
 * {@code META-INF/services/org.apache.skywalking.oap.server.graalvm.profile.Traffic}.
 */
public interface Traffic {
    String name();

    long periodMillis();

    /**
     * Called once before the first round.
     */
    default void connect(final Oap oap) throws Exception {
    }

    /**
     * @param round counts up from 0, so counters can grow with it
     * @return the items sent
     */
    int send(int round) throws Exception;

    /**
     * Called once after the last round, to complete what is still open.
     */
    default void finish() throws Exception {
    }
}
