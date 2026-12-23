package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class UiTestTagsTest {

    @Nested
    inner class SuiteTags {

        @Test
        fun `should collect the suite tags, but not smoke`() {
            val suites = UiTestTags.suiteTags()

            assertTrue("tool-window" in suites, "found: $suites")
            assertTrue("smoke" !in suites, "found: $suites")
        }
    }

    @Nested
    inner class UiTests {

        @Test
        fun `should discover the smoke test with its class's tags`() {
            val tests = UiTestTags.uiTests()

            val smokeTests = tests.filterKeys { it.startsWith("ConfluentToolWindowSmokeTest.") }
            assertTrue(smokeTests.isNotEmpty(), "found: ${tests.keys}")
            assertEquals(setOf(setOf("smoke", "tool-window")), smokeTests.values.toSet())
        }

        @Test
        fun `should leave out the harness's own tests`() {
            val tests = UiTestTags.uiTests()

            assertTrue(tests.keys.none { it.startsWith("harness.") }, "found: ${tests.keys}")
        }

        @Test
        fun `every UI test should have exactly one suite tag`() {
            val tests = UiTestTags.uiTests()

            val problems = UiTestTags.problems(tests, UiTestTags.suiteTags())

            assertTrue(tests.isNotEmpty(), "found no UI tests")
            assertEquals(emptyList<String>(), problems)
        }
    }

    @Nested
    inner class Problems {
        private val suites = setOf("suite-a", "suite-b")

        @Test
        fun `should accept a test with one suite tag`() {
            val problems = UiTestTags.problems(mapOf("A.test" to setOf("smoke", "suite-a")), suites)

            assertEquals(emptyList<String>(), problems)
        }

        @Test
        fun `should name a test with no suite tag`() {
            val problems = UiTestTags.problems(mapOf("A.test" to setOf("smoke")), suites)

            assertEquals(listOf("A.test has no suite tag"), problems)
        }

        @Test
        fun `should name a test with two suite tags`() {
            val problems = UiTestTags.problems(mapOf("A.test" to setOf("suite-b", "suite-a")), suites)

            assertEquals(listOf("A.test has 2 suite tags: suite-a, suite-b"), problems)
        }
    }
}
