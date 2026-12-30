---
name: compiling-policy-build
description: Decide which profile (.iprof, published as `compiling-policy`) a native OAP image is optimized with (PGO), and record one - in the SkyWalking GraalVM distro or in a project that builds its own image from it, with its own rules, modules or storage. Checks what a profile covers, reads the code on the hot paths against it, writes the missing cases, records in scenarios, builds and checks an image, and pushes the profile to a registry from this machine. Use when an image is to be built with a profile, after rules or receivers were added, after an upstream sync or a move of the distro submodule, on a GraalVM bump, or when asked about profile coverage.
---

# Build the Compiling Policy: the Native Image's Profile

`docs/native-profile.md` of the distro explains what the profile is, how it is recorded, and every variable used here.
This is the procedure, and how to judge the result.

**Five hot paths decide**, here and in every project. A recording has to cover them; the coverage report has the zones that
tell. Sort a project's own code by the same five before you write a case, and spend the effort in this order:

| Hot path | Zones of the report | A project's own code on it |
|---|---|---|
| 1. ingest, analysis and processing of traces, logs and metrics | `entry points`, `providers` | receivers, fetchers, their handlers |
| 2. the script engines LAL, MAL, OAL, TAL | `... rules`, `MAL expressions`, `OAL dispatchers`, `OAL metrics`, `meter classes` | the rules of its overlay |
| 3. L1 and L2 aggregation | `aggregation and persistence` | workers, stream processors |
| 4. persistence in its storages | `aggregation and persistence` | batch DAOs, bulk writers |
| 5. the query APIs and their DAOs | `entry points`, `queries <storage>` | query handlers, query DAOs |

Zones of a project's own jars begin with `own`. What is on none of the five (the setup, dashboard templates, an
administrator's calls) may stay a known gap; write no case for it.

## 1. Where you are

The distro is this repository, or a submodule or checkout inside the project you run in. Find it, and use absolute
paths from here on: `make -C` resolves relative ones against the distro.

```bash
for d in . $(git config -f .gitmodules --get-regexp '\.path$' 2>/dev/null | cut -d' ' -f2); do
    [ -x "$d/test/profile/record.sh" ] && DISTRO=$(cd "$d" && pwd) && break
done
echo "$DISTRO"; git -C "$DISTRO" log -1 --oneline
```

A fork of the distro is a project of its own too: it finds the distro in `.`, may keep its cases in
`test/profile/cases`, and publishes to its own registry.

