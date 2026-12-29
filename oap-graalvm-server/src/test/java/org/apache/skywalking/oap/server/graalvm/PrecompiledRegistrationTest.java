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

package org.apache.skywalking.oap.server.graalvm;

import com.google.common.collect.ImmutableSet;
import com.google.common.reflect.ClassPath;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.apache.skywalking.oap.server.core.analysis.FunctionCategory;
import org.apache.skywalking.oap.server.core.analysis.ISourceDecorator;
import org.apache.skywalking.oap.server.core.analysis.SourceDispatcher;
import org.apache.skywalking.oap.server.core.analysis.Stream;
import org.apache.skywalking.oap.server.core.analysis.meter.function.AcceptableValue;
import org.apache.skywalking.oap.server.core.analysis.meter.function.MeterFunction;
import org.apache.skywalking.oap.server.core.annotation.AnnotationScan;
import org.apache.skywalking.oap.server.core.source.DefaultScopeDefine;
import org.apache.skywalking.oap.server.core.source.ISource;
import org.apache.skywalking.oap.server.core.source.ScopeDeclaration;
import org.apache.skywalking.oap.server.graalvm.rules.CompiledMalExpression;
import org.apache.skywalking.oap.server.graalvm.rules.CompiledMalFilter;
import org.apache.skywalking.oap.server.graalvm.rules.CompiledRules;
import org.apache.skywalking.oap.server.graalvm.rules.LalRule;
import org.apache.skywalking.oap.server.graalvm.rules.MalFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Verifies that the manifests and the rule registry the precompiler produced are complete
 * and consistent. Checks:
 * 1. Manifest contents match live Guava ClassPath scan (for hardcoded classes)
 * 2. All OAL-generated classes are loadable and properly annotated
 * 3. DefaultScopeDefine initializes correctly from manifests
 * 4. Source -> Dispatcher -> Metrics chain is consistent
 */
class PrecompiledRegistrationTest {

    private static final String OAL_RT_PACKAGE =
        "org.apache.skywalking.oap.server.core.source.oal.rt.";

    @BeforeAll
    static void initScopeDefine() throws Exception {
        DefaultScopeDefine.reset();
        AnnotationScan scopeScan = new AnnotationScan();
        scopeScan.registerListener(new DefaultScopeDefine.Listener());
        scopeScan.scan();
    }

    @AfterAll
    static void cleanUp() {
        DefaultScopeDefine.reset();
    }

    // =========================================================================
    // 1. Manifest vs Guava ClassPath comparison (hardcoded classes only)
    // =========================================================================

    @Test
    void scopeDeclarationManifestMatchesClasspath() throws Exception {
        Set<String> manifest = readManifestAsSet("META-INF/annotation-scan/ScopeDeclaration.txt");
        Set<String> scanned = guavaScanAnnotation(ScopeDeclaration.class);
        assertFalse(manifest.isEmpty(), "ScopeDeclaration manifest is empty");
        assertEquals(scanned, manifest,
            "ScopeDeclaration manifest does not match classpath scan");
    }

    @Test
    void hardcodedStreamManifestMatchesClasspath() throws Exception {
        Set<String> manifest = readManifestAsSet("META-INF/annotation-scan/Stream.txt");
        Set<String> scanned = guavaScanAnnotation(Stream.class);
        // Filter out OAL-generated classes from Guava scan
        scanned.removeIf(name -> name.startsWith(OAL_RT_PACKAGE));
        assertFalse(manifest.isEmpty(), "Stream manifest is empty");
        assertEquals(scanned, manifest,
            "Hardcoded @Stream manifest does not match classpath scan");
    }

    @Test
    void sourceDispatcherManifestMatchesClasspath() throws Exception {
        Set<String> manifest = readManifestAsSet("META-INF/annotation-scan/SourceDispatcher.txt");
        Set<String> scanned = guavaScanInterface(SourceDispatcher.class);
        // Filter out OAL-generated dispatchers from Guava scan
        scanned.removeIf(name -> name.startsWith(OAL_RT_PACKAGE));
        assertFalse(manifest.isEmpty(), "SourceDispatcher manifest is empty");
        assertEquals(scanned, manifest,
            "SourceDispatcher manifest does not match classpath scan");
    }

