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
"""Lays a native profile (.iprof) over the code it was recorded from. coverage.py tells what never ran; this tells which
way the code that ran went, so that a case can be written for the way it never took.

  --code <class>[.<method>]  the methods of a class: how often each was called, and at every condition how often it went
                             on or jumped to which line, and the types a call met there. "never reached" is a condition
                             the data did not come to
  without --code             the conditions that ran --min-runs times and always went one way, those run most first.
                             --in <regular expression> takes the classes of one path

A condition is shown by its line, and by what it is made of: the calls, fields and strings before it. That is all there
is for a class generated from a rule, whose source is in the generated jar, next to the class. The list has the classes
that somebody wrote, the rules, and those of an --extension-jar, not what is generated from a protocol. It leaves out the
gates of debugging and logging, equals and hashCode, and a side that only throws; --nulls adds the null checks.

The source is the one the image was made of: the distro's own copy where it replaces a class of upstream, which is said.
--source names the source tree of a project's own code. An .iprof is JSON, its format is public:
https://www.graalvm.org/latest/reference-manual/native-image/optimizations-and-performance/PGO/iprof-file-format/
"""
import argparse
import collections
import glob
import os
import re
import struct
import sys
import zipfile

import coverage

ROOT = os.path.join(coverage.HERE, "../..")
REPLACEMENTS = [os.path.join(ROOT, d) for d in ("oap-libs-for-graalvm", "oap-graalvm-server")]
JAVA = "src/main/java/"
GATES = re.compile(r"\b(isGateOn|isDebugging|is(Trace|Debug|Info|Warn|Error)Enabled)\b")
# The operands of the instructions that are longer than one byte
OPERANDS = {0x10: 1, 0x11: 2, 0x12: 1, 0x13: 2, 0x14: 2, 0x84: 2, 0xA9: 1, 0xB9: 4, 0xBA: 4, 0xBC: 1, 0xBB: 2, 0xBD: 2,
            0xC0: 2, 0xC1: 2, 0xC5: 3, 0xC8: 4, 0xC9: 4, **{i: 1 for i in (*range(0x15, 0x1A), *range(0x36, 0x3B))},
            **{i: 2 for i in (*range(0x99, 0xA9), *range(0xB2, 0xB9), 0xC6, 0xC7)}}
IFS, NULLS, SWITCHES, THROW = {*range(0x99, 0xA7), 0xC6, 0xC7}, {0xC6, 0xC7}, {0xAA, 0xAB}, 0xBF
# Where the code of a condition cannot reach back over: a jump, a return, a throw, a pop, a write of a field or an array
ENDS = {*range(0x4F, 0x59), *IFS, *SWITCHES, *range(0xA7, 0xAA), *range(0xAC, 0xB2), 0xB3, 0xB5, THROW, 0xC8, 0xC9}

Condition = collections.namedtuple("Condition", "following words null throws")
Method = collections.namedtuple("Method", "lines conditions")


def simple(descriptor):
    """(Ljava/lang/String;[J) as (String, long[])."""
    names = {letter: name for name, letter in coverage.PRIMITIVES.items()}
    found = re.findall(r"(\[*)(?:L([^;]+);|(\w))", descriptor[1:].partition(")")[0])
    return "(%s)" % ", ".join((names[letter] if letter else re.split(r"[/$]", name)[-1]) + "[]" * len(array)
                              for array, name, letter in found)


def line_of(method, bci):
    return next((line for start, line in reversed(method.lines) if start <= bci), 0)


