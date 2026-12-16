---
name: regression-checks
description:
  Checks that catch the bug classes that escaped into v261.0 (platform/binary compatibility, dependency
  bumps, EDT freezes, missed sibling callers, parser round-trips, retry/cancellation races, validation gaps).
  Use before calling a fix or feature done, before opening or porting a PR, and always when a change touches
  plugin.xml, build.gradle.kts dependencies, platform APIs, an enum/`when`, a parser, a retry loop, or a
  release branch. Triggers on "is this ready", "open a PR", "port to main", "bump dependency", "self-check".
allowed-tools:
  - Bash
  - Read
  - Grep
  - Glob
---

# Regression checks

Every rule below comes from a bug that shipped to a release branch or was caught late in review in the
v261.0 cycle. The PR numbers are the evidence; read them when a rule seems arbitrary.

Run the sections that match the diff (`git diff --name-only <base>...HEAD`). Report each check as
**done**, **not applicable** or **not done: why**. Never imply coverage you did not run.

## 1. Platform and binary compatibility (plugin.xml, platform APIs, Kotlin defaults)

Four 2026.3 breakages were found only after the release branch was cut: #690, #715, #716 and #718
(scaffold). Each one compiled cleanly against 261 and looked fine in review. Our jar contains platform
code that our source doesn't show: inlined function bodies, `$default` calls, and platform types in our own
signatures.

- **Run Plugin Verifier on the built zip against the newest IDE as well as the oldest supported one.** That
  means the newest EAP or release as well as `since-build`. `./gradlew verifyPlugin` with `ides {}` is broken
  on gradle plugin 2.9.0, so use the verifier CLI on `build/distributions/*.zip` and mute
  `ForbiddenPluginIdPrefix` and `TemplateWordInPluginId`. Treat new `NoSuchMethod`/`NoSuchClass`/missing-module
  results as blockers. **A verifier problem on a supported build is a bug unless you can name why it's a
  false positive.** Every 263 finding reproduced. The only false positive (Spring `SpringLibraryUtil`) was
  because the local install lacked the Spring plugin.
