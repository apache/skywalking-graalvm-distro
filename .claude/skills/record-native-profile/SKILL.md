---
name: record-native-profile
description: Decide which profile (.iprof) a native OAP image is optimized with (PGO), and record one - in the SkyWalking GraalVM distro or in a project that builds its own image from it, with its own rules, modules or storage. Checks what a profile covers, writes the missing cases, records in scenarios, builds and checks an image, and publishes the profile to a registry. Use when an image is to be built with a profile, after rules or receivers were added, after an upstream sync or a move of the distro submodule, on a GraalVM bump, or when asked about profile coverage.
---

# Record the Native Image's Profile

`docs/native-profile.md` of the distro explains what the profile is, how it is recorded, and every variable used here.
This is the procedure, and how to judge the result.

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
with GraalVM Community, say so and stop.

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
| It names rules, receivers, queries or providers that matter to this project (TAL and LAL first, then MAL) | **(b) ours plus an own recording**: record with `BASE_PROFILE=<dir>/ours/oap.iprof`, build with both |
| A GraalVM that refuses the profile (`incompatible with the profile version`), most bundled rules excluded, or a very different mix of traffic, such as access logs only | **(c) an own full recording**, built with alone |

Many missing rules of files nobody here changed mean that the profile is of another upstream commit: generated class
names carry the rule's line. Compare its `submodule=` with `git -C $DISTRO/skywalking rev-parse HEAD`.

Tell the user which way you take and why, with the table the check printed. **What it names is the list of cases to
write.** From here on the order is fixed:

1. write or extend the cases (step 3)
2. record (step 4)
3. the coverage gate passes (step 5)
4. only then build an optimized image (step 6) or publish the profile (step 7)

## 3. Write the cases

In the distro a case goes to `test/profile/cases` and its traffic into a scenario under `test/profile/scenarios`,
`everything` if no other fits. Another project has a scenario directory of its own, with the same layout; never edit the
distro's files from a project that has it as a submodule.

Read the code before you write: the rule's `filter` and `layer`, the handler's route, parameters and body, what the
handler does with a normal request and what makes it return early. A case that only reaches the early return covers
nothing, even if the gate counts its call.

Take a case from upstream before you make one up: `skywalking/oap-server/analyzer/*/src/test/resources/scripts` (rule
samples), `skywalking/test/e2e-v2/cases` (requests and scenarios). For a rule or a receiver of the project's own, take
its test samples, or what its agents really send, without names, addresses or keys of real systems.

| Missing | Case | Format |
|---|---|---|
| LAL rule | `cases/lal/<file>.data.yaml` | rule name, then its logs: `service`, `body-type`, `body`, `tags`; `source-attributes` for a rule over OTLP logs |
| MAL expression | `cases/mal/<file>.data.yaml` | `script` (the rule file, as `otel-rules/vm.yaml`) and `input`: metric, labels, value. It replaces upstream's sample of that file, so copy what that one covers |
| TAL rule, a virtual service | `cases/otlp/<name>.json` | a trace as OTLP JSON |
| native trace rule | `NativeAgents` in the distro, or a fixture upstream | |
| a query API over HTTP | `cases/queries/<api>.yaml`, and `<api>` in `TRAFFIC` | one request per handler method: `port`, `path`, `params` or `body`, `status`; variables as in `Names` |
| a GraphQL query | nothing | it is read from the schema; a new argument name may need a line in `GraphqlQueries` |
| a receiver, a gRPC service | a `Traffic` class, and its name in `TRAFFIC` | every handler method, bodies like the senders', values that grow |
| what only a real agent does | a directory in `e2e-cases.txt` with the reason | its compose file takes the image from `OAP_IMAGE` |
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
the names the report prints (`fleet_L2_.*`), so its own profile is checked, not only the sum. A new scenario needs a reason: a deployment whose settings or mix differ, not one more receiver.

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

