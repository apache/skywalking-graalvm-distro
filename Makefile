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

# Extract SkyWalking version from submodule
SW_VERSION := $(shell grep '<revision>' skywalking/pom.xml | head -1 | sed 's/.*<revision>\(.*\)<\/revision>.*/\1/')

# The GraalVM release the native image is built with. CI pins the same `version` in setup-graalvm.
GRAALVM_VERSION ?= 25.6
# The Linux builder of native-image-macos; `25i6` is the GraalVM Community 25.6 innovation release.
GRAALVM_IMAGE ?= ghcr.io/graalvm/native-image-community:25i6

# The newest sdkman GraalVM $(GRAALVM_VERSION), Oracle before Community, then a GraalVM JAVA_HOME or GRAALVM_HOME, then
# the newest sdkman GraalVM 25. `make GRAAL_HOME=<dir>` overrides the pick.
SDKMAN_JAVA := $(HOME)/.sdkman/candidates/java
GRAAL_HOME := $(shell \
	for p in '$(GRAALVM_VERSION).*-graal' '$(GRAALVM_VERSION).*-graalce'; do \
		d=$$(ls -d $(SDKMAN_JAVA)/$$p 2>/dev/null | sort -V | tail -1); \
		if [ -n "$$d" ]; then echo "$$d"; exit 0; fi; \
	done; \
	for d in "$$JAVA_HOME" "$$GRAALVM_HOME"; do \
		if grep -qs '^GRAALVM_VERSION=' "$$d/release"; then echo "$$d"; exit 0; fi; \
	done; \
	ls -d $(SDKMAN_JAVA)/*graal* 2>/dev/null | grep 25 | sort -V | tail -1)
ifneq ($(GRAAL_HOME),)
  export JAVA_HOME := $(GRAAL_HOME)
  # Where the native-image plugin looks first
  export GRAALVM_HOME := $(GRAAL_HOME)
  GRAAL_HOME_VERSION := $(shell sed -n 's/^GRAALVM_VERSION="\(.*\)"/\1/p' "$(GRAAL_HOME)/release" 2>/dev/null)
  ifeq ($(filter $(GRAALVM_VERSION).%,$(GRAAL_HOME_VERSION)),)
    $(warning GraalVM at $(GRAAL_HOME) is $(or $(GRAAL_HOME_VERSION),of unknown version), not $(GRAALVM_VERSION). Install GraalVM $(GRAALVM_VERSION), e.g. through sdkman (`sdk list java`).)
  endif
endif

MVN := ./mvnw
# Extra Maven arguments for every build, e.g. MVN_ARGS="-o". Appended to the arguments the targets need.
MVN_ARGS ?=
BASE_MVN_ARGS := -Dskywalking.version=$(SW_VERSION) $(MVN_ARGS)
# The native-image-macos container only packages what the host compiled: no overlay, its own Maven repository mount.
CONTAINER_MVN_ARGS := $(BASE_MVN_ARGS)
HOST_MVN_ARGS := $(BASE_MVN_ARGS)

# A rules overlay compiled into the image: a directory laid out like OAP's config/ with a rules-overlay.yaml
# declaring what it adds, overrides and excludes (docs/rules-overlay.md).
RULES_OVERLAY ?=
ifneq ($(strip $(RULES_OVERLAY)),)
  ifneq ($(words $(RULES_OVERLAY)),1)
    $(error RULES_OVERLAY must be a path without spaces: "$(RULES_OVERLAY)")
  endif
  HOST_MVN_ARGS += -Drules.overlay="$(abspath $(RULES_OVERLAY))"
endif

# A local Maven repository to build with instead of ~/.m2/repository. Host builds get it as maven.repo.local, the
# native-image-macos container mounted over its repository (with ~/.m2 for settings); unset, ~/.m2 is used as before.
M2_REPO ?=
ifneq ($(strip $(M2_REPO)),)
  ifneq ($(words $(M2_REPO)),1)
    $(error M2_REPO must be a path without spaces: "$(M2_REPO)")
  endif
  HOST_MVN_ARGS += -Dmaven.repo.local="$(abspath $(M2_REPO))"
  # ~/.m2 for its settings and the wrapper's cache, the chosen repository over its repository.
  M2_MOUNT := "$(HOME)/.m2":/root/.m2 -v "$(abspath $(M2_REPO))":/root/.m2/repository
  # A localRepository in the mounted settings.xml must not move it elsewhere.
  CONTAINER_MVN_ARGS += -Dmaven.repo.local=/root/.m2/repository
else
  M2_MOUNT := "$(HOME)/.m2":/root/.m2
endif

# The name docker-native gives its image, without a tag: that is `:latest`, or `:latest-large-heap` when the binary was built
# with LARGE_HEAP=true. docker-native-instrumented adds `:instrumented`
DOCKER_IMAGE ?= skywalking-oap-native

# The native image has the G1 collector, with regions of a size fixed in the image. LARGE_HEAP=true makes the image for
# heaps above 32 GB: larger regions, uncompressed references, and `-large-heap` on the docker tag. An empty
# G1_REGION_SIZE leaves the image with the Serial collector, the only one of GraalVM Community, native-image-macos's too.
LARGE_HEAP ?=
ifneq ($(filter-out true,$(LARGE_HEAP)),)
  $(error LARGE_HEAP is true or empty: "$(LARGE_HEAP)")
endif
HAS_G1 := $(if $(filter native-image-macos,$(MAKECMDGOALS)),,$(shell grep -s '^IMPLEMENTOR="Oracle Corporation"' "$(GRAAL_HOME)/release"))
G1_REGION_SIZE ?= $(if $(HAS_G1),$(if $(LARGE_HEAP),32m,16m))
ifneq ($(strip $(G1_REGION_SIZE)),)
  # Also of the image that records a profile: it knows the code of its own collector only
  GC_MVN_ARGS := -Dg1.region.size=$(strip $(G1_REGION_SIZE)) $(if $(LARGE_HEAP),-Dlarge.heap)
endif
ifneq ($(or $(if $(HAS_G1),,$(GC_MVN_ARGS)),$(if $(GC_MVN_ARGS),,$(LARGE_HEAP))),)
  $(error LARGE_HEAP and G1_REGION_SIZE need G1, which only Oracle GraalVM has, and native-image-macos builds without)
endif

# Recorded profiles (.iprof, comma separated) the native image is optimized with; unset, the image is built without.
# Oracle GraalVM only (docs/native-profile.md). `make fetch-profile` gets the published one, PROFILE_TAG=<timestamp> an
# earlier one.
PGO_PROFILE ?=
PROFILE_TAG ?= latest
FETCHED_PROFILE := test/profile/target/fetched/oap.iprof
# What the last native image was built with, for the docker image's label
BUILT_PROFILE := oap-graalvm-native/target/native-profile.txt
# And for its tag: the suffix of the image for large heaps, or nothing
BUILT_SUFFIX := oap-graalvm-native/target/image-suffix.txt
BUILT_IMAGE := $(DOCKER_IMAGE):latest$$(cat $(BUILT_SUFFIX) 2>/dev/null)
# What the last instrumented binary was built from, for the docker image's labels; every build cleans it away
INSTRUMENTED_FROM := oap-graalvm-native/target/instrumented-from.properties
PROFILE_LABEL := org.apache.skywalking.compiling-policy
comma := ,
PGO_PROFILES := $(abspath $(subst $(comma), ,$(PGO_PROFILE)))
ifneq ($(PGO_PROFILES),)
  PGO_MISSING := $(filter-out $(wildcard $(PGO_PROFILES)),$(PGO_PROFILES))
  ifneq ($(PGO_MISSING),)
    $(error PGO_PROFILE names no file: $(PGO_MISSING))
  endif
  NATIVE_MVN_ARGS += -Dpgo.profile="$(subst $(eval) ,$(comma),$(PGO_PROFILES))"
endif

# The tests verify-rules runs: the precompiler's and the ones that read the compiled rules, not the ones pinned to
# the bundled rule set.
VERIFY_RULES_PRECOMPILER_TESTS := PrecompilerTest,OalPassTest,ClasspathScansTest,PrecompileFailureTest,TALPrecompileTest,RegistryParityTest,RegistryGeneratorTest,RulesStagerTest,LalRegistrationCheckTest,LalConfigDataTest,LalPrecompileTest,TalActivationCheckTest,HierarchyCheckTest,HierarchyPrecompileTest,ManifestEscapeTest
VERIFY_RULES_SERVER_TESTS := TALPrecompiledRuleTest,TalDSLManifestTest,OverlayRuleTest,MalCoordinatesLookupTest,OverlayLalRuleTest,LalRuntimeTypeParityTest,CompiledRuleActivationTest,BundledRuleCatalogParityTest

.PHONY: all clean build init-submodules init-skywalking build-distro compile test javadoc dist info docker-up docker-down boot shutdown native-image native-image-macos native-dist trace-agent docker-native verify-rules \
	native-image-instrumented docker-native-instrumented fetch-profile record-profile check-native-image profile-coverage read-profile \
	test-profile

all: build

info:
	@echo "SkyWalking version: $(SW_VERSION)"
	@echo "JAVA_HOME: $(JAVA_HOME)"
	@"$(JAVA_HOME)/bin/native-image" --version 2>/dev/null || echo "native-image: not found under JAVA_HOME"

# Initialize skywalking nested submodules (proto files, query protocol, etc.)
init-submodules:
	cd skywalking && git submodule update --init --recursive

# Init skywalking submodule and install artifacts to local Maven repo
# flatten-maven-plugin resolves ${revision} in installed POMs so external projects can depend on them
init-skywalking: init-submodules
	cd skywalking && ../mvnw flatten:flatten install -DskipTests -Dmaven.javadoc.skip=true -Dcheckstyle.skip=true -Dgpg.skip=true $(if $(strip $(M2_REPO)),-Dmaven.repo.local="$(abspath $(M2_REPO))") $(MVN_ARGS)

# Compile + install to local repo (no tests).
# Install is needed so standalone goals like javadoc:javadoc (which don't trigger the reactor
# lifecycle) can resolve the precompiler-*-generated.jar from the local Maven repo.
compile:
	$(MVN) clean install -DskipTests $(HOST_MVN_ARGS)

# Run tests (includes compile)
test:
	$(MVN) clean test $(HOST_MVN_ARGS)

# Generate javadoc (validates javadoc correctness)
javadoc:
	$(MVN) javadoc:javadoc -DskipTests $(HOST_MVN_ARGS)

# Build the distro modules (package + assembly, no tests)
# Phase 1: install the precompiler, whose generated jar (the compiled rule registry) the *-for-graalvm libs
#           compile against, and the repackaged *-for-graalvm libs, so dependency-reduced POMs
#           are available in the local Maven repo for downstream resolution.
# Phase 2: package oap-graalvm-server and oap-graalvm-native with assembly, cleaned first: the assembly directory
#           would keep the jar of a module the build no longer has, which the launcher still loads.
#           -am (also-make) automatically builds build-common, precompiler,
#           and other dependencies in the reactor.
build-distro:
	$(MVN) clean install -pl build-tools/precompiler,oap-libs-for-graalvm -am -DskipTests $(HOST_MVN_ARGS)
	$(MVN) install -f oap-libs-for-graalvm -DskipTests $(HOST_MVN_ARGS)
	$(MVN) clean -pl oap-graalvm-server,oap-graalvm-native $(HOST_MVN_ARGS)
	$(MVN) package -pl oap-graalvm-server,oap-graalvm-native -am -DskipTests $(HOST_MVN_ARGS)

# Show the distribution directory
dist: build-distro
	@echo "JVM distribution created at:"
	@echo "  oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/"
	@echo "  oap-graalvm-server/target/oap-graalvm-jvm-distro.tar.gz"

# Show the native distribution directory
native-dist: native-image
	@echo "Native distribution created at:"
	@ls -d oap-graalvm-native/target/oap-graalvm-native-*-native-dist/oap-native/ 2>/dev/null
	@ls oap-graalvm-native/target/oap-graalvm-native-*-native-dist.tar.gz 2>/dev/null

# Full build: skywalking first, then distro
build: init-skywalking build-distro

clean:
	$(MVN) clean $(HOST_MVN_ARGS)
	cd skywalking && ../mvnw clean $(if $(strip $(M2_REPO)),-Dmaven.repo.local="$(abspath $(M2_REPO))") $(MVN_ARGS)

# Start BanyanDB for local development
docker-up:
	docker compose -f docker/docker-compose.yml up -d banyandb
	@echo "Waiting for BanyanDB to be ready..."
	@until docker compose -f docker/docker-compose.yml exec banyandb sh -c 'nc -nz 127.0.0.1 17912' 2>/dev/null; do sleep 1; done
	@echo "BanyanDB is ready on localhost:17912"

# Stop BanyanDB
docker-down:
	docker compose -f docker/docker-compose.yml down

# Stop a previously running OAP server
shutdown:
	@oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/bin/oapServiceStop.sh 2>/dev/null || true

# Compile the rules, RULES_OVERLAY merged in, and run the tests that check them, without building the native image:
# the fast gate for a rules overlay. The same install order as build-distro, so the *-for-graalvm libs are built
# against this build's rule registry.
verify-rules:
	$(MVN) clean install -pl build-tools/precompiler,oap-libs-for-graalvm -am -DskipTests $(HOST_MVN_ARGS)
	$(MVN) install -f oap-libs-for-graalvm -DskipTests $(HOST_MVN_ARGS)
	$(MVN) test -pl build-tools/precompiler,oap-graalvm-server -Dtest='$(VERIFY_RULES_PRECOMPILER_TESTS),$(VERIFY_RULES_SERVER_TESTS)' -Dsurefire.failIfNoSpecifiedTests=false $(HOST_MVN_ARGS)

# Build native image (requires GraalVM JDK)
native-image: compile
	$(MVN) package -pl oap-graalvm-native -Pnative -DskipTests $(HOST_MVN_ARGS) $(GC_MVN_ARGS) $(NATIVE_MVN_ARGS)
	@$(if $(PGO_PROFILES),test/profile/registry.sh names $(PGO_PROFILES),echo none) > $(BUILT_PROFILE)
	@echo "$(if $(LARGE_HEAP),-large-heap)" > $(BUILT_SUFFIX)
	@echo "native profile: $$(cat $(BUILT_PROFILE))"

# The image that records a profile: slower, and it writes default.iprof when it stops (or where
# -XX:ProfilesDumpFile names). Never the image to ship.
native-image-instrumented: compile
	@mkdir -p $(dir $(INSTRUMENTED_FROM)) && \
		commit=$$(git rev-parse HEAD)$$([ -z "$$(git status --porcelain)" ] || echo -dirty) && submodule=$$(git -C skywalking rev-parse HEAD) && \
		printf 'commit=%s\nsubmodule=%s\ngraalvm=%s\n' "$$commit" "$$submodule" "$(GRAAL_HOME_VERSION)" > $(INSTRUMENTED_FROM).new
	$(MVN) package -pl oap-graalvm-native -Pnative,pgo-instrument -DskipTests $(HOST_MVN_ARGS) $(GC_MVN_ARGS)
	@mv $(INSTRUMENTED_FROM).new $(INSTRUMENTED_FROM)
	@echo instrumented > $(BUILT_PROFILE)

docker-native-instrumented:
	@[ -f $(INSTRUMENTED_FROM) ] || \
		{ echo "the last native image is not an instrumented one: make native-image-instrumented first" >&2; exit 1; }
	dist=$$(ls oap-graalvm-native/target/oap-graalvm-native-*-native-dist.tar.gz) && docker build -f docker/Dockerfile.native \
		--build-arg DIST=$$dist \
		$$(sed 's/^/--label $(PROFILE_LABEL)./' $(INSTRUMENTED_FROM)) \
		-t $(DOCKER_IMAGE):instrumented .

# Fetch the published profile and print the timestamp and digest it is
fetch-profile:
	test/profile/registry.sh pull $(dir $(FETCHED_PROFILE)) '$(PROFILE_TAG)'
	@echo "build with it: make native-image PGO_PROFILE=$(FETCHED_PROFILE)"

# Record a profile with the instrumented image, a run for each scenario and storage. The result is
# test/profile/target/profile/oap.iprof with its coverage report. test/profile/record.sh names the variables that
# change the run.
RECORD := M2_REPO="$(if $(strip $(M2_REPO)),$(abspath $(M2_REPO)))" GRAAL_HOME="$(GRAAL_HOME)" \
	PROFILE_MVN_ARGS="$(BASE_MVN_ARGS)" test/profile/record.sh
record-profile:
	OAP_IMAGE="$${OAP_IMAGE:-$(DOCKER_IMAGE):instrumented}" $(RECORD)

# Run the same traffic against an image, by default the one docker-native made, to see that it answers
check-native-image:
	OAP_IMAGE="$${OAP_IMAGE:-$(BUILT_IMAGE)}" $(RECORD) check

# What the profiles in PGO_PROFILE, or else the last recording, cover of the last build (or the jars in the directory
# LIBS) and of EXTENSION_JARS, and of the calls in the profile OTHER_LOAD, of a load that was not recorded
profile-coverage:
	test/profile/coverage.py --gate $(if $(OTHER_LOAD),--other-load $(abspath $(OTHER_LOAD))) $(if $(LIBS),--libs $(abspath $(LIBS))) $(addprefix --gaps ,$(abspath $(subst $(comma), ,$(KNOWN_GAPS)))) \
		$(addprefix --extension-jar ,$(abspath $(subst $(comma), ,$(EXTENSION_JARS)))) \
		$(or $(PGO_PROFILES),test/profile/target/profile/oap.iprof)

# The same profiles over the code they were recorded from: which way each condition went in the methods CODE names, or of
# all that ran often the ones that always went one way, or the ways OTHER_LOAD went that the profiles never saw. CLASSES is
# a regular expression on the classes of these lists, LEAST how often is often, SOURCES the source trees of a project's
# own code
read-profile:
	@test/profile/read_profile.py $(addprefix --code ,$(subst $(comma), ,$(CODE))) $(if $(CLASSES),--in '$(CLASSES)') $(if $(LEAST),--least $(LEAST)) \
		$(if $(OTHER_LOAD),--other-load $(abspath $(OTHER_LOAD))) \
		$(if $(LIBS),--libs $(abspath $(LIBS))) $(addprefix --source ,$(abspath $(subst $(comma), ,$(SOURCES)))) \
		$(addprefix --extension-jar ,$(abspath $(subst $(comma), ,$(EXTENSION_JARS)))) \
		$(or $(PGO_PROFILES),test/profile/target/profile/oap.iprof)

# The tests of the tools that judge, read and check a profile: seconds, no Docker and no build
test-profile:
	python3 -B -m unittest discover -s test/profile/tools-test

# Build Linux native image from macOS using Docker.
# Java compilation is platform-independent (already done on host via `compile`).
# Only the native-image step needs Linux — runs inside a GraalVM container
# with the host .m2 cache and project dir mounted.
native-image-macos: compile
	docker run --rm --entrypoint bash \
		-v $(M2_MOUNT) \
		-v $(CURDIR):/workspace \
		-w /workspace \
		$(GRAALVM_IMAGE) \
		./mvnw package -pl oap-graalvm-native -Pnative -DskipTests $(CONTAINER_MVN_ARGS)
	@echo none > $(BUILT_PROFILE)

# Run tracing agent to capture supplementary native-image metadata
# Merges with pre-generated reflect-config.json from the precompiler
trace-agent: build-distro docker-up
	SW_STORAGE_BANYANDB_TARGETS=localhost:17912 \
	SW_CLUSTER=standalone \
	SW_CONFIGURATION=none \
	JAVA_OPTS="-Xms256M -Xmx4096M -agentlib:native-image-agent=config-merge-dir=oap-graalvm-native/src/main/resources/META-INF/native-image/org.apache.skywalking/oap-graalvm-native" \
	  oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/bin/oapService.sh

# Build Docker image with native binary (requires prior: make native-image)
docker-native:
	dist=$$(ls oap-graalvm-native/target/oap-graalvm-native-*-native-dist.tar.gz) && docker build -f docker/Dockerfile.native \
		--build-arg DIST=$$dist \
		--label $(PROFILE_LABEL)="$$(cat $(BUILT_PROFILE) 2>/dev/null || echo none)" \
		-t $(BUILT_IMAGE) .

# Build distro and boot OAP with BanyanDB
boot: build-distro docker-up
	SW_STORAGE_BANYANDB_TARGETS=localhost:17912 \
	SW_CLUSTER=standalone \
	SW_CONFIGURATION=none \
	  oap-graalvm-server/target/oap-graalvm-jvm-distro/oap-graalvm-jvm-distro/bin/oapService.sh