    @Test
    void sourceDecoratorManifestMatchesClasspath() throws Exception {
        Set<String> manifest = readManifestAsSet("META-INF/annotation-scan/ISourceDecorator.txt");
        Set<String> scanned = guavaScanInterface(ISourceDecorator.class);
        assertFalse(manifest.isEmpty(), "ISourceDecorator manifest is empty");
        assertEquals(scanned, manifest,
            "ISourceDecorator manifest does not match classpath scan");
    }

    // =========================================================================
    // 1b. The registry's meter functions vs Guava ClassPath comparison
    // =========================================================================

    @Test
    void functionNamesMatchClasspath() throws Exception {
        Set<String> scanned = new TreeSet<>();
        for (FunctionCategory category : FunctionCategory.values()) {
            for (String name : guavaScanAnnotation(category.getAnnotationClass())) {
                scanned.add(FunctionCategory.uniqueFunctionName(Class.forName(name)));
            }
        }
        assertEquals(scanned, new TreeSet<>(FunctionCategory.allUniqueFunctionNames()),
            "Function names manifest does not match classpath scan");
    }

    @Test
    void meterFunctionsMatchClasspath() throws Exception {
        Map<String, String> registry = new HashMap<>();
        CompiledRules.meterFunctions().forEach((name, clazz) -> registry.put(name, clazz.getName()));
        assertFalse(registry.isEmpty(), "The meter functions of the rule registry are empty");
        assertEquals(guavaScanMeterFunctions(), registry,
            "The meter functions of the rule registry do not match the classpath scan");
    }

    @Test
    void meterFunctionsHaveTheExpectedFunctions() {
        Map<String, Class<? extends AcceptableValue>> functions = CompiledRules.meterFunctions();

        // Verify well-known meter functions exist
        String[] expectedFunctions = {
            "apdex",
            "avg", "avgLabeled", "avgHistogram", "avgHistogramPercentile",
            "latest", "latestLabeled",
            "max", "maxLabeled", "min", "minLabeled",
            "percent",
            "sum", "sumLabeled", "sumHistogram", "sumHistogramPercentile",
            "sumPerMin", "sumPerMinLabeled"
        };
        for (String fn : expectedFunctions) {
            assertTrue(functions.containsKey(fn),
                "Missing expected meter function: " + fn);
        }
        assertEquals(expectedFunctions.length, functions.size(),
            "The rule registry should have exactly " + expectedFunctions.length + " meter functions");
    }

    @Test
    void meterFunctionsAreAnnotatedWithTheirName() {
        CompiledRules.meterFunctions().forEach((functionName, clazz) -> {
            assertTrue(clazz.isAnnotationPresent(MeterFunction.class),
                "MeterFunction class " + clazz.getName() + " should have @MeterFunction annotation");
            assertEquals(functionName, clazz.getAnnotation(MeterFunction.class).functionName(),
                "functionName mismatch for " + clazz.getName());
        });
    }

    // =========================================================================
    // 2. OAL-generated classes: loadable and properly annotated
    // =========================================================================

    @Test
    void allOalMetricsClassesLoadAndHaveStreamAnnotation() throws Exception {
        List<String> classes = classNames(oalMetrics());
        assertFalse(classes.isEmpty(), "OAL metrics manifest is empty");
        for (String className : classes) {
            Class<?> clazz = Class.forName(className);
            assertTrue(clazz.isAnnotationPresent(Stream.class),
                "OAL metrics class missing @Stream: " + className);
        }
    }

    @Test
    void allOalDispatcherClassesLoadAndImplementInterface() throws Exception {
        List<String> classes = classNames(oalDispatchers());
        assertFalse(classes.isEmpty(), "OAL dispatcher manifest is empty");
        for (String className : classes) {
            Class<?> clazz = Class.forName(className);
            assertTrue(SourceDispatcher.class.isAssignableFrom(clazz),
                "OAL dispatcher doesn't implement SourceDispatcher: " + className);
        }
    }

    // =========================================================================
    // 3. Scope registration verification
    // =========================================================================

    @Test
    void allDeclaredScopesRegisteredInDefaultScopeDefine() throws Exception {
        List<String> classes = readManifest("META-INF/annotation-scan/ScopeDeclaration.txt");
        for (String className : classes) {
            Class<?> clazz = Class.forName(className);
            ScopeDeclaration decl = clazz.getAnnotation(ScopeDeclaration.class);
            assertNotNull(decl, "Missing @ScopeDeclaration on " + className);

            String registeredName = DefaultScopeDefine.nameOf(decl.id());
            assertEquals(decl.name(), registeredName,
                "Scope name mismatch for id=" + decl.id() + " on " + className);
        }
    }

