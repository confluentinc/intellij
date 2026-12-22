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
E2E_ENABLE_DISPLAY=1 E2E_VIDEO=on testUi/docker/run.sh --tests "*SmokeTest"
```

- `run.sh` avoids `make test-ui TEST_UI_ARGS='...'` quoting trouble when the filter has spaces or quotes.
- `E2E_ENABLE_DISPLAY=1`: wait for `E2E display: open vnc://localhost:5900 (password: e2e)` (printed after
  `buildPlugin`), then `open vnc://localhost:5900` (macOS Screen Sharing, view-only).
- `E2E_VIDEO=on`: each test's `recording.mp4` in its folder, trimmed to the IDE on screen (PR clips).
  `retain-on-failure` (CI's setting) keeps failed tests' clips only, untrimmed, and CI uploads them unwatched.
- The secret scan can't read video, so it deletes every clip when it finds a leak in another file. Watch a clip
  before sharing it, and don't open the Confluent Cloud connection in Settings, which shows the account's email.
- Recording costs memory: get a passing run without it first if the IDE gets killed.
- The harness hides the `Kafka Notification` group in every run (its sign-in notification shows the account's
  email): no balloon, and no entry in the Notifications tool window or status bar, so a test can't wait on one.
- Each test boots its own IDE: about a minute warm, much longer on the first run (IDE download into `build/docker/`).
- `run.sh` makes two container runs: `buildPlugin` (which starts an IDE too, for searchable options), then the
  tests. Either can be OOM-killed; the VNC line marks the second one starting.

## Doctor (local run fails or the IDE dies)

Local only. CI runs Gradle on the agent with no Docker; see "Reading the failure" for its diagnostics.

| Check           | How                                                                | Meaning                                                                                    |
| --------------- | ------------------------------------------------------------------ | ------------------------------------------------------------------------------------------ |
| Docker running  | `docker info`                                                      | `run.sh` says so if not                                                                    |
| Free memory     | the `warning: only N MiB free in Docker` line                      | needs ~4 GB; raise Docker's limit or stop other containers                                 |
| OOM kill        | kernel-log command below; exit code 137                            | `Killed process ... (idea)` = the IDE was OOM-killed                                       |
| Hang, not OOM   | `[e2e] the IDE's error reports and logs did not arrive`            | force-killed after a hung exit; plugin errors may be gone                                  |
| Port 5900 busy  | `docker run` fails to bind with `E2E_ENABLE_DISPLAY=1`             | Screen Sharing or another VNC server holds 5900                                            |
| Display helpers | `E2E: Xvfb did not start`, `x11vnc did not start`                  | logs in `build/reports/e2e/display/`                                                       |
| No recording    | `[e2e] could not finish the recording`, or no `recording.mp4`      | the test folder's `ffmpeg.log`, kept only when ffmpeg printed something                    |
| Reset caches    | `docker volume rm intellij-e2e-gradle`; `./gradlew clean`          | last resort; `clean` deletes `build/docker/` (re-download)                                 |
| CCloud skipped  | `E2E credentials not set (...)`                                    | no repo-root `.env` (message names the path); CONTRIBUTING.md, "CCloud tests"                                     |
| Chromium        | `Chromium install failed` / `timed out`                            | the login browser (~290 MB) downloads into `build/playwright-browsers/`; check the network |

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
recording.mp4                                  # E2E_VIDEO: the screen, from before the IDE starts; CI keeps failures only
login-failure.png                              # CCloud tests: the login page when sign-in failed, inputs masked
logs-*/
  screenshots/NNN_driverError/full_screen.png  # failed Driver call only: the screen when the wait gave up
  screenshots/NNN_beforeIdeClosed/             # every run: the last screen, the fallback when there's no driverError
  ui-hierarchy/ui.html                         # failure only: the Swing tree Driver searched; grep for locator text
  idea.log                                     # plugin logs at DEBUG
  errors/error-N/stacktrace.txt                # each IDE-reported error; [Plugin: <id>] ends the FIRST line
  monitoring-thread-dumps-ide/                 # non-empty = UI freeze
  heap-dump/  jvm-crash/                       # non-empty = OOM or crash
  xvfb-log.txt                                 # Starter's own display, used when neither E2E_VIDEO nor E2E_ENABLE_DISPLAY
                                               # is set; otherwise e2e/display/xvfb.log. Read it if screenshots are black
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
- The CI artifact leaves out heap dumps (`*.hprof`) and any test's folder holding `SCAN-INCOMPLETE`; the
  epilogue prints `<dir> left out of the artifact` for each. The test was killed before its secret scan
  finished, failed during setup before the IDE started, or the scan couldn't delete a leaked file (its JUnit
  failure says so).
- `a secret value appeared in the test failure, so its text was withheld: <class>`: the failure's message or
  stack trace quoted a loaded secret, so the harness replaced it, locally too. Look for an assertion or
  error message that quotes a typed value.
- The Tests tab shows each failure's message and stack trace but no test output (the JUnit XML leaves it out).
  A test's stderr, including the harness's `[e2e]` lines, is in the job log; its stdout isn't kept anywhere.
- `the CI job has <n>s left, too little to start the IDE for <test>`: the job's time limit
  (`E2E_DEADLINE_EPOCH`, from the E2E prologue) is nearly used up. The job's clock includes the prologue, the
  plugin build, and the IDE download, so a cold run can hit this on its first test; otherwise look at the
  slowest earlier test. Locally the limit applies only when you export `E2E_DEADLINE_EPOCH` before
  `make test-ui`.
