package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

class E2eConfigTest {

    @Nested
    inner class Timeout {

        @Test
        fun `should double the timeout when CI is true`() {
            val env = mapOf("CI" to "true")

            val timeout = E2eConfig.timeout(5.minutes, env)

            assertEquals(10.minutes, timeout)
        }

        @Test
        fun `should keep the timeout outside CI`() {
            val timeout = E2eConfig.timeout(5.minutes, emptyMap())

            assertEquals(5.minutes, timeout)
        }

        @Test
        fun `should keep the timeout when CI is false`() {
            val timeout = E2eConfig.timeout(5.minutes, mapOf("CI" to "false"))

            assertEquals(5.minutes, timeout)
        }
    }

    @Nested
    inner class ReportsDir {

        @Test
        fun `should replace characters that are unsafe in file names`() {
            val dir = E2eConfig.reportsDir("ConfluentToolWindowSmokeTest/opens the panel()")

            assertEquals("ConfluentToolWindowSmokeTest_opens_the_panel__", dir.fileName.toString())
            assertEquals(Path.of("build", "reports", "e2e").toAbsolutePath(), dir.parent)
        }
    }

    @Nested
    inner class DesktopRunProblem {

        @Test
        fun `should block a macOS desktop run`() {
            val problem = E2eConfig.desktopRunProblem(emptyMap(), "Mac OS X")

            assertTrue("make test-ui" in problem.orEmpty(), problem)
        }

        @Test
        fun `should block a Linux run on a real display`() {
            val problem = E2eConfig.desktopRunProblem(mapOf("DISPLAY" to ":0"), "Linux")

            assertTrue("make test-ui" in problem.orEmpty(), problem)
        }

        @Test
        fun `should block a desktop run when CI is false`() {
            val problem = E2eConfig.desktopRunProblem(mapOf("CI" to "false"), "Mac OS X")

            assertTrue("make test-ui" in problem.orEmpty(), problem)
        }

        @Test
        fun `should allow a Linux run with no display`() {
            val problem = E2eConfig.desktopRunProblem(emptyMap(), "Linux")

            assertEquals(null, problem)
        }

        @Test
        fun `should allow the test container`() {
            val problem = E2eConfig.desktopRunProblem(mapOf("E2E_IN_CONTAINER" to "1", "DISPLAY" to ":99"), "Linux")

            assertEquals(null, problem)
        }

        @Test
        fun `should allow CI`() {
            val problem = E2eConfig.desktopRunProblem(mapOf("CI" to "true", "DISPLAY" to ":0"), "Linux")

            assertEquals(null, problem)
        }
    }
}
