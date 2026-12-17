package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opentest4j.TestAbortedException

class PluginFailureTest {

    @Test
    fun `should return null when the test passed and the plugin reported nothing`() {
        val failure = combineFailures(null, emptyList())

        assertEquals(null, failure)
    }

    @Test
    fun `should return the test's own failure when the plugin reported nothing`() {
        val testError = AssertionError("sign-in title shown")

        val failure = combineFailures(testError, emptyList())

        assertSame(testError, failure)
    }

    @Test
    fun `should keep the test's own failure first and attach the plugin errors to it`() {
        val testError = AssertionError("sign-in title shown")

        val failure = combineFailures(testError, listOf("plugin error 1", "plugin error 2"))

        assertSame(testError, failure)
        assertEquals(listOf("plugin error 1", "plugin error 2"), failure!!.suppressed.map { it.message!!.lines().last() })
    }

    @Test
    fun `should fail with the first plugin error when the test passed`() {
        val failure = combineFailures(null, listOf("plugin error 1", "plugin error 2"))

        assertTrue(failure is PluginFailure, "$failure")
        assertTrue(failure!!.message!!.endsWith("plugin error 1"), failure.message)
        assertEquals(1, failure.suppressed.size)
    }

    @Test
    fun `should not let a skipped test hide a plugin error`() {
        val aborted = TestAbortedException("assumption failed")

        val failure = combineFailures(aborted, listOf("plugin error 1"))

        assertTrue(failure is PluginFailure, "$failure")
        assertSame(aborted, failure!!.suppressed.single())
    }
}
