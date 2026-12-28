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

import com.fasterxml.jackson.databind.AnnotationIntrospector;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.introspect.AnnotatedClassResolver;
import com.google.common.reflect.ClassPath;
import com.google.common.reflect.TypeToken;
import com.linecorp.armeria.server.docs.ServiceSpecification;
import java.io.InputStream;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.StreamSupport;
import one.jfr.JfrReader;
import one.jfr.event.Event;
import org.apache.skywalking.library.banyandb.v1.client.DataPoint;
import org.apache.skywalking.library.banyandb.v1.client.Element;
import org.apache.skywalking.library.banyandb.v1.client.TagAndValue;
import org.apache.skywalking.library.banyandb.v1.client.TopNQueryResponse;
import org.apache.skywalking.library.elasticsearch.ElasticSearch;
import org.apache.skywalking.library.elasticsearch.requests.search.Query;
import org.apache.skywalking.library.elasticsearch.requests.search.Scroll;
import org.apache.skywalking.library.elasticsearch.requests.search.Search;
import org.apache.skywalking.library.elasticsearch.requests.search.aggregation.Aggregation;
import org.apache.skywalking.library.elasticsearch.response.Document;
import org.apache.skywalking.library.elasticsearch.response.Documents;
import org.apache.skywalking.library.elasticsearch.response.Index;
import org.apache.skywalking.library.elasticsearch.response.IndexTemplate;
import org.apache.skywalking.library.elasticsearch.response.NodeInfo;
import org.apache.skywalking.library.elasticsearch.response.bulk.BulkResponse;
import org.apache.skywalking.library.elasticsearch.response.search.SearchResponse;
import org.apache.skywalking.oap.server.admin.inspect.request.InspectValuesRequest;
import org.apache.skywalking.oap.server.core.analysis.manual.process.ProcessTraffic;
import org.apache.skywalking.oap.server.core.profiling.continuous.storage.ContinuousProfilingPolicyConfiguration;
import org.apache.skywalking.oap.server.core.query.type.EBPFProfilingTaskContinuousProfiling;
import org.apache.skywalking.oap.server.core.query.type.EBPFProfilingTaskExtension;
import org.apache.skywalking.oap.server.core.storage.annotation.Column;
import org.apache.skywalking.oap.server.core.storage.type.StorageDataComplexObject;
import org.apache.skywalking.oap.server.network.trace.component.command.ContinuousProfilingPolicy;
import org.apache.skywalking.oap.server.network.trace.component.command.EBPFProfilingTaskExtensionConfig;
import org.apache.skywalking.oap.server.storage.plugin.elasticsearch.base.AnalyzerSetting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The types Jackson and Gson bind inside the server, where no route or resolver signature names them. In the image, a
 * type without reflection metadata has no property at all, and that does not fail: the Elasticsearch client's codecs
 * ignore unknown properties, so every search reads as an empty one, and Gson writes a profile as {@code {}}. Walks the
 * types from the ones the server passes to its codecs, and requires the generated reflect-config to give each full
 * access.
 */
class JsonReflectionTest {
    private static final String REFLECT_CONFIG =
        "META-INF/native-image/org.apache.skywalking/oap-graalvm-distro/reflect-config.json";
    private static final String CLIENT_PACKAGE = ElasticSearch.class.getPackageName() + ".";
    private static final String SKYWALKING = "org.apache.skywalking.";

    /**
     * The classes the client encodes or decodes. {@code IndexTemplateWrapper}, package-private, is what the codec of
     * Elasticsearch 7.8+ and OpenSearch reads an index template into.
     */
    private static final List<Class<?>> ROOTS = List.of(
        Search.class, Scroll.class,
        NodeInfo.class, SearchResponse.class, Document.class, Documents.class, BulkResponse.class, Index.class,
        IndexTemplate.class, loadClass(CLIENT_PACKAGE
            + "requests.factory.v7plus.codec.V78IndexTemplatesDeserializer$IndexTemplateWrapper"));

    @Test
    void everyTypeTheClientBindsToJsonHasFullAccess() throws Exception {
        final Set<Class<?>> bound = new LinkedHashSet<>();
        for (final Class<?> root : ROOTS) {
            collect(root, bound);
        }
        // Jackson serializes a query and an aggregation by its own class, not by the type of the field holding it
        for (final Class<?> held : List.of(Query.class, Aggregation.class)) {
            final Set<Class<?>> subclasses = concreteSubclasses(held);
            assertTrue(subclasses.size() > 3, held + ": " + subclasses);
            subclasses.forEach(c -> collect(c, bound));
        }

        assertFullAccess(bound);
    }