- `missing E2E credentials: ...` on CI means `scripts/get-e2e-secrets.sh` exported nothing; its own error line in
  the prologue names the Vault field. `CCloud login failed at step '<name>' (<class>)` names the login-page step
  and Playwright's error class (`TimeoutError`: the page never showed that field); read `login-failure.png`. The error carries no cause, so the page's own message is only in the screenshot.
- `the CCloud sign-in page refused the test user's email or password`: the secret in Vault (or `.env`) is likely
  wrong, or the account may be locked. Later CCloud tests in the same run then fail with `an earlier test's CCloud
  sign-in was refused`, without trying, so they don't add to the lockout count. Fix the secret before rerunning.
  `the sign-in outcome was gone before it could be read` stops later tests the same way; read `login-failure.png`.
- `Kafka REST <step> failed: HTTP <status>` comes from the test JVM's own topic calls, before or after the IDE.
  - 401: the Kafka API key is wrong or belongs to another cluster than `cluster.id` in `ccloud.properties`.
  - 403: the key lacks an ACL (see CONTRIBUTING.md, "CCloud tests"). A 403 deleting a topic fails the test too.
  - 404: `cluster.id` names no cluster on the bootstrap host.
  - `the response body isn't JSON`: something other than Kafka REST answered, such as a proxy.
- `<n> test topics younger than a day remain on <id>`: more than 80 of this suite's topics are left (the tool
  window lists 100), likely from concurrent runs or failed deletes. Delete the stray `e2e-intellij-` topics.
- `topic <name> listed no partition within <time>`: CCloud accepted the create but didn't finish it in time.
  Rerun; the topic is deleted either way. `the record failed with error_code <n>`: the produce request got
  through, but the broker refused the record.
- `topic <name> not listed under <cluster>`: the topic exists, but the tree doesn't show it under the cluster
  named in `ccloud.properties`. `cluster node shown: false` means no node starts with `cluster.name`; otherwise
  check that `cluster.name` and `cluster.id` name the same cluster.
- `[e2e] could not delete topic <name>` (or `could not sweep topic`) doesn't fail the test. The next run's sweep
  deletes the topic once it's a day old.

**Harmless noise** (in every passing run, local and CI, CCloud tests included, on IDE 2026.3.1; re-check this
list whenever `testUi/ide.properties` changes):

- `SEVERE ... Cannot find service ...MigrationToSingleProductResourceProvider` (and its `errors/error-1/`)
- Balloon "Cannot update plugin: Unable to identify where Confluent was installed from" (zip install)
- The "air"/Junie promo in the editor area; WARNs about Vulkan, `jb.station.dev.sock`, color schemes, shared indexes

**Real:** any stack with `[Plugin: com.intellij.bigdatatools.kafka]` or an `at io.confluent.intellijplugin.`
frame (`PluginExceptionFilter`), `[e2e] IDE error reported after the test ended`, `[e2e] failed to copy`.

## Writing a test

The conventions every test must follow (location, page objects, timeouts, `ConfluentIde.run`, proving it can
fail) are in `.claude/rules/ui-tests.md`. It's scoped to the e2e test and page-object files, so it loads when
Claude reads, writes, or edits one, but not before the first Write of a new file: read the rule before creating
a test. This section is the reference behind it. Compile with `./gradlew testUiClasses` before the Docker round
trip.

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

**Two JVMs.** Without an `applyVMOptionsPatch` entry the IDE under test uses the plugin's defaults (prod CCloud
hosts, callback port 26638), whatever the test JVM's system properties say.

**Confirmed at runtime against 2026.3.1:**

- Stripe buttons go by display name: `ideFrame { leftToolWindowToolbar.stripeButton("Confluent") }`.
- Scope a locator to the tool window when the text also appears elsewhere:
  `componentWithChild(byType("com.intellij.toolWindow.InternalDecoratorImpl"), byVisibleText(...))`, then
  `.x { ... }` inside it. For a `ComboBox` next to a label, match the label text, then
  `.comboBox { byType("com.intellij.openapi.ui.ComboBox") }`; `listValues()` returns every item's text.
- To catch a URL the plugin opens with `BrowserUtil.browse`: `val browser = replaceIdeBrowser()` before the
  click, then poll `browser.getLatestUrl()`. No real browser opens. Query values arrive URL-encoded.
  `getLatestUrl()` is static and never reset, so save its value before the click and wait for a different one.
- `takeScreenshot(name)` writes `screenshots/NNN_<name>/full_screen.png` and returns its path.
- `waitNotNull(message, timeout = ...) { ... }` and `waitFor(message, timeout = ...) { ... }` from
  `com.intellij.driver.sdk` wait on non-UI values.

**Unverified at runtime** (checked against the 261 jar only; move an item up to the list above once a run
confirms it): `driver.ui.dialog(title = ...)` for a modal dialog (search from `driver.ui`, not the frame);
`DialogUiComponent.cancelButton`.

**Proving the test can fail** (the rule requires it): for a `shouldBe` failure expect a `driverError`
screenshot; for a plain assertion, read `beforeIdeClosed`. Delete the throwaway branch afterwards.

## Common mistakes

| Mistake                                            | Fix                                                                                       |
| -------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| `./gradlew testUi` on the host (or with `CI=true`) | `testUi/docker/run.sh` or `make test-ui`                                                  |
| Copying an API from JetBrains' docs                | check the 261 jar with `javap`                                                            |
| Treating the Migration `SEVERE` as the cause       | it's in every run; look for `PluginFailure`                                               |
| Guessing the dialog title from the button text     | read `getDisplayName()` of the configurable the action opens                              |
| Expecting `driverError` for every failure          | UI step failed: `driverError`; plugin error only: `end-state.png`; else `beforeIdeClosed` |
