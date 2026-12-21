package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.TestInfo
import java.nio.file.Path
import kotlin.time.Duration

object E2eConfig {
    /** The IDE version under test, set by Gradle from `testUi/ide.properties`. */
    val ideVersion: String
        get() = checkNotNull(System.getProperty("e2e.ide.version")?.takeIf { it.isNotBlank() }) {
            "system property e2e.ide.version is unset; run the tests through `./gradlew testUi`"
        }

    /** Scales [base] for slower CI agents. */
    fun timeout(base: Duration, env: Map<String, String> = System.getenv()): Duration =
        if (isCi(env)) base * 2 else base

    /**
     * Why an IDE must not launch here, or null if it may. Driver clicks with the real mouse and screenshots
     * the whole screen, so a run on a developer's desktop grabs their screen and clicks outside the IDE.
     */
    fun desktopRunProblem(
        env: Map<String, String> = System.getenv(),
        osName: String = System.getProperty("os.name"),
    ): String? {
        val safe = isCi(env) || env["E2E_IN_CONTAINER"] == "1" ||
            (osName.startsWith("Linux") && env["DISPLAY"].isNullOrBlank())
        return if (safe) null else
            "UI tests take over the screen and mouse, so they don't run on a desktop; run `make test-ui`, " +
                "which runs them in a container"
    }

    /** `<Class>.<method>`: names the test's IDE context and its reports dir. */
    fun testName(testInfo: TestInfo): String = "${testInfo.testClass.get().simpleName}.${testInfo.testMethod.get().name}"

    fun reportsDir(testName: String): Path =
        Path.of("build", "reports", "e2e").toAbsolutePath()
            .resolve(testName.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    // some tools export CI=false
    internal fun isCi(env: Map<String, String>): Boolean = env["CI"]?.lowercase() in setOf("true", "1")
}
