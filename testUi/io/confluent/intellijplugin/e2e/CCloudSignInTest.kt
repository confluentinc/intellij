package io.confluent.intellijplugin.e2e

import com.intellij.driver.sdk.replaceIdeBrowser
import com.intellij.driver.sdk.ui.notPresent
import com.intellij.driver.sdk.ui.present
import com.intellij.driver.sdk.ui.shouldBe
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitNotNull
import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudResources
import io.confluent.intellijplugin.e2e.harness.ConfluentIde
import io.confluent.intellijplugin.e2e.harness.E2eConfig
import io.confluent.intellijplugin.e2e.harness.E2eCredentials
import io.confluent.intellijplugin.e2e.harness.isNewSignInUrl
import io.confluent.intellijplugin.e2e.objects.ConfluentToolWindow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CCloudSignInTest {

    @Test
    fun `should list the test environment once after signing in through the browser`(testInfo: TestInfo) {
        val user = E2eCredentials.ccloudUser()
        val resources = CCloudResources.load()
        CCloudLogin.installBrowser()
        val reportsDir = E2eConfig.reportsDir(E2eConfig.testName(testInfo))

        ConfluentIde.run(testInfo, runTimeout = 12.minutes) {
            val toolWindow = ConfluentToolWindow(this)
            val wait = E2eConfig.timeout(30.seconds)
            toolWindow.stripeButton().shouldBe("Confluent stripe button shown", present, wait)
            toolWindow.openViaStripe()
            toolWindow.signInButton().shouldBe("Sign in button shown", present, wait)
            // the plugin opens the sign-in page through this instead of a real browser
            val browser = replaceIdeBrowser()
            val before = browser.getLatestUrl()

            toolWindow.signInButton().click()
            // the query string carries OAuth state, so a failure reports only the URL's path
            var lastUrl: String? = null
            val url = waitNotNull(
                "the plugin opened the CCloud sign-in page",
                timeout = wait,
                errorMessage = { "last URL opened: ${lastUrl?.substringBefore('?')}" },
            ) {
                browser.getLatestUrl()?.also { lastUrl = it }?.takeIf { isNewSignInUrl(before, it) }
            }
            CCloudLogin.signIn(url, user, reportsDir)

            toolWindow.signInTitle().shouldBe("sign-in panel gone after signing in", notPresent, wait)
            var lastNames: List<String>? = null
            waitFor(
                "environments listed or a connection problem shown",
                timeout = E2eConfig.timeout(5.minutes),
                errorMessage = { "Environment list last showed: ${lastNames ?: "no list"}" },
            ) {
                lastNames = toolWindow.environmentNamesIfShown()
                toolWindow.connectionProblem().present() || !lastNames.isNullOrEmpty()
            }
            // fail now rather than wait: the panel stays until the next refresh
            assertFalse(
                toolWindow.connectionProblem().present(),
                "the tool window showed \"Connection problem.\" after signing in",
            )
            val names = toolWindow.environmentNames()
            // exact match: a name like intellij-test-env-2 must not count
            assertEquals(1, names.count { it == resources.environmentName }, "environments listed: $names")
        }
    }
}
