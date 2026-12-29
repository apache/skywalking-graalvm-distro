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
"""What a native profile (.iprof) covers of the classes an image is built with.

A class the traffic never ran on data gets no profile, and the native compiler then guesses at the code of a hot zone.
For each zone this prints how many generated classes ran at least --min-runs times, and names the ones that did not, so
the next case to write is plain. Constructors and the methods called at boot do not count as runs.

Any profile goes with any build: the published one with the classes of a rules overlay tells what it misses of them.
The classes are those of the precompiler's generated jar of that build.

known-gaps.txt lists what the traffic cannot reach, a regular expression and the reason each; --gate fails on a class
missing from both, and on an entry that is no longer true.
"""
import argparse
import collections
import glob
import json
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
# Zone, the package its classes are generated into, the method that runs one on data
ZONES = [
    ("TAL rules", "org.apache.skywalking.oap.trace.analyzer.v2.compiler.rt.", {"execute"}),
    ("LAL rules", "org.apache.skywalking.oap.log.analyzer.v2.compiler.rt.", {"execute"}),
    ("MAL expressions", "org.apache.skywalking.oap.meter.analyzer.v2.compiler.rt.", {"run", "test"}),
    ("OAL dispatchers", "org.apache.skywalking.oap.server.core.source.oal.rt.dispatcher.", {"dispatch"}),
    ("hierarchy rules", "org.apache.skywalking.oap.server.core.config.v2.compiler.hierarchy.rule.rt.", {"apply"}),
    ("meter classes", "org.apache.skywalking.oap.server.core.analysis.meter.dynamic.", {"createNew"}),
]


def generated_classes(jar):
    with zipfile.ZipFile(jar) as entries:
        names = [n[:-len(".class")].replace("/", ".") for n in entries.namelist() if n.endswith(".class")]
    # The closures of an expression ($_forEach...) run with it
    return {zone: sorted(n[len(package):] for n in names if n.startswith(package) and "$" not in n)
            for zone, package, _ in ZONES}


def runs(profile):
    """Runs on data of each generated class: the calls of its zone's method, over all callers."""
    with open(profile) as source:
        data = json.load(source)
    types = {t["id"]: t["name"] for t in data["types"]}
    wanted = {}
    for method in data["methods"]:
        owner = types.get(method["signature"][0], "")
        for zone, package, entry in ZONES:
            if owner.startswith(package) and method["name"] in entry:
                wanted[method["id"]] = (zone, owner[len(package):])
    counts = collections.Counter()
    for call in data["callCountProfiles"]:
        # "ctx" is the call path, "method:bci<caller:bci<...": the first is the method called
        method = wanted.get(int(call["ctx"].split("<", 1)[0].split(":", 1)[0]))
        if method and call["records"]:
            counts[method] += call["records"][0]
    return counts


def known_gaps(paths):
    gaps = []
    for path in paths:
        for line in open(path):
            if line.strip() and not line.startswith("#"):
                pattern, reason = line.strip().split(None, 1)
                gaps.append((re.compile(pattern), reason))
    return gaps


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("profile", nargs="+", help=".iprof files, counted together")
    parser.add_argument("--min-runs", type=int, default=100, help="runs that count as covered (default 100)")
    parser.add_argument("--jar", help="the precompiler's generated jar (default: the one in its target directory)")
    parser.add_argument("--gaps", action="append", help="known gaps, may be repeated (default: known-gaps.txt here)")
    parser.add_argument("--gate", action="store_true", help="exit with 1 on a class missing without a known reason")
    args = parser.parse_args()
    jar = args.jar or next(iter(glob.glob(os.path.join(HERE, "../../build-tools/precompiler/target/*-generated.jar"))), None)
    if not jar:
        sys.exit("no generated jar: build the precompiler, or name it with --jar")

    total = collections.Counter()
    for profile in args.profile:
        total.update(runs(profile))
    gaps = known_gaps(args.gaps or [os.path.join(HERE, "known-gaps.txt")])
    reasons = collections.defaultdict(list)
    used = set()
    unexplained = collections.defaultdict(list)
    print(f"{'zone':<18}{'covered':>9}{'of':>7}{'%':>8}{'known gaps':>12}{'missing':>9}")
    for zone, classes in generated_classes(jar).items():
        missing = [c for c in classes if total[zone, c] < args.min_runs]
        for name in missing:
            pattern, reason = next((gap for gap in gaps if gap[0].fullmatch(name)), (None, None))
            used.add(pattern)
            (reasons[reason] if reason else unexplained[zone]).append(name)
        covered = len(classes) - len(missing)
        share = 100.0 * covered / len(classes) if classes else 0
        print(f"{zone:<18}{covered:>9}{len(classes):>7}{share:>7.1f}%"
              f"{len(missing) - len(unexplained[zone]):>12}{len(unexplained[zone]):>9}")

    if reasons:
        print("\nnot covered, for a known reason:")
        for reason, names in reasons.items():
            print(f"  {len(names):>5}  {reason}")
    for zone, names in unexplained.items():
        if not names:
            continue
        print(f"\n{zone} that ran fewer than {args.min_runs} times: write a case for them, or say why not in the "
              "known gaps")
        by_file = collections.defaultdict(list)
        for name in names:
            # <rule file>_L<line>_<rule>, for the engines that compile rule files
            match = re.match(r"(.+?)_L(\d+)_(.+)", name)
            by_file[match.group(1) if match else ""].append(
                f"L{match.group(2)} {match.group(3)} ({total[zone, name]})" if match else f"{name} ({total[zone, name]})")
        for file, rules in sorted(by_file.items()):
            print(f"  {file}: {len(rules)}" if file else f"  {len(rules)}:")
            for rule in rules:
                print(f"      {rule}")

    stale = [pattern.pattern for pattern, _ in gaps if pattern not in used]
    for pattern in stale:
        print(f"\nknown gap that matches nothing missing, to be removed: {pattern}")
    if args.gate and (stale or any(unexplained.values())):
        sys.exit(1)


if __name__ == "__main__":
    main()
