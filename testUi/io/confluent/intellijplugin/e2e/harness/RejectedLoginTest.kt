package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class RejectedLoginTest {

    @AfterEach
    fun forget() = RejectedLogin.reset()

    @Test
    fun `should allow a sign-in when no password was refused`() {
        assertDoesNotThrow { RejectedLogin.checkNotRejected() }
    }

    @Test
    fun `should stop later sign-ins once a password was refused`() {
        RejectedLogin.record()

        val error = assertThrows<AssertionError> { RejectedLogin.checkNotRejected() }

        assertEquals(
            "an earlier test's CCloud sign-in was refused at the password step; not retrying, since repeated " +
                "failures lock the account",
            error.message,
        )
    }

    @Test
    fun `should allow sign-ins again after a reset`() {
        RejectedLogin.record()

        RejectedLogin.reset()

        assertDoesNotThrow { RejectedLogin.checkNotRejected() }
    }
}