    @Test
    void wellKnownScopesAreRegistered() {
        // Verify essential scopes exist after manifest-based initialization
        assertNotNull(DefaultScopeDefine.nameOf(DefaultScopeDefine.SERVICE));
        assertNotNull(DefaultScopeDefine.nameOf(DefaultScopeDefine.SERVICE_INSTANCE));
        assertNotNull(DefaultScopeDefine.nameOf(DefaultScopeDefine.ENDPOINT));
    }

    // =========================================================================
    // 4. Source -> Dispatcher -> Metrics chain
    // =========================================================================

    @Test
    void allStreamAnnotationsReferenceValidScopes() throws Exception {
        // Check hardcoded @Stream classes
        List<String> hardcoded = readManifest("META-INF/annotation-scan/Stream.txt");
        for (String className : hardcoded) {
            Class<?> clazz = Class.forName(className);
            Stream stream = clazz.getAnnotation(Stream.class);
            assertNotNull(stream, "Missing @Stream on " + className);
            assertScopeExists(stream.scopeId(), className);
        }

        // Check OAL-generated @Stream classes
        List<String> oalMetrics = classNames(oalMetrics());
        for (String className : oalMetrics) {
            Class<?> clazz = Class.forName(className);
            Stream stream = clazz.getAnnotation(Stream.class);
            assertNotNull(stream, "Missing @Stream on OAL class " + className);
            assertScopeExists(stream.scopeId(), className);
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void hardcodedDispatchersHaveDeclaredSourceScopes() throws Exception {
        List<String> dispatchers = readManifest("META-INF/annotation-scan/SourceDispatcher.txt");
        for (String className : dispatchers) {
            Class<?> clazz = Class.forName(className);
            Class<?> sourceType = extractSourceType(clazz);
            if (sourceType == null) {
                fail("Cannot extract source type from " + className);
            }
            ISource source = (ISource) sourceType.newInstance();
            int scopeId = source.scope();
            assertScopeExists(scopeId,
                className + " (source=" + sourceType.getSimpleName() + ")");
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void oalDispatchersHaveDeclaredSourceScopes() throws Exception {
        List<String> dispatchers = classNames(oalDispatchers());
        for (String className : dispatchers) {
            Class<?> clazz = Class.forName(className);
            Class<?> sourceType = extractSourceType(clazz);
            if (sourceType == null) {
                fail("Cannot extract source type from " + className);
            }
            ISource source = (ISource) sourceType.newInstance();
            int scopeId = source.scope();
            assertScopeExists(scopeId,
                className + " (source=" + sourceType.getSimpleName() + ")");
        }
    }

    @Test
    void knownScopesHaveDispatchersAndStreamMetrics() throws Exception {
        // Build scope -> dispatchers map from both hardcoded and OAL manifests
        Map<Integer, List<String>> scopeDispatchers = buildScopeDispatcherMap();

        // Build scope -> @Stream metrics map from both hardcoded and OAL manifests
        Map<Integer, List<String>> scopeStreams = buildScopeStreamMap();

        // Verify key scopes have both dispatchers and stream metrics
        int[] keyScopeIds = {
            DefaultScopeDefine.SERVICE,
            DefaultScopeDefine.ENDPOINT,
            DefaultScopeDefine.SERVICE_INSTANCE,
            DefaultScopeDefine.SERVICE_RELATION,
        };

        for (int scopeId : keyScopeIds) {
            String scopeName = DefaultScopeDefine.nameOf(scopeId);

            assertTrue(
                scopeDispatchers.containsKey(scopeId)
                    && !scopeDispatchers.get(scopeId).isEmpty(),
                "Scope " + scopeName + " (id=" + scopeId + ") has no dispatchers"
            );

            assertTrue(
                scopeStreams.containsKey(scopeId)
                    && !scopeStreams.get(scopeId).isEmpty(),
                "Scope " + scopeName + " (id=" + scopeId + ") has no @Stream metrics"
            );
        }
    }

    // =========================================================================
    // 5. MAL pre-compiled classes
    // =========================================================================

    @Test
    void malMeterClassManifestExistsAndIsNotEmpty() {
        Map<String, Class<?>> meters = CompiledRules.meterClasses();
        assertFalse(meters.isEmpty(), "The meter classes of the rule registry should not be empty");
        // Keyed by the metric name; the class is named by its lowercasing in the build's locale
        for (Map.Entry<String, Class<?>> meter : meters.entrySet()) {
            assertTrue(meter.getValue().getName().equalsIgnoreCase(
                "org.apache.skywalking.oap.server.core.analysis.meter.dynamic." + meter.getKey()),
                "A meter class is keyed by its metric name: " + meter.getKey());
        }
    }

    @Test
    void malMeterClassesAreLoadable() throws Exception {
        for (Class<?> clazz : CompiledRules.meterClasses().values()) {
            Object instance = clazz.getDeclaredConstructor().newInstance();
            assertNotNull(instance, "Should be able to instantiate: " + clazz.getName());
        }
    }

    @Test
    void malV2ManifestExistsAndPerFileConfigsAreReadable() {
        List<MalFile> files = CompiledRules.malFiles();
        assertFalse(files.isEmpty(), "The rule registry should hold MAL rule files");
        int totalExpressions = 0;
        for (MalFile file : files) {
            assertNotNull(file.getRule().getName(), "A MAL rule file has a name: " + file.getCatalog());
            if (file.getRule().getMetricsRules() != null) {
                totalExpressions += file.getRule().getMetricsRules().size();
            }
        }
        assertTrue(totalExpressions > 0, "The MAL rule files should contain expressions");
    }

    @Test
    void malV2ExpressionsAreLoadable() {
        List<CompiledMalExpression> expressions = CompiledRules.malExpressions();
        assertFalse(expressions.isEmpty(), "The MAL expressions of the rule registry should not be empty");
        for (CompiledMalExpression expression : expressions) {
            assertNotNull(expression.getCompiled().get(), "Should be able to instantiate the expression of "
                + expression.getMetricName() + " (" + expression.getSource() + ":" + expression.getLine() + ")");
        }
    }

    @Test
    void malV2FiltersAreLoadable() {
        List<CompiledMalFilter> filters = CompiledRules.malFilters();
        assertFalse(filters.isEmpty(), "The MAL filters of the rule registry should not be empty");
        for (CompiledMalFilter filter : filters) {
            assertNotNull(filter.getCompiled().get(), "Should be able to instantiate the filter "
                + filter.getLiteral() + " (" + filter.getSource() + ":" + filter.getLine() + ")");
        }
    }

    // =========================================================================
    // 6. LAL pre-compiled classes
    // =========================================================================

    @Test
    void lalV2ManifestExistsAndIsNotEmpty() {
        assertFalse(CompiledRules.lalRules().isEmpty(), "The LAL rules of the rule registry should not be empty");
    }

    @Test
    void lalV2ClassesAreLoadable() {
        for (LalRule rule : CompiledRules.lalRules()) {
            assertNotNull(rule.getExpression().get(), "Should be able to instantiate LAL rule: " + rule.getName());
        }
    }

    private static List<String> classNames(List<Class<?>> classes) {
        return classes.stream().map(Class::getName).collect(Collectors.toList());
    }

    private static List<Class<?>> oalMetrics() {
        return CompiledRules.oalScripts().stream().flatMap(s -> s.getMetrics().stream()).collect(Collectors.toList());
    }

    private static List<Class<?>> oalDispatchers() {
        return CompiledRules.oalScripts().stream().flatMap(s -> s.getDispatchers().stream())
                            .collect(Collectors.toList());
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static void assertScopeExists(int scopeId, String context) {
        try {
            DefaultScopeDefine.nameOf(scopeId);
        } catch (Exception e) {
            fail("Invalid scope id=" + scopeId + " referenced by " + context);
        }
    }

    @SuppressWarnings("deprecation")
    private Map<Integer, List<String>> buildScopeDispatcherMap() throws Exception {
        Map<Integer, List<String>> map = new HashMap<>();

        List<String> allDispatchers = new ArrayList<>();
        allDispatchers.addAll(readManifest("META-INF/annotation-scan/SourceDispatcher.txt"));
        allDispatchers.addAll(classNames(oalDispatchers()));

        for (String className : allDispatchers) {
            Class<?> clazz = Class.forName(className);
            Class<?> sourceType = extractSourceType(clazz);
            if (sourceType != null) {
                ISource source = (ISource) sourceType.newInstance();
                map.computeIfAbsent(source.scope(), k -> new ArrayList<>()).add(className);
            }
        }
        return map;
    }

    private Map<Integer, List<String>> buildScopeStreamMap() throws Exception {
        Map<Integer, List<String>> map = new HashMap<>();

        List<String> allStreams = new ArrayList<>();
        allStreams.addAll(readManifest("META-INF/annotation-scan/Stream.txt"));
        allStreams.addAll(classNames(oalMetrics()));

        for (String className : allStreams) {
            Class<?> clazz = Class.forName(className);
            Stream stream = clazz.getAnnotation(Stream.class);
            if (stream != null) {
                map.computeIfAbsent(stream.scopeId(), k -> new ArrayList<>()).add(className);
            }
        }
        return map;
    }

    private static Class<?> extractSourceType(Class<?> dispatcherClass) {
        for (Type genericInterface : dispatcherClass.getGenericInterfaces()) {
            if (genericInterface instanceof ParameterizedType) {
                ParameterizedType parameterized = (ParameterizedType) genericInterface;
                if (parameterized.getRawType().getTypeName().equals(
                    SourceDispatcher.class.getName())) {
                    Type[] args = parameterized.getActualTypeArguments();
                    if (args.length == 1 && args[0] instanceof Class<?>) {
                        return (Class<?>) args[0];
                    }
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> guavaScanMeterFunctions() throws IOException {
        ClassPath classpath = ClassPath.from(
            PrecompiledRegistrationTest.class.getClassLoader());
        ImmutableSet<ClassPath.ClassInfo> classes =
            classpath.getTopLevelClassesRecursive("org.apache.skywalking");
        Map<String, String> result = new HashMap<>();
        for (ClassPath.ClassInfo info : classes) {
            try {
                Class<?> clazz = info.load();
                if (clazz.isAnnotationPresent(MeterFunction.class)
                    && AcceptableValue.class.isAssignableFrom(clazz)) {
                    MeterFunction mf = clazz.getAnnotation(MeterFunction.class);
                    result.put(mf.functionName(), clazz.getName());
                }
            } catch (NoClassDefFoundError | Exception ignored) {
            }
        }
        return result;
    }

    private static Set<String> guavaScanAnnotation(
        Class<? extends java.lang.annotation.Annotation> annotationType) throws IOException {
        ClassPath classpath = ClassPath.from(
            PrecompiledRegistrationTest.class.getClassLoader());
        ImmutableSet<ClassPath.ClassInfo> classes =
            classpath.getTopLevelClassesRecursive("org.apache.skywalking");
        Set<String> result = new TreeSet<>();
        for (ClassPath.ClassInfo info : classes) {
            try {
                Class<?> clazz = info.load();
                if (clazz.isAnnotationPresent(annotationType)) {
                    result.add(clazz.getName());
                }
            } catch (NoClassDefFoundError | Exception ignored) {
            }
        }
        return result;
    }

    private static Set<String> guavaScanInterface(Class<?> interfaceType) throws IOException {
        ClassPath classpath = ClassPath.from(
            PrecompiledRegistrationTest.class.getClassLoader());
        ImmutableSet<ClassPath.ClassInfo> classes =
            classpath.getTopLevelClassesRecursive("org.apache.skywalking");
        Set<String> result = new TreeSet<>();
        for (ClassPath.ClassInfo info : classes) {
            try {
                Class<?> clazz = info.load();
                if (!clazz.isInterface()
                    && !Modifier.isAbstract(clazz.getModifiers())
                    && interfaceType.isAssignableFrom(clazz)) {
                    result.add(clazz.getName());
                }
            } catch (NoClassDefFoundError | Exception ignored) {
            }
        }
        return result;
    }

    private static Set<String> readManifestAsSet(String resourcePath) throws IOException {
        return new TreeSet<>(readManifest(resourcePath));
    }

    private static List<String> readManifest(String resourcePath) throws IOException {
        List<String> lines = new ArrayList<>();
        ClassLoader cl = PrecompiledRegistrationTest.class.getClassLoader();
        try (InputStream is = cl.getResourceAsStream(resourcePath)) {
            assertNotNull(is, "Manifest not found: " + resourcePath);
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty()) {
                        lines.add(line);
                    }
                }
            }
        }
        return lines;
    }
}
