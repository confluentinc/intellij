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
import io.confluent.intellijplugin.e2e.harness.countExact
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
        CCloudLogin.installBrowser()
        val reportsDir = E2eConfig.reportsDir("${javaClass.simpleName}.${testInfo.testMethod.get().name}")

        // the plugin logs the signed-in email, which is accepted in artifacts; the password never is
        ConfluentIde.run(testInfo, runTimeout = 12.minutes, secrets = listOf(user.password)) {
            val toolWindow = ConfluentToolWindow(this)
            val wait = E2eConfig.timeout(30.seconds)
            toolWindow.stripeButton().shouldBe("Confluent stripe button shown", present, wait)
            toolWindow.openViaStripe()
            toolWindow.signInButton().shouldBe("Sign in button shown", present, wait)
            // the plugin opens the sign-in page through this instead of a real browser
            val browser = replaceIdeBrowser()
            val before = browser.getLatestUrl()

            toolWindow.signInButton().click()
            val url = waitNotNull("the plugin opened the CCloud sign-in page", timeout = wait) {
                browser.getLatestUrl()?.takeIf { isNewSignInUrl(before, it) }
            }
            CCloudLogin.signIn(url, user, reportsDir)

            toolWindow.signInTitle().shouldBe("sign-in panel gone after signing in", notPresent, wait)
            waitFor("environments listed or a connection problem shown", timeout = E2eConfig.timeout(5.minutes)) {
                // the combo appears only once environments load, and reading a missing one throws
                toolWindow.connectionProblem().present() ||
                    runCatching { toolWindow.environmentNames().isNotEmpty() }.getOrDefault(false)
            }
            // fail now rather than wait: the panel stays until the next refresh
            assertFalse(toolWindow.connectionProblem().present(), "the tool window showed \"Connection problem.\" after signing in")
            val names = toolWindow.environmentNames()
            assertEquals(1, countExact(names, CCloudResources.environmentName), "environments listed: $names")
        }
    }
}
