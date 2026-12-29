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
# The recorded native profile as an OCI artifact: one zstd layer, tagged with the UTC time of its recording and with
# `latest`, which builds take. The manifest says what was recorded, so both tags are one digest and `latest` names its
# timestamp. docs/native-profile.md has the whole procedure.
#
#   registry.sh pull <dir> [tag]     fetch and unpack a profile (default: latest), print and record what it resolved
#   registry.sh push <dir>           push <dir>/oap.iprof.zst straight to the registry (needs write access to it)
#   registry.sh names <file>...      what builds record of profiles: where each was pulled from, or its digest
#   registry.sh publish <dir>        apache/skywalking-graalvm-distro only: hand the profile to its workflow, which may
#                                    push, through a draft release
#
# It needs nothing else of this repository, only curl, zstd and python3, so a project may call or copy it.
#
# PROFILE_REPOSITORY names another registry and repository; localhost is spoken to over plain HTTP.
# REGISTRY_USER and REGISTRY_TOKEN log in, for a push or a private package; a public one is pulled without.
# PROFILE_SOURCE is the URL of the repository a pushed profile is of, which GHCR links the package to.
set -euo pipefail

GITHUB_REPO=apache/skywalking-graalvm-distro
# Also in the Makefile and record.sh, for the labels, and in the workflow
ARTIFACT=compiling-policy
WORKFLOW=publish-$ARTIFACT.yml
OURS=ghcr.io/$GITHUB_REPO/$ARTIFACT
REPOSITORY=${PROFILE_REPOSITORY:-$OURS}
SOURCE=${PROFILE_SOURCE:-}
[ "$REPOSITORY" != "$OURS" ] || SOURCE=https://github.com/$GITHUB_REPO
REGISTRY=${REPOSITORY%%/*}
NAME=${REPOSITORY#*/}
case $REGISTRY in
    localhost | localhost:* | 127.0.0.1:*) API=http://$REGISTRY/v2/$NAME ;;
    *) API=https://$REGISTRY/v2/$NAME ;;
esac
ARTIFACT_TYPE=application/vnd.apache.skywalking.$ARTIFACT.v1
LAYER_TYPE=$ARTIFACT_TYPE+zstd
MANIFEST_TYPE=application/vnd.oci.image.manifest.v1+json
ANNOTATIONS=org.apache.skywalking.$ARTIFACT
TIMESTAMP='^[0-9]{8}T[0-9]{6}Z$'
WORK=
trap '[ -z "$WORK" ] || rm -rf "$WORK"' EXIT

fail() {
    echo "registry.sh: $*" >&2
    exit 1
}

# macOS has shasum
digest() { (sha256sum "$1" 2>/dev/null || shasum -a 256 "$1") | cut -d' ' -f1; }

property() { sed -n "s/^$2=//p" "$1" | head -1; }

# The authorization header of a registry that asks for one, by the token endpoint its 401 names
# Never empty: bash 3.2, the one of macOS, takes an empty array for an unset variable
AUTH=(-H "User-Agent: registry.sh")
login() {
    local challenge realm service token credentials=("${AUTH[@]}")
    challenge=$(curl -sS -o /dev/null -D - "${API%"/$NAME"}/" | tr -d '\r' | grep -i '^www-authenticate:' || true)
    [ -n "$challenge" ] || return 0
    realm=$(sed -n 's/.*realm="\([^"]*\)".*/\1/p' <<<"$challenge")
    service=$(sed -n 's/.*service="\([^"]*\)".*/\1/p' <<<"$challenge")
    [ -z "${REGISTRY_TOKEN:-}" ] || credentials+=(-u "${REGISTRY_USER:-token}:$REGISTRY_TOKEN")
    token=$(curl -fsS "${credentials[@]}" -G "$realm" --data-urlencode "service=$service" \
        --data-urlencode "scope=repository:$NAME:$1" |
        python3 -c 'import json, sys; t = json.load(sys.stdin); print(t.get("token") or t["access_token"])' 2>/dev/null) ||
        fail "no token for $1 on $REPOSITORY: it does not exist, or REGISTRY_USER and REGISTRY_TOKEN have to log in"
    AUTH+=(-H "Authorization: Bearer $token")
}

