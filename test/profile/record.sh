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

# Records a native profile: runs an instrumented image (make native-image-instrumented docker-native-instrumented)
# under the traffic of this directory, on one storage after the other, and merges what it wrote.
#
#   record.sh          record a profile
#   record.sh check    only run the traffic against OAP_IMAGE, any image, to see that it answers
#
#   STORAGES    storages to record on (default "banyandb elasticsearch")
#   DURATION    seconds of traffic on each (default 300)
#   OAP_IMAGE   the image to run (default skywalking-oap-native:instrumented)
#   OUT_DIR     where the result goes (default target/profile here, target/check for a check)
#   OAP_CPUSET, STORAGE_CPUSET, LOAD_CPUSET
#               CPUs of each part (docker's --cpuset-cpus; default all). Give each its own physical cores
#
# A project that builds an image of its own from this repository adds what is its own. Lists are separated by commas,
# paths have no spaces, relative ones start where the script is called:
#   EXTRA_CASES     directories laid out like cases/; a file of the same name replaces the one here
#   EXTRA_COMPOSE   compose files on top of docker-compose.yml: environment, a storage, more traffic. A storage is a
#                   service with a profile of its own name, to be listed in STORAGES. Relative paths in such a file
#                   start here, in test/profile
#   EXTRA_SERVICES  services of that file to start with the traffic
#   KNOWN_GAPS      known-gaps files instead of known-gaps.txt here
#   BASE_PROFILE    profiles this one will be used together with, counted in its coverage
#   GENERATED_JAR   the precompiler's generated jar of the image (default: the last build's here)
#
# Writes to OUT_DIR: oap.iprof (what --pgo takes), oap.iprof.zst and oap.iprof.properties (what registry.sh
# publishes), <storage>.iprof with the logs of its run, and coverage.txt.
set -euo pipefail

CALLED_FROM=$PWD
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
MODE=${1:-record}
STORAGES=${STORAGES:-banyandb elasticsearch}
export DURATION=${DURATION:-300} OAP_IMAGE=${OAP_IMAGE:-skywalking-oap-native:instrumented}
export COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME:-native-profile}
export OAP_CPUSET=${OAP_CPUSET:-} STORAGE_CPUSET=${STORAGE_CPUSET:-} LOAD_CPUSET=${LOAD_CPUSET:-}
# The images the e2e tests pin
eval "$(grep -E '^SW_(BANYANDB|AI_SESSIONIZER)_COMMIT=[0-9a-f]+$' "$ROOT/test/e2e/script/env")"
export SW_BANYANDB_COMMIT SW_AI_SESSIONIZER_COMMIT

log() { echo "[$(date -u +%H:%M:%S)] $*"; }

fail() {
    echo "record.sh: $*" >&2
    exit 1
}

