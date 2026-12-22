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
- `E2E_VIDEO=on make test-ui`: saves each test's screen as `recording.mp4` in its artifacts folder, cut to the part
  where the IDE is on screen. `E2E_VIDEO=retain-on-failure` keeps only failed tests' recordings, as CI does. The
  values follow Playwright's `video` option. The secret scan can't read video, so watch a clip before sharing it.

Each test's artifacts land in `build/reports/e2e/<test>/`: `end-state.png`, and on failure a `driverError` screenshot
plus `ui-hierarchy/ui.html` under `logs-*/`, next to the IDE's `idea.log`.

The `/intellij-ui-tests` Claude skill covers running these tests, triaging a failed run, and writing new ones.

The IDE version under test is pinned in `testUi/ide.properties`. To move to a newer IntelliJ IDEA release, change
`version`, run `make test-ui`, and commit the change once it passes.
The Starter and Driver libraries follow the build's platform version, not this pin, so when a newer IDE breaks a
locator or a remote call, check that gap first.

#### CCloud tests

Some UI tests sign in to Confluent Cloud, so they need an account and credentials. CI signs in as Confluent's shared
test user, but you can run them against your own Confluent Cloud org. Put the values in a `.env` file at the repo root,
which is gitignored (never commit it). The tests read it when they run:

```bash
E2E_USERNAME=...
E2E_PASSWORD=...
E2E_KAFKA_API_KEY=...
E2E_KAFKA_API_SECRET=...
E2E_SR_API_KEY=...
E2E_SR_API_SECRET=...
```

The account must sign in with an email and password, since the test types them into the login page; an SSO or MFA
login won't work. The sign-in test needs only `E2E_USERNAME` and `E2E_PASSWORD`. The consume test also needs
`E2E_KAFKA_API_KEY` and `E2E_KAFKA_API_SECRET`, for a key on the cluster in `ccloud.properties`: it creates a topic named
`e2e-intellij-<time>-<random>`, produces one record, and deletes the topic, and it deletes any such topic more than a day
old. A service account's key needs CREATE, DELETE, DESCRIBE, and WRITE on topics with the prefix `e2e-intellij-`, and
DESCRIBE on the cluster. The signed-in user must be able to read that cluster's topics.

The resource names the tests look for are checked in at `testUi/resources/e2e/ccloud.properties`. To use your own
environment and cluster, override any of them in the same `.env`:

```bash
E2E_ENVIRONMENT_NAME=...   # must be the only environment with this name
E2E_KAFKA_CLUSTER_NAME=...
E2E_KAFKA_CLUSTER_ID=...   # lkc-..., the cluster the Kafka API key belongs to
E2E_KAFKA_BOOTSTRAP=...    # host:port
E2E_SR_ENDPOINT=...        # https://...
```

Without credentials, the CCloud tests are skipped locally and the rest still run. In CI they fail instead, since
`scripts/get-e2e-secrets.sh` reads the values from Vault there.

#### Rotating the E2E secrets

The credentials belong to Confluent's E2E test user, which the VS Code extension's E2E tests share. These tests use
its `intellij-test-env` environment, plus that environment's `test-cluster` Kafka cluster and Schema Registry.
Rotate them once a year, or right away if a value leaks:

1. In the Confluent Cloud console, create a Kafka API key for `test-cluster` and a Schema Registry API key for
   `intellij-test-env`, with the same owner and permissions as the keys they replace.
2. To rotate the password, reset the test user's password, and tell the VS Code extension's maintainers, since
   their tests sign in as the same user.
3. Write the new values to the Vault paths and fields that `scripts/get-e2e-secrets.sh` reads.
4. Rerun the "E2E Smoke Tests" job, and check that the CCloud tests pass.
5. Delete the old API keys in the console, and update your local `.env`.

Rotating keys doesn't change the endpoints in `ccloud.properties`. Update that file only if the cluster or Schema
Registry is recreated.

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


