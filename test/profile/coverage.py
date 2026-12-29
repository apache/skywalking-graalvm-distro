#!/usr/bin/env python3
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
"""What a native profile (.iprof) covers of the classes an image is made of.

Code the traffic never ran on data gets no profile, and the native compiler takes it for cold. This prints, zone by
zone, what ran, and names what did not, so the next case to write is plain:

  rule zones     every class generated from a rule ran on data --min-runs times
  entry points   every gRPC method, annotated HTTP method and GraphQL query of the hand-written code was called
                 --min-calls times. The boot, error and admin code around them is not judged
  mutations      every GraphQL mutation was called once: a person's action, its work is what follows it
  providers      an entry point of every module provider's package was called as often, or other code of it, besides
                 the provider itself, ran --min-runs times: a boot alone stays far below

Where classes of a zone share a short name, each is printed as "<name> of <class>".

Any profile goes with any build: the published one with the jars of a project's own image tells what it misses there.
--extension-jar names the project's own jars; every class in them is its code, whatever its package.

known-gaps.txt lists what the traffic cannot reach, a regular expression and the reason each; --gate fails on a name
missing from both, and on an entry whose names are all covered.
"""
import argparse
import collections
import contextlib
import glob
import json
import os
import re
import struct
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
LIBS = os.path.join(HERE, "../../oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/libs")
OAP = "org.apache.skywalking.oap."
GENERATED_JAR = "-generated.jar"
# Zone, the package its classes are generated into, the method that runs one on data
RULE_ZONES = [
    ("TAL rules", OAP + "trace.analyzer.v2.compiler.rt.", {"execute"}),
    ("LAL rules", OAP + "log.analyzer.v2.compiler.rt.", {"execute"}),
    ("MAL expressions", OAP + "meter.analyzer.v2.compiler.rt.", {"run", "test"}),
    ("OAL dispatchers", OAP + "server.core.source.oal.rt.dispatcher.", {"dispatch"}),
    ("hierarchy rules", OAP + "server.core.config.v2.compiler.hierarchy.rule.rt.", {"apply"}),
    ("meter classes", OAP + "server.core.analysis.meter.dynamic.", {"createNew"}),
]
PROVIDERS = "META-INF/services/org.apache.skywalking.oap.server.library.module.ModuleProvider"
EXTENSION = "META-INF/oap-graalvm-extension.properties"
HTTP = re.compile(r"Lcom/linecorp/armeria/server/annotation/(Get|Post|Put|Delete|Patch|Head);")
GRPC = re.compile(r".*Grpc\$\w+ImplBase")
# The GraphQL types whose fields a resolver serves; GraphQLResolver<T> those of any other
RESOLVERS = {"Query": re.compile(r"graphql\.kickstart\.tools\.GraphQLQueryResolver"),
             "Mutation": re.compile(r"graphql\.kickstart\.tools\.GraphQLMutationResolver"),
             None: re.compile(r"graphql\.kickstart\.tools\.GraphQLResolver")}
SCHEMA_TYPE = re.compile(r"^\s*(?:extend\s+)?type\s+(\w+)[^{]*\{(.*?)^\s*\}", re.S | re.M)
SCHEMA_FIELD = re.compile(r"^\s*(\w+)\s*(?:\([^)]*\))?\s*:", re.M)
PRIMITIVES = {"void": "V", "boolean": "Z", "byte": "B", "char": "C", "short": "S", "int": "I", "long": "J", "float": "F",
              "double": "D"}

ClassFile = collections.namedtuple("ClassFile", "parents methods constants")


