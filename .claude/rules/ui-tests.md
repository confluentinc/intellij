---
paths:
  - "testUi/io/confluent/intellijplugin/e2e/*Test.kt"
  - "testUi/io/confluent/intellijplugin/e2e/objects/**/*.kt"
---

# UI test conventions (testUi)

These tests launch a real IDE and drive it with JetBrains' Starter + Driver. Run, triage, and API lookups are
in the `/intellij-ui-tests` skill; this file is what every test must follow.

- **Never run them on a developer's desktop.** Locally, use `testUi/docker/run.sh` or `make test-ui`, which
  runs in a container (CI runs `make test-ui` on the agent instead). On the host, only `./gradlew testUiClasses`
  and the `io.confluent.intellijplugin.e2e.harness.*` tests are safe, each with `-PskipSearchableOptions=true`
  (without it, the build starts an IDE to index settings).
- **Every test reaches CI.** The "E2E Smoke Tests" job runs every test under `testUi/` except the harness
  package, on every push (any branch, `main` included) that changes anything outside `.github/` and
  `.deployed-versions/`. There are no tags to
  opt out, and each test boots its own IDE (about a minute), so add a test only for a flow worth that cost.
- **One file per feature:** `testUi/io/confluent/intellijplugin/e2e/<Feature>Test.kt`. Locators live in a
  page object under `e2e/objects/`, never inline in the test.
- **Wrap the body in `ConfluentIde.run(testInfo) { ... }`.** It checks the plugin loaded from the zip, saves
  the artifacts, and fails the test on plugin errors. Don't launch Starter directly.
- **Keep the default `runTimeout` unless the test needs more.** `ConfluentIde.run` gives the IDE 8 minutes
  (doubled on CI). On CI it also cuts the run short so the test, its teardown, and the secret scan end before
  the job's time limit, which every test in the job shares; a longer `runTimeout` takes time from the tests
  after it.
- **Pass a scaled timeout to every wait:** `shouldBe("message", present, E2eConfig.timeout(30.seconds))`, and
  the same for `waitNotNull`/`waitFor`. The defaults (15 s, 5 s) aren't doubled for CI.
- **Assert the negative first.** Check `notPresent` before the action, so the test proves the action caused
  the change rather than finding a state that was already there.
- **Set IDE options with `applyVMOptionsPatch` in `ConfluentIde`.** `systemProperty(...)` in
  `build.gradle.kts` reaches only the test JVM, not the IDE under test.
- **Prove each new test can fail.** Break the product, not the test, on a throwaway branch you never push
  (no-op the handler, or change the `KafkaBundle.properties` string). Run it, and check it fails on the
  expected assertion message (a `shouldBe` or a plain assertion). A compile or locator error doesn't count.

## Shared CCloud org

The CCloud test user, its org, and the org's API rate limits are shared with other Confluent E2E suites.

- **Pin resources by exact name, and assert a single match.** Names and IDs come from `CCloudResources.load()`
  (the checked-in `ccloud.properties`, which a contributor's `.env` can override), never "the first environment"
  or an ID in the test.
- **One sign-in per IDE launch, and no retries.** Don't wrap a sign-in or a CCloud call in a retry loop: the
  plugin's `CCloudRestClient` already retries rate-limited requests, and a run that is still rate-limited fails.
- **Credentials come from `E2eCredentials`**, read before `ConfluentIde.run`, which then scans the test's
  artifacts for every secret it loaded. The username may appear in artifacts; no other secret may. The scan
  doesn't cover the Gradle console (the job log), which echoes each test's stderr, so never print a credential.
  It can't read `recording.mp4` either, so never put a secret on screen.
- **Drive the login page only through `CCloudLogin`, with each page action inside its `step`.** `step` turns a
  Playwright error into one that names the step and holds no value, because Playwright's own messages quote
  what was typed. Never rethrow or log a Playwright exception, and don't turn on Playwright's own tracing or
  video (the browser's, not `E2E_VIDEO`).
- **Clean up what you create.** A test that creates CCloud resources names them with the `e2e-intellij-` prefix
  and a random suffix, and deletes them in a `finally`. For topics, use `TestTopic.withNew` (Kafka REST with the
  E2E Kafka API key), which deletes the topic after its block and sweeps stale ones. Never print a REST response
  body: it can quote the request.
