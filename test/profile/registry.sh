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
#   registry.sh check <dir> [<sha256 of the .zst> <sha256 of the .properties>]
#                                    whether a push would take it, and whether the files are the ones with these digests
#   registry.sh names <file>...      what builds record of profiles: where each was pulled from, or its digest
#   registry.sh publish <dir>        apache/skywalking-graalvm-distro only: hand the profile to its workflow, which may
#                                    push, through a draft release
#
# It needs nothing else of this repository, only curl, zstd and python3, so a project may call or copy it.
#
# PROFILE_REPOSITORY names another registry and repository; localhost is spoken to over plain HTTP.
# REGISTRY_USER and REGISTRY_TOKEN log in, for a push or a private package; a public one is pulled without.
# ALLOW_DIRTY=1 pushes a profile of uncommitted changes, or one that does not name its commit, to a registry of your own.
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
# The file in it that status_of has curl read
LOGIN=login
trap '[ -z "$WORK" ] || rm -rf "$WORK"' EXIT

fail() {
    echo "registry.sh: $*" >&2
    exit 1
}

# macOS has shasum
digest() { (sha256sum "$1" 2>/dev/null || shasum -a 256 "$1") | cut -d' ' -f1; }

property() { sed -n "s/^$2=//p" "$1" | head -1; }

# A line of the file curl reads the login from, so that no list of processes shows it
curl_config() { printf '%s = "%s"\n' "$1" "$(sed 's/[\"]/\\&/g' <<<"$2")"; }

# Prints the HTTP status. The other arguments are curl's
status_of() {
    curl -sS -K "$WORK/$LOGIN" -w '%{http_code}' "$@" || fail "$REGISTRY does not answer"
}

# Fails unless the registry answers with this status. Arguments: the status, what it was asked for, curl's
expect() {
    local expected=$1 what=$2 status
    shift 2
    status=$(status_of "$@")
    case $status in
        "$expected") ;;
        401 | 403) fail "cannot $what: $REGISTRY refuses it (HTTP $status). REGISTRY_USER and REGISTRY_TOKEN have to log in" ;;
        *) fail "cannot $what: $REGISTRY answers HTTP $status" ;;
    esac
}

# Makes WORK, and in it the login the registry asks for: its answer to the request itself tells how, Basic or by the
# token endpoint it names. Arguments: what to do, that request
login() {
    local action=$1 challenge realm service token credentials
    shift
    WORK=$(mktemp -d)
    curl_config user-agent registry.sh >"$WORK/anonymous"
    cp "$WORK/anonymous" "$WORK/login"
    status_of -o /dev/null -D "$WORK/headers" "$@" >/dev/null
    challenge=$(tr -d '\r' <"$WORK/headers" | sed -n 's/^[Ww][Ww][Ww]-[Aa]uthenticate: *//p')
    [ -n "$challenge" ] || return 0
    cp "$WORK/login" "$WORK/credentials"
    credentials="${REGISTRY_USER:-token}:${REGISTRY_TOKEN:-}"
    [ -z "${REGISTRY_TOKEN:-}" ] || curl_config user "$credentials" >>"$WORK/credentials"
    case $challenge in
        *[Bb][Ee][Aa][Rr][Ee][Rr]\ *)
            realm=$(sed -n 's/.*realm="\([^"]*\)".*/\1/p' <<<"$challenge" | head -1)
            service=$(sed -n 's/.*service="\([^"]*\)".*/\1/p' <<<"$challenge" | head -1)
            [[ $API = http:* || $realm = https:* ]] || fail "$REGISTRY wants the login sent unencrypted, to $realm"
            token=$(curl -fsS -K "$WORK/credentials" -G "$realm" ${service:+--data-urlencode "service=$service"} \
                --data-urlencode "scope=repository:$NAME:$action" |
                python3 -c 'import json, sys; t = json.load(sys.stdin); print(t.get("token") or t["access_token"])' 2>/dev/null) ||
                fail "no token for $action on $REPOSITORY: it does not exist, or REGISTRY_USER and REGISTRY_TOKEN have to log in"
            curl_config header "Authorization: Bearer $token" >>"$WORK/login"
            ;;
        *[Bb][Aa][Ss][Ii][Cc]*)
            [ -n "${REGISTRY_TOKEN:-}" ] || fail "$REGISTRY asks for a login: REGISTRY_USER and REGISTRY_TOKEN"
            mv "$WORK/credentials" "$WORK/login"
            ;;
        *) fail "$REGISTRY asks for a login this does not know: $challenge" ;;
    esac
}

