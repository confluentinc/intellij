package io.confluent.intellijplugin.core.settings.defaultui

import com.intellij.testFramework.junit5.TestApplication
import io.confluent.intellijplugin.core.util.MAX_DISPLAYED_ERROR_LENGTH
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ConnectionStatusCopyTextTest {

    private val longText = "x".repeat(MAX_DISPLAYED_ERROR_LENGTH * 2) + " tail"

    @Test
    fun `should copy the full additional description when there is no throwable`() {
        val status = ConnectionError(error = null, additionalErrorDescription = longText)
        assertEquals(longText, status.copyableErrorText())
    }

    @Test
    fun `should copy the full stack trace including the uncapped message`() {
        val text = ConnectionError(IllegalStateException(longText)).copyableErrorText()
        assertTrue(text.startsWith("java.lang.IllegalStateException: $longText"))
        assertTrue(text.contains("\tat "))
    }

    @Test
    fun `should copy nothing when there is no error`() {
        assertEquals("", ConnectionError(error = null).copyableErrorText())
    }
}
