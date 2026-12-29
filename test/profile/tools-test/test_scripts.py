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
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from images import PROFILE, profile, run

COMMIT = "4a142cd130ed749d24109ef16fded5ce88857e1f"
GOOD = f"timestamp=20261229T013000Z\ncommit={COMMIT}\nscenarios=mesh cluster\n"
OWN = "registry.example.com/oap/compiling-policy"


def digest(path):
    with open(path, "rb") as data:
        return hashlib.sha256(data.read()).hexdigest()


class RegistryTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = directory.name
        self.iprof = profile(self.path("oap.iprof"), {"com.example.Sample.run()V": 1})
        self.zst = self.path("oap.iprof.zst")
        self.properties = self.path("oap.iprof.properties")
        self.pack(self.iprof)
        self.write(GOOD)

    def path(self, name):
        return os.path.join(self.directory, name)

    def pack(self, path):
        subprocess.run(["zstd", "-q", "-f", path, "-o", self.zst], check=True)

    def write(self, text, path=None):
        with open(path or self.properties, "w") as out:
            out.write(text)

    def check(self, *digests, repository="", dirty=""):
        return run("registry.sh", "check", self.directory, *digests, PROFILE_REPOSITORY=repository, ALLOW_DIRTY=dirty)

    def assert_refused(self, message, *digests, **how):
        code, printed = self.check(*digests, **how)
        self.assertNotEqual(0, code, printed)
        self.assertIn(message, printed)

    def test_good(self):
        code, printed = self.check(digest(self.zst), digest(self.properties))
        self.assertEqual(0, code, printed)
        self.assertIn("20261229T013000Z", printed)

    def test_digests(self):
        self.assert_refused("has not the digest", "0" * 64, digest(self.properties))
        self.assert_refused("has not the digest", digest(self.zst), "0" * 64)

    def test_properties(self):
        for text, message in {
                GOOD + "timestamp=20270101T000000Z\n": "a key once each, see line 4",
                GOOD + f"commit={COMMIT}\n": "a key once each, see line 4",
                GOOD + "graalvm\n": "key=value", GOOD + "graalvm=\n": "key=value",
                GOOD.replace("timestamp=20261229T013000Z", "timestamp=20261399T990000Z"): "no timestamp",
                GOOD.replace("timestamp=20261229T013000Z", "timestamp=today"): "no timestamp",
                GOOD.partition("\n")[2]: "no timestamp"}.items():
            with self.subTest(text):
                self.write(text)
                self.assert_refused(message)

    def test_uncommitted_changes(self):
        for text in GOOD.replace(COMMIT, COMMIT + "-dirty"), GOOD.replace(f"commit={COMMIT}\n", ""):
            with self.subTest(text):
                self.write(text)
                self.assert_refused("uncommitted changes")
                self.assert_refused("uncommitted changes", dirty="1")
                self.assert_refused("uncommitted changes", repository=OWN)
                code, printed = self.check(repository=OWN, dirty="1")
                self.assertEqual(0, code, printed)

    def test_broken_files(self):
        with open(self.zst, "rb") as whole:
            data = whole.read()
        for broken in data[:-5], data + b"more", b"text", b"":
            with self.subTest(broken), open(self.zst, "wb") as out:
                out.write(broken)
                out.flush()
                self.assert_refused("not a whole profile")
        for text in ("{}", "[1]", '{"types": [], "methods": [], "callCountProfiles": []}',
                     '{"version": "1.1.0", "types": true, "methods": true, "callCountProfiles": true}',
                     '{"version": "1.1.0", "types": [{"id": 1, "name": "A"}], "methods": [{"id": 1, "name": "a", "signature": [1, 1]}], '
                     '"callCountProfiles": [{"ctx": "2:0", "records": [5]}]}'):
            with self.subTest(text):
                self.write(text, self.path("other"))
                self.pack(self.path("other"))
                self.assert_refused("not a whole profile")
        os.remove(self.zst)
        self.assert_refused("record a profile first")

    def test_records_no_reader_can_use(self):
        def broken(change):
            with open(self.iprof) as good:
                data = json.load(good)
            change(data)
            self.write(json.dumps(data), self.path("other"))
            self.pack(self.path("other"))

        broken(lambda data: None)
        self.assertEqual(0, self.check()[0])
        for change in (lambda data: data["methods"][0].update(signature=[]),
                       lambda data: data["methods"][0].update(signature=[1]),
                       lambda data: data["callCountProfiles"][0].update(ctx="1:invalid"),
                       lambda data: data["callCountProfiles"][0].update(records=["1"]),
                       lambda data: data["conditionalProfiles"].append({"ctx": "1:4", "records": [7, 0]}),
                       lambda data: data["virtualInvokeProfiles"].append({"ctx": "2:4", "records": [1, 5]}),
                       lambda data: data.pop("conditionalProfiles")):
            with self.subTest(change):
                broken(change)
                self.assert_refused("not a whole profile")

    def push(self, storage):
        """Pushes to a registry that takes uploads at a storage: what each was sent, as (method, path, login)."""
        seen, stored = {"registry": [], "storage": []}, {}

        class Registry(BaseHTTPRequestHandler):
            def answer(self):
                name = "registry" if self.server is servers[0] else "storage"
                body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
                login = self.headers.get("Authorization")
                seen[name].append((self.command, self.path, login))
                status, headers, sent = 404, {}, b""
                if name == "registry" and not login:
                    status, headers = 401, {"WWW-Authenticate": 'Basic realm="registry"'}
                elif self.command == "POST":
                    status, headers = 202, {"Location": storage.format(*(server.server_port for server in servers))}
                elif self.command == "PUT":
                    stored[self.path.rpartition("digest=")[2] if "digest=" in self.path else self.path] = body
                    status = 201
                elif (key := self.path if "/manifests/" in self.path else self.path.rpartition("/")[2]) in stored:
                    status, sent = 200, stored[key]
                self.send_response(status)
                for header, value in {**headers, "Content-Length": len(sent)}.items():
                    self.send_header(header, str(value))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(sent)

            do_GET = do_HEAD = do_POST = do_PUT = answer

            def log_message(self, *_):
                pass

        servers = [ThreadingHTTPServer(("127.0.0.1", 0), Registry) for _ in range(2)]
        for server in servers:
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
            threading.Thread(target=server.serve_forever, daemon=True).start()
        code, printed = run("registry.sh", "push", self.directory, REGISTRY_USER="me", REGISTRY_TOKEN="secret",
                            PROFILE_REPOSITORY=f"127.0.0.1:{servers[0].server_port}/oap/compiling-policy")
        self.assertEqual(0, code, printed)
        self.assertIn("compiling-policy:latest@sha256:", printed)
        return seen

    def test_only_the_registry_gets_the_login(self):
        seen = self.push("http://127.0.0.1:{1}/bucket?signature=1")
        self.assertEqual([("PUT", None)] * 2, [(method, login) for method, _, login in seen["storage"]])
        for location in "http://127.0.0.1:{0}/upload", "/upload?state=1":
            with self.subTest(location):
                seen = self.push(location)
                self.assertEqual([], seen["storage"])
                self.assertEqual(4, len([1 for method, _, login in seen["registry"] if method == "PUT" and login]))

    def test_names(self):
        local = f"local@sha256:{digest(self.iprof)}"
        self.assertEqual((0, f"{local},{local}\n"), run("registry.sh", "names", self.iprof, self.iprof))
        reference = f"{OWN}:20261229T013000Z@sha256:{'0' * 64}"
        self.write(f"reference={reference}\nunpacked=sha256:{digest(self.iprof)}\n{GOOD}")
        self.assertEqual((0, reference + "\n"), run("registry.sh", "names", self.iprof))
        # Recorded over a pulled one
        profile(self.iprof, {"com.example.Other.run()V": 1})
        self.assertEqual((0, f"local@sha256:{digest(self.iprof)}\n"), run("registry.sh", "names", self.iprof))


