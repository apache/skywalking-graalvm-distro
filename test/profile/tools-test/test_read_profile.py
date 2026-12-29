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
import os
import tempfile
import unittest

from images import jar, method, profile, run

READ = "org.example.Sample.read(Ljava/lang/String;)Z"
RULE = "org.example.rt.Rule.execute()V"
SOURCE = """package org.example;

class Sample {
    boolean read(String kind) {
        if (isReady()) {
            return true;
        }
        if (kind == null) {
            throw null;
        }
        switch (size()) {
            case 0: return false;
        }
        return !kind.equals("tcp");
    }
}
"""
SAMPLE = {"org.example.Sample": {"methods": [method("read", "(Ljava/lang/String;)Z", code=[
    "2a", ("call", "isReady", "()Z"), "99 0005", "04 ac",                   # 0: to 9 when not ready
    "2b", "c7 0005", "01 bf",                                               # 9: to 15 when not null
    "2a", ("call", "size", "()I"),                                          # 15
    "aa", "00000017 00000000 00000000 00000015",                            # 19: to 40 in the one case, or 42
    "00 00 00 00",                                                          # 36
    "03 ac",                                                                # 40
    "2b", ("text", "tcp"), ("call", "equals", "(Ljava/lang/Object;)Z"),     # 42
    "9a 0007", "04 a7 0004", "03", "ac",                                    # 49: a value, not a way
], lines=[(0, 5), (7, 6), (9, 8), (13, 9), (15, 11), (40, 12), (42, 14)])]}}
# return switch (kind) { case 5 -> true; default -> false; }, and one of two cases whose default throws
CHOICE = {"org.example.Choice": {"methods": [
    method("known", "(I)Z", code=["1b", "ab 0000", "00000017 00000001 00000005 00000013", "04 a7 0004", "03 ac"],
           lines=[(0, 3), (20, 4), (24, 5)]),
    method("kind", "(I)I", code=["1b", "ab 0000", "0000001f 00000002 00000005 0000001b 00000009 0000001d", "06 ac", "07 ac",
                                 "01 bf"], lines=[(0, 8), (28, 9), (30, 10), (32, 11)])]}}
GENERATED = {"org.example.rt.Rule": {"methods": [method("execute", code=[
    ("text", "LOG_KIND"), ("call", "tagValue", "(Ljava/lang/String;)Ljava/lang/String;"), "4c",     # 0
    ("call", "isGateOn", "()Z"), "99 0003",                                                         # 7
    "2b", ("text", "NGINX"), ("call", "equals", "(Ljava/lang/Object;)Z"), "99 0004", "b1", "b1"],   # 13
    lines=[(0, 28)])]}}


class ReadProfileTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = directory.name
        os.makedirs(self.path("source/src/main/java/org/example"))
        with open(self.path("source/src/main/java/org/example/Sample.java"), "w") as out:
            out.write(SOURCE)
        jar(self.path("oap.jar"), {**SAMPLE, **CHOICE})
        jar(self.path("precompiler-1-generated.jar"), GENERATED)
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000, RULE: 80_000}, ways=[
            (READ, 4, {7: 0, 9: 50_000}), (READ, 4, {9: 40_000}), (READ, 10, {13: 0, 15: 90_000}),
            (READ, 19, {40: 90_000, 42: 0, -5: 0}),
            (RULE, 10, {13: 0, 16: 80_000}), (RULE, 20, {23: 79_000, 24: 1_000})],
            met=[(READ, 1, {"org.example.Tcp": 89_000, "org.example.Http": 1_000})])

    def path(self, name):
        return os.path.join(self.directory, name)

    def read(self, *arguments):
        return run("read_profile.py", self.iprof, "--libs", self.directory, "--source", self.path("source"), *arguments)

    def test_code_shows_the_ways_at_their_lines(self):
        code, text = self.read("--code", "Sample.read")
        self.assertEqual(code, 0, text)
        self.assertRegex(text, r"read\(String\): called 90,000")
        self.assertRegex(text, r"5 +if \(isReady\(\)\) \{\n +met Tcp 89,000, Http 1,000\n +isReady: goes on 0 \| to line 8 90,000")
        self.assertRegex(text, r"8 +if \(kind == null\) \{\n +condition null\?: goes on 0 \| to line 11 90,000")
        self.assertRegex(text, r"11 +switch \(size\(\)\) \{\n +size: to line 12 90,000 \| to line 14 0")
        self.assertNotIn("equals", text)

    def test_code_shows_a_switch_that_gives_a_boolean(self):
        self.iprof = profile(self.path("oap.iprof"), {"org.example.Choice.known(I)Z": 9}, ways=[
            ("org.example.Choice.known(I)Z", 1, {20: 2, 24: 7})])
        self.assertIn("condition: goes on 2 | to line 5 7", self.read("--code", "Choice")[1])

    def test_list_leaves_out_a_switch_whose_default_only_throws(self):
        kind = "org.example.Choice.kind(I)I"
        for ways, listed in ({28: 40_000, 30: 40_000, 32: 0}, 0), ({28: 80_000, 30: 0, 32: 0}, 1):
            self.iprof = profile(self.path("oap.iprof"), {kind: 80_000}, ways=[(kind, 1, ways)])
            printed = self.read("--extension-jar", self.path("oap.jar"))[1]
            self.assertIn(f"\n{listed} conditions on", "\n" + printed)

    def test_code_of_a_rule_shows_what_a_condition_is_made_of(self):
        code, text = self.read("--code", "Rule")
        self.assertEqual(code, 0, text)
        self.assertIn("precompiler-1-generated.jar!/org/example/rt/Rule.java", text)
        self.assertIn('"LOG_KIND" tagValue "NGINX" equals: goes on 79,000 | jumps 1,000', text)

    def test_what_ran_but_never_came_to_a_condition(self):
        self.iprof = profile(self.path("oap.iprof"), {READ: 5}, ways=[(READ, 4, {7: 5, 9: 0})])
        self.assertIn("size: never reached", self.read("--code", "org.example.Sample")[1])

    def test_end_of_a_loop(self):
        self.iprof = profile(self.path("oap.iprof"), {READ: 60_000}, ways=[(READ, 4, {7: 60_000})])
        self.assertIn("isReady: end of a loop, 60,000\n", self.read("--code", "Sample")[1])
        self.assertIn(" 0 conditions", " " + self.read()[1].strip())

    def test_unknown_code(self):
        for asked in "Missing", "Sample.missing", "ample":
            code, text = self.read("--code", asked)
            self.assertEqual((code, text), (1, f"no class or method {asked} in the jars\n"))

    def test_list_has_what_always_went_one_way(self):
        code, text = self.read()
        self.assertEqual(code, 0, text)
        self.assertIn("org.example.Sample.read:5  if (isReady()) {\n      isReady: goes on 0 | to line 8 90,000\n", text)
        self.assertIn("org.example.Sample.read:11  switch (size()) {", text)
        self.assertNotIn("isGateOn", text)
        self.assertNotIn("null?", text)
        self.assertIn("2 conditions on 2 lines", text)

    def test_list_takes_null_checks_but_no_side_that_only_throws(self):
        self.assertNotIn("null?", self.read("--nulls")[1])
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000}, ways=[(READ, 10, {13: 90_000, 15: 0})])
        self.assertIn("null?: goes on 90,000 | to line 11 0", self.read("--nulls")[1])

    def test_list_is_of_the_classes_and_runs_asked_for(self):
        self.assertIn(" 0 conditions", " " + self.read("--in", "other")[1].strip())
        self.assertIn(" 0 conditions", " " + self.read("--least", "100000")[1].strip())

    def test_other_load_shows_the_ways_the_profile_never_saw(self):
        other = profile(self.path("other.iprof"), {READ: 10_000, RULE: 2_000}, ways=[
            (READ, 4, {7: 600, 9: 9_400}), (READ, 19, {40: 100, 42: 0}), (RULE, 20, {23: 1_990, 24: 10})])
        code, text = self.read("--other-load", other)
        self.assertEqual(code, 0, text)
        self.assertIn("isReady: goes on 600 | to line 8 9,400; the profile: goes on 0 | to line 8 90,000", text)
        self.assertIn("1 conditions on 1 lines", text)
        self.assertIn("knows 95.04% of the 12,100 ways", text)
        self.assertIn(" 0 conditions", " " + self.read("--other-load", other, "--least", "1000")[1].strip())

    def test_other_load_shows_what_the_profile_never_reached(self):
        other = profile(self.path("other.iprof"), {READ: 10_000}, ways=[(READ, 19, {40: 100, 42: 9_900})])
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000}, ways=[(READ, 4, {7: 0, 9: 90_000})])
        self.assertIn("size: to line 12 100 | to line 14 9,900; the profile: never reached", self.read("--other-load", other)[1])

    def test_other_load_shows_a_condition_that_only_has_zeros_in_the_profile(self):
        other = profile(self.path("other.iprof"), {READ: 10_000}, ways=[(READ, 4, {7: 600, 9: 9_400})])
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000}, ways=[(READ, 4, {7: 0, 9: 0})])
        self.assertIn("knows 0.00% of the 10,000 ways", self.read("--other-load", other)[1])

    def test_other_load_does_not_count_the_ways_nobody_knows(self):
        other = profile(self.path("other.iprof"), {READ: 10}, ways=[(READ, 19, {40: 60, 42: 20, -5: 900})])
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000}, ways=[(READ, 19, {40: 90_000, 42: 0})])
        self.assertIn("knows 75.00% of the 80 ways", self.read("--other-load", other)[1])

    def test_other_load_leaves_out_what_only_threw(self):
        other = profile(self.path("other.iprof"), {READ: 10_000}, ways=[(READ, 10, {13: 1_000, 15: 0})])
        self.iprof = profile(self.path("oap.iprof"), {READ: 90_000})
        self.assertIn(" 0 conditions", " " + self.read("--other-load", other, "--nulls")[1].strip())

    def test_list_leaves_out_what_has_no_source_but_not_a_jar_of_the_projects_own(self):
        os.remove(self.path("source/src/main/java/org/example/Sample.java"))
        self.assertIn(" 0 conditions", " " + self.read()[1].strip())
        os.makedirs(self.path("own"))
        os.rename(self.path("oap.jar"), self.path("own/sample.jar"))
        self.assertIn("org.example.Sample.read:5", self.read("--extension-jar", self.path("own/sample.jar"))[1])


if __name__ == "__main__":
    unittest.main()