pull() {
    local dir=$1 tag=${2:-latest} manifest found blob timestamp sha
    mkdir -p "$dir"
    login pull -H "Accept: $MANIFEST_TYPE" "$API/manifests/$tag"
    manifest=$WORK/manifest.json
    expect 200 "find $REPOSITORY:$tag" -L -H "Accept: $MANIFEST_TYPE" -o "$manifest" "$API/manifests/$tag"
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
    expect 200 "fetch $blob" -L -o "$WORK/oap.iprof.zst" "$API/blobs/$blob"
    sha=$(digest "$WORK/oap.iprof.zst")
    [ "sha256:$sha" = "$blob" ] || fail "the profile does not match $blob"
    zstd -q -d -f "$WORK/oap.iprof.zst" -o "$dir/oap.iprof"
    # Kept, so that a profile can be published again
    mv "$WORK/oap.iprof.zst" "$dir/"
    sha=$(digest "$manifest")
    {
        echo "reference=$REPOSITORY:$timestamp@sha256:$sha"
        # What the reference is of: `names` believes it only for this file
        echo "unpacked=sha256:$(digest "$dir/oap.iprof")"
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
    local file=$1 sha location login=anonymous
    sha=sha256:$(digest "$file")
    [ "$(status_of -I -o /dev/null "$API/blobs/$sha")" != 200 ] || return 0
    expect 202 "start an upload" -X POST -H 'Content-Length: 0' -D "$WORK/headers" -o /dev/null "$API/blobs/uploads/"
    location=$(tr -d '\r' <"$WORK/headers" | sed -n 's/^[Ll]ocation: //p')
    [ -n "$location" ] || fail "the registry gave no upload location"
    case $location in
        /*) location=${API%%/v2/*}$location ;;
    esac
    # A registry may name another host, whose URL is signed: that one does not get the login
    [[ $location != "${API%%/v2/*}"/* ]] || login=login
    case $location in
        *\?*) location="$location&digest=$sha" ;;
        *) location="$location?digest=$sha" ;;
    esac
    LOGIN=$login expect 201 "upload $(basename "$file")" -X PUT -H 'Content-Type: application/octet-stream' --data-binary @"$file" \
        -o /dev/null "$location"
    expect 200 "find $sha again" -I -o /dev/null "$API/blobs/$sha"
}

# The digest of what a tag stands for, nothing when there is no such tag
tagged() {
    local status
    status=$(status_of -H "Accept: $MANIFEST_TYPE" -o "$WORK/tagged" "$API/manifests/$1")
    case $status in
        200) echo "sha256:$(digest "$WORK/tagged")" ;;
        404) ;;
        *) fail "cannot read $REPOSITORY:$1: $REGISTRY answers HTTP $status" ;;
    esac
}

# What a push takes, for `push`, `publish` and the workflow alike
check() {
    local zst=$1/oap.iprof.zst properties=$1/oap.iprof.properties line timestamp commit
    [ -f "$zst" ] && [ -f "$properties" ] ||
        fail "$1 has no oap.iprof.zst and oap.iprof.properties: record a profile first (make record-profile)"
    [ -z "${2:-}" ] || [ "$(digest "$zst")" = "$2" ] || fail "$zst has not the digest $2"
    [ -z "${3:-}" ] || [ "$(digest "$properties")" = "$3" ] || fail "$properties has not the digest $3"
    line=$(awk -F= '!bad && (!/^[a-z]+=./ || seen[$1]++) {bad = NR ": " $0} END {print bad}' "$properties")
    [ -z "$line" ] || fail "$properties is not made of key=value lines with a key once each, see line $line"
    timestamp=$(property "$properties" timestamp)
    [[ $timestamp =~ $TIMESTAMP ]] && created "$timestamp" >/dev/null 2>&1 ||
        fail "$properties has no timestamp of a recording, such as 20261229T013000Z"
    commit=$(property "$properties" commit)
    [[ $commit =~ ^[0-9a-f]{40}$ ]] || { [ "${ALLOW_DIRTY:-}" = 1 ] && [ "$REPOSITORY" != "$OURS" ]; } ||
        fail "the profile was recorded from uncommitted changes, or does not say from which commit (commit=$commit)"
    zstd -q -d -c "$zst" | python3 -c '
import json, sys
profile = json.load(sys.stdin)
types = {one["id"] for one in profile["types"] if one["name"]}
# A signature is the class, the return type and the parameter types
methods = {one["id"] for one in profile["methods"]
           if one["name"] and len(one["signature"]) > 1 and types.issuperset(one["signature"])}
def whole(kind, size):
    for one in profile[kind]:
        method, _ = map(int, one["ctx"].split("<")[0].split(":"))
        if method not in methods or len(one["records"]) % size or set(map(type, one["records"])) - {int}:
            return False
    return True
sys.exit(not (profile["version"] and whole("callCountProfiles", 1) and whole("conditionalProfiles", 3)
              and whole("virtualInvokeProfiles", 2)
              and sum(one["records"][0] for one in profile["callCountProfiles"]) > 0))' 2>/dev/null ||
        fail "$zst is not a whole profile"
    echo "$zst: the profile of $timestamp, recorded from ${commit:-an unknown commit}"
}

created() {
    python3 -c 'import datetime, sys
print(datetime.datetime.strptime(sys.argv[1], "%Y%m%dT%H%M%SZ").strftime("%Y-%m-%dT%H:%M:%SZ"))' "$1"
}

push() {
    local dir=$1 timestamp tag sha now
    check "$dir"
    timestamp=$(property "$dir/oap.iprof.properties" timestamp)
    login pull,push -X POST -H 'Content-Length: 0' "$API/blobs/uploads/"
    printf '{}' >"$WORK/config.json"
    upload "$WORK/config.json"
    upload "$dir/oap.iprof.zst"
    python3 - "$dir" "$ANNOTATIONS" "$ARTIFACT_TYPE" "$LAYER_TYPE" "$MANIFEST_TYPE" "$SOURCE" "$(created "$timestamp")" \
        >"$WORK/manifest.json" <<'PY'
import hashlib, json, os, sys
directory, prefix, artifact_type, layer_type, manifest_type, source, created = sys.argv[1:]
layer = os.path.join(directory, "oap.iprof.zst")
# Without what a pull added
recorded = dict(line.rstrip("\n").split("=", 1) for line in open(os.path.join(directory, "oap.iprof.properties"))
                if not line.startswith(("reference=", "unpacked=")))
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
    sha=sha256:$(digest "$WORK/manifest.json")
    # Builds name a timestamp to repeat an earlier one, so it stays what it is; a push that broke off may be repeated
    now=$(tagged "$timestamp")
    [ -z "$now" ] || [ "$now" = "$sha" ] || fail "$REPOSITORY:$timestamp is another profile already, $now"
    # `latest` last: it never names a profile whose own tag is missing
    for tag in "$timestamp" latest; do
        [ "$now" = "$sha" ] && [ "$tag" != latest ] ||
            expect 201 "tag $tag" -X PUT -H "Content-Type: $MANIFEST_TYPE" --data-binary @"$WORK/manifest.json" \
                -o /dev/null "$API/manifests/$tag"
        now=$(tagged "$tag")
        [ "$now" = "$sha" ] || fail "$REPOSITORY:$tag is ${now:-missing} after the push, not $sha"
        echo "pushed $REPOSITORY:$tag@$sha"
    done
}

publish() {
    local dir=$1 release sha properties_sha
    [ "$REPOSITORY" = "$OURS" ] || fail "publish is for $OURS: push to $REPOSITORY"
    check "$dir"
    release=$ARTIFACT-$(property "$dir/oap.iprof.properties" timestamp)
    sha=$(digest "$dir/oap.iprof.zst")
    properties_sha=$(digest "$dir/oap.iprof.properties")
    # A draft is seen only by those who can write to the repository, and makes no git tag
    gh release create "$release" --repo "$GITHUB_REPO" --draft --title "$release" \
        --notes "Handed to the workflow $WORKFLOW, which deletes this draft." \
        "$dir/oap.iprof.zst" "$dir/oap.iprof.properties"
    gh workflow run "$WORKFLOW" --repo "$GITHUB_REPO" \
        -f release="$release" -f sha256="$sha" -f properties_sha256="$properties_sha"
    echo "the workflow pushes it: gh run list --repo $GITHUB_REPO --workflow $WORKFLOW"
}

# What builds record of these profiles: where each was fetched from, or its digest
names() {
    local file sha name all=
    for file in "$@"; do
        sha=sha256:$(digest "$file")
        name=
        # Another profile may lie there by now
        [ ! -f "$file.properties" ] || [ "$(property "$file.properties" unpacked)" != "$sha" ] ||
            name=$(property "$file.properties" reference)
        [ -n "$name" ] || name=local@$sha
        all=${all:+$all,}$name
    done
    echo "$all"
}

[ $# -ge 2 ] || fail "usage: registry.sh pull <dir> [tag] | check <dir> | push <dir> | publish <dir> | names <file>..."
command=$1
shift
case $command in
    pull | check | push | publish | names) "$command" "$@" ;;
    *) fail "unknown command $command" ;;
esac