def methods_of(data):
    """The methods of a class file by name and descriptor: their lines, and their conditions by bytecode index."""
    def u2(at):
        return struct.unpack_from(">H", data, at)[0]

    def u4(at):
        return struct.unpack_from(">I", data, at)[0]

    position, pool, index = 10, {}, 1
    while index < u2(8):
        tag = data[position]
        if tag == 1:
            pool[index] = data[position + 3:position + 3 + u2(position + 1)].decode("utf-8", "replace")
            position += u2(position + 1)
        elif tag in (7, 8, 9, 10, 11, 12, 18):
            pool[index] = tag, u2(position + 1), 0 if tag in (7, 8) else u2(position + 3)
        position += {1: 3, 5: 9, 6: 9, 7: 3, 8: 3, 15: 4, 16: 3, 19: 3, 20: 3}.get(tag, 5)
        index += 2 if tag in (5, 6) else 1

    def attributes(at):
        """Name, start and end of each, and last where they end."""
        count, at = u2(at), at + 2
        for _ in range(count):
            end = at + 6 + u4(at + 2)
            yield pool[u2(at)], at + 6, end
            at = end
        yield None, at, at

    methods, position = {}, position + 6
    position += 2 + 2 * u2(position)
    for is_method in (False, True):
        count, position = u2(position), position + 2
        for _ in range(count):
            name, descriptor, position = pool[u2(position + 2)], pool[u2(position + 4)], position + 6
            code, lines = b"", []
            for attribute, start, position in attributes(position):
                if is_method and attribute == "Code":
                    code = data[start + 8:start + 8 + u4(start + 4)]
                    after = start + 8 + len(code)
                    for inner, at, _ in attributes(after + 2 + 8 * u2(after)):
                        if inner == "LineNumberTable":
                            lines += [(u2(at + 2 + 4 * i), u2(at + 4 + 4 * i)) for i in range(u2(at))]
            if is_method:
                methods[name, descriptor] = Method(sorted(lines), conditions(code, pool))
    return methods


def conditions(code, pool):
    """What each if and switch of a method is made of, and which of its ways do nothing but throw."""
    def u2(at):
        return code[at] << 8 | code[at + 1]

    instructions, at = {}, 0
    while at < len(code):
        operation, start = code[at], at
        if operation in SWITCHES:
            at += 4 - at % 4
            low, high = struct.unpack_from(">ii", code, at + 4)
            at += 12 + 4 * (high - low + 1) if operation == 0xAA else 8 + 8 * low
        elif operation == 0xC4:
            at += 6 if code[at + 1] == 0x84 else 4
        else:
            at += 1 + OPERANDS.get(operation, 0)
        instructions[start] = operation, at

    def throws(at):
        while at in instructions and (instructions[at][0] not in ENDS or instructions[at][0] == THROW):
            if instructions[at][0] == THROW:
                return True
            at = instructions[at][1]
        return False

    found, words, stored = {}, [], {}
    for at, (operation, following) in instructions.items():
        load = 0x15 <= operation <= 0x2D
        if load or 0x36 <= operation <= 0x4E:
            base, first = (0x15, 0x1A) if load else (0x36, 0x3B)
            slot = code[at + 1] if operation < first else (operation - first) % 4
            if load:
                words += stored.get(slot, [])
            else:
                stored[slot], words = words[-4:], []
        elif operation in (0x12, 0x13):
            constant = pool.get(code[at + 1] if operation == 0x12 else u2(at + 1))
            if isinstance(constant, tuple) and constant[0] == 8:
                words.append('"%s"' % pool[constant[1]])
        elif operation in (0xB2, 0xB4, *range(0xB6, 0xBB)):
            name, descriptor = (pool[i] for i in pool[pool[u2(at + 1)][2]][1:])
            words = [] if descriptor.endswith(")V") else words if name.startswith("$") else words + [name]
        elif operation == 0xC1:
            words.append("instanceof " + pool[pool[u2(at + 1)][1]].rpartition("/")[2])
        if operation in IFS or operation in SWITCHES:
            jump = at + (u2(at + 1) ^ 0x8000) - 0x8000 if operation in IFS else following
            # "return a > b" is compiled to a jump over the constants 1 and 0, and takes none in the image
            if not (code[following] in (3, 4) and code[following + 1] == 0xA7 and code[jump] in (3, 4)):
                found[at] = Condition(following, " ".join(words[-6:]), operation in NULLS,
                                      {way for way in {following, jump} if throws(way)} if operation in IFS else set())
        if operation in ENDS:
            words = []
    return found


