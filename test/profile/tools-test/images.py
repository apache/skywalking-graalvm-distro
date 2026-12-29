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
"""An image in miniature: jars of class files made here, and profiles of them."""
import json
import os
import struct
import subprocess
import sys
import zipfile

PROFILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SKYWALKING = "org.apache.skywalking.oap."
CORE = SKYWALKING + "server.core."
ANNOTATION = "Lcom/linecorp/armeria/server/annotation/%s;"
STREAM = "Lio/grpc/stub/StreamObserver;"
PRIMITIVES = {"V": "void", "I": "int", "J": "long", "Z": "boolean"}


def method(name, descriptor="()V", annotation=None, returns=None, access=0x0001, code=(), lines=()):
    """returns: the string, or with a leading / the class, the method begins with loading. code instead: hexadecimal
    instructions, ("call", name, descriptor) and ("text", string); lines: pairs of a bytecode index and a line."""
    return name, descriptor, annotation, returns, access, code, lines


def class_file(name, parent="java.lang.Object", interfaces=(), methods=(), access=0x0021):
    pool, index = [], {}

    def add(tag, value):
        if (tag, value) not in index:
            data = struct.pack(">H", len(value)) + value.encode() if tag == 1 else \
                struct.pack(">HH", *value) if tag in (10, 12) else struct.pack(">H", add(1, value))
            pool.append(bytes([tag]) + data)
            index[tag, value] = len(pool)
        return index[tag, value]

    def owner(value):
        return add(7, value.replace(".", "/"))

    def attribute(attribute_name, data):
        return struct.pack(">HI", add(1, attribute_name), len(data)) + data

    def assembled(item):
        if isinstance(item, str):
            return bytes.fromhex(item)
        if item[0] == "text":
            return b"\x13" + struct.pack(">H", add(8, item[1]))
        return b"\xb6" + struct.pack(">H", add(10, (owner(name), add(12, (add(1, item[1]), add(1, item[2]))))))

    body = struct.pack(">HHHH", access, owner(name), owner(parent), len(interfaces))
    body += b"".join(struct.pack(">H", owner(i)) for i in interfaces) + struct.pack(">HH", 0, len(methods))
    for method_name, descriptor, annotation, returns, method_access, instructions, lines in methods:
        attributes = []
        if instructions:
            code = b"".join(assembled(item) for item in instructions)
            table = struct.pack(">H", len(lines)) + b"".join(struct.pack(">HH", *pair) for pair in lines)
            attributes.append(attribute("Code", struct.pack(">HHI", 2, 2, len(code)) + code + struct.pack(">HH", 0, 1)
                                        + attribute("LineNumberTable", table)))
        if returns:
            constant = owner(returns[1:]) if returns.startswith("/") else add(8, returns)
            # aload_0 before it in a constructor, then ldc_w and return
            code = (b"\x2a" if method_name == "<init>" else b"") + b"\x13" + struct.pack(">H", constant) + b"\xb1"
            attributes.append(attribute("Code", struct.pack(">HHI", 2, 1, len(code)) + code + struct.pack(">HH", 0, 0)))
        if annotation:
            attributes.append(attribute("RuntimeVisibleAnnotations", struct.pack(">HHH", 1, add(1, annotation), 0)))
        body += struct.pack(">HHHH", method_access, add(1, method_name), add(1, descriptor), len(attributes))
        body += b"".join(attributes)
    body += struct.pack(">H", 0)
    return struct.pack(">IHHH", 0xCAFEBABE, 0, 61, len(pool) + 1) + b"".join(pool) + body


def jar(path, classes=None, files=None):
    """classes: name -> the arguments of class_file."""
    with zipfile.ZipFile(path, "w") as out:
        for name, arguments in (classes or {}).items():
            out.writestr(name.replace(".", "/") + ".class", class_file(name, **arguments))
        for name, text in (files or {}).items():
            out.writestr(name, text)
    return path


def profile(path, calls, ways=(), met=()):
    """calls: "class.method(descriptor)" -> how often. ways and met: that method, a bytecode index, and there the bytecode
    index it went to or the class it met -> how often."""
    types, methods, counts = {}, [], []

    def type_id(name):
        return types.setdefault(name, len(types) + 1)

    def names(descriptor):
        while descriptor:
            end = descriptor.index(";") + 1 if descriptor[0] == "L" else 2 if descriptor[0] == "[" else 1
            yield descriptor[1:end - 1].replace("/", ".") if descriptor[0] == "L" else \
                descriptor[:end] if descriptor[0] == "[" else PRIMITIVES[descriptor[0]]
            descriptor = descriptor[end:]

    for number, (called, count) in enumerate(calls.items(), 1):
        full, _, rest = called.partition("(")
        parameters, _, returned = rest.partition(")")
        owner, _, name = full.rpartition(".")
        signature = [type_id(t) for t in [owner, *names(returned), *names(parameters)]]
        methods.append({"id": number, "name": name, "signature": signature})
        counts.append({"ctx": f"{number}:3<999:1", "records": [count]})
    with open(path, "w") as out:
        numbers = {called: number for number, called in enumerate(calls, 1)}
        json.dump({
            "version": "1.1.0",
            "conditionalProfiles": [
                {"ctx": f"{numbers[called]}:{at}<999:1",
                 "records": [n for i, (to, count) in enumerate(counts_.items()) for n in (to, i, count)]}
                for called, at, counts_ in ways],
            "virtualInvokeProfiles": [
                {"ctx": f"{numbers[called]}:{at}", "records": [n for t, count in counts_.items() for n in (type_id(t), count)]}
                for called, at, counts_ in met],
            "types": [{"id": i, "name": n} for n, i in types.items()], "methods": methods,
            "callCountProfiles": counts}, out)
    return path


def run(script, *arguments, **environment):
    """A script of test/profile as a user calls it: its exit code and what it printed."""
    command = [sys.executable, "-B"] if script.endswith(".py") else []
    done = subprocess.run([*command, os.path.join(PROFILE, script), *arguments], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, env={**os.environ, **environment})
    return done.returncode, done.stdout
