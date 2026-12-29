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

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What became of each query of one kind: it answered at least once, never did, or was never asked, as the OAP has nothing of
 * the kind it is about.
 */
final class Answers {
    private final Map<String, String> errors = new TreeMap<>();
    private final Map<String, String> unasked = new TreeMap<>();
    private final Oap oap;
    private final Set<String> neverAnswer;

    /**
     * @param oap         counts the queries, as calls
     * @param neverAnswer the queries of which that is known
     */
    Answers(final Oap oap, final Set<String> neverAnswer) {
        this.oap = oap;
        this.neverAnswer = neverAnswer;
    }

    /**
     * @param error null when the query answered
     * @return whether it did
     */
    boolean asked(final String query, final String error) {
        unasked.remove(query);
        if (error == null || !neverAnswer.contains(query)) {
            oap.calls.increment();
        }
        if (error == null) {
            oap.succeeded.increment();
            errors.put(query, "");
        } else {
            oap.error = query + ": " + error;
            if (!"".equals(errors.get(query))) {
                errors.put(query, error);
            }
        }
        return error == null;
    }

    void notAsked(final String query, final String reason) {
        if (!errors.containsKey(query)) {
            unasked.put(query, reason);
        }
    }

    boolean none() {
        return errors.values().stream().noneMatch(String::isEmpty);
    }

    /**
     * @return whether a query was asked and never answered, and nobody knew
     */
    boolean report(final String kind) {
        System.out.printf("%s: %d of %d queries answered%n", kind, errors.values().stream().filter(String::isEmpty).count(),
                          errors.size() + unasked.size());
        boolean unknown = false;
        for (final Map.Entry<String, String> query : errors.entrySet()) {
            if (!query.getValue().isEmpty()) {
                final boolean known = neverAnswer.contains(query.getKey());
                unknown |= !known;
                System.out.printf("  never answered%s: %s -> %s%n", known ? ", as known" : "", query.getKey(), query.getValue());
            }
        }
        unasked.forEach((query, reason) -> System.out.printf("  never asked: %s -> %s%n", query, reason));
        return unknown;
    }
}