class Profile:
    """The calls, the ways taken and the types met, over all callers and all files."""

    def __init__(self, paths):
        self.calls = collections.Counter()
        self.ways, self.met = (collections.defaultdict(collections.Counter) for _ in range(2))
        for path in paths:
            data, types, methods = coverage.load(path)
            for record in data["callCountProfiles"]:
                self.calls[coverage.place(record, methods)[0]] += sum(record["records"][:1])
            # Triples of the bytecode index it goes to, the number of the way, and how often
            for record in data.get("conditionalProfiles", ()):
                counts = record["records"]
                for i in range(0, len(counts), 3):
                    self.ways[coverage.place(record, methods)][counts[i]] += counts[i + 2]
            # Pairs of a type and how often
            for record in data.get("virtualInvokeProfiles", ()):
                counts = record["records"]
                for i in range(0, len(counts), 2):
                    self.met[coverage.place(record, methods)][types.get(counts[i], "?")] += counts[i + 1]


class Code:
    """The classes of the image, and their source."""

    def __init__(self, jars, extensions, own):
        self.jars, self.parsed, self.texts, self.sources, self.extensions = {}, {}, {}, {}, extensions
        for path in jars + extensions:
            with coverage.reading(path), zipfile.ZipFile(path) as jar:
                self.jars.update((entry[:-6].replace("/", "."), path) for entry in jar.namelist() if entry.endswith(".class"))
        for root in [*own, *REPLACEMENTS, os.path.join(ROOT, "skywalking")]:
            for directory, inside, files in os.walk(root):
                inside[:] = [d for d in inside if d not in ("target", "test", "node_modules") and not d.startswith(".")]
                if JAVA in directory + "/":
                    package = (directory + "/").split(JAVA, 1)[1]
                    for file in files:
                        self.sources.setdefault(package + file, []).append((root, os.path.join(directory, file)))

    def methods(self, name):
        if name not in self.parsed:
            path = self.jars[name]
            with coverage.reading(path), zipfile.ZipFile(path) as jar:
                self.parsed[name] = methods_of(jar.read(name.replace(".", "/") + ".class"))
        return self.parsed[name]

    def named(self, asked):
        """The classes of that name, with or without the package; one nested in another as Outer.Inner or Outer$Inner."""
        return [name for name in self.jars if asked and f".{name}".replace("$", ".").endswith(f".{asked}".replace("$", "."))]

    def source(self, name):
        """Its path and what to say of it."""
        file = name.split("$")[0].replace(".", "/") + ".java"
        found = self.sources.get(file)
        if not found:
            return None, f"{os.path.relpath(self.jars[name])}!/{file}" if self.of_a_rule(name) else "no source"
        root, path = found[0]
        replaced = root in REPLACEMENTS and len(found) > 1
        return path, os.path.relpath(path) + (", the distro's copy, which replaces upstream's" if replaced else "")

    def of_a_rule(self, name):
        return coverage.GENERATED_JAR.fullmatch(os.path.basename(self.jars[name]))

    def written(self, name):
        """Whether somebody wrote it, or a rule it is generated from; not a protocol."""
        return self.of_a_rule(name) or self.jars[name] in self.extensions or self.source(name)[0]

    def line(self, name, number):
        path, _ = self.source(name)
        if path and path not in self.texts:
            with open(path) as text:
                self.texts[path] = text.read().split("\n")
        lines = self.texts.get(path, [])
        return lines[number - 1].strip() if 0 < number <= len(lines) else ""


def ways(method, at, counts):
    """How often a condition went on, and jumped where."""
    following = method.conditions[at].following if at in method.conditions else None
    line = line_of(method, at)
    # Both ways of a jump back to the start of a loop are recorded as the end of it
    shown = [("goes on " if len(counts) > 1 else "end of a loop, ") + f"{counts[following]:,}"] if following in counts else []
    for target, count in sorted(counts.items()):
        # A negative index is none of the bytecode: a way the compiler left out, or one that throws
        if target != following and (target >= 0 or count):
            to = line_of(method, target)
            shown.append(("elsewhere " if target < 0 else f"to line {to} " if to != line else "jumps ") + f"{count:,}")
    return " | ".join(shown)


