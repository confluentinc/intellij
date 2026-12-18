---
name: intellij-ui-tests
description: |
  Use when running, debugging, or writing the plugin's UI smoke tests under testUi/ (IDE Starter + Driver,
  `make test-ui`), or when the "E2E Smoke Tests" Semaphore job fails. Triggers on "run the UI tests",
  "UI smoke test failed", "write a UI test under testUi", "IDE got killed in Docker", or a
  Driver/Starter API question. Not for other Semaphore failures (semaphore-triage) or unit tests
  (intellij-unit-tests).
---

# UI tests (testUi)

The tests in `testUi/` launch a real IntelliJ IDEA (free mode, pinned in `testUi/ide.properties`) with the
plugin zip installed, and drive it with JetBrains' Starter + Driver. CONTRIBUTING.md ("UI smoke tests") is the
human setup guide; this skill adds what an agent needs to run, diagnose, and extend them without guessing.

## Never launch the IDE on a desktop

Driver clicks with the real mouse and `takeScreenshot` captures the whole screen, so a desktop run grabs the
user's screen and clicks outside the IDE. `E2eConfig.desktopRunProblem` refuses to start unless `CI` is
`true`/`1`, `E2E_IN_CONTAINER=1`, or it's Linux with no `DISPLAY`.

- Run UI tests only through `testUi/docker/run.sh` or `make test-ui` (a Linux container with its own Xvfb).
- Never set `CI=true` locally: `make test-ui` then skips the container and the guard lets the IDE take the screen.
- Safe on the host, no visible IDE: `./gradlew testUiClasses` (compile check) and the harness's own unit tests,
  `./gradlew testUi --tests "io.confluent.intellijplugin.e2e.harness.*" -PskipSearchableOptions=true` (name only
  that package; the flag skips the headless IDE that `buildPlugin` would start for searchable options).

## Run

```bash
testUi/docker/run.sh --tests "*SmokeTest"     # one class; Gradle args pass straight through
make test-ui                                  # everything (harness unit tests too, locally)
E2E_ENABLE_DISPLAY=1 E2E_ENABLE_RECORDING=1 testUi/docker/run.sh --tests "*SmokeTest"
```

- `run.sh` avoids `make test-ui TEST_UI_ARGS='...'` quoting trouble when the filter has spaces or quotes.
- `E2E_ENABLE_DISPLAY=1`: wait for `E2E display: open vnc://localhost:5900 (password: e2e)` (printed after
  `buildPlugin`), then `open vnc://localhost:5900` (macOS Screen Sharing, view-only).
- `E2E_ENABLE_RECORDING=1`: `build/reports/e2e/recording.mp4`, the whole run, every run, overwritten by the next.
  Copy it out before rerunning. Recording costs memory: get a passing run without it first if the IDE gets killed.
- Each test boots its own IDE: about a minute warm, much longer on the first run (IDE download into `build/docker/`).
- `run.sh` makes two container runs: `buildPlugin` (which starts an IDE too, for searchable options), then the
  tests. Either can be OOM-killed; the VNC/recording line marks the second one starting.

## Doctor (local run fails or the IDE dies)

Local only. CI runs Gradle on the agent with no Docker; see "Reading the failure" for its diagnostics.

| Check           | How                                                                | Meaning                                                    |
| --------------- | ------------------------------------------------------------------ | ---------------------------------------------------------- |
| Docker running  | `docker info`                                                      | `run.sh` says so if not                                    |
| Free memory     | the `warning: only N MiB free in Docker` line                      | needs ~4 GB; raise Docker's limit or stop other containers |
| OOM kill        | kernel-log command below; exit code 137                            | `Killed process ... (idea)` = the IDE was OOM-killed       |
| Hang, not OOM   | `[e2e] the IDE's error reports and logs did not arrive`            | force-killed after a hung exit; plugin errors may be gone  |
| Port 5900 busy  | `docker run` fails to bind with `E2E_ENABLE_DISPLAY=1`             | Screen Sharing or another VNC server holds 5900            |
| Display helpers | `E2E: Xvfb did not start`, `x11vnc did not start`, `ffmpeg exited` | logs in `build/reports/e2e/display/`                       |
| Reset caches    | `docker volume rm intellij-e2e-gradle`; `./gradlew clean`          | last resort; `clean` deletes `build/docker/` (re-download) |

