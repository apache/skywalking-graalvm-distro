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

package org.apache.skywalking.oap.server.graalvm.mal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.skywalking.oap.meter.analyzer.v2.compiler.MALClassGenerator;
import org.apache.skywalking.oap.meter.analyzer.v2.dsl.MalFilter;
import org.apache.skywalking.oap.server.graalvm.rules.CompiledMalFilter;
import org.apache.skywalking.oap.server.graalvm.rules.CompiledRules;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@code filter} of every MAL rule file keeps and drops the samples a fresh compile of it does: the comparison tests
 * of the files run their expressions only.
 */
class MalFilterComparisonTest {
    private static final Pattern QUOTED = Pattern.compile("'([^']*)'");

    @TestFactory
    Stream<DynamicTest> everyFilterDecidesAsAFreshCompile() {
        return CompiledRules.malFilters().stream()
            .map(filter -> DynamicTest.dynamicTest(filter.getSource(), () -> compare(filter)));
    }

    private static void compare(final CompiledMalFilter filter) throws Exception {
        final MalFilter fresh = new MALClassGenerator().compileFilter(filter.getLiteral());
        final MalFilter compiled = filter.getCompiled().get();
        final Set<Boolean> decisions = new HashSet<>();
        for (final Map<String, String> labels : labelSets(filter.getLiteral())) {
            final boolean kept = fresh.test(labels);
            assertEquals(kept, compiled.test(labels), () -> filter.getLiteral() + " on " + labels);
            decisions.add(kept);
        }
        assertEquals(Set.of(true, false), decisions, () -> "the labels tried are all kept or all dropped by " + filter.getLiteral());
    }

    /**
     * @return every combination of the labels the filter reads, each absent, blank, of another value, and of each value the
     *     filter names
     */
    private static List<Map<String, String>> labelSets(final String literal) {
        final List<String> values = new ArrayList<>(List.of(" ", "other"));
        QUOTED.matcher(literal).results().map(MatchResult::group).map(quoted -> quoted.substring(1, quoted.length() - 1))
              .distinct().forEach(values::add);
        List<Map<String, String>> sets = List.of(Map.of());
        for (final String label : MALScriptComparisonBase.referencedLabels(literal)) {
            final List<Map<String, String>> expanded = new ArrayList<>(sets);
            for (final Map<String, String> set : sets) {
                for (final String value : values) {
                    final Map<String, String> with = new HashMap<>(set);
                    with.put(label, value);
                    expanded.add(with);
                }
            }
            sets = expanded;
        }
        return sets;
    }
}