- **Kotlin `inline` platform APIs and builders compile their bodies into our class.** `OpenProjectTask { }`
  inlined a 25-arg constructor and `setRunConfigurators(boolean)`, and both changed in 263 (#718). Prefer
  non-inline public helpers.
- **A new `<module>` or `<depends>` in plugin.xml:** confirm the module exists in *every* supported build.
  `intellij.charts` exists in 261 but moved to a separate plugin in 263 (#675 → #690).
- **Calling a platform Kotlin function without passing all its default arguments** compiles to a synthetic
  `foo$default` with a fixed JVM signature. If the platform adds a parameter, you get `NoSuchMethodError`
  (#715). Picking a shorter argument list in Kotlin isn't enough. In #715 the two-argument overload already
  existed, and Kotlin still emitted `connectionBuilder$default`. Call it through a small Java bridge
  (`SshConnectionBuilders.java`), which binds to the exact overload. Then confirm the emitted call with
  `javap -c -p` on the compiled class: no `$default`.
- **Type against the broadest stable platform interface** (`ObservableMutableProperty<Boolean>`), not
  specialized ones (`BooleanProperty`, removed in 263, #716).
- **Don't fix a removed API by deleting the call.** Find out what the setting did and how the new version
  treats it when unset. Dropping `runConfigurators = true` would have silently stopped Gradle/Maven import
  on 263, because null means off there. Find the replacement that keeps the behavior (#718 used
  `PlatformProjectOpenProcessor.createOptionsToOpenDotIdeaOrCreateNewIfNotExists`, the File > Open path),
  and confirm its bytecode signature exists on both builds.
- **Linkage errors are `Error`s, not `Exception`s.** `catch (e: Exception)` won't catch `NoSuchMethodError`
  or `NoClassDefFoundError`. Do side effects (writing files) *after* risky platform calls where you can.
  Scaffold extracted the zip and then crashed with no dialog.
- **Click-test the whole flow, to the last step.** Map each verifier finding to its call site and derive the
  click path that reaches it. Opening the dialog isn't enough. Scaffold broke only when the project opened,
  after fetching templates, filling in options and picking a folder.
- **One break means search for the same pattern:** other `OpenProjectTask {` uses, other platform calls
  that rely on default args, other `com.intellij.openapi.observable.properties.*` types in signatures. Rerun
  the verifier after the fix; don't stop at the first one.

## 2. Dependency bumps (build.gradle.kts, transitive versions)

A bump changes more than the library you named.

- Diff the runtime classpath before and after:
  `./gradlew dependencies --configuration runtimeClasspath`. List every transitive jar that changed a
  **major** version: Wire 5→6, protobuf, kotlin-stdlib (#663).
- **Never bundle `kotlin-stdlib`.** The IDE provides it. A bundled copy newer than the oldest supported IDE's
  breaks `kotlin.time.Duration` with `NoSuchMethodError` (#663, now excluded in build.gradle.kts). Check the
  zip: `unzip -l build/distributions/*.zip | grep kotlin-stdlib` must be empty.
- For every library that pins an older version of something you just moved (Glue serde was built for
  kafka-clients 3.6 and Wire 5), **do a live round-trip through that path before merge.** In #663 the
  reviewer asked for Glue + Protobuf. It was deferred, and it shipped as #685 (`NoSuchMethodError`). Matrix:
  Avro / Protobuf / JSON Schema × Confluent SR / Glue, produce and consume.
- "Compiles and the API references resolve" is not verification for third-party code. Say what you ran live.

## 3. EDT and threading

- **Promise callbacks run on the thread that attaches them when the promise has already completed.**
  `onSuccess {}` / `thenAccept {}` after a cache hit therefore runs parse or IO work on the EDT (#696). Hop to a
  background dispatcher explicitly, and test the already-completed path.
- **Cap third-party text before it reaches Swing or HTML.** An AWS exception listing every `~/.aws/config`
  profile froze the EDT for about 40s (#697). Bound length *and* escape HTML: free-form paths and URLs were
  interpolated unescaped in #665. If a capped helper is also used as a dedup key (`SmartLogger`), check that
  capping doesn't merge distinct errors.
- `ActionUpdateThread.BGT` `update()` must not read live Swing state (#696 review).
- Async UI updates must check that the result still matches the **current** selection. A slow response for
  A must not render while B is selected (#696 review).

## 4. Shared code: fix every caller and every branch

Two release fixes were partial because a sibling path was missed (#696: two controllers; #699: CCloud
`when` blocks after #646 added `MESSAGEPACK`).

- Before editing a function, `grep` every caller. Put the fix in the shared function when they all route
  through it (#694 fixed `fetchResolvedReferences` once for three callers).
- **New enum value:** grep every `when (x)` on that type in `src/`. Prefer exhaustive `when` without
  `else -> throw` so the compiler finds missing branches. Test it on both the **direct Kafka** and the
  **CCloud REST** paths.
- Fixes to shared lifecycles (connect, reconnect, refresh) must be traced for every connection type. The
  #654 auto-reconnect broke SSH-tunnelled connections because `connectInner` can't run twice.

## 5. Replacing a dependency or rewriting a parser

#690 → #692 → #712 was a three-PR chain because the CSV reader replacement dropped old behavior.

- Before deleting the old path, **list its behaviors and the formats the UI promises** (grep
  `KafkaBundle.properties` for the dialog text). Write a fixture test for each one: header / no header /
  single row / quoted delimiter / empty quoted field / leading blank lines.
- Enforce documented invariants in the type (`init { require(...) }`), not only in one caller (#712).
- Serializer/parser pairs need a round-trip test, `parse(build(x)) == x`, with quotes, spaces, backslashes
  and empty input (#698).
- Fixtures go in `test/resources/`, not inline strings (see CLAUDE.md).

## 6. Retry, timeout and cancellation

These were the most-reviewed PRs of the cycle (#650–#662, #672, #677). Reviewers repeatedly found:

- **Stop/restart races.** An old job's `finally` stopping a newer run. Give each run its own token and clear
  it with compare-and-set (#662).
- **`withContext(NonCancellable)` and non-suspending calls don't check cancellation.** Check
  `ensureActive()` before side effects that must not happen after Stop (#677). A cancelled `withContext`
  whose block throws rethrows *that* exception, not `CancellationException`, so failure counters and
  telemetry still run unless you `ensureActive()` first (#658).
- **Keep caps consistent.** Apply the ceiling *after* jitter (#654). Never retry before the server's
  `Retry-After` (#660 vs #658: reconcile them, don't diverge).
- **Reject non-finite numeric input** (NaN or Infinity from JWT claims or multipliers) at construction (#657,
  #672).
- **Blocking IO ignores coroutine cancellation.** Give `Socket.connect` an explicit, bounded connect
  timeout (#651). `checkCanceled()` only takes effect when it runs, so it can't interrupt a connect that is
  already blocking. Use it *between* attempts, as well as the timeout, never instead of it.
- A cancelled dependent promise doesn't cancel its source (`AsyncPromise.onError()`, #652).
- Tests must not depend on wall-clock timing. Use injectable clocks and backoff, or they flake on CI and
  slow the suite (#650, #659, #672).

## 7. Forms and validation

- Every mode of a mode-switching form needs an empty-input validation test. `getValidationInfo()` must
  delegate to each sub-controller (#695: a blank schema-file path reached `FileNotFoundException`).
- Background reconnects (`calledByUser = false`) must not open modal dialogs (#665 review).
- Security approvals need a way to revoke them, a non-roaming store, and thread-safe state (#665 review).
- Windows paths: normalize both sides before comparing (`C:/x` vs `C:\x`, #665 review).

## 8. Release-branch and PR process

- **Base branch:** release fixes go to `v261.0.x` (or the current `vNNN.x.x`) first, then get ported to
  `main` after they merge. Confirm the base before `gh pr create`.
- **Before cherry-picking a port,** check whether the fix depends on another unported fix, and stack on its
  port if so (#711 on #691).
- **New `plugin.xml` actions, templates and extensions:** on a release branch, confirm each one is meant to
  be visible in this release. Incomplete project templates leaked into 261.0.0.
- **CHANGELOG:** only new user-facing behavior, or fixes to issues that already shipped. Skip fixes to
  changes made in the same release (#692/#712 fix #690, which never shipped). Wording must not promise more
  than the code does: "Cancel stops waiting", not "Cancel aborts" (#652). Don't restate old changes as new
  (#663).
- **Reviewer asks for a live test:** do it before merge, or record explicitly that it's untested in the PR.
  Don't leave it silently deferred (#663 → #685).
- **CI triage:** check the actual pipeline before reporting a failure. These are known noise: the Sonar
  new-code coverage gate, a superseded post-merge build that Semaphore cancels, and intermediate
  stacked-branch pipelines.
- **Test steps:** quote exact UI labels from `KafkaBundle.properties`; don't paraphrase them.
- **When a check was blocked** by a hook, missing credentials or no cluster: report it as *untested*.
  Don't route around the block, and don't imply that it passed.

## Output

End with a short table:

| Area | Status | Evidence |
|------|--------|----------|
| Plugin Verifier (oldest + newest IDE) | done / n.a. / not done: why | command + result |
| ... | | |

Mark anything not run live as untested.
