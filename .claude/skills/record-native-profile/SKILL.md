---
name: record-native-profile
description: Record the profile (.iprof) the native image is optimized with (PGO), check what it covers, write the missing cases, build and check an image with it, and publish it to GHCR. Use after an upstream sync, when rules or receivers were added, on a GraalVM bump, or when asked about profile coverage.
---

# Record the Native Image's Profile

`docs/native-profile.md` explains what the profile is, how it is recorded and how builds take it. This is the
procedure, and how to judge the result.

## When to record again

- **After an upstream sync** that changed rules (MAL, LAL, TAL, OAL), a DSL engine, a receiver, a query protocol or a
  storage plugin. A sync that only bumps versions does not need one: an older profile still works, it just knows
  nothing of new code.
- **After a rule file was added** here.
- **On a GraalVM bump**, since the format and what the compiler makes of it may change.

`make fetch-profile` prints the commits the latest profile was recorded from. Compare before you spend the time:

```bash
make fetch-profile
git -C skywalking diff --stat <recorded submodule commit> HEAD -- oap-server/server-starter/src/main/resources oap-server/analyzer oap-server/server-receiver-plugin oap-server/server-query-plugin
```

## 1. Record

Commit first: the profile names the commit it was recorded from, and one recorded from uncommitted changes cannot be
published. Oracle GraalVM only.

```bash
make native-image-instrumented docker-native-instrumented
make record-profile
```

Run both in the background, and on a shared machine pin each part to physical cores of its own (`OAP_CPUSET`,
`STORAGE_CPUSET`, `LOAD_CPUSET`). Read `test/profile/target/profile/<storage>-traffic.log` before anything else:

- **`failed` rounds, `gRPC calls that failed`**: the data did not arrive, so its part of the profile is missing. Fix
  that first. The run exits with 1 when a kind of traffic mostly failed.
- **`never answered`**: a query without a success. Is it a wrong case, a limit of the storage (add its `status` to the
  case), or a bug of the native image? Ask a JVM OAP the same to tell. A native-only failure is a finding to report,
  not a line to delete. Two are expected: `getAllDatabases`, whose required `type` upstream never fills, and
  `getProfileTaskSegments`, which needs a profiling task that ran.
- **`<storage>-oap.log`**: `failed to run` names a MAL expression its sample does not fit. Some errors are meant:
  upstream's checker fixtures have malformed segments on purpose (`UNRECOGNIZED`, `For input string: "abc"`).

## 2. The coverage gate

`make profile-coverage` has to pass. The zones, hottest first: TAL and LAL rules, MAL expressions, OAL dispatchers,
then the hierarchy rules and the meter classes, which follow from the rest. For each class it lists as missing, find
out why it did not run, in this order:

1. **The data does not come**: no sample, the wrong protocol, or a receiver that is off in `docker-compose.yml`.
2. **A filter drops it**: read the rule's `filter`, or a LAL rule's `layer` and first `abort`.
3. **It fails**: look for its name in `<storage>-oap.log`.
4. **It ran fewer than 100 times**: raise the rate or the number of samples, not `--min-runs`.
5. **It cannot run here**: it needs a system the recording does not have (a Kubernetes API, an evaluation judge). Only
   then add a line to `test/profile/known-gaps.txt`: a regular expression and the reason. A reason like "no case yet"
   is a case to write.

## 3. Add a case

Take it from upstream before you write one: `skywalking/oap-server/analyzer/*/src/test/resources/scripts` (rule
samples), `skywalking/test/e2e-v2/cases` (requests and scenarios). A sample upstream lacks is worth a PR there, after
which the case here can go.

| Missing | Case | Format |
|---|---|---|
| LAL rule | `test/profile/cases/lal/<file>.data.yaml` | rule name, then its logs: `service`, `body-type`, `body`, `tags`; `source-attributes` for a rule over OTLP logs |
| MAL expression | `test/profile/cases/mal/<file>.data.yaml` | `script` (the rule file) and `input`: metric, labels, value. It replaces upstream's sample of that file, so copy what that one covers |
| TAL rule, a virtual service | `test/profile/cases/otlp/<name>.json` | a trace as OTLP JSON |
| native trace rule | `NativeAgents`, or a fixture upstream | |
| a query | `test/profile/cases/queries/<api>.yaml` | `port`, `path`, `params` or `body`, `status`; variables as in `HttpQueries` |
| a new GraphQL query | nothing | it is read from the schema; a new argument name may need a line in `GraphqlQueries` |
| a new protocol | a `Traffic` in `test/profile/src` | |

Keep the weights true to production: the profile records how often each branch is taken. A normal case may repeat; an
error, an abort or a malformed input has to stay a few percent of its kind, or the compiler lays out the code for the
failure. Counters have to grow between rounds.

To try a case without the two storages: `DURATION=120 STORAGES=banyandb make record-profile`.

## 4. Build and check an image

```bash
make native-image PGO_PROFILE=test/profile/target/profile/oap.iprof
make docker-native
DURATION=150 make check-native-image
```

- The build log names the profile (`native profile: ...`), and so does the image's label
  `org.apache.skywalking.native-profile`.
- `check-native-image` runs the same traffic against it on both storages. The queries that answered during the
  recording have to answer again; the logs are in `test/profile/target/check`.
- Say an image got faster only with a measurement: the same load, the same CPU and memory limits, against an image of
  the same commit without the profile, more than one round each.

## 5. Publish

**Ask the user first**: it moves `latest`, which the next builds take.

```bash
test/profile/registry.sh publish test/profile/target/profile
```

It uploads the profile to a draft release and starts the `Publish Native Profile` workflow, which pushes it to GHCR
under its timestamp and `latest` and deletes the draft. The workflow has to be on `main`. Then check, and give the
user the workflow run's link with the timestamp and digest:

```bash
gh run list --workflow publish-native-profile.yml --limit 1
make fetch-profile     # has to print the new timestamp
```

- `latest` was a mistake: `make fetch-profile PROFILE_TAG=<earlier timestamp>`, then publish `test/profile/target/fetched`.
- To repeat a build, read the timestamp from its log or its image label, and fetch that tag.