Ask before stopping containers you didn't start. The kernel log of Docker Desktop's VM needs a privileged root
container from the `intellij-e2e` image (it exists after one `run.sh`), so ask before running it. Entries last
until Docker Desktop restarts; `-T` timestamps tell an old kill from this one:

```bash
docker run --rm --privileged --user root --entrypoint sh intellij-e2e \
  -c 'dmesg -T | grep -iE "out of memory|killed process" | tail'
```

## Triage a failure

**Where the artifacts are.**

- Local: `build/reports/e2e/<TestClass>.<method>/`, with characters other than letters, digits, `.`, `_` and `-`
  turned into `_` (the smoke test's folder is
  `ConfluentToolWindowSmokeTest.should_show_the_Confluent_Cloud_sign-in_panel_after_clicking_the_stripe_icon/`).
  Wiped per run.
- CI ("E2E Smoke Tests" job): the job log has the full failure, suppressed exceptions included. The Artifacts tab
  has `e2e-linux-x64-<ide version>.tgz`, which unpacks to `e2e/<test folder>/`. Take the job copy; the workflow
  copy is overwritten by reruns. `No UI test reports ... skipping artifacts` means the tests never ran. The Tests
  tab report is "IntelliJ <version> E2E (linux x64)"; the harness's own tests are in "Build and Unit Tests".

**Inside a test's folder** (Starter's layout; `logs-` is followed by the class, the method with spaces removed,
and a timestamp):

```
end-state.png                                  # the UI steps passed (a plugin error can still fail the test)
logs-*/
  screenshots/NNN_driverError/full_screen.png  # failed Driver call only: the screen when the wait gave up
  screenshots/NNN_beforeIdeClosed/             # every run: the last screen, the fallback when there's no driverError
  ui-hierarchy/ui.html                         # failure only: the Swing tree Driver searched; grep for locator text
  idea.log                                     # plugin logs at DEBUG
  errors/error-N/stacktrace.txt                # each IDE-reported error; [Plugin: <id>] ends the FIRST line
  monitoring-thread-dumps-ide/                 # non-empty = UI freeze
  heap-dump/  jvm-crash/                       # non-empty = OOM or crash
  xvfb-log.txt                                 # CI: Starter's own display; read it if screenshots are black
```

**Reading the failure.**

- The headline names the `shouldBe` message that timed out. Find that message in the test, follow the locator
  into the page object (`e2e/objects/`), then to the `KafkaBundle.properties` key behind its text, and check
  whether the PR changed any of them. Waits double on CI (`E2eConfig.timeout`).
- A plugin exception is attached as a suppressed `PluginFailure: the IDE reported an error from plugin code`
  under the headline. Scroll past the first stack trace. If present, it's almost always the cause.
- `[e2e] IDE error, not failing the test:` lines are errors the harness judged not to be the plugin's. Skim them
  anyway: another plugin's error can still explain a UI that never appeared.
- On CI, the epilogue's `make ci-e2e-diagnostics` prints `free -m` and OOM lines from `dmesg`.

**Harmless noise** (in every passing run, local and CI):

- `SEVERE ... Cannot find service ...MigrationToSingleProductResourceProvider` (and its `errors/error-1/`)
- Balloon "Cannot update plugin: Unable to identify where Confluent was installed from" (zip install)
- The "air"/Junie promo in the editor area; WARNs about Vulkan, `jb.station.dev.sock`, color schemes, shared indexes

**Real:** any stack with `[Plugin: com.intellij.bigdatatools.kafka]` or an `at io.confluent.intellijplugin.`
frame (`PluginExceptionFilter`), `[e2e] IDE error reported after the test ended`, `[e2e] failed to copy`.

## Writing a test

New tests go in `testUi/io/confluent/intellijplugin/e2e/<Feature>Test.kt`, locators in a page object under
`e2e/objects/`. Compile with `./gradlew testUiClasses` before the Docker round trip.

