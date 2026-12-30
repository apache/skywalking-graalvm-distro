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
import re
import subprocess
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))


class CollectorTest(unittest.TestCase):
    """Which collector `make` builds the native image with, by the GraalVM and the switches"""

    def build(self, vendor, *switches, target="native-image", by="GRAAL_HOME"):
        with tempfile.TemporaryDirectory() as graalvm:
            with open(os.path.join(graalvm, "release"), "w") as release:
                release.write(f'IMPLEMENTOR="{vendor}"\nGRAALVM_VERSION="25.6.5.1"\n')
            env = {k: v for k, v in os.environ.items() if k not in ("LARGE_HEAP", "G1_REGION_SIZE", "MAKEFLAGS", "MAKELEVEL")}
            if by == "GRAAL_HOME":
                switches += f"GRAAL_HOME={graalvm}",
            else:
                env.update({"JAVA_HOME": "", "GRAALVM_HOME": "", "HOME": graalvm, by: graalvm})
            done = subprocess.run(["make", "-n", target, *switches], cwd=ROOT, env=env,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        image = [line for line in done.stdout.splitlines() if "-Pnative" in line]
        return done.returncode, " ".join(re.findall(r"-D(?:g1|large)\.\S+", " ".join(image))), done.stdout

    def assert_builds(self, expected, vendor, *switches, **how):
        code, arguments, printed = self.build(vendor, *switches, **how)
        self.assertEqual((0, expected), (code, arguments), printed)

    def assert_refused(self, vendor, *switches, **how):
        code, _, printed = self.build(vendor, *switches, **how)
        self.assertNotEqual(0, code, printed)
        self.assertIn("LARGE_HEAP", printed)

    def test_oracle(self):
        for target in "native-image", "native-image-instrumented":
            self.assert_builds("-Dg1.region.size=16m", "Oracle Corporation", target=target)
        self.assert_builds("-Dg1.region.size=32m -Dlarge.heap", "Oracle Corporation", "LARGE_HEAP=true")
        self.assert_builds("-Dg1.region.size=8m", "Oracle Corporation", "G1_REGION_SIZE=8m")
        self.assert_builds("", "Oracle Corporation", "G1_REGION_SIZE=")
        for variable in "JAVA_HOME", "GRAALVM_HOME":
            self.assert_builds("-Dg1.region.size=16m", "Oracle Corporation", by=variable)

    def test_community_has_no_g1(self):
        self.assert_builds("", "GraalVM Community")
        self.assert_refused("GraalVM Community", "LARGE_HEAP=true")
        self.assert_refused("GraalVM Community", "G1_REGION_SIZE=16m")

    def test_large_heap_is_refused_where_it_would_be_ignored(self):
        self.assert_refused("Oracle Corporation", "LARGE_HEAP=true", "G1_REGION_SIZE=")
        for switch in "LARGE_HEAP=true", "G1_REGION_SIZE=8m":
            self.assert_refused("Oracle Corporation", switch, target="native-image-macos")
        self.assert_builds("", "Oracle Corporation", target="native-image-macos")
        self.assert_refused("Oracle Corporation", "LARGE_HEAP=yes")


if __name__ == "__main__":
    unittest.main()
