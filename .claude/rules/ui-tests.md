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
  and the `io.confluent.intellijplugin.e2e.harness.*` tests are safe.
- **Every test reaches CI.** The "E2E Smoke Tests" job runs every test under `testUi/` except the harness
  package, on every PR that changes anything outside `.github/` and `.deployed-versions/`. There are no tags to
  opt out, and each test boots its own IDE (about a minute), so add a test only for a flow worth that cost.
- **One file per feature:** `testUi/io/confluent/intellijplugin/e2e/<Feature>Test.kt`. Locators live in a
  page object under `e2e/objects/`, never inline in the test.
- **Wrap the body in `ConfluentIde.run(testInfo) { ... }`.** It checks the plugin loaded from the zip, saves
  the artifacts, and fails the test on plugin errors. Don't launch Starter directly.
- **Pass a scaled timeout to every wait:** `shouldBe("message", present, E2eConfig.timeout(30.seconds))`, and
  the same for `waitNotNull`/`waitFor`. The defaults (15 s, 5 s) aren't doubled for CI.
- **Assert the negative first.** Check `notPresent` before the action, so the test proves the action caused
  the change rather than finding a state that was already there.
- **Set IDE options with `applyVMOptionsPatch` in `ConfluentIde`.** `systemProperty(...)` in
  `build.gradle.kts` reaches only the test JVM, not the IDE under test.
- **Prove each new test can fail.** Break the product, not the test, on a throwaway branch you never push
  (no-op the handler, or change the `KafkaBundle.properties` string). Run it, and check it fails on the
  expected `shouldBe` message. A compile or locator error doesn't count.
