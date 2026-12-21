package io.confluent.intellijplugin.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.PlaywrightException
import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudUser
import io.confluent.intellijplugin.e2e.harness.SignInOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.seconds

/** Runs Chromium, so it lives outside the harness package and only runs where the UI tests do. */
class CCloudLoginTest {

    @BeforeEach
    fun installBrowser() = CCloudLogin.installBrowser()

    @Test
    fun `should show that Playwright's own error quotes the filled value`() {
        Playwright.create(CCloudLogin.playwrightOptions()).use { playwright ->
            playwright.chromium().launch().use { browser ->
                val page = browser.newPage()
                page.setContent("<input name=password disabled>")

                val error = assertThrows<PlaywrightException> {
                    page.fill("[name=password]", "SENTINEL-pw", Page.FillOptions().setTimeout(1_000.0))
                }

                // if this stops holding, the check in the next test proves nothing
                assertTrue(error.message!!.contains("SENTINEL-pw"))
            }
        }
    }

    @Test
    fun `should not put a filled value in the error when a step fails`() {
        Playwright.create(CCloudLogin.playwrightOptions()).use { playwright ->
            playwright.chromium().launch().use { browser ->
                val page = browser.newPage()
                page.setContent("<input name=password disabled>")

                val error = assertThrows<AssertionError> {
                    CCloudLogin.step("enter the password") {
                        page.fill("[name=password]", "SENTINEL-pw", Page.FillOptions().setTimeout(1_000.0))
                    }
                }

                assertEquals(
                    "CCloud login failed at step 'enter the password' (TimeoutError); see login-failure.png",
                    error.message,
                )
                assertNull(error.cause)
                assertFalse(error.stackTraceToString().contains("SENTINEL"))
            }
        }
    }

    @Test
    fun `should stop before a step the CI deadline leaves no time for, and save the screenshot`(@TempDir dir: Path) {
        val deadlineNow = mapOf("E2E_DEADLINE_EPOCH" to Instant.now().epochSecond.toString())
        val user = CCloudUser("sentinel-user@example.com", "SENTINEL-password")

        val error = assertThrows<IllegalStateException> {
            CCloudLogin.signIn("about:blank", user, dir, deadlineNow)
        }

        assertTrue("the sign-in step 'open the sign-in page'" in error.message!!, error.message)
        assertTrue(dir.resolve("login-failure.png").exists())
    }

    @Test
    fun `should report the sign-in page refusing the password`() {
        val outcome = outcomeOf("<div role=alert><div>Sign in failed. Check your email, password, or sign-in method.</div></div>")

        assertEquals(SignInOutcome.REFUSED, outcome)
    }

    @Test
    fun `should report the callback page's success`() {
        val outcome = outcomeOf("<h1>Authentication Complete</h1>")

        assertEquals(SignInOutcome.COMPLETE, outcome)
    }

    @Test
    fun `should report the callback page's failure`() {
        val outcome = outcomeOf("<h1>Authentication Failed</h1>")

        assertEquals(SignInOutcome.FAILED, outcome)
    }

    private fun outcomeOf(html: String): SignInOutcome =
        Playwright.create(CCloudLogin.playwrightOptions()).use { playwright ->
            playwright.chromium().launch().use { browser ->
                val page = browser.newPage()
                page.setContent(html)
                CCloudLogin.awaitOutcome(page, 5.seconds)
            }
        }
}
