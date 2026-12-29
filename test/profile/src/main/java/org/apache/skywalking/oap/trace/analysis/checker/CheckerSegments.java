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

package org.apache.skywalking.oap.trace.analysis.checker;

import java.util.List;
import java.util.stream.Collectors;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;

/**
 * The segments of upstream's {@link CheckerFixtures}, which only its own package can read. Each is built for a branch of
 * the native trace rules.
 */
public final class CheckerSegments {
    /**
     * The start time every fixture counts from.
     */
    public static final long START = 1_700_000_000_000L;

    private CheckerSegments() {
    }

    public static List<SegmentObject> all() {
        return CheckerFixtures.all().stream().map(CheckerFixtures.CheckerFixture::getSegment).collect(Collectors.toList());
    }
}