**API version.** The test JVM gets Starter/Driver **261.x** (they follow the compile platform, 2026.1), while
the IDE under test is 2026.3.1. JetBrains' docs show 262+ APIs that don't exist here (e.g. `IdeInfo.IdeaUltimate`;
use `IdeProductProvider.IU`). Check a call against the jar instead of the docs:

```bash
J=$(find ~/.gradle/caches/modules-2 -name 'driver-sdk-261*.jar' ! -name '*sources*' | head -1)
unzip -l "$J" | grep -i dialog            # find the class
javap -cp "$J" com.intellij.driver.sdk.ui.components.elements.DialogKt
```

The IDE-side classes these calls reach (`@Remote` targets) are in the IDE under
`build/docker/out/ide-tests/cache/builds/IU-<build>/`. They're Java 25 bytecode, so `javap` needs JDK 25+
(otherwise use `strings`).

**Two JVMs.** `systemProperty(...)` in `build.gradle.kts` reaches only the test JVM. The IDE under test gets VM
options from `applyVMOptionsPatch` in `ConfluentIde`, so without one it uses the plugin's defaults (prod CCloud
hosts, callback port 26638).

**Confirmed at runtime against 2026.3.1:**

- Wrap the test in `ConfluentIde.run(testInfo) { ... }`. It launches the IDE, checks the plugin loaded from the
  zip in free mode, saves logs and `end-state.png`, and fails on plugin errors. Don't launch Starter directly.
- Always pass the timeout: `component.shouldBe("message", present, E2eConfig.timeout(30.seconds))`. The default is
  15 s and isn't scaled for CI. Assert the negative before the action (`notPresent`) so the test proves the
  action caused the change.
- Stripe buttons go by display name: `ideFrame { leftToolWindowToolbar.stripeButton("Confluent") }`.
- Scope a locator to the tool window when the text also appears elsewhere:
  `componentWithChild(byType("com.intellij.toolWindow.InternalDecoratorImpl"), byVisibleText(...))`, then
  `.x { ... }` inside it.
- To catch a URL the plugin opens with `BrowserUtil.browse`: `val browser = replaceIdeBrowser()` before the
  click, then poll `browser.getLatestUrl()`. No real browser opens. Query values arrive URL-encoded.
- `takeScreenshot(name)` writes `screenshots/NNN_<name>/full_screen.png` and returns its path.

**Unverified at runtime** (checked against the 261 jar only): `waitNotNull(message, timeout = ...) { ... }` and
`waitFor` from `com.intellij.driver.sdk` for non-UI values (default timeout is an unscaled 5 s, so pass
`E2eConfig.timeout(...)`); `driver.ui.dialog(title = ...)` for a modal dialog (search from `driver.ui`, not the
frame); `DialogUiComponent.cancelButton`.

**Prove the test can fail.** Break the product, not the test, on a throwaway branch you never push: no-op the
click handler or change the string in `KafkaBundle.properties`. Run, and check it fails on the expected message.
For a `shouldBe` failure expect a `driverError` screenshot; for a plain assertion, read `beforeIdeClosed`. A
compile or locator error doesn't count. Delete the branch afterwards.

## Common mistakes

| Mistake                                            | Fix                                                          |
| -------------------------------------------------- | ------------------------------------------------------------ |
| `./gradlew testUi` on the host (or with `CI=true`) | `testUi/docker/run.sh` or `make test-ui`                     |
| Copying an API from JetBrains' docs                | check the 261 jar with `javap`                               |
| `shouldBe` or `waitNotNull` without a timeout      | `E2eConfig.timeout(...)`                                     |
| Treating the Migration `SEVERE` as the cause       | it's in every run; look for `PluginFailure`                  |
| Guessing the dialog title from the button text     | read `getDisplayName()` of the configurable the action opens |
| Expecting `driverError` for every failure          | UI step failed: `driverError`; plugin error only: `end-state.png`; else `beforeIdeClosed` |
| Setting an IDE option with `systemProperty`        | that's the test JVM; use `applyVMOptionsPatch`               |
