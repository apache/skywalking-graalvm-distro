# Building with a Recorded Profile

GraalVM compiles a native image better when it knows which code runs hot and which way its branches go. An
instrumented image records that while it runs, into a profile (`.iprof`), and `native-image --pgo` optimizes with it
(profile-guided optimization, PGO). This repository has what it takes to record such a profile of the OAP server, to
see what it covers, and to share it.

A profile is optional: `make native-image` builds without one. It needs **Oracle GraalVM**. GraalVM Community, which
`make native-image-macos` runs, has no PGO.

## Building with a Published Profile

```bash
make fetch-profile                                                        # the latest one
make native-image PGO_PROFILE=test/profile/target/fetched/oap.iprof
make docker-native
```

Profiles are published at `ghcr.io/apache/skywalking-graalvm-distro/native-profile`, one OCI artifact per recording,
tagged with the UTC time it was recorded at (`20261229T013000Z`) and with `latest`, which moves to the newest. Builds
take `latest`, so the same source can compile to another binary after a new recording. Each build therefore says what
it took: `make fetch-profile` prints the timestamp `latest` stood for and the artifact's digest, `make native-image`
prints it again and writes it to `oap-graalvm-native/target/native-profile.txt`, and `make docker-native` labels the
image with it (`none` for a build without a profile):

```bash
docker image inspect -f '{{index .Config.Labels "org.apache.skywalking.native-profile"}}' skywalking-oap-native
# ghcr.io/apache/skywalking-graalvm-distro/native-profile:20261229T013000Z@sha256:...
```

To repeat that build, fetch the profile by its timestamp: `make fetch-profile PROFILE_TAG=20261229T013000Z`.

A profile of an older commit still works: GraalVM takes what matches and guesses at the rest. The artifact's
annotations tell what it was recorded from (the commits of this repository and of the submodule, and the GraalVM
version); `make fetch-profile` prints them.

## Recording a Profile

```bash
make native-image-instrumented     # an image that counts what it runs; never one to ship
make docker-native-instrumented    # skywalking-oap-native:instrumented
make record-profile
```

`make record-profile` runs `test/profile/record.sh`. For BanyanDB, then for Elasticsearch, it starts the storage, the
instrumented OAP and a traffic generator with Docker Compose, sends five minutes of a medium load, and stops the OAP,
which then writes its profile. It merges the two and compresses the result:

| File in `test/profile/target/profile/` | |
|---|---|
| `oap.iprof` | the merged profile, what `PGO_PROFILE` takes |
| `oap.iprof.zst`, `oap.iprof.properties` | what is published: the profile compressed, and what it was recorded from |
| `<storage>.iprof` | the profile of one storage |
| `<storage>-traffic.log` | what was sent, and every query that never answered |
| `<storage>-oap.log`, `<storage>-conversations.log` | the logs of the OAP and of the AI Sessionizer |
| `coverage.txt` | the coverage report |

`DURATION` (seconds on each storage) and `STORAGES` change the run. `OAP_CPUSET`, `STORAGE_CPUSET` and `LOAD_CPUSET`
pin each part to CPUs of its own, such as `0-7,24-31`; on a shared machine, keep them on separate physical cores. It
needs Docker, with limits that add up to 18 CPUs and 26 GB, `zstd` and Python 3.

`make check-native-image` sends the same traffic to an image without recording, by default to the one `make
docker-native` made: a way to see that an image built with a new profile boots and answers.

### The Traffic

`test/profile/` is a Maven module of its own, not part of the build. It replays upstream's samples rather than data
made up here, so it follows the submodule:

| Data | From |
|---|---|
| SkyWalking agent segments, logs, JVM and .NET metrics | a two-service flow written here, and upstream's native trace checker fixtures, one per rule branch, at a few percent of its rate |
| Envoy access logs, HTTP and TCP | a mesh with Istio's peer metadata |
| Rover access logs of Kubernetes pods | written here |
| Metrics of every bundled MAL rule file | upstream's MAL test samples and `cases/mal`, each through the protocol its rules listen to: OTLP, the meter protocol, Envoy's metrics service, Telegraf, Zabbix |
| Logs of every LAL rule | upstream's LAL test samples, and `cases/lal` |
| OTLP traces and Zipkin spans | upstream's recorded OpenTelemetry Demo trace, and `cases/otlp` (database, messaging and generative AI calls, an iOS app) |
| AI agent conversations | upstream's e2e scenarios, pushed by the AI Sessionizer |
| Browser data and events | written here |
| Every query of the GraphQL schema | read from the running OAP, asked with names it has data of |
| MQE, PromQL, LogQL, TraceQL, Zipkin and streaming queries | `cases/queries`, from upstream's e2e cases |

Counters grow from round to round, so `rate` and `increase` have something to compute. The load is a medium one on
purpose. What matters is that the common paths run far more often than the rare ones, as they do in production; a
heavier load adds nothing to a profile but queueing.

### Coverage

```bash
make profile-coverage
```

It counts, for each engine, the classes compiled at build time that ran at least 100 times on data, and names the
others. A class that never ran gets no profile, and the compiler guesses at it. The command fails when a class is
neither covered nor listed with a reason in `test/profile/known-gaps.txt`, and when an entry there is no longer true.

To cover a rule, add a case under `test/profile/cases`; none needs a change of the Java code:

- `lal/*.data.yaml`: the logs of a rule, in the format of upstream's LAL tests
- `mal/*.data.yaml`: the samples of a rule file, in the format of upstream's MAL tests, used in place of upstream's
- `otlp/*.json`: a trace as OTLP JSON
- `queries/*.yaml`: requests with a port, a path, parameters or a body, and variables such as `${service}`

## Publishing a Profile

```bash
test/profile/registry.sh publish test/profile/target/profile
```

This needs a GitHub login that may write to the repository, not one that may write packages. It uploads the profile
to a draft release and starts the `Publish Native Profile` workflow, which checks it, pushes it to GHCR under its
timestamp and `latest`, and deletes the draft. A profile recorded from uncommitted changes is refused.

`registry.sh push <dir>` pushes to a registry directly. With `NATIVE_PROFILE_REPOSITORY=localhost:5000/native-profile`
it does so to a local one, to try a change of the script.
