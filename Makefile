### BEGIN MK-INCLUDE UPDATE ###
### This section is managed by service-bot and should not be edited here.
### You can make changes upstream in https://github.com/confluentinc/cc-service-bot

CURL ?= curl
FIND ?= find
TAR ?= tar

# Mount netrc so curl can work from inside a container
DOCKER_NETRC_MOUNT ?= 1

GITHUB_API = api.github.com
GITHUB_MK_INCLUDE_OWNER := confluentinc
GITHUB_MK_INCLUDE_REPO := cc-mk-include
GITHUB_API_CC_MK_INCLUDE := https://$(GITHUB_API)/repos/$(GITHUB_MK_INCLUDE_OWNER)/$(GITHUB_MK_INCLUDE_REPO)
GITHUB_API_CC_MK_INCLUDE_TARBALL := $(GITHUB_API_CC_MK_INCLUDE)/tarball
GITHUB_API_CC_MK_INCLUDE_VERSION ?= $(GITHUB_API_CC_MK_INCLUDE_TARBALL)/$(MK_INCLUDE_VERSION)

MK_INCLUDE_DIR := mk-include
MK_INCLUDE_LOCKFILE := .mk-include-lockfile
MK_INCLUDE_TIMESTAMP_FILE := .mk-include-timestamp
# For optimum performance, you should override MK_INCLUDE_TIMEOUT_MINS above the managed section headers to be
# a little longer than the worst case cold build time for this repo.
MK_INCLUDE_TIMEOUT_MINS ?= 240
# If this latest validated release is breaking you, please file a ticket with DevProd describing the issue, and
# if necessary you can temporarily override MK_INCLUDE_VERSION above the managed section headers until the bad
# release is yanked.
MK_INCLUDE_VERSION ?= v0.1616.0

