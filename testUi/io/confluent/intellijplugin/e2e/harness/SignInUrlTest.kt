package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class SignInUrlTest {

    private val authorize = "https://login.confluent.io/oauth/authorize?state=new"

    @Nested
    inner class IsNewSignInUrl {

        @Test
        fun `should reject the URL seen before the click`() {
            assertFalse(isNewSignInUrl(before = authorize, now = authorize))
        }

        @Test
        fun `should reject a non-CCloud URL`() {
            assertFalse(isNewSignInUrl(before = null, now = "https://example.com/oauth/authorize"))
        }

        @Test
        fun `should reject no URL`() {
            assertFalse(isNewSignInUrl(before = null, now = null))
        }

        @Test
        fun `should accept a new authorize URL`() {
            assertTrue(isNewSignInUrl(before = "https://login.confluent.io/oauth/authorize?state=old", now = authorize))
        }
    }

    @Nested
    inner class CountExact {

        @Test
        fun `should not count a name that only contains the target`() {
            val names = listOf("intellij-test-env-2", "intellij-test-env", "default")

            assertEquals(1, countExact(names, "intellij-test-env"))
        }

        @Test
        fun `should count every exact match`() {
            assertEquals(2, countExact(listOf("a-env", "a-env"), "a-env"))
        }
    }
}