    /**
     * What the profiling services write into the storage and read back, what the commands to the rover carry of it, the
     * processes the query of the eBPF schedules logs, and the body of {@code POST /inspect/values}.
     */
    @Test
    void everyTypeTheServerStoresOrReadsAsJsonHasFullAccess() throws Exception {
        final Set<Class<?>> bound = new LinkedHashSet<>();
        for (final Class<?> root : List.of(
            org.apache.skywalking.oap.server.library.jfr.type.FrameTree.class,
            org.apache.skywalking.oap.server.library.pprof.type.FrameTree.class,
            EBPFProfilingTaskExtension.class, EBPFProfilingTaskContinuousProfiling.class,
            ContinuousProfilingPolicyConfiguration.class, ContinuousProfilingPolicy.class,
            EBPFProfilingTaskExtensionConfig.class, ProcessTraffic.class, InspectValuesRequest.class)) {
            collect(root, bound);
        }
        assertFullAccess(bound);
    }

    /**
     * The storage builders hand a column's value to the document as it is, so Jackson creates the serializer its type
     * names. From every {@code @Column} field of the server's classes, which generated metrics inherit theirs from.
     */
    @Test
    void everySerializerOfADocumentValueHasFullAccess() throws Exception {
        final ClassLoader loader = getClass().getClassLoader();
        final SerializationConfig config = new ObjectMapper().getSerializationConfig();
        final AnnotationIntrospector introspector = config.getAnnotationIntrospector();
        final Set<String> serializers = new TreeSet<>();
        for (final ClassPath.ClassInfo info : ClassPath.from(loader).getAllClasses()) {
            if (!info.getName().startsWith("org.apache.skywalking.oap.server.core.")) {
                continue;
            }
            for (final Field field : Class.forName(info.getName(), false, loader).getDeclaredFields()) {
                if (field.isAnnotationPresent(Column.class)) {
                    final Object serializer = introspector.findSerializer(AnnotatedClassResolver.resolve(
                        config, config.constructType(field.getType()), config));
                    if (serializer != null) {
                        serializers.add(((Class<?>) serializer).getName());
                    }
                }
            }
        }
        assertTrue(serializers.contains(StorageDataComplexObject.Serializer.class.getName()), serializers::toString);
        serializers.removeAll(fullAccessClasses());
        assertEquals(Set.of(), serializers);
    }

    /**
     * What the admin port's debugging queries bind: the spans read back from a Zipkin answer, a constant of their enum
     * by its field, and the rows of a BanyanDB answer written with {@code dumpDBRsp=true}. Gson writes a tag of a
     * top-N row by its own class.
     */
    @Test
    void everyTypeTheDebuggingQueriesBindHasFullAccess() throws Exception {
        final Set<Class<?>> bound = new LinkedHashSet<>(
            List.of(zipkin2.Span.class, zipkin2.Span.Kind.class, zipkin2.Endpoint.class, zipkin2.Annotation.class));
        for (final Class<?> row : List.of(DataPoint.class, Element.class, TopNQueryResponse.TopNList.class)) {
            collect(row, bound);
        }
        for (final Class<?> tag : TagAndValue.class.getDeclaredClasses()) {
            // Binary and timestamp tags are no entity of a measure, so a top-N row has none
            if (tag != TagAndValue.BinaryTagPair.class && tag != TagAndValue.TimestampTagPair.class) {
                collect(tag, bound);
            }
        }
        assertFullAccess(bound);
    }

    /**
     * {@code GET /docs/specification.json}.
     */
    @Test
    void everyTypeOfTheDocumentationServiceHasFullAccess() throws Exception {
        final SerializationConfig config = new ObjectMapper().getSerializationConfig();
        final Set<Class<?>> bound = new LinkedHashSet<>();
        final Deque<JavaType> open = new ArrayDeque<>(List.of(config.constructType(ServiceSpecification.class)));
        while (!open.isEmpty()) {
            final JavaType type = open.pop();
            for (int i = 0; i < type.containedTypeCount(); i++) {
                open.push(type.containedType(i));
            }
            final Class<?> raw = type.getRawClass();
            if (!raw.getPackage().equals(ServiceSpecification.class.getPackage()) || raw.isEnum()) {
                continue;
            }
            final JsonSerialize serialize = raw.getAnnotation(JsonSerialize.class);
            if (serialize != null) {
                bound.add(serialize.using());
            } else if (bound.add(raw)) {
                config.introspect(type).findProperties().forEach(p -> open.push(p.getAccessor().getType()));
            }
        }
        assertTrue(bound.size() > 5, bound::toString);
        assertFullAccess(bound);
    }

