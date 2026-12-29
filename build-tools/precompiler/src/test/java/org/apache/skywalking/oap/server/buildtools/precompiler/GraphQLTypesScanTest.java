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
 */

package org.apache.skywalking.oap.server.buildtools.precompiler;

import java.util.List;
import org.apache.skywalking.oap.query.graphql.resolver.AsyncProfilerQuery;
import org.apache.skywalking.oap.query.graphql.resolver.EBPFProcessProfilingQuery;
import org.apache.skywalking.oap.query.graphql.resolver.MetricsQuery;
import org.apache.skywalking.oap.server.core.profiling.ebpf.EBPFProfilingQueryService;
import org.apache.skywalking.oap.server.core.query.input.AsyncProfilerAnalyzatonRequest;
import org.apache.skywalking.oap.server.core.query.type.AsyncProfilerStackTree;
import org.apache.skywalking.oap.server.core.query.type.HeatMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * graphql-java-tools creates a query's input, and reads its answer, by the class in the resolver's signature: one the
 * schema names differently, or nests in another class, is not found by the schema's type names.
 */
class GraphQLTypesScanTest {

    @Test
    void theTypesOfAResolversSignaturesAreScannedWhateverTheSchemaCallsThem() {
        final List<String> types = ClasspathScans.scanResolverTypes(
            List.of(AsyncProfilerQuery.class.getName(), EBPFProcessProfilingQuery.class.getName(),
                MetricsQuery.class.getName()));
        for (final Class<?> type : List.of(
            AsyncProfilerAnalyzatonRequest.class, AsyncProfilerStackTree.class, HeatMap.HeatMapColumn.class)) {
            assertTrue(types.contains(type.getName()), type + " is not in " + types);
        }
        assertFalse(types.contains(EBPFProfilingQueryService.class.getName()), "a resolver's service is no query's type");
    }
}