Then find out how the project builds its image: its `RULES_OVERLAY`, `M2_REPO`, `GRAAL_HOME`, image name and storage.
They are in its build script or CI. Pass the same ones below. A profile needs Oracle GraalVM: if the project builds
with GraalVM Community, say so and stop. Note the garbage collector it builds with too (`G1_REGION_SIZE`, or `--gc` in the
native image's arguments): the image that records has to have the same one, as the collector is compiled into the image.

## 2. What does the published profile miss?

Ask this first: it takes a compile, not a native build, and decides the rest.

```bash
$DISTRO/test/profile/registry.sh pull <dir>/ours        # prints what it was recorded from
make -C $DISTRO compile [RULES_OVERLAY=...]             # the classes this project's image is made of
make -C $DISTRO profile-coverage PGO_PROFILE=<dir>/ours/oap.iprof [EXTENSION_JARS=<jar>,<jar>] [LIBS=<dir>]
```

`EXTENSION_JARS` are the jars of the project's own code, `LIBS` the directory of all jars its image is made of when the
project assembles them itself. Without a published profile, or without access to it, go on with (c).

| What you find | Do |
|---|---|
| The gate passes, or names only code that sees little data | **(a) take ours**: go to step 6 with `PGO_PROFILE=<dir>/ours/oap.iprof` |
| It names rules, receivers, queries or providers on the five hot paths of this project (its scripts first: TAL and LAL, then MAL) | **(b) ours plus an own recording**: record with `BASE_PROFILE=<dir>/ours/oap.iprof`, build with both |
| A GraalVM that refuses the profile (`incompatible with the profile version`), most bundled rules excluded, or a very different mix of traffic, such as access logs only | **(c) an own full recording**, built with alone |

Many missing rules of files nobody here changed mean that the profile is of another upstream commit: generated class
names carry the rule's line. Compare its `submodule=` with `git -C $DISTRO/skywalking rev-parse HEAD`.

Tell the user which way you take and why, with the table the check printed. **What it names is the list of cases to
write.** From here on the order is fixed:

1. read the code, and write or extend the cases (step 3)
2. record (step 4)
3. the coverage gate passes (step 5)
4. only then build an optimized image (step 6) or publish the profile (step 7)

## 3. Write the cases

In the distro a case goes to `test/profile/cases` and its traffic into a scenario under `test/profile/scenarios`,
`everything` if no other fits. Another project has a scenario directory of its own, with the same layout; never edit the
distro's files from a project that has it as a submodule.

### Read the code first

**The code decides what a case has to be.** A profile is a record of which way every condition went, so a case is designed
from the decisions on a hot path, not from a list of features. The gate only says that a class ran. A receiver whose data
all has one shape passes it, and the compiler takes every other shape for code that never runs.

Read each hot path from its entry to the storage or the answer: in full for the project's own code and for whatever the
gate named, for the rest at least the code that is new since the last recording.

| Hot path | Start at | Follow it to |
|---|---|---|
| 1. ingest | the handler of the protocol (`server-receiver-plugin/*`, `server-fetcher-plugin/*`) and its `analyzer/*` | `SourceReceiver.receive`, `MeterSystem` |
| 2. script engines | the rule, then the class generated from it: its source is next to it in `precompiler-*-generated.jar` | the helpers it calls: `*RuntimeHelper`, `SampleFamily`, `core/dsl`, the functions in `core/analysis/meter/function` |
| 3. aggregation | the dispatcher or `MeterSystem`, then `core/analysis/worker` | `core/remote`, `MetricsPersistentWorker`, `core/analysis/metrics` |
| 4. persistence | `PersistenceTimer`, `IBatchDAO` | the storage plugin's converters and bulk processors, `library-*-client` |
| 5. queries | the resolver or HTTP handler | `core/query`, the storage's `*QueryDAO`, how the answer is written |

Read the code the image has. The distro replaces classes of upstream with copies of the same name, and runs the rules as
compiled classes, so upstream's file may not be the one. These are replaced, in `oap-libs-for-graalvm` and
`oap-graalvm-server`:

```bash
cd $DISTRO
classes() { sed 's#.*/src/main/java/##' | sort -u; }
comm -12 <(git ls-files 'oap-libs-for-graalvm/*.java' 'oap-graalvm-server/src/main/*.java' | classes) \
         <(git -C skywalking ls-files '*/src/main/java/*.java' | classes)
```

At every condition, switch and call of an interface on the way, ask **what decides it**. That says where the case goes:

| Decided by | For example | Goes into |
|---|---|---|
| the shape of the data | a number sent as integer or double, the protocol, a gateway instead of a sidecar, an attribute that is there or not | the data of a case or the `Traffic` class |
| a setting | the sample rate, how indices are cut | `compose.yml` of a scenario |
| a provider or an SPI | the storage, the analyzers in use | `STORAGES`, `compose.yml` |
| the state | the first time a service is seen and every time after, a cache hit, a full batch, the next minute, a stream that stays open or one for each message, another node | names that repeat, the rate, `DURATION`, streams kept as the senders keep them, the scenario `cluster` |
| the question | the step, the order, a condition given or left out | a query |
| a failure | null, a malformed input, a full queue | nowhere, or a few percent |

Then ask the profile which way it went, of the last recording or of `PGO_PROFILE`:

```bash
make -C $DISTRO read-profile CODE=<class>.<method>,<class>     # each condition of this code, with its counts
make -C $DISTRO read-profile CLASSES='\.server\.receiver\.'     # what ran often and always went one way, in these classes
```

For the project's own code add `EXTENSION_JARS=<jar> SOURCES=<its source tree>`, for an image it assembles itself `LIBS`.

```
  405      if (sum.getIsMonotonic()) {
               getSum getIsMonotonic: goes on 477,248 | to line 419 0
```

Here no sum ever went down, and what begins at line 419 is cold. Judge each condition that went one way:

- **Production goes the other way too**: write the case. Prove it first: what senders really send is in the protocol's
  `.proto` file, in their SDK, and in upstream's test samples, not in the name of the condition. In
  `LogEntry2MetricsAdapter.requestProtocol` only a scheme other than http is gRPC, and Envoy logs gRPC calls with `http`:
  that way stays cold in production too.
- **Both ways ran, but not as in production**: an error that is half of the calls, a cache that never hits. Change the
  weight, the names or the rate, not the case.
- **A call `met` one class where deployments have several**: a case for the others.
- **Only a failure goes there, or a value nobody sets**: leave it. Most of the list is this.

Behind a way that was never taken there is more code, shown as `never reached` or `called 0`: read on there, a case has to
take its conditions both ways as well. Early returns are such conditions: a request the handler turns away at once is
called, passes the gate, and covers nothing.

**A case is done when its line has the count**, not when the gate passes: record its scenario, and look at the same lines
again. Write down for the user which conditions you left one-sided on a hot path, and why.

### Write the case

Take a case from upstream before you make one up: `skywalking/oap-server/analyzer/*/src/test/resources/scripts` (rule
samples), `skywalking/test/e2e-v2/cases` (requests and scenarios). For a rule or a receiver of the project's own, take
its test samples, or what its agents really send, without names, addresses or keys of real systems.

| Missing | Case | Format |
|---|---|---|
| LAL rule | `cases/lal/<file>.data.yaml` | rule name, then its logs: `service`, `body-type`, `body`, `tags`; `source-attributes` for a rule over OTLP logs |
| MAL expression | `cases/mal/<file>.data.yaml` | `script` (the rule file, as `otel-rules/vm.yaml`) and `input`: metric, labels, value. It replaces upstream's sample of that file, so copy what that one covers |
| TAL rule, a virtual service | `cases/otlp/<name>.json` | a trace as OTLP JSON |
| native trace rule | `NativeAgents` in the distro, or a fixture upstream | |
| a query API over HTTP | `cases/queries/<api>.yaml`, and `<api>` in `TRAFFIC` | one request per handler method: `port`, `path`, `params` or `body`, `status`; variables as in `HttpQueries` |
| a GraphQL query | nothing | it is read from the schema; a new argument name may need a line in `GraphqlQueries` |
| a receiver, a gRPC service | a `Traffic` class, and its name in `TRAFFIC` | every handler method, bodies like the senders', values that grow; asynchronous calls with `oap.ignore()`, which counts failures; a `KeptStream` where senders keep their stream open |
| an OAL metric whose dispatcher ran | the traffic that has the source | the value the metric's `filter` asks for: a status code, a protocol, a pool type |
| a DAO method (`queries <storage>`) | the query that reaches it | find its callers; the arguments decide which method a service takes |
| a worker, a bulk writer | its stream's data | a kind of record or metric nothing sends |
| what only a real agent does | a directory in `e2e-cases.txt` with the reason | its compose file takes the image from `OAP_IMAGE` |
| a setup an e2e case has, under load | `E2E_SETUP=<path of the case>` in `scenario.env` | the case's compose file as it is, with `TRAFFIC` sent into it; never copy the case |
| a setting that turns code on | `compose.yml` of a scenario | |

`docs/native-profile.md` has an example of a query file and of a `Traffic` class under "Adding a Case". In the distro
the class goes to `test/profile/src` and into the list in `ProfileTraffic`; in another project into a jar in the
scenario's `lib/`:

```bash
javac -cp "$DISTRO/test/profile/target/classes:$DISTRO/test/profile/target/lib/*" -d <classes> <Traffic>.java
mkdir -p <classes>/META-INF/services
echo <class name> > <classes>/META-INF/services/org.apache.skywalking.oap.server.graalvm.profile.Traffic
jar -cf <scenario>/lib/traffic.jar -C <classes> .
```

(`$DISTRO/mvnw -f $DISTRO/test/profile/pom.xml package` makes the two directories; a recording does it too.)

A scenario starts from the `scenario.env` of the one here that is nearest: `TRAFFIC` names the data and the queries, and
a query answers only when data of its kind is sent too. What is off by default is turned on in `compose.yml`;
`scenarios/everything/compose.yml` has the settings. `COVERS` says what the scenario is for, as regular expressions on
the names the report prints (`fleet_L2_.*`), so its own profile is checked, not only the sum. A new scenario needs a
reason: a deployment whose settings or mix differ, not one more receiver. Its directory's name is the name of its files, so
give it one no other scenario has.

### Compare with upstream's tests

Reading can miss a setting that is decided far from the hot path, or a word of the query language. Upstream's e2e cases show
those. List what they use and nothing here does:

```bash
cd $DISTRO
settings() { grep -rhoE '\bSW_[A-Z0-9_]+' "$@" | sort -u; }
# Settings of the image that upstream's e2e cases set, and no scenario
comm -12 <(settings skywalking/test/e2e-v2/cases --include='docker-compose*.yml') \
         <(settings oap-graalvm-server/src/main/resources/application.yml) |
    comm -23 - <(settings test/profile/docker-compose.yml test/profile/scenarios)
# Words of the MQE grammar that no query uses
comm -23 <(grep -oE "'[a-z_]+'" skywalking/oap-server/mqe-grammar/src/main/antlr4/org/apache/skywalking/mqe/rt/grammar/MQELexer.g4 |
           tr -d "'" | sort -u) <(grep -oE '[a-z_]+' test/profile/cases/queries/mqe.yaml | sort -u)
```

Of the settings, most are addresses, passwords, ports and shorter periods for a quick test. Take one into a scenario when it
picks other code on one of the five paths, as `SW_STORAGE_ES_LOGIC_SHARDING` (how Elasticsearch's indices are cut) and
`SW_OTEL_TRACE_STORAGE` (how OTLP traces are stored) do, in a scenario that already has the data. TLS and other
versions of a storage are left out on purpose, see the docs. A project does the same with the settings of its own
deployments.

Keep the weights true to production: the profile records how often each branch is taken. A normal case may repeat; an
error, an abort or a malformed input has to stay a few percent of its kind, or the compiler lays out the code for the
failure. Counters have to grow between rounds.

## 4. Record

```bash
make -C $DISTRO native-image-instrumented docker-native-instrumented [RULES_OVERLAY=...] [DOCKER_IMAGE=<name>]
make -C $DISTRO record-profile [DOCKER_IMAGE=<name>] [SCENARIOS=<dir>/scenarios/<own>,mesh] [OUT_DIR=<dir>/own] \
    [BASE_PROFILE=<dir>/ours/oap.iprof] [EXTENSION_JARS=...] [LIBS=...]
```

- Try the cases first, with one scenario and `DURATION=150 STORAGES=banyandb`. The gate says what the rest would have to
  cover, so read only the zones you wrote cases for.
- Commit before the real recording: the profile names the commit it was recorded from.
- For (b), record the scenarios of your own, and of ours the ones like your deployments; for (c), all of them.
- Run both in the background, and on a shared machine pin each part to physical cores of its own (`OAP_CPUSET`,
  `STORAGE_CPUSET`, `LOAD_CPUSET`).

Read `<scenario>-<storage>-traffic.log` in the output directory (`$DISTRO/test/profile/target/profile` without
`OUT_DIR`) before anything else:

- **`did not start`**, with `exited (1)` above it: `docker run` the image with the same mounts and read its log. Files of a
  checkout made with umask 077 cannot be read by the container's user (`AccessDenied`): `chmod -R a+rX` on them.
- **`failed`**, once for rounds and once for calls: the data did not arrive, so its part of the profile is missing. Fix
  that first; a few in a hundred, at the start, are none. The recording fails when half of a kind's did, and names the
  kind in the line `failed: ...`.
- **`never answered`**: a query was asked and never had a success, or its answer told of an error inside. Is it a wrong
  case, a limit of the storage (add its `status` to the case), or a bug of the native image? Ask a JVM OAP the same to
  tell. A native-only failure is a finding to report, not a line to delete. `never answered, as known` is
  `getAllDatabases`, whose required `type` upstream never fills.
- **`never asked`**: the OAP had nothing to ask it for, such as a trace id or a profiling task. That is fine in a scenario
  that sends no data of that kind, and a missing case in the one that is about it.
- **An error in the OAP's log for a query that answered** is a finding too: some answers hide it.
- **`<scenario>-<storage>-oap.log`**: `failed to run` names a MAL expression its sample does not fit. Some errors are
  meant: upstream's checker fixtures have malformed segments on purpose (`UNRECOGNIZED`, `For input string: "abc"`).
- **`rounds` far below `planned`, or `the OAP lost data`** at the end: the load is too high, see below.

### How much payload

The load has to be production's in kind and in its proportions, not in its rate. Measured with the scenario `mesh` (4,000
access logs/s, agents, meters and queries for three minutes, the OAP on 8 CPUs, before it had the sidecars' metrics),
recorded again with another load:

| The other load | Compared with `mesh` |
|---|---|
| a quarter of the rate | too little: it lacks a way that `mesh` went, and three that four times the rate went, such as a top-N list that is full |
| twice, four times the rate | five new ways and one, most by chance: an alarm fired, the OAP booted late in a minute. 0.3% and 0.6% of all branch runs went otherwise |
| eight times the rate | the OAP lost 166,000 metrics, the log sender did 246 of 1,435 rounds and GraphQL 22 of 141: what it starves counts for little in the profile |
| the same rate for eight minutes | 21 new ways: alarms that fired, their events, timers, metadata that is looked up again. With them it knew all that four times the rate did |

So decide in this order:

1. **Kinds, and their share.** Step 3. No rate makes up for a shape that nobody sends. For each kind ask what the senders
   of a large deployment push: how many there are, how often each sends, how much is in one message. Every rule's class
   having run does not answer that. `envoy-metrics`, eight sidecars that send the rules' test samples, passed the gate, and
   only one of the receiver's three types of metric ever ran. 80 sidecars that send their statistics as Envoy does, 290 in
   a message every five seconds, doubled the calls of `mesh`, most of them to match the rules' regular expressions.
2. **Time and state.** At least three minutes for a scenario, as metrics are stored by the minute and queries begin after 75
   seconds, and more than five for the one with alarms and timers. Dozens of services whose names come back, so that caches
   hit and lists fill up.
3. **Rate, not too low.** Start with the `TRAFFIC` of the nearest scenario here. Then record once more with twice the data
   for twice the time, and ask what that knows and your recording does not:

   ```bash
   make -C $DISTRO record-profile SCENARIOS=<yours> OUT_DIR=<dir>/more BASE_PROFILE=<recorded>[,<base>] RATE=2 DURATION=<twice its own> \
     [EXTENSION_JARS=... LIBS=... KNOWN_GAPS=...]
   make -C $DISTRO read-profile PGO_PROFILE=<recorded>[,<base>] OTHER_LOAD=<dir>/more/oap.iprof [EXTENSION_JARS=... SOURCES=...] [LIBS=...]
   ```

   Compare with all profiles you build with: what one scenario lacks, another one often has. **It is enough when the list
   names nothing on a hot path.** What it does name is judged as in step 3: a state that takes time wants a longer
   `DURATION`, a shape wants a case, and only what comes with the amount wants a higher rate in `TRAFFIC`.
4. **Rate, not too high.** `rounds` close to `planned` for every kind, and `the OAP lost nothing`. Otherwise give the OAP
   more CPUs or lower the rates; the image that records is slower than the one you ship.
5. **The proof** is a load nobody recorded for, at the end of step 5, and after that the CPU, in step 6.

**On top of an e2e setup.** The requests of an e2e case, one every few seconds, show that something works. They make
nothing hot: `simple-java-agent` made a 25th of the calls of `mesh`. Where the setup is what you want, a real agent, a
gateway, several OAPs, name the case in `scenario.env` (`E2E_SETUP=<path from the scenario>`) and choose `TRAFFIC` and
`DURATION` as above. The recording starts the case's compose file as it is, without its trigger and checks, and sends the
load into it. Do not copy the case, and do not raise the rate of its trigger.

## 5. The coverage gate

The recording ends with it, and it has to pass: only then does the output directory have the `oap.iprof.zst` that can be
published. `coverage.txt` is its report. For each name it lists as missing, find out
why it did not run, in this order, and go back to step 3:

1. **The data does not come**: no sample, the wrong protocol, traffic that `TRAFFIC` does not name, or a receiver that
   is off in the Compose file.
2. **A filter drops it**: read the rule's `filter`, or a LAL rule's `layer` and first `abort`.
3. **It fails**: look for its name in `<scenario>-<storage>-oap.log`.
4. **It ran too seldom**: raise the rate, the number of samples or `DURATION`, not `--min-runs` or `--min-calls`.
5. **It cannot run here**: it needs a system the recording does not have (an evaluation judge, a Cilium cluster), or only
   answers "not supported". Only then add a line to the known gaps: a regular expression and the reason. A reason like
   "no case yet" is a case to write.

The known gaps are `test/profile/known-gaps.txt`; a project adds its own with
`KNOWN_GAPS=$DISTRO/test/profile/known-gaps.txt,<own file>`.

"Own classes that never ran" do not fail the gate. Go through them all the same: error handling and configuration
classes are expected there, a class of a hot path is a case to write.

**Then measure it on a load that was not recorded.** The gate says that everything ran once; only another load says whether
that was the code a real one runs. Take one the scenarios do not have, in this order: a copy of the project's real traffic or
its load test, its e2e cases, some of the distro's (`$DISTRO/test/e2e/cases`: a real agent, a storage, alarms, meters).

- **E2e cases**: a directory `<dir>/other-load` with an `e2e-cases.txt`, on each line the path of a case from there and the
  reason. Its compose file has to say `image: "${OAP_IMAGE:-...}"`, as those in the distro do, except the few that run in a
  Kubernetes cluster (`kind` in their `e2e.yaml`): leave these out. A case that names its image runs that one, and fails as
  `no container of ... ran`. Then record them, with the finished profile as the base, so that the gate at the end counts it:

  ```bash
  make -C $DISTRO record-profile SCENARIOS=<dir>/other-load OUT_DIR=<dir>/other-load/out BASE_PROFILE=<recorded>[,<base>]
  ```

  The load's profile is `<dir>/other-load/out/oap.iprof`.
- **Any other load**: run it against the *instrumented* image, stop that with `docker stop --timeout 300`, and copy
  `default.iprof` out of its working directory.

```bash
make -C $DISTRO profile-coverage PGO_PROFILE=<recorded>[,<base>] OTHER_LOAD=<load's profile> [EXTENSION_JARS=...] [LIBS=...]
make -C $DISTRO read-profile PGO_PROFILE=<recorded>[,<base>] OTHER_LOAD=<load's profile> [EXTENSION_JARS=... SOURCES=...] [LIBS=...]
```

The first prints the share of that load's calls whose methods the profile knows, and the most called ones it does not. **Below
99.5%, or with a hot method of the project's own among the unknown, a case is missing**: find what in that load calls it, and
go back to step 3. Unknown methods that are nearly all `com.oracle.svm.core.g1` or `...genscavenge` mean that the two images
have different garbage collectors.

The second names the conditions that went a way in that load which no scenario ever took. It is the sharper of the two: all
methods can be known, and a setting or a shape of data still missing. Judge each as in step 3. Both have to be recorded with
images of the same build, or conditions that only moved are listed too. The load of a test
is light: with it add `LEAST=20`, or the little it does is not listed. This is also the quickest
way to find what a deployment does that nobody thought of when reading the code.

## 6. Build and check an image

```bash
make -C $DISTRO native-image PGO_PROFILE=<file>[,<file>] [RULES_OVERLAY=...]
make -C $DISTRO docker-native [DOCKER_IMAGE=<name>]
DURATION=150 make -C $DISTRO check-native-image SCENARIOS=everything [DOCKER_IMAGE=<name>]
```

- The build log names the profiles (`native profile: ...`), and so does the image's label
  `org.apache.skywalking.compiling-policy`.
- GraalVM rates the profile while it builds, when `make` runs with
  `NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:+PGOPrintProfileQuality -H:-UnlockExperimentalVMOptions"`. In
  `Profile applicability is 26.69%. Profile relevance is 98.63%.` the second is the share of the profile that fits this
  code. It falls when the code moves on, so a `latest` far below that of its own commit is time for a new recording. The
  first is the share of all code, libraries included, that the profile has something of: compare it between recordings only.
- `check-native-image` runs the same traffic against it, of your own scenario too if you have one, and fails on a single
  query that was asked and never answered; the logs are in `OUT_DIR`, or in `test/profile/target/check`.
- Say an image got faster only with a measurement: the same load, the same CPU and memory limits, against an image of
  the same commit without the profile, more than one round each.

## 7. Keep the profile

**Ask the user before you push anything**: `latest` moves, and the next builds may take it. A project of its own
pushes to its own registry, with its own login:

```bash
export PROFILE_REPOSITORY=<registry>/<name>
REGISTRY_USER=... REGISTRY_TOKEN=... $DISTRO/test/profile/registry.sh push <dir>/own
```

`registry.sh check <dir>/own` tells beforehand whether a push takes it. One from uncommitted changes is refused: record
again from a commit, and set `ALLOW_DIRTY=1` only when the user says so. A timestamp never changes its profile.

Give the user the timestamp and the digest it printed. A build pulls it by either tag, and names it in its record and
label once it was pulled. Never push to the distro's own repository from another project.

**A new package on GHCR** is private when a login creates it, whatever the repository is, and only its admin can change that, on
the website. One that a workflow creates with its `GITHUB_TOKEN` has the visibility of the repository. So for a public
one let a workflow run `registry.sh push` once, on a branch you delete afterwards; later pushes come from the machine.

---

## Only in the distro's own repository

Everything above holds here too, with `DISTRO=.` and without the variables in brackets. In addition:

**When to record again**

- **After an upstream sync** that changed rules (MAL, LAL, TAL, OAL), a DSL engine, a receiver, a query protocol or a
  storage plugin. A sync that only bumps versions does not need one.
- **After a rule file, a module or a query API was added** here, and **on a GraalVM bump**.

After a sync, run the two comparisons of step 3 as well: a new setting or MQE function is not in the gate's report. Then read
the code on the hot paths that changed, as in step 3: a new condition in a class that already ran is in no report either.
Step 2 tells the rest; what changed since the recording is

```bash
git -C skywalking diff --stat <recorded submodule commit> HEAD -- oap-server/server-starter/src/main/resources oap-server/analyzer oap-server/server-receiver-plugin oap-server/server-query-plugin oap-server/server-core oap-server/server-storage-plugin
```

Record always in full, all scenarios: others build with this profile. A sample upstream lacks is worth
a PR there, after which the case here can go.

**Publishing `latest`**

Ask the user first: every build that does not name a timestamp takes it. The push goes straight from this machine to GHCR,
from no workflow, with a `gh` login that may write packages. `gh auth status` lists `write:packages`, or the user adds it, as
it is confirmed in a browser: `gh auth refresh -h github.com -s write:packages`.

```bash
REGISTRY_USER=$(gh api user -q .login) REGISTRY_TOKEN=$(gh auth token) test/profile/registry.sh push test/profile/target/profile
make fetch-profile     # as every build does, without a login: has to print the new timestamp
```

Give the user the timestamp and the digest.

- `latest` was a mistake: `make fetch-profile PROFILE_TAG=<earlier timestamp>`, then push `test/profile/target/fetched`: only `latest` moves.
- To repeat a build, read the timestamp from its log or its image label, and fetch that tag.
