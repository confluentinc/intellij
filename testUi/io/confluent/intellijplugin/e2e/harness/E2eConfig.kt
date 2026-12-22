package io.confluent.intellijplugin.e2e.harness

import com.intellij.tools.ide.util.common.logError
import org.junit.jupiter.api.TestInfo
import java.nio.file.Path
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Thrown when the CI job's deadline leaves too little time to start a step. */
class CiDeadlineException(message: String) : IllegalStateException(message)

object E2eConfig {
    /** [ConfluentIde]'s wait for the IDE to close, before [timeout] scales it. */
    val CLOSE_IDE_TIMEOUT = 1.minutes

    /** [ConfluentIde]'s wait for the IDE's error reports after that, before [timeout] scales it. */
    val ERROR_REPORTS_TIMEOUT = 2.minutes

    /** [E2eCiServer]'s wait for an artifact copy in progress when a test ends, before [timeout] scales it. */
    val ARTIFACT_COPY_TIMEOUT = 30.seconds

    /** [E2eVideo]'s wait for ffmpeg to finish a recording when the IDE closes, before [timeout] scales it. */
    val VIDEO_STOP_TIMEOUT = 10.seconds

    internal const val DEADLINE = "E2E_DEADLINE_EPOCH"
    // the secret scan reads every artifact, heap dumps included
    private val SCAN_MARGIN = 1.minutes
    // below this the IDE barely finishes starting, so the test could only time out
    private val MIN_RUN = 2.minutes

    /** The IDE version under test, set by Gradle from `testUi/ide.properties`. */
    val ideVersion: String
        get() = checkNotNull(System.getProperty("e2e.ide.version")?.takeIf { it.isNotBlank() }) {
            "system property e2e.ide.version is unset; run the tests through `./gradlew testUi`"
        }

    /** Scales [base] for slower CI agents. */
    fun timeout(base: Duration, env: Map<String, String> = System.getenv()): Duration =
        if (isCi(env)) base * 2 else base

    /**
     * [budget] capped so [what] ends [reserve] before `E2E_DEADLINE_EPOCH` (set by the CI job); by default that's
     * the time to close the IDE and scan its artifacts, which Semaphore killing the job would lose. Throws
     * [CiDeadlineException] when that leaves less than [minimum], which defaults to the shortest useful IDE run.
     */
    fun capAtDeadline(
        budget: Duration,
        what: String,
        env: Map<String, String> = System.getenv(),
        now: Instant = Instant.now(),
        minimum: Duration = MIN_RUN,
        reserve: Duration =
            timeout(CLOSE_IDE_TIMEOUT + VIDEO_STOP_TIMEOUT + ERROR_REPORTS_TIMEOUT + ARTIFACT_COPY_TIMEOUT, env) + SCAN_MARGIN,
    ): Duration {
        val deadline = env[DEADLINE]?.takeIf { it.isNotBlank() } ?: return budget
        val epoch = checkNotNull(deadline.toLongOrNull()) { "$DEADLINE is not epoch seconds: $deadline" }
        val left = (epoch - now.epochSecond).coerceAtLeast(0).seconds
        if (left - reserve < minimum) throw CiDeadlineException("the CI job has ${left.inWholeSeconds}s left, too little to start $what")
        if (left - reserve >= budget) return budget
        // Starter's own timeout error won't say why the run was cut short
        logError("[e2e] the CI job's deadline cuts $what to ${(left - reserve).inWholeSeconds}s")
        return left - reserve
    }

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
