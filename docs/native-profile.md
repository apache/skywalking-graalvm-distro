# Building with a Recorded Profile

**Build every image that serves real data with a recorded profile.** The published images are built with one. For an image of
your own, the published profile is one command away:

```bash
make fetch-profile
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
```

An instrumented image records the profile (`.iprof`) while it runs: which code runs hot, and which way its branches go.
`native-image --pgo` optimizes with it (profile-guided optimization, PGO). This repository has what it takes to record
such a profile of the OAP server, to see what it covers, and to share it. A project that builds its own image from this
repository can use the published profile, record its own, or both: see
[In a Project of Your Own](#in-a-project-of-your-own).

## Always Build with a Profile

A JVM optimizes while it runs: its JIT compiler counts what the server does, and compiles the hot code for what it saw. A
native image is compiled once, before it has run at all, and stays that way. Without a profile the compiler has to guess
which of the methods run all the time and which once at boot, which way a condition goes, and which of the classes behind an
interface is called.

In an OAP these guesses are expensive. All its data goes through a small part of the code: the parsers of the protocols, the
classes generated from the rules, the aggregation, the bulk writers. Much of that is reached through interfaces that
hundreds of generated classes implement, so the compiler can neither tell the hot part from the rest nor inline across it.
The profile tells it both. The same source under the same load:

| | Without a profile | With the profile | |
|---|---|---|---|
| CPU | 4.45 cores | 3.50 cores | 21% less |
| Memory of the process | 5.0 GB | 4.5 GB | 10% less |
| Writing a round of metrics to the storage | 8.5 s | 6.5 s | 24% less |
| Size of the binary | 369 MB | 265 MB | 28% less |

(Access logs of a mesh with 2,000 services, 10,000 a second, stored in BanyanDB, which is one of the loads the profile was
recorded with; G1, `-Xmx20g` with about 15% of it in use, amd64; one run of four minutes each.)

It costs a download of 10 MB, and the build takes no longer. The published profile is enough as long as it knows your hot
code. Rules and modules of your own, a module that is off by default, or very different traffic can need a recording:
[In a Project of Your Own](#in-a-project-of-your-own) shows how to find out.

Build without one only to see whether a change compiles, boots and answers. `make native-image` then says `native profile:
none`, and so does the label of the Docker image. Neither deploy such an image nor measure with it: it is slower than the same
code has to be. Profiles need **Oracle GraalVM**. GraalVM Community, which `make native-image-macos` runs, has no PGO, so its
image is one to try a change with.

## Building with the Published Profile

```bash
make fetch-profile                                                        # the latest one
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
make docker-native
```

Profiles are published at `ghcr.io/apache/skywalking-graalvm-distro/compiling-policy`, one OCI artifact per recording.
What it holds is GraalVM's profile (PGO); the name keeps it apart from SkyWalking's own profiling features.

It is tagged with the UTC time it was recorded at (`20261229T013000Z`) and with `latest`, which moves to the newest.
Builds take `latest`, so the same source can compile to another binary after a new recording. Each build therefore says
what it took: `make fetch-profile` prints the timestamp `latest` stood for and the artifact's digest, `make
native-image` prints it again and writes it to `oap-graalvm-native/target/native-profile.txt`, and `make docker-native`
labels the image with it (`none` for a build without a profile):

```bash
docker image inspect -f '{{index .Config.Labels "org.apache.skywalking.compiling-policy"}}' skywalking-oap-native
# ghcr.io/apache/skywalking-graalvm-distro/compiling-policy:20261229T013000Z@sha256:...
```

To repeat that build, fetch the profile by its timestamp: `make fetch-profile PROFILE_TAG=20261229T013000Z`.

`PGO_PROFILE` takes several profiles, separated by commas, and the record and the label name every one of them; one
that was not fetched from a registry is named `local@sha256:<digest of the file>`.

A profile of an older commit always gives a correct image: code it does not know is compiled as cold. The artifact's
annotations tell what it was recorded from (the commits of this repository and of the submodule, and the GraalVM
version); `make fetch-profile` prints them. With another GraalVM version, the format of the profile decides: another
major version of it fails the build (`incompatible with the profile version`), another minor one is accepted.

An image built with a profile is compiled at `-O3`, which by default drops top frames, or gives a wrong line, in the
stack trace of an exception the JVM itself throws, such as a `NullPointerException`. The build keeps these stack traces
exact, for 3% of the binary's size.

## What a Recording Must Cover

The compiler spends its effort on the code the profile knows and little or none on the rest, so an image is only as good as
its profile on the paths that see all its data. These are the five, the zone of the [coverage report](#the-coverage-gate)
that judges each, and what of a project's own code belongs to it:

| Hot path | Judged by the zones | Your own code on it |
|---|---|---|
| 1. ingest, analysis and processing of traces, logs and metrics | `entry points`, `providers` | a receiver, a fetcher, their handlers |
| 2. the script engines: LAL, MAL, OAL, TAL | `TAL rules`, `LAL rules`, `MAL expressions`, `OAL dispatchers`, `OAL metrics`, `hierarchy rules`, `meter classes` | the rules an overlay adds or changes |
| 3. L1 and L2 aggregation, within a node and between nodes | `aggregation and persistence` | a stream processor or worker |
| 4. persistence in each supported storage | `aggregation and persistence` | the batch DAO or bulk writer of a storage plugin |
| 5. the query APIs and the DAOs below them | `entry points`, `queries <storage>` | a query handler, the query DAOs of a storage plugin |

What is on one of them needs a case. What is off them, such as the setup, dashboard templates or an administrator's calls,
may stay out with a reason.

## Recording a Profile

The order matters, as what the traffic forgets is a slow path in the image:

1. write or extend the cases, until each rule, receiver, storage and query API has one
2. record
3. the coverage gate passes
4. only then build an optimized image, or publish the profile

**Record with the garbage collector the image ships with.** The collector is compiled into the image, so the profile of an
image with another one knows nothing of its code, the write barriers and allocation paths that every method runs.
`make native-image-instrumented` and `make native-image` both take G1; where you set `G1_REGION_SIZE=`, for the Serial
collector, set it for both. One profile serves the `-large-heap` image too.

```bash
make native-image-instrumented     # an image that counts what it runs; never one to ship
make docker-native-instrumented    # skywalking-oap-native:instrumented
make record-profile                # about 50 minutes
```

`make docker-native-instrumented` labels the image with what its binary was built from (the commits of this repository and
of the submodule, the GraalVM version), which the profile takes over.

`make record-profile` runs `test/profile/record.sh`: one run of the instrumented OAP for each scenario and storage, each
writing its own profile. The profiles are merged into the one that is published. Every recording has a Compose project
of its own, named in the first line it prints, and touches nothing outside it. Pick scenarios with
`SCENARIOS=mesh,cluster`; `DURATION` and `STORAGES` replace what they say, for a quick try, and `RATE` multiplies the
rates of the data. The script's header has all variables. The CPUs of the OAP, the storage and the load can be pinned
with `OAP_CPUSET`, `STORAGE_CPUSET` and `LOAD_CPUSET`, such as `0-7,24-31`; on a shared machine, keep them on separate
physical cores. They do not reach the containers of e2e cases, whose compose files would need a `cpuset` of their own.

The run needs Docker, with limits that add up to 18 CPUs and 26 GB (the cluster scenario: 24 CPUs and 36 GB), `zstd` and
Python 3. The `e2e` scenario also needs [`e2e`](https://github.com/apache/skywalking-infra-e2e), `swctl` and `yq` on the
`PATH`.

| File in `test/profile/target/profile/` | |
|---|---|
| `oap.iprof` | the merged profile, what `PGO_PROFILE` takes. After a recording that failed, only to look into |
| `oap.iprof.zst`, `oap.iprof.properties` | what is published: the profile compressed, and what it was recorded from. Written last, when the traffic and the coverage gate have passed |
| `<scenario>-<storage>.iprof` | the profile of one run, and `-1`, `-2` for the OAPs of a cluster; kept here only |
| `<scenario>-<storage>-traffic.log`, `-oap.log` | what was sent, the calls that failed and every query that never answered; the OAP's log |
| `coverage.txt` | the coverage report |

A recording fails when a kind of traffic never ran, when half of its rounds or calls did not succeed, or when none of its
queries answered: its part of the profile would be missing. An answer that tells of an error inside, as MQE, PromQL and
GraphQL do with HTTP 200, is none.

`make check-native-image` sends the same traffic to an image without recording, by default to the one `make
docker-native` made: a way to see that an image built with a new profile boots and answers. There, a single query that was
asked and never answered fails it.

### The Scenarios

An OAP is not used one way. Each scenario under `test/profile/scenarios` is a directory with the settings and the load of
one typical use, which is what makes its code hot, and one brings the rest of the features in at a medium load:

| Scenario | Storage | Runs hot |
|---|---|---|
| `mesh` | both | what sidecars push: access logs through ALS and the LAL rules, and Envoy's metrics through the MAL rules; over few agent segments |
| `otlp-analysis` | BanyanDB | OTLP traces analyzed by the TAL rules, with OTLP metrics |
| `metrics-and-traces` | BanyanDB | OTLP metrics through the MAL rules, traces only stored; PromQL and TraceQL |
| `cluster` | BanyanDB | two OAPs that find each other through a Kubernetes API and send metrics to one another; OTLP traces stored as Zipkin's, native ones sampled by half |
| `everything` | both | every receiver, fetcher and exporter, every query API, and alarm rules that fire; in Elasticsearch an index for each kind of metric and record, where `mesh` has one for all |
| `e2e` | as the cases | profiling tasks real agents carry out: the few e2e cases in its `e2e-cases.txt` |

| In a scenario's directory | |
|---|---|
| `scenario.env` | `STORAGES`, `DURATION`, `TRAFFIC` (names, `name*2` for twice the rate; a wrong one prints them all) and `COVERS`, what this profile alone has to cover: regular expressions on the names of the coverage report |
| `compose.yml` | optional: the OAP's settings and more services, merged into `test/profile/docker-compose.yml` |
| `cases/`, `lib/` | optional: cases added to `test/profile/cases`, and jars with traffic of your own |
| `e2e-cases.txt` | instead of all these: directories of e2e cases, with the reason for each. They run as they are, with the few requests they send |

**The setup of an e2e case, with this load.** An e2e case has a setup worth recording, such as a real agent, a gateway or
several OAPs, but its own requests are few: one every few seconds, enough to test and not to make code hot. Name the case in
`scenario.env` instead of copying it, and the recording starts its compose file as it is, then sends `TRAFFIC` into it:

```bash
E2E_SETUP=../../../e2e/cases/simple-java-agent
DURATION=180
TRAFFIC="agents agent-polls logs graphql mqe"
```

The path starts at the scenario's directory. The case has to run on Compose and take the OAP's image from `OAP_IMAGE`, as
those in `test/e2e/cases` do. Its trigger and its checks do not run. `STORAGES` is not used, the case has a storage of its
own, and the files of the run are named `<scenario>-<case>`.

**One version of each storage is enough**, as the OAP's client runs the same code against the others. The same load on
Elasticsearch 7.17 and 8.18, on a BanyanDB liaison with a data node, on BanyanDB with a password, and of two OAPs on
Elasticsearch had less than 0.001% of its calls in methods the profile does not know. To ask about another storage, record a
run on it (`ES_VERSION`, or `E2E_SETUP`) and name its profile in [`OTHER_LOAD`](#a-load-that-was-not-recorded).

Not recorded: TLS, which takes certificates, and clients that use them. Towards the storage it is little: with TLS and a
password, on BanyanDB, Elasticsearch and OpenSearch, less than 0.05% of the calls were new to the profile. Of an OAP that
ends TLS on its gRPC and HTTP ports nothing was measured: let a proxy do it, or record a scenario of your own.

The load is a medium one on purpose. What matters is that the common paths run far more often than the rare ones, as
they do in production. Four times the data went one way in the OAP's code that the recording of `mesh` did not know, eight
times the data overloaded the OAP, but five more minutes at the same rate went 21: alarms, timers, caches that expire. The
traffic's log ends with the rounds each kind did against those planned, and with what the OAP lost, which is how a load
that is too high shows. `RATE=2` sends twice the data, of every kind but the queries, to see whether a load is enough; the
skill has the procedure.

`test/profile/` is a Maven module of its own, not part of the build. It replays upstream's samples rather than data made
up here, so it follows the submodule: the test samples of the MAL and LAL rules, each through the protocol its rules
listen to, the recorded OpenTelemetry Demo trace, the native trace checker fixtures, the AI agent conversations of the
e2e tests. The GraphQL queries are read from the schema of the running OAP, and asked with names it has data of.

### The Coverage Gate

```bash
make profile-coverage                             # of the last recording
make profile-coverage PGO_PROFILE=<file>,<file>   # of these profiles together
```

| Zone | Covered when |
|---|---|
| TAL, LAL, MAL and hierarchy rules, OAL dispatchers and metrics, meter classes | the class generated from the rule ran on data 100 times. Of OAL each metric, as a filter may keep every source of its dispatcher from it |
| aggregation and persistence | the worker, stream processor, remote client or handler between nodes, or bulk writer took data 100 times |
| queries `<storage>` | the public method of a DAO of that storage was called once. For every storage the profile ran on; one it did not is missing among the providers. A DAO of your own outside the package of a storage provider is in `own queries elsewhere` |
| entry points | the gRPC, HTTP or GraphQL query method, or the Netty or Kafka handler was called 10 times. A person asks a query now and then, and its work is in the code below it, which the call runs thousands of times |
| mutations | the GraphQL mutation was called once |
| providers | the module provider started, and an entry point in its package was called, or other code there ran 100 times. A provider's package inside it is judged alone. One that no jar has is missing |

The zones are read from the class files of the image's jars, so new code shows up by itself. The rest of the hand-written
code is not judged: much of it only handles errors, or runs once at boot. The gate fails on a name that is neither covered
nor listed with a reason in `test/profile/known-gaps.txt`, and on an entry there whose names are covered by now. Where two
classes of a zone share a short name, each is named `<name> of <class>`. The classes judged are the ones of the last build
here; `LIBS=<directory>` names the jars of another one, which have to be all the jars of an image.

A generated class is known by its name, made of the rule's file, line and metric. A rule whose expression changed in place,
in a rules overlay or after an upstream sync, keeps its name and passes the gate with the profile of the old expression. Record
again when such a rule is hot.

`make test-profile` tests the gate, the reader below, and the checks of a profile before it is published, on small made-up
jars.

### Reading the Profile

The gate knows that a class ran, not which way. A receiver whose data all has the same shape passes it, and the compiler
takes the code for every other shape for cold. An `.iprof` has the count of each way of a condition, and
`make read-profile` lays them over the source:

```bash
make read-profile CODE=OpenTelemetryMetricRequestProcessor.adaptMetrics   # a method or a class, several by commas
make read-profile CLASSES='\.server\.receiver\.'                          # conditions that always went one way
```

```
  405      if (sum.getIsMonotonic()) {
               getSum getIsMonotonic: goes on 477,248 | to line 419 0
```

All sums only grew: what line 419 does with the others is cold, though the receiver, its rules and its storage are covered.
A condition is shown by its line and by the calls, fields and strings it is made of, which is all there is for a class
generated from a rule. The source is the one the image has, so where this repository replaces a class of upstream it is the
copy here. `PGO_PROFILE`, `LIBS` and `EXTENSION_JARS` are those of the gate, `SOURCES` the source trees of your own code. The
[format](https://www.graalvm.org/latest/reference-manual/native-image/optimizations-and-performance/PGO/iprof-file-format/)
is public.

Most conditions that went one way only guard against failures and stay so. The others are what cases are designed from: read
the code of a hot path from its entry to the storage, and for each decision on it send what goes either way in production,
about as often. The skill has the procedure.

### A Load That Was Not Recorded

The gate knows what has to run. Whether the profile also knows what a real load runs is a measurement: record a load the
scenarios do not have with the same instrumented image, and ask how much of it the profile knows. The e2e cases of this
repository are such loads. Name some in the `e2e-cases.txt` of a scenario directory of your own, each as a path from there
and the reason:

```bash
make record-profile SCENARIOS=$PWD/other-load OUT_DIR=$PWD/other-load/out BASE_PROFILE=<recorded profile>
make profile-coverage PGO_PROFILE=<recorded profile> OTHER_LOAD=$PWD/other-load/out/oap.iprof
make read-profile PGO_PROFILE=<recorded profile> OTHER_LOAD=$PWD/other-load/out/oap.iprof
```

With `BASE_PROFILE` the gate at the end of the recording counts both, so it does not ask a few cases to cover everything. A
benchmark or a copy of real traffic works too: run it against the instrumented image, which writes `default.iprof` into its
working directory when it is stopped with `SIGTERM`.

`profile-coverage` prints the share of that load's calls that went to methods the profile knows, and the most called
others. Less than 99.5%, or a method of your own among them with one of 100,000 calls, fails: a case is missing. When the
others are nearly all `com.oracle.svm.core` classes of a garbage collector, the two images were built with different ones.

`read-profile` prints the conditions that went a way in that load which the recording never took, such as those behind a
setting that no scenario has. Record both with images of the same build: a condition is known by its place in the bytecode.
`LEAST=<n>` is how often one has to go such a way to be listed, 500 times by default; take 20 for a light load, such as an
e2e case.

### Adding a Case

| Missing | Case |
|---|---|
| a LAL rule | `cases/lal/*.data.yaml`: its logs, in the format of upstream's LAL tests |
| a MAL rule file | `cases/mal/*.data.yaml`: its samples, in the format of upstream's MAL tests, used in place of upstream's. `script` names the rule file, `otel-rules/vm.yaml` for example |
| a TAL rule | `cases/otlp/*.json`: a trace as OTLP JSON |
| an HTTP query | `cases/queries/<api>.yaml`; the file's name goes into `TRAFFIC` |
| a GraphQL query | nothing, it is read from the schema |
| a receiver | a `Traffic` class; its name goes into `TRAFFIC` |
| an OAL metric whose dispatcher ran | the value its `filter` asks for, in the traffic that has the source |
| a DAO method | a query that reaches it: look for its callers |
| a way of a condition, seen with `make read-profile` | what decides it: the shape of the data, a setting of the scenario, or the state, such as names that repeat or a stream that stays open |

A **query API** needs a request per handler method, with parameters that find data, so its traffic must run in the same
scenario. Variables such as `${service}` are filled with what the OAP has (`HttpQueries` lists them); `${duration}` is a
range by the minute, now and then by the hour or the day, as each has tables of its own:

```yaml
defaults:
  port: 12800
requests:
  - path: /graph/v1/neighbors
    params: {service: '${service}', depth: 2}
```

A **receiver** needs data like its senders', with values that grow, over the protocol they use, for each of its handler
methods. `Oap` has the gRPC channel (`channel`), sends HTTP bodies (`send`), asks GraphQL (`graphql`) and gives the
observer for asynchronous gRPC calls (`ignore()`), which counts the ones that fail. A sender that keeps its stream open
has to do so here too, with a `KeptStream`, or the setup of a call is recorded as a part of every message:

```java
public final class TrackTraffic implements Traffic {
    private Oap oap;

    @Override
    public String name() {
        return "tracks";
    }

    @Override
    public long periodMillis() {
        return 200;
    }

    @Override
    public void connect(final Oap oap) {
        this.oap = oap;
    }

    @Override
    public int send(final int round) throws Exception {
        final String track = "{\"truck\":\"truck-" + round % 20 + "\",\"km\":" + round + "}";
        oap.send(12800, "/v1/tracks", "application/json", track.getBytes(StandardCharsets.UTF_8));
        return 1;
    }
}
```

## In a Project of Your Own

A project with this repository as a submodule or a fork, and rules, modules or a storage of its own (see
[Compiling Your Own Rules](rules-overlay.md)), starts with the profile published here and asks what it misses. That
takes a compile, not a native build:

```bash
DISTRO=$PWD/skywalking-graalvm-distro
$DISTRO/test/profile/registry.sh pull $PWD/profile/ours                       # no login, no make; any directory
make -C $DISTRO compile RULES_OVERLAY=$PWD/rules
make -C $DISTRO profile-coverage PGO_PROFILE=$PWD/profile/ours/oap.iprof \
    EXTENSION_JARS=$PWD/my-receiver/target/my-receiver.jar LIBS=$PWD/my-dist/target/libs
```

`EXTENSION_JARS` are the jars of your own code: their entry points, providers, workers and DAOs get zones of their own in
the report (`own entry points`), whatever their packages, and classes in them that never ran are listed, which does not
fail the gate. `LIBS` is the directory of all jars your image is made of, without it the last build here. When one of your
jars has `META-INF/oap-graalvm-extension.properties`, its `modules` are the providers that are judged, and one the jars do
not have is missing: name the jar that has it too.

- **It misses little that is hot for you**: build with the published profile.
- **It misses your own rules, receivers, queries or storage**: what it names is the list of cases to write. Record those,
  and build with both profiles. Add the bundled rules you changed: the gate knows them by name only.
- **Your image is another one**, built with another GraalVM version or for a very different mix of traffic: record a
  profile of its own and build with that alone.

### Recording Your Own

Write a scenario directory in your repository, with your settings, cases and `Traffic` classes. Its `scenario.env` can be
as short as this, and a receiver or a query API that is off by default is turned on in its `compose.yml`, as
`scenarios/everything/compose.yml` does:

```bash
STORAGES=elasticsearch
DURATION=180
TRAFFIC="tracks otlp-metrics logs graphql mqe"
COVERS="otel_rules_fleet_.* fleet_L\d+_.*"
```

Run it on your instrumented image, with scenarios of this repository if you like:

```bash
make -C $DISTRO native-image-instrumented docker-native-instrumented RULES_OVERLAY=$PWD/rules DOCKER_IMAGE=my-oap
make -C $DISTRO record-profile DOCKER_IMAGE=my-oap SCENARIOS=$PWD/profile/scenarios/fleet,mesh OUT_DIR=$PWD/profile/own \
    BASE_PROFILE=$PWD/profile/ours/oap.iprof
make -C $DISTRO native-image RULES_OVERLAY=$PWD/rules \
    PGO_PROFILE=$PWD/profile/ours/oap.iprof,$PWD/profile/own/oap.iprof
make -C $DISTRO docker-native DOCKER_IMAGE=my-oap
```

Give absolute paths without spaces: `make -C` resolves a relative one against this repository. Several are separated by
commas.

| Variable | |
|---|---|
| `SCENARIOS` | paths of your scenario directories, names of the ones here. No two directories of one recording may have the same name |
| `DOCKER_IMAGE` | the name of your image, without a tag; the instrumented one is `<name>:instrumented`. `OAP_IMAGE` names any other image to run |
| `OUT_DIR` | where the result goes |
| `BASE_PROFILE` | profiles the recording will be used together with, counted by the gate |
| `EXTENSION_JARS`, `LIBS` | as above |
| `KNOWN_GAPS` | known-gaps files used instead of the one here. To add yours to it, name both |

- Relative paths in a scenario's `compose.yml` start at `test/profile`; `${SCENARIO_DIR}` is the scenario's directory.
  What the traffic has to wait for, such as a sender of yours, goes into `depends_on` of the `traffic` service.
- A storage of your own is a service with a profile of its name and a health check. `SW_STORAGE` is that name too, unless
  the file sets another.
- `Traffic` classes come in a jar in `lib/`, compiled against `test/profile/target/classes` and named in
  `META-INF/services/org.apache.skywalking.oap.server.graalvm.profile.Traffic`.
- E2e cases of yours go into an `e2e-cases.txt`; their compose files have to take the image from `OAP_IMAGE`, as
  `image: "${OAP_IMAGE:-my-oap:latest}"`. A case that ran another image fails.
- The traffic is made for the rule files the image carries in `compiled-rules/`, so an excluded bundled rule gets no data
  and an added one needs a case.

An image built another way than by `make docker-native-instrumented` works too, as long as it is started the same way
(`JAVA_OPTS` reaches the binary, `compiled-rules/` is in the working directory). What it was built from goes into the
profile through its labels; without them the recording warns, and the profile does not say it:

| Label | |
|---|---|
| `org.apache.skywalking.compiling-policy.commit` | the commit of this repository, `-dirty` for uncommitted changes |
| `org.apache.skywalking.compiling-policy.submodule` | the commit of `skywalking/` in it |
| `org.apache.skywalking.compiling-policy.graalvm` | the GraalVM version |
| `org.apache.skywalking.compiling-policy.<name>` | anything else in lower case letters, such as your own `revision` |

### Publishing Your Own

Push to a registry of yours with a login that may write there:

```bash
export PROFILE_REPOSITORY=registry.example.com/my-oap/compiling-policy
REGISTRY_USER=... REGISTRY_TOKEN=... $DISTRO/test/profile/registry.sh push $PWD/profile/own
$DISTRO/test/profile/registry.sh pull $PWD/profile/own          # the login too, if the registry is private
```

`push` sets the timestamp and `latest`, as here, by the login the registry asks for, Basic or by token. A timestamp keeps its
profile: pushing the same one again is fine, another one under it is refused. So is a profile recorded from uncommitted
changes, or without the commit it was recorded from, unless `ALLOW_DIRTY=1` says that you want it.
`registry.sh check <directory>` tells beforehand. `PROFILE_SOURCE=<repository URL>` links the package to its
repository on GHCR. `localhost:<port>` is spoken to over plain HTTP, to try it out.

On GHCR, a package that a login creates is private, also in a public repository, and only its admin can make it public, on the
website. One that a workflow creates with its `GITHUB_TOKEN` has the visibility of the repository: let a workflow push the first
profile, and push the later ones from your machine.

### The Skill

`.claude/skills/compiling-policy-build` is the procedure for an AI agent: it decides between the three ways above, reads the
code of the hot paths, yours too, against the profile, and writes the cases that are missing. Link it into your project, so
that it follows the submodule:

```bash
mkdir -p .claude/skills
ln -s ../../skywalking-graalvm-distro/.claude/skills/compiling-policy-build .claude/skills/compiling-policy-build
```

Or copy the directory, where links are not an option.

## Publishing This Repository's Profile

A profile is recorded and pushed from the same machine, by a GitHub login that may write the packages of the repository:

```bash
gh auth refresh -h github.com -s write:packages     # once, when `gh auth status` does not list it
REGISTRY_USER=$(gh api user -q .login) REGISTRY_TOKEN=$(gh auth token) test/profile/registry.sh push test/profile/target/profile
make fetch-profile                                  # without a login: prints the new timestamp
```

It sets the timestamp and `latest`. A profile recorded from uncommitted changes is refused.