- **`failed` rounds, `gRPC calls that failed`**: the data did not arrive, so its part of the profile is missing. Fix
  that first. The recording fails when a kind of traffic mostly failed.
- **`never answered`**: a query without a success. Is it a wrong case, a limit of the storage (add its `status` to the
  case), or a bug of the native image? Ask a JVM OAP the same to tell. A native-only failure is a finding to report,
  not a line to delete. Two are expected: `getAllDatabases`, whose required `type` upstream never fills, and
  `getProfileTaskSegments`, which needs a profiling task that ran. `nothing known for ${...}`, and `queryTrace` without
  a `traceId`, mean that the scenario sends no data of that kind; that is fine in a scenario that is not about it.
- **`<scenario>-<storage>-oap.log`**: `failed to run` names a MAL expression its sample does not fit. Some errors are
  meant: upstream's checker fixtures have malformed segments on purpose (`UNRECOGNIZED`, `For input string: "abc"`).

## 5. The coverage gate

The recording ends with it, and it has to pass; `coverage.txt` is its report. For each name it lists as missing, find out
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

## 6. Build and check an image

```bash
make -C $DISTRO native-image PGO_PROFILE=<file>[,<file>] [RULES_OVERLAY=...]
make -C $DISTRO docker-native [DOCKER_IMAGE=<name>]
DURATION=150 make -C $DISTRO check-native-image SCENARIOS=everything [DOCKER_IMAGE=<name>]
```

- The build log names the profiles (`native profile: ...`), and so does the image's label
  `org.apache.skywalking.compiling-policy`.
- `check-native-image` runs the same traffic against it, of your own scenario too if you have one. The queries that
  answered during the recording have to answer again; the logs are in `OUT_DIR`, or in `test/profile/target/check`.
- Say an image got faster only with a measurement: the same load, the same CPU and memory limits, against an image of
  the same commit without the profile, more than one round each.

## 7. Keep the profile

**Ask the user before you push anything**: `latest` moves, and the next builds may take it. A project of its own
pushes to its own registry, with its own login:

```bash
export PROFILE_REPOSITORY=<registry>/<name>
REGISTRY_USER=... REGISTRY_TOKEN=... $DISTRO/test/profile/registry.sh push <dir>/own
```

Give the user the timestamp and the digest it printed. A build pulls it by either tag, and names it in its record and
label once it was pulled. Never push to the distro's own repository from another project.

---

## Only in the distro's own repository

Everything above holds here too, with `DISTRO=.` and without the variables in brackets. In addition:

**When to record again**

- **After an upstream sync** that changed rules (MAL, LAL, TAL, OAL), a DSL engine, a receiver, a query protocol or a
  storage plugin. A sync that only bumps versions does not need one.
- **After a rule file, a module or a query API was added** here, and **on a GraalVM bump**.

Step 2 tells; what changed since the recording is

```bash
git -C skywalking diff --stat <recorded submodule commit> HEAD -- oap-server/server-starter/src/main/resources oap-server/analyzer oap-server/server-receiver-plugin oap-server/server-query-plugin
```

Record always in full, all scenarios: others build with this profile. A sample upstream lacks is worth
a PR there, after which the case here can go.

**Publishing `latest`**

Ask the user first: every build that does not name a timestamp takes it.

```bash
test/profile/registry.sh publish test/profile/target/profile
```

It uploads the profile to a draft release and starts the `Publish Compiling Policy` workflow, which pushes it to GHCR
under its timestamp and `latest` and deletes the draft. The workflow has to be on `main`, and a profile recorded from
uncommitted changes is refused. Then check, and give the user the workflow run's link with the timestamp and digest:

```bash
gh run list --workflow publish-compiling-policy.yml --limit 1
make fetch-profile     # has to print the new timestamp
```

- `latest` was a mistake: `make fetch-profile PROFILE_TAG=<earlier timestamp>`, then publish `test/profile/target/fetched`.
- To repeat a build, read the timestamp from its log or its image label, and fetch that tag.