# The paths of a comma separated list, absolute; fails on one that does not exist
paths() {
    local path
    for path in ${1//,/ }; do
        [[ $path = /* ]] || path=$CALLED_FROM/$path
        [ -e "$path" ] || fail "no such file or directory: $path"
        echo "$path"
    done
}

case $MODE in
    check) export OAP_PROFILE_OPTS=" " ;;
    record) ;;
    *) fail "unknown mode $MODE: record (the default) or check" ;;
esac
OUT=${OUT_DIR:-$PWD/target/$([ "$MODE" = record ] && echo profile || echo check)}
[[ $OUT = /* ]] || OUT=$CALLED_FROM/$OUT
mkdir -p "$OUT"
CASES=$(paths "${EXTRA_CASES:-}")
GAPS=$(paths "${KNOWN_GAPS:-}")
BASES=$(paths "${BASE_PROFILE:-}")
JAR=$(paths "${GENERATED_JAR:-}")
COMPOSES=$(paths "${EXTRA_COMPOSE:-}")
COMPOSE_FILES=(-f docker-compose.yml)
for file in $COMPOSES; do COMPOSE_FILES+=(-f "$file"); done

compose() { docker compose "${COMPOSE_FILES[@]}" --profile "$STORAGE" --profile traffic "$@"; }

# With every profile: `down` leaves the containers of one that is not named running
clean() { docker compose "${COMPOSE_FILES[@]}" --profile '*' down --volumes --remove-orphans >/dev/null 2>&1; }

docker image inspect "$OAP_IMAGE" >/dev/null 2>&1 ||
    fail "no image $OAP_IMAGE"
GRAAL=${GRAAL_HOME:-${JAVA_HOME:-}}

# What the image says it was built from, as key=value lines: its org.apache.skywalking.native-profile.* labels
LABELS=$(docker image inspect --format '{{range $k, $v := .Config.Labels}}{{println $k "=" $v}}{{end}}' "$OAP_IMAGE" |
    sed -n 's/^org\.apache\.skywalking\.native-profile\.\([a-z]*\) = \(.*\)/\1=\2/p')

# The rule files the image was compiled with, a rules overlay included: the traffic is made for these
container=$(docker create "$OAP_IMAGE")
rm -rf target/rules target/cases
docker cp --quiet "$container:$(docker image inspect --format '{{.Config.WorkingDir}}' "$OAP_IMAGE")/compiled-rules" \
    target/rules || { docker rm "$container" >/dev/null; fail "$OAP_IMAGE has no compiled-rules in its working directory"; }
docker rm "$container" >/dev/null
cp -R cases target/cases
for dir in $CASES; do cp -R "$dir/." target/cases/; done

if [ "$MODE" = record ]; then
    [ -x "$GRAAL/bin/native-image-utils" ] ||
        fail "no bin/native-image-utils in GRAAL_HOME (\"$GRAAL\"): it merges the profiles"
    for key in commit submodule graalvm; do
        grep -q "^$key=." <<<"$LABELS" ||
            echo "WARNING: $OAP_IMAGE has no label org.apache.skywalking.native-profile.$key, so the profile will not say it" >&2
    done
    [ -n "$JAR" ] ||
        cmp -s target/rules/BUILD-INFO "$ROOT/build-tools/precompiler/target/rule-overlay/compiled-rules/BUILD-INFO" ||
        fail "the last build here compiled other rules than $OAP_IMAGE carries: name the generated jar of its build in GENERATED_JAR"
fi

log "packaging the traffic"
(cd "$ROOT" && ./mvnw -q -f test/profile/pom.xml package ${M2_REPO:+-Dmaven.repo.local="$M2_REPO"} ${PROFILE_MVN_ARGS:-})

# Agent sessions out of upstream's scenarios, then the same files pushed: a few hundred conversation files
conversations() {
    # Copied, as the image's user may not be allowed to read the checkout
    compose run --rm asz-data sh -c "cp /upstream/*.yaml /asz/cases && chown -R 65532:65532 /asz"
    compose run --rm asz scenario build /asz/cases/fixture.yaml --format sd --out /asz/data --repeat 40
    local scenario
    for scenario in workspace-changes provider-bodies mcp-calls; do
        compose run --rm asz scenario build "/asz/cases/$scenario.yaml" --format sd --out /asz/data
    done
    compose run --rm asz-data sh -c "printf 'export:\n  otlp:\n    protocol: grpc\n    endpoint: oap:11800\n    service_name: profile-ai-agent\n    instance_id: profile-sender\n' >>/asz/data/asz.yaml"
    compose run --rm asz collect -once -config /asz/data/asz.yaml
}

record() {
    export STORAGE=$1
    local oap started=$SECONDS
    log "$STORAGE: starting"
    clean
    compose up --detach --wait "$STORAGE" >/dev/null 2>&1
    compose up --detach --wait oap >/dev/null 2>&1 || { compose logs oap | tail -50 >&2; fail "the OAP did not start"; }
    [ -z "${EXTRA_SERVICES:-}" ] || compose up --detach ${EXTRA_SERVICES//,/ } >/dev/null 2>&1 || fail "$EXTRA_SERVICES did not start"
    log "$STORAGE: $DURATION s of traffic"
    conversations >"$OUT/$STORAGE-conversations.log" 2>&1 &
    local conversations=$!
    compose run --rm traffic >"$OUT/$STORAGE-traffic.log" 2>&1 || TRAFFIC_FAILED="$TRAFFIC_FAILED $STORAGE"
    wait "$conversations" || TRAFFIC_FAILED="$TRAFFIC_FAILED $STORAGE-conversations"
    cat "$OUT/$STORAGE-traffic.log"
    oap=$(compose ps --all --quiet oap)
    log "$STORAGE: stopping the OAP"
    # An instrumented image writes its profile now
    docker stop "$oap" >/dev/null
    docker logs "$oap" >"$OUT/$STORAGE-oap.log" 2>&1
    if [ "$MODE" = record ]; then
        docker cp --quiet "$oap:/tmp/oap.iprof" "$OUT/$STORAGE.iprof" || fail "no profile: see $OUT/$STORAGE-oap.log"
        log "$STORAGE: profile $(du -h "$OUT/$STORAGE.iprof" | cut -f1)"
    fi
    log "$STORAGE: done in $((SECONDS - started)) s, errors in the OAP's log: $(grep -c ' ERROR ' "$OUT/$STORAGE-oap.log" || true)"
}

rm -f "$OUT"/oap.iprof* "$OUT/coverage.txt"
for storage in $STORAGES; do rm -f "$OUT/$storage".iprof "$OUT/$storage"-{oap,traffic,conversations}.log; done
STORAGE=${STORAGES%% *}
TRAFFIC_FAILED=
trap clean EXIT
timestamp=$(date -u +%Y%m%dT%H%M%SZ)
inputs=()
for storage in $STORAGES; do
    record "$storage"
    inputs+=("--input-file=$OUT/$storage.iprof")
done

if [ "$MODE" = check ]; then
    [ -z "$TRAFFIC_FAILED" ] || fail "traffic failed on$TRAFFIC_FAILED: see the logs in $OUT"
    log "$OAP_IMAGE answered on $STORAGES: the logs are in $OUT"
    exit 0
fi
if [ ${#inputs[@]} -gt 1 ]; then
    "$GRAAL/bin/native-image-utils" merge-pgo-profiles "${inputs[@]}" "--output-file=$OUT/oap.iprof"
else
    cp "$OUT/$STORAGE.iprof" "$OUT/oap.iprof"
fi
zstd -q -19 -T4 -f "$OUT/oap.iprof" -o "$OUT/oap.iprof.zst"
{
    echo "timestamp=$timestamp"
    [ -z "$LABELS" ] || echo "$LABELS"
    echo "storages=$STORAGES"
    echo "duration=$DURATION"
} >"$OUT/oap.iprof.properties"
log "profile: $(du -h "$OUT/oap.iprof" | cut -f1), compressed $(du -h "$OUT/oap.iprof.zst" | cut -f1)"
[ -z "$TRAFFIC_FAILED" ] || fail "traffic failed on$TRAFFIC_FAILED: see the logs in $OUT; do not publish this profile"
./coverage.py --gate ${JAR:+--jar "$JAR"} $(for file in $GAPS; do echo --gaps "$file"; done) $BASES "$OUT/oap.iprof" |
    tee "$OUT/coverage.txt"
