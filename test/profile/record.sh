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

# Records a native profile: runs the instrumented image (make native-image-instrumented docker-native-instrumented)
# under the traffic of this directory, on one storage after the other, and merges what it wrote.
#
#   record.sh          record a profile
#   record.sh check    only run the traffic against OAP_IMAGE, any image, to see that it answers
#
#   STORAGES    storages to record on (default "banyandb elasticsearch")
#   DURATION    seconds of traffic on each (default 300)
#   OAP_CPUSET, STORAGE_CPUSET, LOAD_CPUSET
#               CPUs of each part (docker's --cpuset-cpus; default all). Give each its own physical cores
#   OAP_IMAGE   the image to run (default skywalking-oap-native:instrumented)
#
# Writes to test/profile/target/profile: oap.iprof (what --pgo takes), oap.iprof.zst and oap.iprof.properties (what
# registry.sh publishes), <storage>.iprof with the logs of its run, and coverage.txt.
set -euo pipefail

cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
MODE=${1:-record}
OUT=$PWD/target/profile
[ "$MODE" = record ] || OUT=$PWD/target/check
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

compose() { docker compose --profile "$STORAGE" --profile traffic "$@"; }

# With every profile: `down` leaves the containers of one that is not named running
clean() { docker compose --profile banyandb --profile elasticsearch --profile traffic down --volumes --remove-orphans >/dev/null 2>&1; }

label() { docker image inspect --format "{{index .Config.Labels \"org.apache.skywalking.native-profile.$1\"}}" "$OAP_IMAGE"; }

case $MODE in
    check) export OAP_PROFILE_OPTS=" " ;;
    record) ;;
    *) fail "unknown mode $MODE: record (the default) or check" ;;
esac
docker image inspect "$OAP_IMAGE" >/dev/null 2>&1 ||
    fail "no image $OAP_IMAGE"
GRAAL=${GRAAL_HOME:-${JAVA_HOME:-}}
if [ "$MODE" = record ]; then
    [ -x "$GRAAL/bin/native-image-utils" ] ||
        fail "no bin/native-image-utils in GRAAL_HOME (\"$GRAAL\"): it merges the profiles"
    [ -n "$(label commit)" ] || fail "$OAP_IMAGE does not say what it was built from: make docker-native-instrumented"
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

mkdir -p "$OUT"
rm -f "$OUT"/*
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
    echo "commit=$(label commit)"
    echo "submodule=$(label submodule)"
    echo "graalvm=$(label graalvm)"
    echo "storages=$STORAGES"
    echo "duration=$DURATION"
} >"$OUT/oap.iprof.properties"
log "profile: $(du -h "$OUT/oap.iprof" | cut -f1), compressed $(du -h "$OUT/oap.iprof.zst" | cut -f1)"
[ -z "$TRAFFIC_FAILED" ] || fail "traffic failed on$TRAFFIC_FAILED: see the logs in $OUT; do not publish this profile"
./coverage.py --gate "$OUT/oap.iprof" | tee "$OUT/coverage.txt"
