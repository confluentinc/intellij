package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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
    inner class CapAtDeadline {

        private val now = Instant.parse("2026-12-21T12:00:00Z")

        // the CI reserve is 8m20s (500s), so the tests below add 20s to land on whole minutes
        private fun deadlineIn(minutes: Int, seconds: Int = 0) =
            mapOf("CI" to "true", "E2E_DEADLINE_EPOCH" to (now.epochSecond + minutes * 60 + seconds).toString())

        @Test
        fun `should keep the budget when no deadline is set`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the IDE", mapOf("CI" to "true"), now)

            assertEquals(10.minutes, budget)
        }

        @Test
        fun `should keep the budget when the deadline is blank`() {
            val env = mapOf("CI" to "true", "E2E_DEADLINE_EPOCH" to "")

            val budget = E2eConfig.capAtDeadline(10.minutes, "the IDE", env, now)

            assertEquals(10.minutes, budget)
        }

        @Test
        fun `should keep the budget when the deadline leaves more`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the IDE", deadlineIn(30), now)

            assertEquals(10.minutes, budget)
        }

        @Test
        fun `should cap the budget at the deadline less the scaled teardown time`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the IDE", deadlineIn(12, seconds = 20), now)

            assertEquals(4.minutes, budget)
        }

        @Test
        fun `should allow a run of exactly the minimum length`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the IDE", deadlineIn(10, seconds = 20), now)

            assertEquals(2.minutes, budget)
        }

        @Test
        fun `should keep a budget under the minimum when the deadline is far off`() {
            val budget = E2eConfig.capAtDeadline(90.seconds, "the install", deadlineIn(60), now)

            assertEquals(90.seconds, budget)
        }

        @Test
        fun `should give a wait inside a running IDE whatever time is left above its minimum`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the wait", deadlineIn(9, seconds = 20), now, minimum = 1.seconds)

            assertEquals(1.minutes, budget)
        }

        @Test
        fun `should hold back only the given reserve`() {
            val budget = E2eConfig.capAtDeadline(10.minutes, "the call", deadlineIn(1), now, minimum = 1.seconds, reserve = Duration.ZERO)

            assertEquals(1.minutes, budget)
        }

        @Test
        fun `should refuse when too little time is left`() {
            val error = assertThrows<CiDeadlineException> {
                E2eConfig.capAtDeadline(10.minutes, "the IDE", deadlineIn(8), now)
            }

            assertEquals("the CI job has 480s left, too little to start the IDE", error.message)
        }

        @Test
        fun `should report no time left once the deadline has passed`() {
            val error = assertThrows<IllegalStateException> {
                E2eConfig.capAtDeadline(10.minutes, "the IDE", deadlineIn(-1), now)
            }

            assertEquals("the CI job has 0s left, too little to start the IDE", error.message)
        }

        @Test
        fun `should reject a deadline that is not a number`() {
            val env = mapOf("E2E_DEADLINE_EPOCH" to "soon")

            val error = assertThrows<IllegalStateException> { E2eConfig.capAtDeadline(10.minutes, "the IDE", env, now) }

            assertTrue(error.message!!.contains("E2E_DEADLINE_EPOCH"), error.message)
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