pull() {
    local dir=$1 tag=${2:-latest} manifest found blob timestamp sha
    mkdir -p "$dir"
    WORK=$(mktemp -d)
    login pull
    manifest=$WORK/manifest.json
    curl -fsSL "${AUTH[@]}" -H "Accept: $MANIFEST_TYPE" -o "$manifest" "$API/manifests/$tag" ||
        fail "no profile $REPOSITORY:$tag"
    # What the tag stands for right now; a build that names this timestamp gets the same profile again
    found=$(python3 - "$manifest" "$ANNOTATIONS" "$LAYER_TYPE" 2>/dev/null <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1]))
layers = [l for l in manifest["layers"] if l["mediaType"] == sys.argv[3]]
print(manifest["annotations"][sys.argv[2] + ".timestamp"], layers[0]["digest"])
PY
    ) || fail "$REPOSITORY:$tag is not a native profile"
    read -r timestamp blob <<<"$found"
    [[ $timestamp =~ $TIMESTAMP && $blob =~ ^sha256:[0-9a-f]{64}$ ]] || fail "$REPOSITORY:$tag is not a native profile"
    curl -fsSL "${AUTH[@]}" -o "$WORK/oap.iprof.zst" "$API/blobs/$blob"
    sha=$(digest "$WORK/oap.iprof.zst")
    [ "sha256:$sha" = "$blob" ] || fail "the profile does not match $blob"
    zstd -q -d -f "$WORK/oap.iprof.zst" -o "$dir/oap.iprof"
    # Kept, so that a profile can be published again
    mv "$WORK/oap.iprof.zst" "$dir/"
    sha=$(digest "$manifest")
    {
        echo "reference=$REPOSITORY:$timestamp@sha256:$sha"
        python3 - "$manifest" "$ANNOTATIONS." <<'PY'
import json, sys
for key, value in sorted(json.load(open(sys.argv[1]))["annotations"].items()):
    if key.startswith(sys.argv[2]):
        print(key[len(sys.argv[2]):] + "=" + value)
PY
    } >"$dir/oap.iprof.properties"
    echo "native profile $REPOSITORY:$tag resolved to:"
    sed 's/^/  /' "$dir/oap.iprof.properties"
}