# Make sure we always have a copy of the latest cc-mk-include release less than $(MK_INCLUDE_TIMEOUT_MINS) old:
# Note: The simply-expanded make variable makes sure this is run once per make invocation.
UPDATE_MK_INCLUDE := $(shell \
	func_fatal() { echo "$$*" >&2; echo output here triggers error below; exit 1; } ; \
	test -z "`git ls-files $(MK_INCLUDE_DIR)`" || { \
		func_fatal 'fatal: checked in $(MK_INCLUDE_DIR)/ directory is preventing make from fetching recent cc-mk-include releases for CI'; \
	} ; \
	trap "rm -f $(MK_INCLUDE_LOCKFILE); exit" 0 2 3 15; \
	waitlock=0; while ! ( set -o noclobber; echo > $(MK_INCLUDE_LOCKFILE) ); do \
	   sleep $$waitlock; waitlock=`expr $$waitlock + 1`; \
	   test 14 -lt $$waitlock && { \
	      echo 'stealing stale lock after 105s' >&2; \
	      break; \
	   } \
	done; \
	test -s $(MK_INCLUDE_TIMESTAMP_FILE) || rm -f $(MK_INCLUDE_TIMESTAMP_FILE); \
	{ test -d $(MK_INCLUDE_DIR) && test -d /proc && test -z "$(cat /proc/1/sched 2>&1 |head -n 1 |grep init)"; } || \
	test -z "`$(FIND) $(MK_INCLUDE_TIMESTAMP_FILE) -mmin +$(MK_INCLUDE_TIMEOUT_MINS) 2>&1`" || { \
	   GHAUTH=$$(grep -sq 'machine $(GITHUB_API)' ~/.netrc && echo netrc || \
	     ( command -v gh > /dev/null && gh auth status -h github.com > /dev/null && echo gh )); \
	   test -n "$$GHAUTH" || \
	     func_fatal 'error: no GitHub token available via "~/.netrc" or "gh auth status".\nFollow https://confluentinc.atlassian.net/l/cp/0WXXRLDh to setup GitHub authentication.\n'; \
	   echo "downloading $(GITHUB_MK_INCLUDE_OWNER)/$(GITHUB_MK_INCLUDE_REPO) $(MK_INCLUDE_VERSION) using $$GHAUTH" >&2; \
	   if [ "netrc" = "$$GHAUTH" ]; then \
	     $(CURL) --fail --silent --netrc --location "$(GITHUB_API_CC_MK_INCLUDE_VERSION)" --output $(MK_INCLUDE_TIMESTAMP_FILE)T --write-out '$(GITHUB_API_CC_MK_INCLUDE_VERSION): %{errormsg}\n' >&2; \
	   else \
	     gh release download --clobber --repo=$(GITHUB_MK_INCLUDE_OWNER)/$(GITHUB_MK_INCLUDE_REPO) \
	        --archive=tar.gz --output $(MK_INCLUDE_TIMESTAMP_FILE)T $(MK_INCLUDE_VERSION) >&2; \
	   fi \
	   && TMP_MK_INCLUDE_DIR=$$(mktemp -d -t cc-mk-include.XXXXXXXXXX) \
	   && $(TAR) -C $$TMP_MK_INCLUDE_DIR --strip-components=1 -zxf $(MK_INCLUDE_TIMESTAMP_FILE)T \
	   && rm -rf $$TMP_MK_INCLUDE_DIR/tests \
	   && rm -rf $(MK_INCLUDE_DIR) \
	   && mv $$TMP_MK_INCLUDE_DIR $(MK_INCLUDE_DIR) \
	   && mv -f $(MK_INCLUDE_TIMESTAMP_FILE)T $(MK_INCLUDE_TIMESTAMP_FILE) \
	   && echo 'installed cc-mk-include $(MK_INCLUDE_VERSION) from $(GITHUB_MK_INCLUDE_OWNER)/$(GITHUB_MK_INCLUDE_REPO)' >&2 \
	   || func_fatal unable to install cc-mk-include $(MK_INCLUDE_VERSION) from $(GITHUB_MK_INCLUDE_OWNER)/$(GITHUB_MK_INCLUDE_REPO) \
	   ; \
	} || { \
	   rm -f $(MK_INCLUDE_TIMESTAMP_FILE)T; \
	   if test -f $(MK_INCLUDE_TIMESTAMP_FILE); then \
	      touch $(MK_INCLUDE_TIMESTAMP_FILE); \
	      func_fatal 'unable to access $(GITHUB_MK_INCLUDE_REPO) fetch API to check for latest release; next try in $(MK_INCLUDE_TIMEOUT_MINS) minutes'; \
	   else \
	      func_fatal 'unable to access $(GITHUB_MK_INCLUDE_REPO) fetch API to bootstrap mk-include subdirectory'; \
	   fi; \
	} \
)
ifneq ($(UPDATE_MK_INCLUDE),)
    $(error mk-include update failed)
endif

# Export the (empty) .mk-include-check-FORCE target to allow users to trigger the mk-include
# download code above via make but without having to run any of the other targets, e.g. build.
.PHONY: .mk-include-check-FORCE
.mk-include-check-FORCE:
	@echo -n ""
### END MK-INCLUDE UPDATE ###
### BEGIN HEADERS ###
# This block is managed by ServiceBot plugin - Make. The content in this block is created using a common
# template and configurations in service.yml.
# Modifications in this block will be overwritten by generated content in the nightly run.
# For more information, please refer to the page:
# https://confluentinc.atlassian.net/wiki/spaces/Foundations/pages/2871328913/Add+Make
SERVICE_NAME := intellij
SERVICE_DEPLOY_NAME := intellij

### END HEADERS ###
### BEGIN INCLUDES ###
# This block is managed by ServiceBot plugin - Make. The content in this block is created using a common
# template and configurations in service.yml.
# Modifications in this block will be overwritten by generated content in the nightly run. To include
# additional mk files, please add them before or after this generated block.
# For more information, please refer to the page:
# https://confluentinc.atlassian.net/wiki/spaces/Foundations/pages/2871328913/Add+Make
include ./mk-include/cc-begin.mk
include ./mk-include/cc-semver.mk
include ./mk-include/cc-semaphore.mk
include ./mk-include/cc-testbreak.mk
include ./mk-include/cc-vault.mk
include ./mk-include/cc-sonarqube.mk
include ./mk-include/cc-end.mk
### END INCLUDES ###

include ./mk-files/ci-build-cache.mk
include ./mk-files/e2e.mk

