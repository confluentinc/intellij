package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginExceptionFilterTest {

    private fun stack(name: String): String =
        javaClass.getResourceAsStream("/fixtures/stacks/$name")!!.bufferedReader().readText()

    @Test
    fun `should attribute a plugin frame in a Caused by chain to the plugin`() {
        val trace = stack("plugin-caused-by.txt")

        val result = PluginExceptionFilter.isPluginFailure(trace)

        assertTrue(result)
    }

    @Test
    fun `should attribute an error the IDE tags with the plugin id, with no plugin frame`() {
        val trace = stack("plugin-descriptor-error.txt")

        val result = PluginExceptionFilter.isPluginFailure(trace)

        assertTrue(result)
    }

    @Test
    fun `should not attribute an IDE-only stack`() {
        val trace = stack("ide-only.txt")

        val result = PluginExceptionFilter.isPluginFailure(trace)

        assertFalse(result)
    }

    @Test
    fun `should not attribute another Big Data Tools plugin's error that names the package in its message`() {
        val trace = stack("other-bdt-plugin.txt")

        val result = PluginExceptionFilter.isPluginFailure(trace)

        assertFalse(result)
    }
}
