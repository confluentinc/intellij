package io.confluent.intellijplugin.e2e.harness

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class RejectedLoginTest {

    private val saved = RejectedLogin.rejected

    @BeforeEach
    fun forget() = RejectedLogin.restore(false)

    @AfterEach
    fun putBack() = RejectedLogin.restore(saved)

    @Test
    fun `should allow a sign-in when no password was refused`() {
        assertDoesNotThrow { RejectedLogin.checkNotRejected() }
    }

    @Test
    fun `should stop later sign-ins once a password was refused`() {
        RejectedLogin.record()

        val error = assertThrows<AssertionError> { RejectedLogin.checkNotRejected() }

        assertEquals(
            REFUSED_BEFORE,
            error.message,
        )
    }

    @Test
    fun `should stop CCloudLogin before it opens a browser once a password was refused`(@TempDir reportsDir: Path) {
        RejectedLogin.record()

        val error = assertThrows<AssertionError> {
            CCloudLogin.signIn("about:blank", CCloudUser("sentinel-user@example.com", "SENTINEL-password"), reportsDir)
        }

        assertEquals(REFUSED_BEFORE, error.message)
    }

    @Test
    fun `should allow sign-ins again after restoring an earlier state`() {
        RejectedLogin.record()

        RejectedLogin.restore(false)

        assertDoesNotThrow { RejectedLogin.checkNotRejected() }
    }

    private companion object {
        const val REFUSED_BEFORE = "an earlier test's CCloud sign-in was refused (wrong email or password); not " +
            "retrying, since repeated failures lock the account"
    }
}