# SDKMAN initialization
SDKMAN_INIT = source "$(HOME)/.sdkman/bin/sdkman-init.sh"
# Gradle command using wrapper (consistent with build.gradle.kts)
GRADLE = $(SDKMAN_INIT) && ./gradlew

# PR builds skip the settings search index (it launches a headless IDE); main and releases still build it
ifeq ($(SEMAPHORE_GIT_REF_TYPE),pull-request)
PR_GRADLE_ARGS := -PskipSearchableOptions=true
endif

.PHONY: setup-sdk
setup-sdk:
	# Install SDKMAN! (https://sdkman.io/install/#ci-mode) if restored in cache already
	@if [ ! -d "$(HOME)/.sdkman" ]; then \
		curl -s "https://get.sdkman.io?ci=true&rcupdate=false" | bash; \
	fi
	# Install dependencies as defined in .sdkmanrc
	$(SDKMAN_INIT) && sdk install java $$(grep "java=" .sdkmanrc | cut -d'=' -f2);

.PHONY: build
build: setup-sdk
	$(GRADLE) build testUi --tests "$(E2E_HARNESS_PACKAGE).*" -Dorg.gradle.console=plain $(PR_GRADLE_ARGS)

# prepare the IntelliJ plugin sandbox with all dependencies (without running tests), which is
# required for the `collect-notices-binary` target to gather all NOTICE files from dependency JARs
.PHONY: prepare-sandbox
prepare-sandbox: setup-sdk
	$(GRADLE) prepareSandbox -Dorg.gradle.console=plain

.PHONY: build-plugin
build-plugin: setup-sdk
	$(GRADLE) buildPlugin -Dorg.gradle.console=plain

.PHONY: test
test: setup-sdk
	$(GRADLE) test -Dorg.gradle.console=plain

# UI smoke tests: in a Linux container locally, directly on the CI agent. with-display.sh starts a shared Xvfb when
# E2E_VIDEO needs one to record; otherwise IDE Starter starts its own per IDE.
# Pass Gradle arguments with TEST_UI_ARGS, e.g. make test-ui TEST_UI_ARGS='--tests "*SmokeTest"'
.PHONY: test-ui
ifeq ($(CI),true)
# CI compiles in a Gradle run of its own, with no daemons, so the compiler's memory is freed before the IDE
# starts (the 8 GB agent ran out of memory otherwise)
TEST_UI_GRADLE_FLAGS = --no-daemon -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.console=plain $(PR_GRADLE_ARGS)
# the secrets prologue exports these for the tests; the searchable-options IDE that buildPlugin starts doesn't need them
E2E_SECRET_NAMES := E2E_USERNAME E2E_PASSWORD E2E_KAFKA_API_KEY E2E_KAFKA_API_SECRET E2E_SR_API_KEY E2E_SR_API_SECRET
test-ui: setup-sdk
	(unset $(E2E_SECRET_NAMES); $(GRADLE) $(TEST_UI_GRADLE_FLAGS) buildPlugin testUiClasses)
	$(SDKMAN_INIT) && testUi/docker/with-display.sh ./gradlew $(TEST_UI_GRADLE_FLAGS) testUi -PskipE2eHarnessTests=true $(TEST_UI_ARGS)
else
test-ui:
	testUi/docker/run.sh $(TEST_UI_ARGS)
endif


# To run locally, ensure you're logged into Vault
# Generates the `THIRD_PARTY_NOTICES.txt` using FOSSA and saves it to the root of the project.
.PHONY: generate-third-party-notices
generate-third-party-notices:
	./scripts/generate-third-party-notices.sh

# Collects and appends all NOTICE files from the project's dependency JARs into a NOTICE-binary.txt file.
# Runs gradle prepareSandbox before collecting the notices to ensure the dependency JARs are available.
.PHONY: collect-notices-binary
collect-notices-binary: prepare-sandbox
	./scripts/collect-notices-binary.sh . .

# Creates a PR against the currently checked out branch with a newly generated `THIRD_PARTY_NOTICES.txt` file.
# Runs `generate-third-party-notices` before creating the PR.
.PHONY: update-third-party-notices-pr
update-third-party-notices-pr:
	./scripts/update-third-party-notices-pr.sh