class RecordTest(unittest.TestCase):
    def setUp(self):
        # A copy of the script, with a docker and other tools that only write down how they were called
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = temporary.name
        self.calls = self.write("calls", "")
        self.write("tree/test/profile/cases/a.yaml", "")
        for script in "record.sh", "e2e_setup.py":
            shutil.copy(os.path.join(PROFILE, script), os.path.join(self.directory, "tree/test/profile"))
        self.write("tree/test/e2e/script/env", "SW_BANYANDB_COMMIT=1\nSW_AI_SESSIONIZER_COMMIT=2\n")
        self.write("tree/mvnw", "#!/bin/sh\n")
        self.write("bin/docker", '''#!/bin/sh
echo "$COMPOSE_PROJECT_NAME $*" >>"$CALLS"
case "$*" in
    "cp "*default.iprof*) for to; do :; done; echo profile >"$to" ;;
    "cp "*) for to; do :; done; mkdir "$to" ;;
    # Of the e2e cases, the first one runs another image
    "ps "*"-1 --filter"*) ;;
    "ps "*) echo 1 ;;
    *"/case/docker-compose.yml config "*) cat "$CASE" ;;
    *" config "*) echo '{"services": {"traffic": {"profiles": ["traffic"], "depends_on": {"oap": {}}, "environment": {}}}}' ;;
    *" ps "*) echo "1 oap $OAP_IMAGE" ;;
esac
''')
        # It prints what it reads from JSON as JSON, a string in quotes, but not with -r
        self.write("bin/yq", '''#!/bin/sh
[ "$1" = -r ] && shift || quote=\\"
case "$1" in
    .setup.env) echo compose ;;
    .setup.file) echo docker-compose.yml ;;
    .setup.init*) echo ../env ;;
    *OAP_HOST) echo "${quote}gateway${quote}" ;;
esac
''')
        self.write("bin/swctl", "#!/bin/sh\n")
        # Its helper would remove what the script has yet to read
        self.write("bin/e2e", '''#!/bin/sh
[ "$TESTCONTAINERS_RYUK_DISABLED" = true ] && echo 3 passed
''')
        self.write("graal/bin/native-image-utils", "#!/bin/sh\n")

    def write(self, name, text):
        path = os.path.join(self.directory, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as out:
            out.write(text)
        os.chmod(path, 0o755)
        return path

    def check(self, scenario, mode="check", **environment):
        done = subprocess.run([os.path.join(self.directory, "tree/test/profile/record.sh"), mode],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env={
                                  **os.environ, "PATH": f"{self.directory}/bin:{os.environ['PATH']}", "CALLS": self.calls,
                                  "OUT_DIR": f"{self.directory}/out", "SCENARIOS": f"{self.directory}/{scenario}",
                                  **environment})
        with open(self.calls) as calls:
            return done.returncode, done.stdout, calls.read().splitlines()

    def test_runs_of_the_same_name(self):
        with tempfile.TemporaryDirectory() as directory:
            for name in "a/fleet", "b/fleet":
                os.makedirs(os.path.join(directory, name))
                with open(os.path.join(directory, name, "scenario.env"), "w") as out:
                    out.write('STORAGES="banyandb elasticsearch"\n')
            code, printed = run("record.sh", "check", SCENARIOS=f"{directory}/a/fleet,{directory}/b/fleet")
            self.assertNotEqual(0, code)
            self.assertIn("fleet-banyandb fleet-elasticsearch", printed)

    def test_keeps_what_others_put_into_the_output_directory(self):
        self.write("fleet/scenario.env", "TRAFFIC=agents\n")
        self.write("none/e2e-cases.txt", "# none\n")
        theirs = [self.write(f"out/{name}", "theirs") for name in (
            ".gitignore", "-notes", "rules/own.yaml", "e2e/case.yaml", "scenario/scenario.env", "oap.iprof.txt",
            "fleet-banyandb.md", "fleet-banyandb-1.md", "fleet-banyandb/scenario.env")]
        earlier = [self.write(f"out/{name}", "earlier") for name in (
            "oap.iprof", "oap.iprof.zst", "oap.iprof.properties", "coverage.txt", "fleet-banyandb.iprof",
            "fleet-banyandb-1.iprof", "fleet-banyandb-2-oap.log")]
        code, printed, _ = self.check("none")
        for path in theirs + earlier:
            self.assertTrue(os.path.exists(path), path)
        self.assertNotEqual(0, code)
        self.assertIn("nothing to run", printed)
        code, printed, _ = self.check("fleet")
        self.assertEqual(0, code, printed)
        for path in theirs:
            self.assertTrue(os.path.exists(path), path)
        for path in earlier:
            self.assertFalse(os.path.exists(path), path)

    def test_case_that_runs_another_image_fails_and_the_next_one_records(self):
        for name in "other", "ours":
            self.write(f"{name}/e2e.yaml", "")
        self.write("cases/e2e-cases.txt", "../other names its image\n../ours takes it from OAP_IMAGE\n")
        self.write("tree/test/profile/coverage.py", "#!/bin/sh\n")
        code, printed, _ = self.check("cases", "record", LIBS=self.directory, GRAAL_HOME=f"{self.directory}/graal")
        self.assertNotEqual(0, code)
        self.assertIn("cases-other: no container of ", printed)
        self.assertIn("failed in: cases-other,", printed)
        self.assertTrue(os.path.exists(f"{self.directory}/out/cases-ours.iprof"))
        self.assertFalse(os.path.exists(f"{self.directory}/out/oap.iprof.zst"))

    def test_takes_the_setup_of_an_e2e_case(self):
        self.write("case/e2e.yaml", "")
        self.write("fleet/scenario.env", "E2E_SETUP=../case\nTRAFFIC=agents\n")
        case = self.write("case.json", json.dumps({"services": {
            "db": {"image": "db", "networks": {"e2e": None}}, "gateway": {"image": "oap:own", "networks": {"e2e": None}}}}))
        code, printed, calls = self.check("fleet", CASE=case, OAP_IMAGE="oap:own", OAP_CPUSET="1", STORAGE_CPUSET="2",
                                          STORAGES="elasticsearch")
        self.assertEqual(0, code, printed)
        up = next(call for call in calls if " up " in call)
        self.assertIn(f"--env-file {self.directory}/fleet/../case/../env -f {self.directory}/fleet/../case/docker-compose.yml", up)
        with open(up.split(" -f ")[2].split()[0]) as setup:
            services = json.load(setup)["services"]
        self.assertEqual({"db": {"cpuset": "2"}, "gateway": {"cpuset": "1"}},
                         {name: services[name] for name in ("db", "gateway")})
        self.assertEqual({"profiles": ["traffic"], "environment": {"OAP_HOST": "gateway"}, "networks": {"e2e": None}},
                         services["traffic"])
        self.assertTrue([call for call in calls if " up " in call and call.endswith("--wait gateway")])
        self.assertTrue(os.path.exists(f"{self.directory}/out/fleet-case-traffic.log"))
        code, printed, _ = self.check("fleet", CASE=case, OAP_IMAGE="oap:other")
        self.assertNotEqual(0, code)
        self.assertIn("no service of the e2e case runs oap:other", printed)

    def test_replaces_no_profile_it_is_recorded_on_top_of(self):
        self.write("fleet/scenario.env", "TRAFFIC=agents\n")
        for name in "oap.iprof", "fleet-banyandb.iprof":
            base = self.write(f"out/{name}", "base")
            other = self.write("other.iprof", "other")
            code, printed, _ = self.check("fleet", BASE_PROFILE=f"{other},{base}")
            self.assertNotEqual(0, code)
            self.assertIn(f"would replace {base}", printed)
            self.assertTrue(os.path.exists(base))
            os.remove(base)

    def test_reads_a_last_line_that_does_not_end(self):
        self.write("cases/e2e-cases.txt", "../agent a real agent")
        code, printed, _ = self.check("cases")
        self.assertNotEqual(0, code)
        self.assertIn("cases: left out", printed)
        self.assertNotIn("nothing to run", printed)

    def test_touches_only_a_project_of_its_own(self):
        self.write("fleet/scenario.env", "TRAFFIC=agents\n")
        code, printed, calls = self.check("fleet", COMPOSE_PROJECT_NAME="theirs")
        self.assertEqual(0, code, printed)
        self.assertTrue([call for call in calls if " down " in call])
        self.assertEqual([], [call for call in calls if not call.startswith("native-profile-") or "theirs" in call])
        # Not a process ID, which another recorder of the same second may have
        self.assertRegex(calls[-1], r"^native-profile-\d{8}t\d{6}z-[0-9a-f]{12} ")
        self.write("fleet/scenario.env", "COMPOSE_PROJECT_NAME=theirs\n")
        code, printed, calls = self.check("fleet")
        self.assertNotEqual(0, code)
        self.assertIn("COMPOSE_PROJECT_NAME: readonly", printed)
        self.assertEqual([], [call for call in calls if "theirs" in call])


if __name__ == "__main__":
    unittest.main()
