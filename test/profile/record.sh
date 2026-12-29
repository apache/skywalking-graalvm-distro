#!/usr/bin/env bash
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

# Records a native profile: runs an instrumented image (make native-image-instrumented docker-native-instrumented) once
# for every scenario on each of its storages, and merges what the runs wrote.
#
#   record.sh          record a profile
#   record.sh check    only run the traffic against OAP_IMAGE, any image, to see that it answers
#
# A scenario is a directory, scenarios/ has those of this repository:
#   scenario.env   STORAGES to run on, DURATION of the traffic in seconds, TRAFFIC (the kinds and their rates, see
#                  ProfileTraffic), COVERS (regular expressions of what its profile has to cover)
#   compose.yml    optional: the OAP's settings and more services, merged into docker-compose.yml. A storage of your own
#                  is a service with a profile of its own name. Relative paths start here, ${SCENARIO_DIR} is the scenario
#                  With E2E_SETUP in scenario.env, the directory of an e2e case (from the scenario): the case's own compose
#                  file instead of docker-compose.yml, as it is, with the traffic in its network. The case's trigger and
#                  checks do not run, STORAGES is not used, and relative paths in compose.yml start at the case
#   cases/         optional: laid out like cases/ here and added to it; a file of the same name replaces the one here
#   lib/           optional: jars with your own Traffic
#   e2e-cases.txt  instead of all these: e2e cases to run, a directory (from the scenario) and the reason on each line
#
#   SCENARIOS       names of scenarios here or paths of yours, separated by commas (default: all here)
#   STORAGES, DURATION
#                   instead of what the scenarios say, for a quick try
#   RATE            how much of the data to send, of every kind but the queries: 2 for twice as much (default 1). A recording
#                   at twice the rate tells whether the load is enough, see the skill record-native-profile
#   OAP_IMAGE       the image to run (default skywalking-oap-native:instrumented)
#   OUT_DIR         where the result goes (default target/profile here, target/check for a check)
#   OAP_CPUSET, STORAGE_CPUSET, LOAD_CPUSET
#                   CPUs of each part (docker's --cpuset-cpus; default all). Give each its own physical cores. Not of e2e
#                   cases, whose compose files say it themselves
#   EXTENSION_JARS, KNOWN_GAPS, BASE_PROFILE, LIBS
#                   for the coverage of the result, separated by commas: jars of your own code, known-gaps files instead of
#                   known-gaps.txt here, profiles this one will be used together with, and the directory of the image's
#                   jars (default: the last build's here)
#
# Relative paths start where the script is called. Writes to OUT_DIR: oap.iprof (what --pgo takes), oap.iprof.zst and
# oap.iprof.properties (what registry.sh publishes, so only when everything passed), coverage.txt, and
# <scenario>-<storage>.iprof with the logs of its run. What the traffic reads and what e2e cases write goes into a new
# directory below target/ here, named like the recording.
set -euo pipefail

CALLED_FROM=$PWD
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
MODE=${1:-record}
ONLY_STORAGES=${STORAGES:-}
ONLY_DURATION=${DURATION:-}
export OAP_IMAGE=${OAP_IMAGE:-skywalking-oap-native:instrumented} RATE=${RATE:-1}
timestamp=$(date -u +%Y%m%dT%H%M%SZ)
# A name of this run alone, never the environment's or a scenario's: whatever has it is stopped, read and removed below.
# Random, as recorders in containers of one Docker daemon may have the same process ID
COMPOSE_PROJECT_NAME=native-profile-$(tr '[:upper:]' '[:lower:]' <<<"$timestamp")-$(od -An -N6 -tx1 /dev/urandom | tr -d ' \n')
export COMPOSE_PROJECT_NAME
readonly COMPOSE_PROJECT_NAME
export OAP_CPUSET=${OAP_CPUSET:-} STORAGE_CPUSET=${STORAGE_CPUSET:-} LOAD_CPUSET=${LOAD_CPUSET:-}
# The images the e2e tests pin
commits=$(grep -E '^SW_(BANYANDB|AI_SESSIONIZER)_COMMIT=[0-9a-f]+$' "$ROOT/test/e2e/script/env")
eval "$commits"
export SW_BANYANDB_COMMIT SW_AI_SESSIONIZER_COMMIT

