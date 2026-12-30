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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.skywalking.oap.server.graalvm.CarriedRuleFiles;
import org.apache.skywalking.oap.server.graalvm.rules.RuleCatalog;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Staleness detector for pre-compiled YAML rule files.
 *
 * <p>Tracks all YAML files that feed into the precompiler: MAL
 * (meter-analyzer-config, otel-rules), LAL (log-mal-rules), envoy,
 * telegraf, and zabbix rules.
 *
 * <p>This test compares the SHA-256 hash of each tracked YAML file
 * against the recorded hash in {@code precompiled-yaml-sha256.properties}.
 * If any file's content has changed (e.g. after a {@code skywalking/}
 * submodule update), the test fails with a clear list of which files
 * changed and need their comparison tests regenerated.
 *
 * <p><b>AI workflow</b>: Before starting MAL test work, run this test
 * first. If it passes, all existing tests are up-to-date. If it fails,
 * re-read only the changed YAML files, regenerate their test classes,
 * then update the SHA-256 in the properties file.
 *
 * @see MALScriptComparisonBase
 */
class PrecompiledYamlStalenessTest {

    private static final String PROPS_RESOURCE = "precompiled-yaml-sha256.properties";
    /** Every file upstream has in the rule directories: {@code ImmigrationScopeTest} holds it to the submodule. */
    private static final String INVENTORY_RESOURCE = "rule-file-inventory.properties";

    @Test
    void allTrackedYamlFilesMatchRecordedSha256() throws Exception {
        Properties props = loadProperties(PROPS_RESOURCE);
        assertTrue(!props.isEmpty(),
            PROPS_RESOURCE + " is empty or not found");

        List<String> mismatches = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        for (String yamlPath : props.stringPropertyNames()) {
            String expectedSha = props.getProperty(yamlPath).trim();
            String actualSha = computeSha256(yamlPath);

            if (actualSha == null) {
                missing.add(yamlPath);
            } else if (!expectedSha.equals(actualSha)) {
                mismatches.add(String.format(
                    "  %s%n    expected: %s%n    actual:   %s",
                    yamlPath, expectedSha, actualSha));
            }
        }

        StringBuilder msg = new StringBuilder();
        if (!mismatches.isEmpty()) {
            msg.append("Pre-compiled YAML files changed (regenerate corresponding tests):\n");
            for (String m : mismatches) {
                msg.append(m).append('\n');
            }
        }
        if (!missing.isEmpty()) {
            msg.append("Pre-compiled YAML files not found on classpath:\n");
            for (String m : missing) {
                msg.append("  ").append(m).append('\n');
            }
        }

        if (msg.length() > 0) {
            fail(msg.toString());
        }
    }

    @Test
    void everyRuleFileHasARecordedSha256() throws Exception {
        final Properties recorded = loadProperties(PROPS_RESOURCE);
        final List<String> untracked = yamlRuleFiles().filter(file -> !recorded.containsKey(file)).toList();
        assertEquals(List.of(), untracked, "rule files without a hash in " + PROPS_RESOURCE);
    }

    @Test
    void everyMalFileWithRulesHasAComparisonTest() throws Exception {
        final String tests;
        try (Stream<Path> sources = Files.list(Path.of("src/test/java", getClass().getPackageName().split("\\.")))) {
            tests = sources.filter(source -> source.toString().endsWith("Test.java"))
                .map(PrecompiledYamlStalenessTest::read)
                .filter(source -> source.contains("@TestFactory") && source.contains("generateComparisonTests("))
                .collect(Collectors.joining());
        }
        final List<String> malDirectories = Stream.concat(RuleCatalog.malRules().stream(), Stream.of(RuleCatalog.ZABBIX_RULES))
            .map(catalog -> catalog.getDirectory() + "/").toList();
        final List<String> untested = yamlRuleFiles()
            .filter(file -> malDirectories.stream().anyMatch(file::startsWith))
            .filter(file -> !tests.contains('"' + file + '"'))
            .filter(PrecompiledYamlStalenessTest::hasRules)
            .toList();
        assertEquals(List.of(), untested, "MAL rule files no test of this package names");
    }

    private Stream<String> yamlRuleFiles() throws IOException {
        final Properties inventory = loadProperties(INVENTORY_RESOURCE);
        assertFalse(inventory.isEmpty(), INVENTORY_RESOURCE + " is empty or not found");
        return Stream.concat(inventory.stringPropertyNames().stream(), RuleCatalog.RULE_FILES.stream())
            .filter(CarriedRuleFiles::isRuleFileName).sorted();
    }

    /** A file of comments only holds none. */
    private static boolean hasRules(final String malFile) {
        try (InputStream is = PrecompiledYamlStalenessTest.class.getClassLoader().getResourceAsStream(malFile)) {
            assertNotNull(is, "rule file not on the class path: " + malFile);
            return new Yaml().load(is) != null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(final Path source) {
        try {
            return Files.readString(source);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Properties loadProperties(final String resource) throws IOException {
        Properties props = new Properties();
        try (InputStream is = getClass().getClassLoader()
                .getResourceAsStream(resource)) {
            if (is != null) {
                props.load(is);
            }
        }
        return props;
    }

    private String computeSha256(final String resourcePath) {
        try (InputStream is = getClass().getClassLoader()
                .getResourceAsStream(resourcePath)) {
            if (is == null) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = is.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (IOException | NoSuchAlgorithmException e) {
            return null;
        }
    }
}