upload() {
    local file=$1 sha location
    sha=sha256:$(digest "$file")
    if curl -fsSI "${AUTH[@]}" -o /dev/null "$API/blobs/$sha" 2>/dev/null; then
        return 0
    fi
    location=$(curl -fsS "${AUTH[@]}" -X POST -H 'Content-Length: 0' -D - -o /dev/null "$API/blobs/uploads/" |
        tr -d '\r' | sed -n 's/^[Ll]ocation: //p')
    [ -n "$location" ] || fail "the registry gave no upload location"
    case $location in
        /*) location=${API%%/v2/*}$location ;;
    esac
    case $location in
        *\?*) location="$location&digest=$sha" ;;
        *) location="$location?digest=$sha" ;;
    esac
    curl -fsS "${AUTH[@]}" -X PUT -H 'Content-Type: application/octet-stream' --data-binary @"$file" -o /dev/null \
        "$location"
}

check() {
    local dir=$1
    [ -f "$dir/oap.iprof.zst" ] && [ -f "$dir/oap.iprof.properties" ] ||
        fail "$dir has no oap.iprof.zst and oap.iprof.properties: record a profile first (make record-profile)"
    [[ $(property "$dir/oap.iprof.properties" timestamp) =~ $TIMESTAMP ]] || fail "the profile has no timestamp"
    # No pipe into head or grep -q: under pipefail, zstd stopped early would look like a broken file
    [ "$(zstd -q -d -c "$dir/oap.iprof.zst" | python3 -c '
import json, sys
print("callCountProfiles" in json.load(sys.stdin))')" = True ] || fail "$dir/oap.iprof.zst is not a profile"
}

push() {
    local dir=$1 timestamp tag sha
    check "$dir"
    timestamp=$(property "$dir/oap.iprof.properties" timestamp)
    WORK=$(mktemp -d)
    login pull,push
    printf '{}' >"$WORK/config.json"
    upload "$WORK/config.json"
    upload "$dir/oap.iprof.zst"
    python3 - "$dir" "$ANNOTATIONS" "$ARTIFACT_TYPE" "$LAYER_TYPE" "$MANIFEST_TYPE" "$SOURCE" >"$WORK/manifest.json" <<'PY'
import datetime, hashlib, json, os, sys
directory, prefix, artifact_type, layer_type, manifest_type, source = sys.argv[1:]
layer = os.path.join(directory, "oap.iprof.zst")
recorded = dict(line.rstrip("\n").split("=", 1) for line in open(os.path.join(directory, "oap.iprof.properties"))
                if "=" in line and not line.startswith("reference="))
created = datetime.datetime.strptime(recorded["timestamp"], "%Y%m%dT%H%M%SZ").strftime("%Y-%m-%dT%H:%M:%SZ")
annotations = {prefix + "." + key: value for key, value in recorded.items()}
annotations["org.opencontainers.image.created"] = created
if source:
    annotations["org.opencontainers.image.source"] = source
print(json.dumps({
    "schemaVersion": 2, "mediaType": manifest_type,
    "artifactType": artifact_type,
    "config": {"mediaType": "application/vnd.oci.empty.v1+json", "size": 2,
               "digest": "sha256:" + hashlib.sha256(b"{}").hexdigest()},
    "layers": [{"mediaType": layer_type, "size": os.path.getsize(layer),
                "digest": "sha256:" + hashlib.sha256(open(layer, "rb").read()).hexdigest(),
                "annotations": {"org.opencontainers.image.title": "oap.iprof.zst"}}],
    "annotations": annotations}, indent=2, sort_keys=True))
PY
    sha=$(digest "$WORK/manifest.json")
    # `latest` last: it never names a profile whose own tag is missing
    for tag in "$timestamp" latest; do
        curl -fsS "${AUTH[@]}" -X PUT -H "Content-Type: $MANIFEST_TYPE" --data-binary @"$WORK/manifest.json" \
            -o /dev/null "$API/manifests/$tag"
        echo "pushed $REPOSITORY:$tag@sha256:$sha"
    done
}

publish() {
    local dir=$1 release sha
    check "$dir"
    [[ $(property "$dir/oap.iprof.properties" commit) =~ ^[0-9a-f]{40}$ ]] ||
        fail "the profile was recorded from uncommitted changes, or does not say from which commit"
    release=$ARTIFACT-$(property "$dir/oap.iprof.properties" timestamp)
    sha=$(digest "$dir/oap.iprof.zst")
    # A draft is seen only by those who can write to the repository, and makes no git tag
    gh release create "$release" --repo "$GITHUB_REPO" --draft --title "$release" \
        --notes "Handed to the workflow $WORKFLOW, which deletes this draft." \
        "$dir/oap.iprof.zst" "$dir/oap.iprof.properties"
    gh workflow run "$WORKFLOW" --repo "$GITHUB_REPO" \
        -f release="$release" -f sha256="$sha"
    echo "the workflow pushes it: gh run list --repo $GITHUB_REPO --workflow $WORKFLOW"
}

# What builds record of these profiles: where each was fetched from, or its digest
names() {
    local file name all=
    for file in "$@"; do
        name=
        [ ! -f "$file.properties" ] || name=$(property "$file.properties" reference)
        [ -n "$name" ] || name=local@sha256:$(digest "$file")
        all=${all:+$all,}$name
    done
    echo "$all"
}

[ $# -ge 2 ] || fail "usage: registry.sh pull <dir> [tag] | push <dir> | publish <dir> | names <file>..."
command=$1
shift
case $command in
    pull | push | publish | names) "$command" "$@" ;;
    *) fail "unknown command $command" ;;
esac
