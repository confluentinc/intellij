---
name: regression-checks
description:
  Self-checks for the bug classes that most often escape review in this plugin: platform/binary
  compatibility, dependency bumps, EDT freezes, missed sibling callers, parser round-trips,
  retry/cancellation races and validation gaps. Use before calling a fix or feature done, before opening or
  porting a PR, and whenever a change touches plugin.xml, build.gradle.kts dependencies, platform APIs, an
  enum/`when`, a parser, a retry loop or a release branch. Triggers on "is this ready", "open a PR",
  "port to main", "bump dependency", "self-check".
allowed-tools:
  - Bash
  - Read
  - Grep
  - Glob
---

# Regression checks

Run the sections that match the diff (`git diff --name-only <base>...HEAD`). Report each check as
**done**, **n/a** or **not done: why**. Never imply coverage you did not run.

## 1. Platform and binary compatibility

Our jar contains platform code our source doesn't show (inlined bodies, `$default` calls, platform types in
our signatures), so a change can compile against `since-build` and still break on a newer IDE.

- **Run Plugin Verifier on `build/distributions/*.zip` against both `since-build` and the newest
  EAP/release.** If `./gradlew verifyPlugin` with `ides {}` doesn't work, use the verifier CLI and mute
  `ForbiddenPluginIdPrefix` and `TemplateWordInPluginId`. Any `NoSuchMethod`/`NoSuchClass`/missing-module
  result on a supported build is a blocker unless you can name why it's a false positive (e.g. the local
  IDE lacks an optional plugin).
- **Avoid Kotlin `inline` platform APIs and builders** (e.g. `OpenProjectTask { }`); their bodies compile
  into our class. Prefer non-inline public helpers.
- **Calling a platform Kotlin function without every default argument** emits `foo$default` with a fixed
  JVM signature, even if a matching shorter overload exists. Call through a small Java bridge, then confirm
  with `javap -c -p` that no `$default` call remains.
- **New `<module>`/`<depends>` in plugin.xml:** confirm it exists in every supported build.
- **Type against broad stable interfaces** (`ObservableMutableProperty<Boolean>`), not specialized ones
  (`BooleanProperty`).
- **Don't fix a removed API by deleting the call.** Learn what the setting did and what the new default is,
  find the replacement that preserves behavior, and confirm its signature exists on both builds.
- **Linkage errors are `Error`s:** `catch (e: Exception)` misses `NoSuchMethodError`. Do side effects (file
  writes) after risky platform calls.
- **Click-test the full flow to its last step**, following each verifier finding to its call site.
- **One break means search for the pattern** across the codebase, fix all, and rerun the verifier.

## 2. Dependency bumps

- Diff `./gradlew dependencies --configuration runtimeClasspath` before and after; list every transitive
  **major** version change.
- **Never bundle `kotlin-stdlib`:** `unzip -l build/distributions/*.zip | grep kotlin-stdlib` must be empty.
- For any library built against an older version of something you moved (e.g. Glue serde vs kafka-clients
  or Wire), do a live round-trip through that path before merge. Matrix: Avro / Protobuf / JSON Schema ×
  Confluent SR / Glue, produce and consume.
- "Compiles and resolves" is not verification. Say what you ran live.

## 3. EDT and threading

- Promise callbacks (`onSuccess`, `thenAccept`) attached to an already-completed promise run on the
  attaching thread, so a cache hit can run work on the EDT. Hop dispatchers explicitly and test that path.
- Cap the length of, and HTML-escape, third-party text before it reaches Swing. If the capped string is also
  a dedup key, check capping doesn't merge distinct errors.
- `ActionUpdateThread.BGT` `update()` must not read live Swing state.
- Async UI updates must check the result still matches the current selection.

## 4. Shared code: every caller, every branch

- Grep every caller before editing a function; fix once in the shared function when they all route through
  it.
- **New enum value:** grep every `when` on that type. Prefer exhaustive `when` without `else -> throw`.
  Test both the direct Kafka and CCloud REST paths.
- Changes to shared lifecycles (connect, reconnect, refresh) must be traced for every connection type,
  including SSH-tunnelled ones.

## 5. Replacing a dependency or rewriting a parser

- Before deleting the old path, list its behaviors and the formats the UI promises (grep
  `KafkaBundle.properties`), and add a fixture test for each: header / no header / single row / quoted
  delimiter / empty quoted field / leading blank lines.
- Enforce invariants in the type (`init { require(...) }`), not in one caller.
- Serializer/parser pairs need a round-trip test `parse(build(x)) == x` with quotes, spaces, backslashes
  and empty input.

## 6. Retry, timeout and cancellation

- **Stop/restart races:** give each run its own token, cleared with compare-and-set, so an old run's
  `finally` can't stop a newer one.
- `withContext(NonCancellable)` and non-suspending code don't check cancellation; call `ensureActive()`
  before side effects. A cancelled `withContext` whose block throws rethrows that exception, not
  `CancellationException`, so guard failure counters/telemetry with `ensureActive()` too.
- Apply ceilings after jitter, and never retry before the server's `Retry-After`.
- Reject NaN/Infinity numeric input at construction.
- Blocking IO ignores coroutine cancellation: give `Socket.connect` a bounded timeout, and use
  `checkCanceled()` between attempts as well, not instead.
- Cancelling a dependent promise doesn't cancel its source.
- Tests must not depend on wall-clock timing; inject clocks and backoff.

## 7. Forms and validation

- Every mode of a mode-switching form needs an empty-input validation test; `getValidationInfo()` must
  delegate to each sub-controller.
- Background reconnects (`calledByUser = false`) must not open modal dialogs.
- Security approvals need revocation, a non-roaming store and thread-safe state.
- Normalize Windows paths on both sides before comparing.

## 8. Release branch and PR process

- **Base branch:** release fixes target the current `vNNN.x.x` branch first and are ported to `main` after
  merge. Confirm the base before `gh pr create`.
- **Before cherry-picking a port,** check whether it depends on another unported fix; stack on that port
  if so.
- **New plugin.xml actions, templates or extensions on a release branch:** confirm each is meant to ship.
- **CHANGELOG:** only new user-facing behavior or fixes to already-shipped issues. Don't overstate
  ("Cancel stops waiting", not "Cancel aborts") or restate old changes as new.
- **Reviewer asks for a live test:** run it before merge, or state in the PR that it's untested.
- **CI triage:** check the actual pipeline. Known noise: Sonar new-code coverage gate, superseded
  post-merge builds cancelled by Semaphore, intermediate stacked-branch pipelines.
- **Test steps:** quote exact UI labels from `KafkaBundle.properties`.
- **Blocked checks** (hook, credentials, no cluster): report as untested; don't route around the block.

## Output

End with a short table:

| Area | Status | Evidence |
|------|--------|----------|
| Plugin Verifier (oldest + newest IDE) | done / n/a / not done: why | command + result |
| ... | | |

Mark anything not run live as untested.