def parse(data):
    """The parents of a class file, its public instance methods (name, descriptor, annotation types), and by method the
    constant it begins with loading, which is what a method that only returns one does."""
    position, pool, index = 10, {}, 1
    while index < struct.unpack_from(">H", data, 8)[0]:
        tag = data[position]
        if tag == 1:
            end = position + 3 + struct.unpack_from(">H", data, position + 1)[0]
            pool[index] = data[position + 3:end].decode("utf-8", "replace")
            position = end
        else:
            if tag in (7, 8):
                pool[index] = struct.unpack_from(">H", data, position + 1)[0]
            position += {5: 9, 6: 9, 7: 3, 8: 3, 15: 4, 16: 3, 19: 3, 20: 3}.get(tag, 5)
        index += 2 if tag in (5, 6) else 1

    def u2():
        nonlocal position
        position += 2
        return struct.unpack_from(">H", data, position - 2)[0]

    def annotation():
        kind = pool[u2()]
        for _ in range(u2()):
            u2()
            value()
        return kind

    def value():
        nonlocal position
        position += 1
        tag = chr(data[position - 1])
        if tag == "@":
            annotation()
        elif tag == "[":
            for _ in range(u2()):
                value()
        else:
            position += 4 if tag == "e" else 2

    position += 4
    parents = [pool[pool[i]].replace("/", ".") for i in [u2()] + [u2() for _ in range(u2())] if i]
    methods, constants = [], {}
    for is_method in (False, True):
        for _ in range(u2()):
            access, name, descriptor, annotations = u2(), pool[u2()], pool[u2()], []
            for _ in range(u2()):
                attribute, size = pool[u2()], u2() << 16 | u2()
                end = position + size
                if is_method and attribute == "RuntimeVisibleAnnotations":
                    annotations = [annotation() for _ in range(u2())]
                elif is_method and attribute == "Code":
                    code = data[position + 8:end]
                    # After "this" for the constructor: ldc or ldc_w
                    code = code[1:] if code[0] == 0x2A else code
                    if code[0] in (0x12, 0x13):
                        constant = pool.get(code[1] if code[0] == 0x12 else code[1] << 8 | code[2])
                        constants[name] = pool[constant] if isinstance(constant, int) else None
                position = end
            # Public, and none of static, bridge, abstract or synthetic
            if is_method and access & 0x1449 == 0x0001 and not name.startswith("<"):
                methods.append((name, descriptor, annotations))
    return ClassFile(parents, methods, constants)


class Classes:
    """The OAP's classes in the jars of an image, and those of a project's own jars among them."""

    def __init__(self, jars, extensions):
        self.generated, self.files, self.jar, services, shipped = [], {}, {}, {}, set()
        # The fields of the GraphQL types: Query, Mutation, and all others under None
        self.fields = collections.defaultdict(set)
        own = {os.path.basename(path) for path in extensions}
        for path in [p for p in jars if os.path.basename(p) not in own] + extensions:
            with reading(path), zipfile.ZipFile(path) as jar:
                for entry in jar.namelist():
                    name = entry[:-len(".class")].replace("/", ".")
                    if entry == PROVIDERS:
                        services.update((line.strip(), path) for line in jar.read(entry).decode().splitlines()
                                        if line.strip() and not line.startswith("#"))
                    elif entry == EXTENSION:
                        shipped.update(modules(jar.read(entry).decode()))
                    elif entry.endswith(".graphqls"):
                        self.read_schema(jar.read(entry).decode())
                    elif not entry.endswith(".class"):
                        continue
                    elif path.endswith(GENERATED_JAR):
                        self.generated.append(name)
                    elif path in extensions or name.startswith("org.apache.skywalking."):
                        self.files[name], self.jar[name] = parse(jar.read(entry)), path
        # The module/provider pair of every provider class
        self.providers = {}
        for name, path in services.items():
            if name not in self.files:
                print(f"WARNING: {name} is not judged, name its jar with --extension-jar: {path}", file=sys.stderr)
            elif not shipped or self.pair(name) in shipped:
                self.providers[name] = self.pair(name)
        for pair in sorted(shipped - set(self.providers.values())):
            print(f"WARNING: no jar has the provider {pair} that {EXTENSION} names", file=sys.stderr)

    def pair(self, provider):
        """How application.yml and the accepted modules name it, module/provider."""
        module = self.constant(provider, "module").replace("/", ".")
        return f"{self.constant(module, '<init>')}/{self.constant(provider, 'name')}"

    def constant(self, name, method):
        """What the method returns, of the class or the nearest parent that has it."""
        file = self.files[name]
        return file.constants[method] if method in file.constants else self.constant(file.parents[0], method)

    def read_schema(self, text):
        text = re.sub(r'""".*?"""|"[^"\n]*"|#[^\n]*', "", text, flags=re.S)
        for name, fields in SCHEMA_TYPE.findall(text):
            self.fields[name if name in RESOLVERS else None].update(SCHEMA_FIELD.findall(fields))

    def descends(self, name, pattern):
        """Whether a parent, or a parent of one as far as the classes are ours, matches."""
        return any(pattern.fullmatch(p) or p in self.files and self.descends(p, pattern)
                   for p in self.files[name].parents)

    def entry_points(self):
        """Class, method, descriptor and whether it is a GraphQL mutation."""
        for name, file in self.files.items():
            grpc = self.descends(name, GRPC)
            resolved = [kind for kind, resolver in RESOLVERS.items() if self.descends(name, resolver)]
            for method, descriptor, annotations in file.methods:
                if any(HTTP.fullmatch(a) for a in annotations) or \
                        grpc and "Lio/grpc/stub/StreamObserver;)" in descriptor:
                    yield name, method, descriptor, False
                    continue
                # A field "alarm" may be served by alarm() or getAlarm()
                fields = {method, method[3:4].lower() + method[4:]} if method.startswith("get") else {method}
                kind = next((kind for kind in resolved if fields & self.fields[kind]), "")
                if kind != "":
                    yield name, method, descriptor, kind == "Mutation"