log() { echo "[$(date -u +%H:%M:%S)] $*"; }

fail() {
    echo "record.sh: $*" >&2
    exit 1
}

# These two set a variable: a failure in $(...) would be lost wherever it is not the whole of an assignment
# FOUND: the path, absolute; fails when there is nothing
find_path() {
    FOUND=$1
    [[ $FOUND = /* ]] || FOUND=$CALLED_FROM/$FOUND
    [ -e "$FOUND" ] || fail "no such file or directory: $FOUND"
}

# PATHS: those of a comma separated list
find_paths() {
    local path list
    PATHS=()
    # Never empty: bash 3.2 (macOS) takes an empty array for an unset variable
    IFS=, read -ra list <<<"$1,"
    for path in "${list[@]}"; do
        [ -z "$path" ] || { find_path "$path"; PATHS+=("$FOUND"); }
    done
}

[ "$MODE" = record ] || [ "$MODE" = check ] || fail "unknown mode $MODE: record (the default) or check"
OUT=${OUT_DIR:-$PWD/target/$([ "$MODE" = record ] && echo profile || echo check)}
[[ $OUT = /* ]] || OUT=$CALLED_FROM/$OUT
readonly OUT
# The runs of a scenario, a line each: <scenario>-<storage>, or <scenario>-<case> of e2e cases
runs_of() (
    if [ -f "$1/e2e-cases.txt" ]; then
        while read -r case _ || [ -n "$case" ]; do
            [[ -z $case || $case = \#* ]] || echo "$(basename "$1")-$(basename "$case")"
        done <"$1/e2e-cases.txt"
    else
        STORAGES=banyandb E2E_SETUP=
        . "$1/scenario.env"
        [ -z "$E2E_SETUP" ] || STORAGES=$(basename "$E2E_SETUP") ONLY_STORAGES=
        for storage in ${ONLY_STORAGES:-$STORAGES}; do echo "$(basename "$1")-$storage"; done
    fi
)

# Everything named is looked up now: a wrong name should not wait for the end of the recording
DIRS=()
IFS=, read -ra scenarios <<<"${SCENARIOS:-mesh,otlp-analysis,metrics-and-traces,cluster,everything,e2e}"
for scenario in "${scenarios[@]}"; do
    [ -n "$scenario" ] || continue
    [ ! -d "scenarios/$scenario" ] || scenario=$PWD/scenarios/$scenario
    find_path "$scenario"
    DIRS+=("$FOUND")
    if [ ! -f "$FOUND/e2e-cases.txt" ]; then
        [ -f "$FOUND/scenario.env" ] || fail "no scenario.env or e2e-cases.txt in $FOUND"
        setup=$(E2E_SETUP=; . "$FOUND/scenario.env"; echo "$E2E_SETUP")
        if [ -n "$setup" ]; then
            command -v yq >/dev/null || fail "no yq on the PATH, which E2E_SETUP in $FOUND/scenario.env needs"
            [ -f "$FOUND/$setup/e2e.yaml" ] || fail "no such file or directory: $FOUND/$setup/e2e.yaml"
            [ "$(yq '.setup.env' "$FOUND/$setup/e2e.yaml")" = compose ] ||
                fail "$FOUND/$setup/e2e.yaml has no setup with Docker Compose"
        fi
    elif [ "$MODE" = record ]; then
        for command in e2e yq swctl; do
            command -v "$command" >/dev/null || fail "no $command on the PATH, which $FOUND/e2e-cases.txt needs"
        done
        while read -r case _ || [ -n "$case" ]; do
            [[ -z $case || $case = \#* ]] || [ -f "$FOUND/$case/e2e.yaml" ] ||
                fail "no such file or directory: $FOUND/$case/e2e.yaml"
        done <"$FOUND/e2e-cases.txt"
    fi
done
[ ${#DIRS[@]} -gt 0 ] || fail "SCENARIOS names none"
runs=$(for dir in "${DIRS[@]}"; do runs_of "$dir"; done)
[ -n "$runs" ] || fail "nothing to run in ${SCENARIOS:-}"
twice=$(sort <<<"$runs" | uniq -d | tr '\n' ' ')
[ -z "$twice" ] || fail "two runs would have the same name, and one's profile replace the other's: $twice"
COVERAGE=(./coverage.py)
[ -z "${LIBS:-}" ] || { find_path "$LIBS"; COVERAGE+=(--libs "$FOUND"); }
find_paths "${EXTENSION_JARS:-}"
for path in ${PATHS[@]+"${PATHS[@]}"}; do COVERAGE+=(--extension-jar "$path"); done
find_paths "${KNOWN_GAPS:-}"
for path in ${PATHS[@]+"${PATHS[@]}"}; do COVERAGE+=(--gaps "$path"); done
find_paths "${BASE_PROFILE:-}"
BASES=(${PATHS[@]+"${PATHS[@]}"})
# What an earlier recording left in OUT, removed before the first run. Only the files this script writes, as the directory
# is the caller's
STALE=("$OUT"/oap.iprof{,.zst,.properties} "$OUT/coverage.txt")
while read -r run; do
    # With a number each, when a run has more than one OAP
    STALE+=("$OUT/$run"{,-[0-9],-[0-9][0-9]}{.iprof,-oap.log} "$OUT/$run"{-traffic,-e2e}.log)
done <<<"$runs"
for path in "${STALE[@]}"; do
    for base in ${BASES[@]+"${BASES[@]}"}; do
        [ ! "$base" -ef "$path" ] || fail "this recording would replace $base, which BASE_PROFILE names: take another OUT_DIR"
    done
done

docker image inspect "$OAP_IMAGE" >/dev/null 2>&1 || fail "no image $OAP_IMAGE"
WORKDIR=$(docker image inspect --format '{{.Config.WorkingDir}}' "$OAP_IMAGE")
GRAAL=${GRAAL_HOME:-${JAVA_HOME:-}}

# What the image says it was built from, as key=value lines: its labels below this name
LABEL=org.apache.skywalking.compiling-policy
LABELS=$(docker image inspect --format '{{range $k, $v := .Config.Labels}}{{println $k "=" $v}}{{end}}' "$OAP_IMAGE" |
    sed -n "s/^${LABEL//./\\.}\.\([a-z]*\) = \(.*\)/\1=\2/p")

COMPOSE=(docker compose -f docker-compose.yml)
E2E=()
E2E_CASE=

# With every profile: `down` leaves the containers of one that is not named running
clean() {
    local attempt left=true
    # Again when it fails: a signal to all processes at once, as when a service is stopped, may end this one too
    for attempt in 1 2 3; do
        "${COMPOSE[@]}" --profile '*' down --volumes --remove-orphans --rmi local >/dev/null 2>&1 &&
            left= && break
        sleep 1
    done
    [ -z "$left" ] || echo "WARNING: could not remove the containers of the Compose project $COMPOSE_PROJECT_NAME" >&2
    docker rm --force "$COMPOSE_PROJECT_NAME-rules" >/dev/null 2>&1 || true
    [ ! -f "$E2E_CASE" ] || (cd "$ROOT" && "${E2E[@]}" cleanup -c "$E2E_CASE") >/dev/null 2>&1 ||
        echo "WARNING: could not remove the containers of the Compose project $GITHUB_RUN_ID" >&2
    rm -f "$E2E_CASE"
}
trap 'trap "" INT TERM HUP; clean' EXIT

# The rule files the image was compiled with, a rules overlay included: the traffic is made for these
mkdir -p "$OUT" target
export RECORDING=$PWD/target/$COMPOSE_PROJECT_NAME RUN=
readonly RECORDING
mkdir "$RECORDING"
docker create --name "$COMPOSE_PROJECT_NAME-rules" "$OAP_IMAGE" >/dev/null
docker cp --quiet "$COMPOSE_PROJECT_NAME-rules:$WORKDIR/compiled-rules" "$RECORDING/rules" ||
    fail "$OAP_IMAGE has no compiled-rules in its working directory"
docker rm "$COMPOSE_PROJECT_NAME-rules" >/dev/null

if [ "$MODE" = record ]; then
    [ -x "$GRAAL/bin/native-image-utils" ] ||
        fail "no bin/native-image-utils in GRAAL_HOME (\"$GRAAL\"): it merges the profiles"
    for key in commit submodule graalvm; do
        grep -q "^$key=." <<<"$LABELS" ||
            echo "WARNING: $OAP_IMAGE has no label $LABEL.$key, so the profile will not say it" >&2
    done
    [ -n "${LIBS:-}" ] ||
        cmp -s "$RECORDING/rules/BUILD-INFO" "$ROOT/build-tools/precompiler/target/rule-overlay/compiled-rules/BUILD-INFO" ||
        fail "the last build here compiled other rules than $OAP_IMAGE carries: name the directory of its jars in LIBS"
    # What the end of the recording needs can be read
    "${COVERAGE[@]}" ${BASES[@]+"${BASES[@]}"} >/dev/null ||
        fail "coverage.py cannot use what LIBS, EXTENSION_JARS, KNOWN_GAPS or BASE_PROFILE name"
fi

log "Compose project $COMPOSE_PROJECT_NAME"
log "$OAP_IMAGE: created $(docker image inspect --format '{{.Created}}' "$OAP_IMAGE" | cut -d. -f1)"
log "packaging the traffic"
(cd "$ROOT" && ./mvnw -q -f test/profile/pom.xml package ${M2_REPO:+-Dmaven.repo.local="$M2_REPO"} ${PROFILE_MVN_ARGS:-})

# Stops the OAPs of a run, which makes an instrumented one write its profile, and takes the profiles and the logs.
# Arguments: the run, the log to read when it has none, the containers
collect() {
    local run=$1 reason=$2 oap name number=0
    shift 2
    [ $# -gt 0 ] || fail "$run has no OAP to read: see $reason"
    docker stop --timeout 300 "$@" >/dev/null
    for oap in "$@"; do
        number=$((number + 1))
        name=$run$([ $# = 1 ] || echo "-$number")
        # As of a case fleet with two OAPs, and a case fleet-1
        [ ! -e "$OUT/$name-oap.log" ] || fail "another OAP has the name $name already: rename the directory of a case"
        docker logs "$oap" >"$OUT/$name-oap.log" 2>&1
        if [ "$MODE" = record ]; then
            docker cp --quiet "$oap:$WORKDIR/default.iprof" "$OUT/$name.iprof" || fail "no profile: see $OUT/$name-oap.log"
            PROFILES+=("$OUT/$name.iprof")
        fi
        log "$name: errors in the OAP's log: $(grep -c ' ERROR ' "$OUT/$name-oap.log" || true)"
    done
}

# COMPOSE: the setup of an e2e case, with the traffic
e2e_setup() {
    local case=$1 files=$RECORDING/$RUN variables
    variables=$(yq '.setup.init-system-environment // ""' "$case/e2e.yaml")
    # The versions in its own file, not those exported above
    COMPOSE=(env -u SW_BANYANDB_COMMIT -u SW_AI_SESSIONIZER_COMMIT docker compose
        ${variables:+--env-file "$case/$variables"} -f "$case/$(yq '.setup.file' "$case/e2e.yaml")")
    docker compose -f docker-compose.yml --profile '*' config --format json >"$files/here.json"
    "${COMPOSE[@]}" config --format json >"$files/case.json"
    ./e2e_setup.py "$files/here.json" "$files/case.json" >"$files/setup.json" || fail "cannot use $case"
    COMPOSE+=(-f "$files/setup.json")
}

# Arguments: the scenario, and its storage or else the name of the e2e case whose setup it takes
load() {
    export SCENARIO_DIR=$1 STORAGE=$2
    local run oaps started=$SECONDS
    run=$(basename "$SCENARIO_DIR")-$STORAGE
    log "$run: $DURATION s$([ "$RATE" = 1 ] || echo " at $RATE times the rate") of $(tr -s ' \n' '  ' <<<"$TRAFFIC")"
    export RUN=$run
    mkdir -p "$RECORDING/$run/lib"
    cp -R cases "$RECORDING/$run/cases"
    [ ! -d "$SCENARIO_DIR/cases" ] || cp -R "$SCENARIO_DIR/cases/." "$RECORDING/$run/cases/"
    [ ! -d "$SCENARIO_DIR/lib" ] || cp -R "$SCENARIO_DIR/lib/." "$RECORDING/$run/lib/"
    clean
    COMPOSE=(docker compose -f docker-compose.yml)
    [ -z "$E2E_SETUP" ] || e2e_setup "$SCENARIO_DIR/$E2E_SETUP"
    [ ! -f "$SCENARIO_DIR/compose.yml" ] || COMPOSE+=(-f "$SCENARIO_DIR/compose.yml")
    local compose=("${COMPOSE[@]}" --profile "$STORAGE")
    if [ -n "$E2E_SETUP" ]; then
        # All of it, as something may depend on the OAP, and then the OAP until it is ready
        "${compose[@]}" up --detach >"$OUT/$run-traffic.log" 2>&1 && "${compose[@]}" up --detach --no-recreate --wait \
            "$(yq -r '.services.traffic.environment.OAP_HOST' "$RECORDING/$run/setup.json")" >>"$OUT/$run-traffic.log" 2>&1
    else
        "${compose[@]}" up --detach --wait "$STORAGE" >"$OUT/$run-traffic.log" 2>&1
    fi || fail "$STORAGE did not start: see $OUT/$run-traffic.log"
    compose+=(--profile traffic)
    # Starts what it depends on, the OAP first of all
    "${compose[@]}" run --rm traffic >>"$OUT/$run-traffic.log" 2>&1 || FAILED="$FAILED $run"
    sed -n '/^traffic  /,$p' "$OUT/$run-traffic.log"
    oaps=$("${compose[@]}" ps --all --format '{{.ID}} {{.Service}} {{.Image}}' | sort -k2 | awk -v image="$OAP_IMAGE" '$3 == image {print $1}')
    collect "$run" "$OUT/$run-traffic.log" $oaps
    clean
    log "$run: done in $((SECONDS - started)) s"
}

# Runs each case, but stops and reads its OAPs before the cleanup
e2e_cases() {
    local dir=$1 case reason run started oaps number=0
    # Not beyond these cases: it would replace the version an E2E_SETUP names in its own file
    local -x SW_AGENT_JDK_VERSION=${SW_AGENT_JDK_VERSION:-17}
    # The tool's helper removes the containers of a case ten seconds after it, whether they are read by then or not, and with
    # them those of the next one
    local -x TESTCONTAINERS_RYUK_DISABLED=true
    while read -r case reason <&3 || [ -n "$case" ]; do
        [[ -n $case && $case != \#* ]] || continue
        run=$(basename "$dir")-$(basename "$case")
        started=$SECONDS
        number=$((number + 1))
        # The tool names its Compose project by it, or else the same for every run on this machine. One for each case: what
        # a cleanup left would be taken for an OAP of the next one
        export GITHUB_RUN_ID=$COMPOSE_PROJECT_NAME-$(basename "$dir" | tr '[:upper:]' '[:lower:]' | tr -cd 'a-z0-9')-$number
        log "$run: $reason"
        mkdir "$RECORDING/$run"
        E2E=(e2e --work-dir "$RECORDING/$run" --log-dir "$RECORDING/$run/logs")
        # Next to the original, as its paths are relative to it
        E2E_CASE=$dir/$case/.$COMPOSE_PROJECT_NAME.yaml
        yq '.cleanup.on = "never"' "$dir/$case/e2e.yaml" >"$E2E_CASE"
        # The tool exits with 0 as well when it checked nothing
        if ! (cd "$ROOT" && "${E2E[@]}" run -c "$E2E_CASE") >"$OUT/$run-e2e.log" 2>&1 ||
                ! grep -Eq '[1-9][0-9]* passed' "$OUT/$run-e2e.log"; then
            FAILED="$FAILED $run"
        fi
        # One that ended by itself too, for its log
        oaps=$(docker ps --all --quiet --filter "label=com.docker.compose.project=$GITHUB_RUN_ID" --filter "ancestor=$OAP_IMAGE")
        if [ -n "$oaps" ]; then
            collect "$run" "$OUT/$run-e2e.log" $oaps
        else
            log "$run: no container of $OAP_IMAGE ran: the case did not start it, or its compose file does not take the image from OAP_IMAGE; see $OUT/$run-e2e.log"
            [[ $FAILED = *" $run" ]] || FAILED="$FAILED $run"
        fi
        clean
        log "$run: done in $((SECONDS - started)) s"
    done 3<"$dir/e2e-cases.txt"
}

# All before the first run: none removes what another one wrote
rm -f "${STALE[@]}"
PROFILES=()
FAILED=
RUNS=
UNCOVERED=
# A check is about the answers, so there a single query that never answered fails too
ALL_ANSWER=$([ "$MODE" = check ] && echo true || echo false)
export ALL_ANSWER
for dir in "${DIRS[@]}"; do
    if [ "$MODE" = check ] && [ -f "$dir/e2e-cases.txt" ]; then
        log "$(basename "$dir"): left out, its cases only record"
        continue
    fi
    RUNS="$RUNS $(basename "$dir")"
    before=${#PROFILES[@]}
    COVERS=
    if [ -f "$dir/e2e-cases.txt" ]; then
        e2e_cases "$dir"
    else
        STORAGES=banyandb DURATION=300 TRAFFIC= E2E_SETUP=
        . "$dir/scenario.env"
        DURATION=${ONLY_DURATION:-$DURATION}
        export TRAFFIC DURATION
        if [ -n "$E2E_SETUP" ]; then
            load "$dir" "$(basename "$E2E_SETUP")"
        else
            for storage in ${ONLY_STORAGES:-$STORAGES}; do load "$dir" "$storage"; done
        fi
    fi
    if [ "$MODE" = record ] && [ -n "$COVERS" ]; then
        "${COVERAGE[@]}" --covers "$COVERS" "${PROFILES[@]:$before}" || UNCOVERED="$UNCOVERED $(basename "$dir")"
    fi
done

if [ "$MODE" = check ]; then
    [ -n "$RUNS" ] || fail "nothing was checked"
    [ -z "$FAILED" ] || fail "traffic failed in$FAILED: see the logs in $OUT"
    log "$OAP_IMAGE answered in$RUNS: the logs are in $OUT"
    exit 0
fi
[ ${#PROFILES[@]} -gt 0 ] || fail "no run wrote a profile, failed in:$FAILED; see the logs in $OUT"
if [ ${#PROFILES[@]} -gt 1 ]; then
    "$GRAAL/bin/native-image-utils" merge-pgo-profiles "${PROFILES[@]/#/--input-file=}" "--output-file=$OUT/oap.iprof"
else
    cp "${PROFILES[0]}" "$OUT/oap.iprof"
fi
passed=true
"${COVERAGE[@]}" --gate ${BASES[@]+"${BASES[@]}"} "$OUT/oap.iprof" | tee "$OUT/coverage.txt" || passed=
[ -z "$FAILED$UNCOVERED" ] ||
    fail "failed in:${FAILED:- none}, covered too little in:${UNCOVERED:- none}; $OUT has the logs and oap.iprof, not to be used"
[ -n "$passed" ] || fail "the coverage gate failed: $OUT has the report, and oap.iprof to look into"
# Only now: what is there can be published
zstd -q -19 -T4 -f "$OUT/oap.iprof" -o "$OUT/oap.iprof.zst"
{
    echo "timestamp=$timestamp"
    [ -z "$LABELS" ] || echo "$LABELS"
    echo "scenarios=${RUNS# }"
    [ "$RATE" = 1 ] || echo "rate=$RATE"
} >"$OUT/oap.iprof.properties"
log "profile: $(du -h "$OUT/oap.iprof" | cut -f1), compressed $(du -h "$OUT/oap.iprof.zst" | cut -f1)"
