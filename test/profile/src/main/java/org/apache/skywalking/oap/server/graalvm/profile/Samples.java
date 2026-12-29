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
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;

/**
 * The input samples upstream's rule tests are written with, and this directory's own in the same format.
 */
final class Samples {
    private Samples() {
    }

    static Map<String, Object> yaml(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new Yaml().load(in);
        }
    }

    /**
     * @return every file of the directory and below with the suffix, sorted; empty without the directory
     */
    static List<Path> files(final Path dir, final String suffix) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(suffix)).sorted().collect(Collectors.toList());
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(final Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    /**
     * @return the list, or the one value as a list
     */
    static List<Object> list(final Object value) {
        return value == null ? List.of() : value instanceof List ? new ArrayList<>((List<?>) value) : List.of(value);
    }

    static String text(final Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