def modules(properties):
    """The module/provider pairs a build that adds modules of its own ships, all of them."""
    lines = re.sub(r"\\\r?\n\s*", "", properties).splitlines()
    return [pair.strip() for line in lines for key, _, value in [line.partition("=")] if key.strip() == "modules"
            for pair in value.split(",") if pair.strip()]


@contextlib.contextmanager
def reading(path):
    """Ends with a message that names the file when it is not what it should be."""
    try:
        yield
    except (OSError, LookupError, TypeError, ValueError, re.error, zipfile.BadZipFile) as error:
        sys.exit(f"cannot read {path}: {error!r}")


def code_of(provider):
    """The package of a provider's code: it often has a package of its own in there."""
    return re.sub(r"(\.module|\.provider)?\.\w+$", "", provider)


def read_calls(profile, calls):
    """Adds the calls of every method, over all callers, to calls[class][method, descriptor]."""
    with reading(profile), open(profile) as source:
        data = json.load(source)
        types = {t["id"]: t["name"] for t in data["types"]}
    written = {i: PRIMITIVES.get(name) or (name if name.startswith("[") else f"L{name};").replace(".", "/")
               for i, name in types.items()}
    # A signature is the class, the return type and the parameter types
    methods = {m["id"]: (types.get(m["signature"][0], ""), (m["name"], "(%s)%s" % (
        "".join(written.get(i, "?") for i in m["signature"][2:]), written.get(m["signature"][1], "?"))))
        for m in data["methods"]}
    for call in data["callCountProfiles"]:
        # "ctx" is the call path, "method:bci<caller:bci<...": the first is the method called
        method = methods.get(int(call["ctx"].split("<", 1)[0].split(":", 1)[0]))
        if method and call["records"]:
            calls[method[0]][method[1]] += call["records"][0]


def by_name(counted):
    """name -> calls, of (short name, class, calls). Of overloads, the one called least counts; where classes share a short
    name, each has its full one: none hides another."""
    classes, zone = collections.defaultdict(set), {}
    for short, name, _ in counted:
        classes[short].add(name)
    for short, name, count in counted:
        shown = short if len(classes[short]) == 1 else f"{short} of {name}"
        zone[shown] = min(count, zone.get(shown, count))
    return zone


