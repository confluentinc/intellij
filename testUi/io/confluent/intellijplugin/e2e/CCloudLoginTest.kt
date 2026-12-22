package io.confluent.intellijplugin.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.PlaywrightException
import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudUser
import io.confluent.intellijplugin.e2e.harness.RejectedLogin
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
import java.util.Base64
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
    fun `should skip a hidden refusal ahead of the outcome shown`() {
        val outcome = outcomeOf("<div style='display:none'>Sign in failed</div><h1>Authentication Complete</h1>")

        assertEquals(SignInOutcome.COMPLETE, outcome)
    }

    @Test
    fun `should mask the email where the sign-in page shows it as text`() {
        val masked = onPage("<p>Signing in as ${USER.username}</p>") { page ->
            CCloudLogin.screenshotMask(page, USER).sumOf { it.count() }
        }

        assertEquals(1, masked)
    }

    @Test
    fun `should stop later sign-ins after the sign-in page refuses the password`(@TempDir reportsDir: Path) {
        val saved = RejectedLogin.rejected
        RejectedLogin.restore(false)
        try {
            val error = assertThrows<AssertionError> { CCloudLogin.signIn(REFUSING_PAGE, USER, reportsDir) }

            assertEquals(
                "the CCloud sign-in page refused the test user's email or password; see login-failure.png",
                error.message,
            )
            assertTrue(RejectedLogin.rejected)
        } finally {
            RejectedLogin.restore(saved)
        }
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

    private fun outcomeOf(html: String): SignInOutcome = onPage(html) { CCloudLogin.awaitOutcome(it, 5.seconds) }

    private fun <T> onPage(html: String, block: (Page) -> T): T =
        Playwright.create(CCloudLogin.playwrightOptions()).use { playwright ->
            playwright.chromium().launch().use { browser ->
                val page = browser.newPage()
                page.setContent(html)
                block(page)
            }
        }

    private companion object {
        val USER = CCloudUser("sentinel-user@example.com", "SENTINEL-password")

        // a stand-in for login.confluent.io: email, then password, then its refusal
        val REFUSING_PAGE = "data:text/html;base64," + Base64.getEncoder().encodeToString(
            """
            <form onsubmit="event.preventDefault(); next(this)">
              <input name="email"><button type="submit">Continue</button>
            </form>
            <script>
              let submitted = 0
              function next(form) {
                if (++submitted === 1) {
                  form.innerHTML = '<p>' + form.email.value + '</p><input name="password"><button type="submit">Sign in</button>'
                } else {
                  document.body.insertAdjacentHTML('beforeend',
                    '<div role="alert">Sign in failed. Check your email, password, or sign-in method.</div>')
                }
              }
            </script>
            """.trimIndent().toByteArray(),
        )
    }
}
