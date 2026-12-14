package io.confluent.intellijplugin.core.util

import com.intellij.testFramework.junit5.TestApplication
import io.confluent.intellijplugin.ccloud.client.CCloudApiException
import io.confluent.intellijplugin.ccloud.client.CCloudConnectException
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.net.ConnectException

@TestApplication
class PresentableTextTest {

    @Test
    fun `should return CCloudApiException message as-is`() {
        assertEquals("Not found (HTTP 404)", CCloudApiException("Not found (HTTP 404)", 404).toPresentableText())
    }

    @Test
    fun `should return CCloudApiException subclass message as-is`() {
        val exception = CCloudConnectException("Request failed: Connection refused", ConnectException("Connection refused"))
        assertEquals("Request failed: Connection refused", exception.toPresentableText())
    }

    @Test
    fun `should prefix other exceptions with their class name`() {
        assertEquals("IllegalStateException: boom", IllegalStateException("boom").toPresentableText())
    }

    @Nested
    inner class Truncation {
        private val suffix = KafkaMessagesBundle.message("error.text.truncated")

        // Mimics the AWS SDK credential-chain message that embeds every profile in ~/.aws/config (~2 MB).
        private val hugeMessage = "Unable to load credentials from any of the providers in the chain: " +
                (1..20_000).joinToString(", ") { "Profile(name=synthetic-profile-$it, properties=[region])" }

        @Test
        fun `should keep messages differing only past the cap distinct when uncapped`() {
            val a = IllegalStateException(hugeMessage + "cause A")
            val b = IllegalStateException(hugeMessage + "cause B")

            assertEquals(a.toPresentableText(), b.toPresentableText())
            assertNotEquals(a.toPresentableText(Int.MAX_VALUE), b.toPresentableText(Int.MAX_VALUE))
        }

        @Test
        fun `should leave short text unchanged`() {
            val text = "short message"
            assertSame(text, text.truncateForDisplay())
        }

        @Test
        fun `should cap huge exception messages in toPresentableText`() {
            val text = IllegalStateException(hugeMessage).toPresentableText()

            assertTrue(text.length <= MAX_DISPLAYED_ERROR_LENGTH + suffix.length, "length was ${text.length}")
            assertTrue(text.startsWith("IllegalStateException: Unable to load credentials"))
            assertTrue(text.endsWith(suffix))
        }

        @Test
        fun `should cut at the last space or line break within the limit`() {
            val text = ("word ".repeat(30) + "\n").repeat(10).truncateForDisplay(100)
            val body = text.removeSuffix(suffix)

            assertTrue(body.length <= 100)
            assertTrue(body.endsWith("word"), "body was '$body'")
        }

        @Test
        fun `should hard cut when there is no boundary in the window`() {
            assertEquals("a".repeat(100) + suffix, "a".repeat(1_000).truncateForDisplay(100))
        }

        @Test
        fun `should not split a surrogate pair at the cut`() {
            val text = ("a".repeat(99) + "\uD83D\uDE00").repeat(3).truncateForDisplay(100)
            assertEquals("a".repeat(99) + suffix, text)
        }
    }
}