def show(name, only, code, profile):
    print(f"\n## {name}\n   {code.source(name)[1]}")
    for (method_name, descriptor), method in code.methods(name).items():
        if only and method_name != only and not method_name.startswith(f"lambda${only}$"):
            continue
        key = name, (method_name, descriptor)
        called = profile.calls[key]
        print(f"\n{line_of(method, 0):5}  {method_name}{simple(descriptor)}: called {called:,}")
        notes = []
        for at, condition in method.conditions.items():
            counts = profile.ways.get((key, at))
            if counts or called:
                notes.append((at, f"{condition.words or 'condition'}{' null?' if condition.null else ''}: "
                                  f"{ways(method, at, counts) if counts else 'never reached'}"))
        for (of, at), types in profile.met.items():
            if of == key:
                shown = ", ".join(f"{t.rpartition('.')[2]} {n:,}" for t, n in types.most_common(4))
                notes.append((at, f"met {shown}" + (f" and {len(types) - 4} more" if len(types) > 4 else "")))
        before = None
        for at, note in sorted(notes):
            line = line_of(method, at)
            if line != before and code.line(name, line):
                print(f"{line:5}      {code.line(name, line)[:110]}")
            before = line
            print(f"               {note}")


def one_sided(code, profile, wanted, least, nulls):
    """The conditions that always went one way, by how often they ran."""
    found = collections.defaultdict(list)
    for (key, at), counts in profile.ways.items():
        runs = sum(counts.values())
        # A few of 100,000 are the start of the process, or a race
        never = {way for way, count in counts.items() if count * 100_000 < runs and way >= 0}
        if not key or runs < least or not never or not wanted.search(key[0]) or key[0] not in code.jars \
                or not code.written(key[0]) or key[1][0] in ("equals", "hashCode"):
            continue
        method = code.methods(key[0]).get(key[1])
        condition = method and method.conditions.get(at)
        if not condition or GATES.search(condition.words) or never <= condition.throws or condition.null and not nulls:
            continue
        found[key[0], key[1][0], line_of(method, at)].append((runs, condition, ways(method, at, counts)))
    for (name, method, line), conditions_ in sorted(found.items(), key=lambda item: -max(c[0] for c in item[1])):
        print(f"{name}.{method}:{line}  {code.line(name, line)[:110]}")
        for _, condition, taken in conditions_:
            print(f"      {condition.words or 'condition'}{' null?' if condition.null else ''}: {taken}")
    print(f"\n{sum(map(len, found.values())):,} conditions on {len(found):,} lines ran {least:,} times or more, always one way",
          file=sys.stderr)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("profile", nargs="+", help=".iprof files, counted together")
    parser.add_argument("--code", action="append", default=[], metavar="CLASS[.METHOD]")
    parser.add_argument("--in", dest="wanted", type=re.compile, default=re.compile(""), metavar="CLASSES",
                        help="those to list, a regular expression on the full name")
    parser.add_argument("--min-runs", type=int, default=50_000, help="(default 50000)")
    parser.add_argument("--nulls", action="store_true", help="list the null checks too")
    parser.add_argument("--libs", default=coverage.LIBS, help="the jars of the image (default those of the last build)")
    parser.add_argument("--extension-jar", action="append", default=[], help="a jar of the project's own")
    parser.add_argument("--source", action="append", default=[], help="a source tree of the project's own")
    options = parser.parse_args()
    jars = sorted(glob.glob(os.path.join(options.libs, "*.jar")))
    if not jars:
        sys.exit(f"no jars in {options.libs}: build first (make compile), or name the directory with --libs")
    code, profile = Code(jars, options.extension_jar, options.source), Profile(options.profile)
    for asked in options.code:
        only, names = None, code.named(asked)
        if not names:
            outer, _, only = asked.rpartition(".")
            names = [name for name in code.named(outer) if only in (method for method, _ in code.methods(name))]
        if not names:
            sys.exit(f"no class or method {asked} in the jars")
        for name in names:
            show(name, only, code, profile)
    if not options.code:
        one_sided(code, profile, options.wanted, options.min_runs, options.nulls)


if __name__ == "__main__":
    try:
        main()
    except BrokenPipeError:
        sys.stderr.close()
