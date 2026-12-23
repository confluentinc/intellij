## Greetings contributor!

👾Thanks for your intent to contribute to our codebase. We look forward to working with you! 
This project is an open-source IntelliJ plugin for data streaming, managed by Confluent.

There are a few “rules of engagement” we’d like you to know before getting into technical details:

## Building trust with the maintainers of this repo 🤝

Please do not open a PR that does not have an associated issue. Before getting started with anything,  
read our [AI_POLICY.md](./AI_POLICY.md)

If you would like to be assigned an issue, either [create an issue](https://github.com/confluentinc/intellij/issues/new) 
that you’ve run into (check for [pre-existing issues](https://github.com/confluentinc/intellij/issues) first) 
or comment on an issue, asking to be assigned.

It would also help us all understand the context from which you’re coming if you can identify yourself and the capacity
in which you use the extension/plugin. If you’re a first-time contributor, just getting to know the codebase, 
and that’s your main goal, let us know and we may reassign you to a ticket which is a good first issue.

Lastly, we ask that you self-review your PRs. Is there any weirdness, like commented-out blocks, repeated code present?
Is it introducing new libraries that need not be introduced? Is there any preliminary work that should be broken into a
new branch? Check that the tests pass locally. Do they increase the coverage? You can use the [/pr-review](./.claude/skills/pr-review) skill we 
have written in addition to asking yourself these questions.
Did you clicktest both happy and sad paths? When you create your PR description, consider including the following:

- PR title that is legible from something like a changelog 
- Summary of changes, readable and not overly full of bullet points 
- Before/after screenshots and an optional demo video for significant UI changes
- Steps to clicktest both happy and sad paths 
- Related ticket(s) 
- A link or description of how this will be used later on, if part of a multi-branch contribution

## Ways To Contribute

In addition to making PRs, we welcome you to file bug reports, make documentation fixes (a great first contribution!), 
make feature requests, and engage with us in GitHub discussions.

## Setting up your development environment

For tool installation and getting started with a local build, etc, see our README.md

## Short helpful links

File an [issue](https://github.com/confluentinc/intellij/issues/new)
Official [IntelliJ SDK Docs](https://plugins.jetbrains.com/docs/intellij/)

## Codebase Structure

This is the backbone of our codebase:

```
intellij/                                                                                                                                                                              
├── resources/              # plugin.xml, icons, i18n strings, templates                                                                                                               
├── src/io/confluent/intellijplugin/                                                                                                                                                   
│   ├── core/               # Plugin infrastructure: RFS, connections, settings, UI, monitoring, tables                                                                                
│   ├── client/             # Kafka admin client wrappers (BdtKafkaAdminClient, KafkaClientBuilder)                                                                                    
│   ├── consumer/           # Consumer editor, client, models (filters, groups, limits)                                                                                                
│   ├── producer/           # Producer editor, client, models                                                                                                                          
│   ├── common/             # Shared editor components, serializers, config storage                                                                                                    
│   ├── registry/           # Schema Registry integration (Confluent + AWS Glue)                                                                                                       
│   ├── aws/                # AWS/MSK auth (IAM, SSO, profiles, credentials)                                                                                                           
│   ├── ccloud/             # Confluent Cloud OAuth, API client, resource fetching                                                                                                     
│   ├── toolwindow/         # Kafka tool window (actions, config, controllers)                                                                                                         
│   ├── scaffold/           # Project scaffolding (actions, client, UI)                                                                                                                
│   ├── telemetry/          # Sentry + Segment analytics                                                                                                                               
│   ├── completion/         # Code completion for producer configs       
│   ├── spring/             # Spring framework integration                                                                                                                             
│   └── util/               # CSV export, code generation utilities                                                                                                                    
├── test/                   # Mirrors src structure + test fixtures in test/resources/                                                                                                 
├── testUi/                 # UI smoke tests (IDE Starter + Driver), see "UI smoke tests"
├── build.gradle.kts        # Build config (JDK 21+, IntelliJ 2025.3+)                                                                                                                 
└── Makefile                # Build shortcuts
```

Static resources like icons and templates are in resources, core logic is in [`src/io/confluent/intellijplugin/`](./src/io/confluent/intellijplugin).

We use the Kotlin DSL (preferred) and Swing for UI components. 
Text copy is kept in [KafkaBundle.properties](/resources/messages/KafkaBundle.properties). All styling is in the component properties.

Auto-generated files are in `build/generated`, don’t check them in!

## Testing
We unit-test everything we add to this codebase, and PRs must pass the SonarQube quality gate for test coverage 
before being merged. You can use the `/intellij-unit-tests` Claude skill to add unit tests to your PR.

### UI smoke tests

The UI tests in `testUi/` install the plugin zip into a real IntelliJ IDEA (free mode, no license) and drive it with
JetBrains' [Starter + Driver](https://plugins.jetbrains.com/docs/intellij/integration-tests-intro.html) framework.
Run them with:

```bash
make test-ui                                          # or ./testUi/docker/run.sh
make test-ui TEST_UI_ARGS='--tests "*SmokeTest"'      # pass Gradle arguments
```

Docker is the only prerequisite. The tests run in a Linux container with a virtual display, because the Driver moves
the real mouse and screenshots the whole screen. They refuse to start on a desktop, so don't run `./gradlew testUi`
directly. The first run downloads the IDE into `build/docker/` (1.7 GB, 5 GB unpacked) and Gradle's caches into a
Docker volume. Docker needs about 4 GB of free memory; the script warns when it has less. `./gradlew clean` deletes
`build/docker/`, so the next run downloads the IDE again. To reset the Gradle caches, run
`docker volume rm intellij-e2e-gradle`.

To watch or record a run:

- `E2E_ENABLE_DISPLAY=1 make test-ui`: then `open vnc://localhost:5900` (password `e2e`) for a live, view-only window.
- `E2E_ENABLE_RECORDING=1 make test-ui`: saves `build/reports/e2e/recording.mp4`.

Each test's artifacts land in `build/reports/e2e/<test>/`: `end-state.png`, and on failure a `driverError` screenshot
plus `ui-hierarchy/ui.html` under `logs-*/`, next to the IDE's `idea.log`.

The IDE version under test is pinned in `testUi/ide.properties`. To move to a newer IntelliJ IDEA release, change
`version`, run `make test-ui`, and commit the change once it passes.
The Starter and Driver libraries follow the build's platform version, not this pin, so when a newer IDE breaks a
locator or a remote call, check that gap first.

#### Tagging UI tests

Each UI test carries JUnit tags, as annotations from
[`Tags.kt`](testUi/io/confluent/intellijplugin/e2e/tags/Tags.kt), on its class or its test method:

- exactly one suite tag, like `@ToolWindow`, for the feature it covers. A harness test fails when a UI test has none
  or more than one.
- `@Smoke`, if it should run on every PR.

For a test that covers a new feature, add a suite annotation in `Tags.kt` (copy `ToolWindow`, with a new `@Tag`
name) and put it on the test. To run some of the tests, pass a JUnit
[tag expression](https://docs.junit.org/current/user-guide/#running-tests-tag-expressions):

```bash
make test-ui E2E_TAGS=smoke
make test-ui E2E_TAGS='smoke & tool-window'   # quote expressions with spaces or ! & |
```

The harness's own tests have no tags, so they don't run when `E2E_TAGS` is set, and an expression that matches no
test fails the run.

On CI, the "E2E Smoke Tests" job runs only `smoke`, on PRs and on `main`. To run the other UI tests on a branch, open
its workflow in Semaphore and start the "Run UI Tests" promotion (Confluent engineers only). Leave `E2E_TAGS` blank to
run every UI test, or enter a tag expression without quotes. A new test or tag needs no CI change: a blank `E2E_TAGS`
always includes it.

## Troubleshooting
If upon building the plugin or running a command that involves building the plugin like `./gradlew runIde`, you run into this error:

```bash
FAILURE: Build failed with an exception.

* What went wrong:
  Execution failed for task ':compileJava'.
> Java compilation initialization error
error: invalid source release: 21
```

Run `sdk env install` to reconcile your Java version.

## Reach Out
You can ping the [Confluent Community Slack](https://cnfl.io/slack-dp) with any questions.

Let’s build together!

_____________________________
_With the exception of the codebase markdown map which was generated by Claude, this document has been hand-crafted with love by the Confluent maintenance 🔧 team_


