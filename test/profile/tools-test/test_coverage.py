# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
import importlib.util
import os
import tempfile
import unittest

from images import ANNOTATION, CORE, PROFILE, SKYWALKING, STREAM, jar, method, profile, run

STORAGE = SKYWALKING + "server.storage.plugin.sample."
RECEIVER = SKYWALKING + "server.receiver.sample.provider."
PROVIDER = SKYWALKING + "server.library.module.ModuleProvider"
SPI = "META-INF/services/" + PROVIDER
METRICS = CORE + "source.oal.rt.metrics."
COLLECT = f"collect({STREAM}){STREAM}"
SEARCH = "search(Ljava/lang/String;)Ljava/util/List;"
RECORD = "(Lorg/apache/kafka/clients/consumer/ConsumerRecord;)V"
MESSAGE = "(Lio/netty/channel/ChannelHandlerContext;Ljava/lang/Object;)V"


def module(package, name, provider, start=True, parent=PROVIDER):
    """The classes of a module and its provider."""
    return {
        f"{package}{name}Module": {"methods": [method("<init>", returns=name.lower())]},
        f"{package}{name}Provider": {"parent": parent, "methods": [
            method("name", "()Ljava/lang/String;", returns=provider),
            method("module", "()Ljava/lang/Class;", returns=f"/{package}{name}Module"),
            *([method("start")] if start else [])]}}


def image():
    """The classes of the OAP, and those generated of its rules."""
    classes = {
        PROVIDER: {"methods": [method("start", access=0x0401)], "access": 0x0421},
        **module(RECEIVER, "Receiver", "default"), **module(STORAGE, "Storage", "sample"),
        RECEIVER + "handler.SampleHandler": {"parent": "org.example.SampleGrpc$SampleImplBase",
                                             "methods": [method("collect", COLLECT[len("collect"):])]},
        RECEIVER + "handler.SampleRestHandler": {"methods": [method("report", annotation=ANNOTATION % "Post")]},
        RECEIVER + "handler.SampleQuery": {
            "interfaces": ["graphql.kickstart.tools.GraphQLQueryResolver"],
            "methods": [method("getSamples"), method("helper")]},
        CORE + "storage.DAO": {"access": 0x0601}, CORE + "storage.IBatchDAO": {"interfaces": [CORE + "storage.DAO"],
                                                                              "access": 0x0601},
        CORE + "worker.AbstractWorker": {"access": 0x0421},
        CORE + "analysis.worker.SampleWorker": {"parent": CORE + "worker.AbstractWorker", "methods": [method("in")]},
        STORAGE + "SampleQueryDAO": {"interfaces": [CORE + "storage.DAO"],
                                     "methods": [method("search", SEARCH[len("search"):])]},
        STORAGE + "SampleBatchDAO": {"interfaces": [CORE + "storage.IBatchDAO"], "methods": [method("flush")]}}
    generated = [CORE + "source.oal.rt.dispatcher.SampleDispatcher", METRICS + "SampleCpmMetrics",
                 METRICS + "builder.SampleCpmMetricsBuilder", METRICS + "SampleErrorCpmMetrics"]
    return classes, generated


CALLS = {
    CORE + "source.oal.rt.dispatcher.SampleDispatcher.dispatch(Ljava/lang/Object;)V": 100,
    METRICS + "SampleCpmMetrics.id0()V": 1000, METRICS + "SampleErrorCpmMetrics.id0()V": 100,
    RECEIVER + "ReceiverProvider.start()V": 1, STORAGE + "StorageProvider.start()V": 1,
    RECEIVER + "handler.SampleHandler." + COLLECT: 10, RECEIVER + "handler.SampleRestHandler.report()V": 10,
    RECEIVER + "handler.SampleQuery.getSamples()V": 10, CORE + "analysis.worker.SampleWorker.in()V": 100,
    STORAGE + "SampleQueryDAO." + SEARCH: 1, STORAGE + "SampleBatchDAO.lambda$flush$0()V": 100}


class CoverageTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = directory.name
        self.libs = os.path.join(self.directory, "libs")
        os.mkdir(self.libs)
        self.classes, self.generated = image()
        self.services = [RECEIVER + "ReceiverProvider", STORAGE + "StorageProvider"]
        self.calls = dict(CALLS)
        self.gaps = ""

    def path(self, name):
        return os.path.join(self.directory, name)

    def gate(self, *arguments):
        """Writes what the fields say, and runs the gate over it."""
        jar(os.path.join(self.libs, "server.jar"), self.classes, {
            SPI: "\n".join(self.services), "samples.graphqls": "extend type Query {\n  samples: [Int!]!\n}"})
        if self.generated:
            jar(os.path.join(self.libs, "precompiler-1-generated.jar"), files={
                name.replace(".", "/") + ".class": "" for name in self.generated})
        with open(self.path("gaps.txt"), "w") as out:
            out.write(self.gaps)
        return run("coverage.py", "--gate", "--libs", self.libs, "--gaps", self.path("gaps.txt"), *arguments,
                   profile(self.path("oap.iprof"), self.calls))

    def assert_passes(self, *arguments):
        code, printed = self.gate(*arguments)
        self.assertEqual(0, code, printed)
        return printed

    def assert_missing(self, name, *arguments):
        code, printed = self.gate(*arguments)
        self.assertEqual(1, code, printed)
        self.assertIn(f"      {name} (", printed)
        return printed

    def test_all_covered(self):
        self.assert_passes()

    def test_every_call_is_needed(self):
        for call, name in {
                RECEIVER + "handler.SampleHandler." + COLLECT: "SampleHandler.collect",
                RECEIVER + "handler.SampleRestHandler.report()V": "SampleRestHandler.report",
                RECEIVER + "handler.SampleQuery.getSamples()V": "SampleQuery.getSamples",
                CORE + "source.oal.rt.dispatcher.SampleDispatcher.dispatch(Ljava/lang/Object;)V": "SampleDispatcher",
                CORE + "analysis.worker.SampleWorker.in()V": "SampleWorker.in",
                STORAGE + "SampleQueryDAO." + SEARCH: "SampleQueryDAO.search",
                STORAGE + "SampleBatchDAO.lambda$flush$0()V": "SampleBatchDAO.flush"}.items():
            with self.subTest(name):
                self.calls = {**CALLS, call: CALLS[call] - 1}
                self.assert_missing(name)

    def test_metric_that_a_filter_kept_every_source_from(self):
        del self.calls[METRICS + "SampleErrorCpmMetrics.id0()V"]
        printed = self.assert_missing("SampleErrorCpmMetrics")
        self.assertNotIn("SampleDispatcher (", printed)

    def test_classes_of_the_same_short_name(self):
        other = SKYWALKING + "server.receiver.other.SampleRestHandler"
        for first in (True, False):
            with self.subTest(other_first=first):
                one = {other: {"methods": [method("report", annotation=ANNOTATION % "Get")]}}
                self.classes = {**one, **image()[0]} if first else {**image()[0], **one}
                self.assert_missing(f"SampleRestHandler.report of {other}")

    def test_overloads_are_judged_one_by_one(self):
        self.classes[STORAGE + "SampleQueryDAO"]["methods"].append(method("search", "(I)V"))
        self.assert_missing("SampleQueryDAO.search")

    def test_inventory_that_is_not_an_image(self):
        self.generated = []
        self.assert_refused("no generated rules")
        self.generated = image()[1]
        self.services = []
        self.assert_refused("no providers")
        self.services = [RECEIVER + "ReceiverProvider"]
        self.classes = {name: file for name, file in self.classes.items() if "handler" not in name}
        self.assert_refused("no entry points")

    def assert_refused(self, message):
        code, printed = self.gate()
        self.assertNotEqual(0, code)
        self.assertIn(message, printed)

    def test_provider_that_never_started(self):
        # Its package ran, by the entry points of the other provider in there
        self.classes.update(module(RECEIVER, "Spare", "none"))
        self.services.append(RECEIVER + "SpareProvider")
        self.calls[RECEIVER + "SpareProvider.name()Ljava/lang/String;"] = 5
        self.assert_missing("spare/none")

    def test_provider_that_inherits_its_start(self):
        base = RECEIVER + "BaseProvider"
        self.classes[base] = {"parent": PROVIDER, "methods": [method("start")], "access": 0x0421}
        self.classes.update(module(RECEIVER, "Spare", "none", start=False, parent=base))
        self.services.append(RECEIVER + "SpareProvider")
        self.assert_missing("spare/none")
        self.calls[base + ".start()V"] = 1
        self.assert_passes()

    def test_providers_that_share_their_start(self):
        base = RECEIVER + "BaseProvider"
        self.classes[base] = {"parent": PROVIDER, "methods": [method("start")], "access": 0x0421}
        for name in "First", "Second":
            self.classes.update(module(RECEIVER, name, name.lower(), start=False, parent=base))
            self.classes[f"{RECEIVER}{name}Provider"]["methods"].append(method("prepare"))
            self.services.append(f"{RECEIVER}{name}Provider")
        self.calls.update({base + ".start()V": 1, RECEIVER + "FirstProvider.prepare()V": 1,
                           RECEIVER + "SecondProvider.name()Ljava/lang/String;": 9})
        self.assertNotIn("      first/first (", self.assert_missing("second/second"))
        self.calls.update({base + ".start()V": 2, RECEIVER + "SecondProvider.prepare()V": 1})
        self.assert_passes()

    def test_provider_whose_child_was_selected(self):
        # What the child inherits is called on the parent's class
        parent = RECEIVER + "ReceiverProvider"
        self.classes[parent]["methods"] += [method("prepare"), method("notifyAfterCompleted")]
        self.classes.update(module(RECEIVER, "Child", "child", start=False, parent=parent))
        self.classes[RECEIVER + "ChildProvider"]["methods"].append(method("prepare"))
        self.services.append(RECEIVER + "ChildProvider")
        self.calls.update({RECEIVER + "ChildProvider.prepare()V": 1, parent + ".notifyAfterCompleted()V": 1})
        self.assertNotIn("child/child (", self.assert_missing("receiver/default"))
        self.calls.update({parent + ".start()V": 2, parent + ".prepare()V": 1})
        self.assert_passes()

    def test_provider_no_jar_has(self):
        self.services.append("com.example.TrackProvider")
        self.assertIn("name its jar with --extension-jar", self.assert_missing("com.example.TrackProvider"))

    def test_rule_with_a_dollar_in_its_name(self):
        rule = METRICS + "customer$region"
        self.generated += [rule, METRICS + "SampleCpmMetrics$_forEach"]
        self.assertNotIn("_forEach", self.assert_missing("customer$region"))
        self.calls[rule + ".id0()V"] = 100
        self.assert_passes()
        # Of a rule whose name begins as that of another
        self.generated.append(METRICS + "SampleCpmMetrics$local")
        self.assert_missing("SampleCpmMetrics$local")

    def test_own_query_dao_outside_its_providers_package(self):
        own = {"com.example.query.TrackDAO": {"interfaces": [CORE + "storage.DAO"], "methods": [method("track")]}}
        path = jar(self.path("own.jar"), own)
        self.assertIn("own queries elsewhere", self.assert_missing("TrackDAO.track", "--extension-jar", path))
        self.calls["com.example.query.TrackDAO.track()V"] = 1
        self.assert_passes("--extension-jar", path)

    def test_storage_that_did_not_run(self):
        del self.calls[STORAGE + "StorageProvider.start()V"]
        printed = self.assert_missing("storage/sample")
        self.assertNotIn("queries sample", printed)

    def test_comments_in_the_provider_files(self):
        self.services = ["# all of them", RECEIVER + "ReceiverProvider # the receiver", " " + STORAGE + "StorageProvider", ""]
        self.assertIn("providers                               2      2", self.assert_passes())

    def test_kafka_and_netty_handlers(self):
        base = SKYWALKING + "server.analyzer.agent.kafka.provider.handler."
        netty = SKYWALKING + "server.receiver.sample.NettyHandler"
        self.classes.update({
            base + "KafkaHandler": {"access": 0x0601},
            base + "LogHandler": {"interfaces": [base + "KafkaHandler"], "methods": [method("handle", RECORD)]},
            netty: {"parent": "io.netty.channel.SimpleChannelInboundHandler",
                    "methods": [method("channelRead0", MESSAGE, access=0x0004), method("helper", access=0x0004)]}})
        self.assert_missing("LogHandler.handle")
        self.calls[base + "LogHandler.handle" + RECORD] = 10
        self.assert_missing("NettyHandler.channelRead0")
        self.calls[netty + ".channelRead0" + MESSAGE] = 10
        self.assert_passes()

    def test_zipkin_kafka_handler(self):
        # Of its own, with a private method for each message
        handler = SKYWALKING + "server.receiver.zipkin.kafka.KafkaHandler"
        self.classes[handler] = {"methods": [method("start"), method("handleRecord", "([B)V", access=0x0002)]}
        self.assert_missing("KafkaHandler.handleRecord")
        self.calls[handler + ".handleRecord([B)V"] = 10
        self.assert_passes()

    def test_own_code(self):
        own = {"com.example.TrackHandler": {"methods": [method("track", annotation=ANNOTATION % "Post")]}}
        # A project's jar is its own whatever its name is, and also when the directory of the image's jars has it too
        for name in "server-own.jar", "precompiler-own-generated.jar":
            with self.subTest(name):
                jar(os.path.join(self.libs, name), own)
                printed = self.assert_missing("TrackHandler.track", "--extension-jar", jar(self.path(name), own))
                self.assertIn("own entry points                        0      1", printed)
                os.remove(os.path.join(self.libs, name))

    def test_known_gaps(self):
        del self.calls[STORAGE + "SampleQueryDAO." + SEARCH]
        self.gaps = "SampleQueryDAO\\.search nobody asks\n"
        self.assertIn("nobody asks", self.assert_passes())
        self.calls = dict(CALLS)
        code, printed = self.gate()
        self.assertEqual(1, code, printed)
        self.assertIn("known gap that is covered, to be removed", printed)

    def test_other_load(self):
        other = profile(self.path("other.iprof"), {**{call: 1000 for call in CALLS}, SKYWALKING + "Sampler.pick()V": 50})
        self.assertIn("99.55% went to methods this knows", self.assert_passes("--other-load", other))
        code, printed = self.gate("--other-load", other, "--min-known", "99.6")
        self.assertEqual(1, code, printed)
        self.assertIn(SKYWALKING + "Sampler.pick", printed)
        # The calls of two overloads add up
        other = profile(self.path("other.iprof"), {**{call: 1000 for call in CALLS}, SKYWALKING + "Sampler.pick()V": 50,
                                                   SKYWALKING + "Sampler.pick(I)V": 50})
        self.assertIn("99.10% went to methods this knows", self.gate("--other-load", other)[1])

    def test_schema(self):
        spec = importlib.util.spec_from_file_location("coverage", os.path.join(PROFILE, "coverage.py"))
        coverage = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(coverage)
        self.assertEqual(
            [("Query", "one"), ("Query", "two"), ("Query", "three"), ("Track", "id"), ("Mutation", "type")],
            list(coverage.schema_fields('''
                """ type Query { inText: Int } """
                extend type Query { one: Int two(id: ID!, filter: Filter = {a: 1}): [Track!]!
                    # commented: Int
                    three
                    (
                        id: ID!
                    ): Track @deprecated(reason: "type Query { inReason: Int }") }
                type Track implements Named & Other @key(fields: "id") { id: ID! }
                input Filter { a: Int }  enum Kind { A B }
                type Mutation{type:Int}''')))


if __name__ == "__main__":
    unittest.main()