    /**
     * Gson creates the Kafka options, {@code kafkaConsumerConfig} and {@code kafkaProducerConfig}, by it.
     */
    @Test
    void theConstructorOfPropertiesIsRegistered() throws Exception {
        assertTrue(entries().stream().filter(e -> Properties.class.getName().equals(e.path("name").asText()))
                            .flatMap(e -> StreamSupport.stream(e.path("methods").spliterator(), false))
                            .anyMatch(m -> "<init>".equals(m.path("name").asText())
                                && m.path("parameterTypes").isArray() && m.path("parameterTypes").isEmpty()));
    }

    @Test
    void theAnalyzerSettingsGsonReadsHaveFullAccess() throws Exception {
        assertTrue(fullAccessClasses().contains(AnalyzerSetting.class.getName()));
    }

    /**
     * The events {@code JfrReader} registers by their {@code (JfrReader)} constructor when it opens a profile.
     */
    @Test
    void everyJfrEventTheReaderCreatesHasFullAccess() throws Exception {
        final Set<Class<?>> events = new LinkedHashSet<>();
        for (final ClassPath.ClassInfo info : ClassPath.from(JfrReader.class.getClassLoader())
                                                       .getTopLevelClasses(Event.class.getPackageName())) {
            final Class<?> event = info.load();
            for (final Constructor<?> constructor : event.getConstructors()) {
                if (Arrays.equals(constructor.getParameterTypes(), new Class<?>[] {JfrReader.class})) {
                    events.add(event);
                }
            }
        }
        assertFalse(events.isEmpty(), "no event has a (JfrReader) constructor");
        assertFullAccess(events);
    }

    private static void assertFullAccess(final Set<Class<?>> bound) throws Exception {
        final Set<String> missing = new TreeSet<>();
        bound.forEach(c -> missing.add(c.getName()));
        missing.removeAll(fullAccessClasses());
        assertEquals(Set.of(), missing);
    }

    /**
     * Adds the class, the serializers and deserializers it and its fields name, and the types its fields hold.
     */
    private static void collect(final Class<?> type, final Set<Class<?>> bound) {
        if (!type.getName().startsWith(SKYWALKING) || !bound.add(type)) {
            return;
        }
        collectNamed(type, bound);
        if (type.isEnum()) {
            // Written by the constant's name, not by its fields
            return;
        }
        if (type.getSuperclass() != null) {
            collect(type.getSuperclass(), bound);
        }
        for (final Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                collectNamed(field, bound);
                collectHeld(field.getGenericType(), bound);
            }
        }
    }

    private static void collectNamed(final AnnotatedElement element, final Set<Class<?>> bound) {
        final JsonSerialize serialize = element.getAnnotation(JsonSerialize.class);
        if (serialize != null) {
            collect(serialize.using(), bound);
        }
        final JsonDeserialize deserialize = element.getAnnotation(JsonDeserialize.class);
        if (deserialize != null) {
            collect(deserialize.using(), bound);
        }
    }

    private static void collectHeld(final Type type, final Set<Class<?>> bound) {
        collect(TypeToken.of(type).getRawType(), bound);
        if (type instanceof ParameterizedType) {
            for (final Type argument : ((ParameterizedType) type).getActualTypeArguments()) {
                collectHeld(argument, bound);
            }
        }
    }

    private static Set<Class<?>> concreteSubclasses(final Class<?> type) throws Exception {
        final Set<Class<?>> subclasses = new LinkedHashSet<>();
        for (final ClassPath.ClassInfo info : ClassPath.from(type.getClassLoader())
                                                       .getTopLevelClassesRecursive(type.getPackageName())) {
            final Class<?> candidate = info.load();
            if (type.isAssignableFrom(candidate) && !Modifier.isAbstract(candidate.getModifiers())) {
                subclasses.add(candidate);
            }
        }
        return subclasses;
    }

    private static Set<String> fullAccessClasses() throws Exception {
        final Set<String> classes = new TreeSet<>();
        for (final JsonNode entry : entries()) {
            if (entry.path("allDeclaredFields").asBoolean() && entry.path("allDeclaredMethods").asBoolean()
                && entry.path("allDeclaredConstructors").asBoolean()) {
                classes.add(entry.get("name").asText());
            }
        }
        return classes;
    }

    private static List<JsonNode> entries() throws Exception {
        final List<JsonNode> entries = new ArrayList<>();
        for (final URL url : Collections.list(
            JsonReflectionTest.class.getClassLoader().getResources(REFLECT_CONFIG))) {
            try (InputStream in = url.openStream()) {
                new ObjectMapper().readTree(in).forEach(entries::add);
            }
        }
        assertFalse(entries.isEmpty(), "no " + REFLECT_CONFIG + " on the class path");
        return entries;
    }

    private static Class<?> loadClass(final String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
