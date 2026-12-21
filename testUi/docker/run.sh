#!/usr/bin/env bash
# Runs the UI tests in a Linux container with a virtual display, so they never touch the developer's screen.
# Docker is the only prerequisite. Extra arguments go to the testUi Gradle run, e.g. --tests "*SmokeTest".
set -euo pipefail

if ! command -v docker >/dev/null 2>&1; then
  echo "make test-ui needs Docker: https://docs.docker.com/get-started/get-docker/" >&2
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "Docker is installed but not running; start Docker Desktop (or the Docker daemon) and retry" >&2
  exit 1
fi

repo="$(cd "$(dirname "$0")" && git rev-parse --show-toplevel)"
# a worktree's .git file points here, so Gradle's git lookups need it too
git_common="$(cd "$repo" && cd "$(git rev-parse --git-common-dir)" && pwd)"
# container-only copies of dirs whose host contents (macOS IDE builds, native binaries) don't run on Linux
cache="$repo/build/docker"
image=intellij-e2e
mkdir -p "$cache/out" "$cache/intellijPlatform" "$cache/project-gradle"
# create the mount points as this user; otherwise dockerd creates them as root on Linux
mkdir -p "$repo/out" "$repo/.intellijPlatform" "$repo/.gradle"
docker build -q --build-arg UID="$(id -u)" --build-arg GID="$(id -g)" -t "$image" "$repo/testUi/docker" >/dev/null

# the IDE under test alone needs ~3 GB
avail_kb="$(docker run --rm "$image" awk '/MemAvailable/ {print $2}' /proc/meminfo || true)"
if [ -z "$avail_kb" ]; then
  echo "warning: could not read Docker's free memory" >&2
elif [ $((avail_kb / 1024)) -lt 4096 ]; then
  echo "warning: only $((avail_kb / 1024)) MiB free in Docker; the IDE may be killed. Raise Docker's memory" \
    "limit or stop other containers." >&2
fi

# $1: Gradle heap; the rest: docker run options, then "--", then Gradle arguments
run() {
  local heap="$1"
  shift
  local opts=()
  while [ "$1" != "--" ]; do opts+=("$1"); shift; done
  shift
  local jvm="-Xmx$heap -XX:MaxMetaspaceSize=768m"
  # TINI_KILL_PROCESS_GROUP lets Ctrl-C reach Gradle, not just the entrypoint
  docker run --rm --init -e TINI_KILL_PROCESS_GROUP=1 ${opts[@]+"${opts[@]}"} \
    -v "$repo:$repo" -v "$git_common:$git_common:ro" \
    -v "$cache/out:$repo/out" -v "$cache/intellijPlatform:$repo/.intellijPlatform" \
    -v "$cache/project-gradle:$repo/.gradle" \
    -v intellij-e2e-gradle:/home/dev/.gradle \
    -w "$repo" "$image" \
    ./gradlew --console=plain --no-daemon -Dorg.gradle.jvmargs="$jvm" \
      -Pkotlin.compiler.execution.strategy=in-process "$@"
}

# display and recording apply to the IDE under test, not to the build's own IDE
test_opts=(-e E2E_ENABLE_RECORDING="${E2E_ENABLE_RECORDING:-}" -e E2E_ENABLE_DISPLAY="${E2E_ENABLE_DISPLAY:-}")
[ "${E2E_ENABLE_DISPLAY:-}" = "1" ] && test_opts+=(-p 127.0.0.1:5900:5900)
# reproduces CI's job deadline locally (see E2eConfig.capAtDeadline); empty means none
test_opts+=(-e E2E_DEADLINE_EPOCH="${E2E_DEADLINE_EPOCH:-}")

# remove old zips so the tests can't pick up one left from an earlier version
rm -f "$repo"/build/distributions/*.zip
# build the zip in its own run: buildSearchableOptions starts an IDE too, and two IDEs don't fit in memory
run 1g -- buildPlugin
zips=("$repo"/build/distributions/*.zip)
if [ "${#zips[@]}" -ne 1 ] || [ ! -f "${zips[0]}" ]; then
  echo "expected one plugin zip in build/distributions, found: ${zips[*]}" >&2
  exit 1
fi
run 768m "${test_opts[@]}" -e E2E_PLUGIN_ZIP="${zips[0]}" -- testUi "$@"