def known_gaps(paths):
    gaps = []
    for path in paths:
        with reading(path), open(path) as lines:
            for line in lines:
                if line.strip() and not line.startswith("#"):
                    pattern, reason = line.strip().split(None, 1)
                    gaps.append((re.compile(pattern), reason))
    return gaps


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("profile", nargs="*", help=".iprof files, counted together")
    parser.add_argument("--min-runs", type=int, default=100, help="runs on data that count as covered (default 100)")
    parser.add_argument("--min-calls", type=int, default=10, help="calls of an entry point that do (default 10: a query "
                        "is asked every few seconds, and does its work in the code below it)")
    parser.add_argument("--libs", default=LIBS, help="the jars the image is made of (default: the last build's here)")
    parser.add_argument("--extension-jar", action="append", default=[], help="a jar of your own code, may be repeated")
    parser.add_argument("--gaps", action="append", help="known gaps, may be repeated (default: known-gaps.txt here)")
    parser.add_argument("--gate", action="store_true", help="exit with 1 on a name missing without a known reason")
    parser.add_argument("--covers", help="only check, instead of the report, that everything these regular expressions, "
                        "separated by spaces, match is covered; for the profile of one scenario")
    args = parser.parse_args()
    jars = glob.glob(os.path.join(args.libs, "*.jar"))
    if not jars:
        sys.exit(f"no jars in {args.libs}: build first (make compile), or name the directory with --libs")

    calls = collections.defaultdict(collections.Counter)
    for profile in args.profile:
        read_calls(profile, calls)
    classes = Classes(jars, args.extension_jar)

    # zone -> {name: its calls}, and what is enough
    zones = collections.OrderedDict()
    for zone, package, entry in RULE_ZONES:
        # The closures of an expression ($_forEach...) run with it
        zones[zone] = args.min_runs, {
            name[len(package):]: sum(count for (method, _), count in calls[name].items() if method in entry)
            for name in classes.generated if name.startswith(package) and "$" not in name}
    entry_points = list(classes.entry_points())
    called = {(name, (method, descriptor)) for name, method, descriptor, _ in entry_points
              if calls[name][method, descriptor] >= args.min_calls}

    # Runs of the code in each provider's package, without those of a provider's package inside it. Two of one package are
    # judged together. The providers themselves do not count: every one that is loaded runs
    packages = {code_of(provider): 0 for provider in classes.providers}
    for name in classes.files:
        package = name.rpartition(".")[0]
        while package and package not in packages:
            package = package.rpartition(".")[0]
        if package and name.split("$")[0] not in classes.providers:
            for method, count in calls[name].items():
                if not method[0].startswith("<"):
                    packages[package] = max(packages[package], count, args.min_runs if (name, method) in called else 0)

    def is_own(name):
        return classes.jar[name] in args.extension_jar

    for own in (False, True) if args.extension_jar else (False,):
        prefix = "own " if own else ""
        for zone, enough, mutations in ("entry points", args.min_calls, False), ("mutations", 1, True):
            zones[prefix + zone] = enough, by_name([
                (f"{name.rpartition('.')[2]}.{method}", name, calls[name][method, descriptor])
                for name, method, descriptor, mutation in entry_points if mutation == mutations and is_own(name) == own])
        zones[prefix + "providers"] = args.min_runs, by_name([
            (pair, provider, packages[code_of(provider)]) for provider, pair in classes.providers.items()
            if is_own(provider) == own])
    if args.covers:
        sys.exit(covers(zones, args.covers.split()))
    report(zones, known_gaps(args.gaps or [os.path.join(HERE, "known-gaps.txt")]), args.gate)
    never = [name for name in classes.files if is_own(name) and not calls[name]]
    if never:
        print("\nown classes that never ran, to be judged: " + "".join(f"\n      {name}" for name in sorted(never)))


def covers(zones, patterns):
    """The number of expressions that match nothing, or something that is not covered."""
    failed = 0
    for pattern in patterns:
        matched = [(name, calls >= enough) for enough, names in zones.values() for name, calls in names.items()
                   if re.fullmatch(pattern, name)]
        missing = [name for name, covered in matched if not covered]
        failed += bool(missing) or not matched
        print(f"  covers {pattern}: {len(matched) - len(missing)} of {len(matched)}"
              + "".join(f"\n      not {name}" for name in missing))
    return failed


def report(zones, gaps, gate):
    reasons, unexplained, used = collections.defaultdict(list), collections.defaultdict(list), set()
    print(f"{'zone':<18}{'covered':>9}{'of':>7}{'%':>8}{'known gaps':>12}{'missing':>9}")
    for zone, (enough, names) in zones.items():
        missing = [name for name in sorted(names) if names[name] < enough]
        for name in missing:
            pattern, reason = next((gap for gap in gaps if gap[0].fullmatch(name)), (None, None))
            used.add(pattern)
            (reasons[reason] if reason else unexplained[zone]).append(name)
        covered = len(names) - len(missing)
        print(f"{zone:<18}{covered:>9}{len(names):>7}{100.0 * covered / len(names) if names else 100:>7.1f}%"
              f"{len(missing) - len(unexplained[zone]):>12}{len(unexplained[zone]):>9}")

    if reasons:
        print("\nnot covered, for a known reason:")
        for reason, names in reasons.items():
            print(f"  {len(names):>5}  {reason}")
    for zone, names in unexplained.items():
        if not names:
            continue
        enough, counts = zones[zone]
        if len(names) > 50 and not any(calls >= enough for calls in counts.values()):
            print(f"\n{zone}: none ran")
            continue
        print(f"\n{zone} that ran fewer than {enough} times: write a case for them, or say why not in the known gaps")
        for name in names:
            print(f"      {name} ({counts[name]})")
    # An entry that matches no name at all is of another build's rules or modules
    stale = [pattern.pattern for pattern, _ in gaps if pattern not in used
             and any(pattern.fullmatch(name) for _, names in zones.values() for name in names)]
    for pattern in stale:
        print(f"\nknown gap that is covered, to be removed: {pattern}")
    if gate and (stale or any(unexplained.values())):
        sys.exit(1)


if __name__ == "__main__":
    main()
