package io.confluent.intellijplugin.e2e

import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudResources
import io.confluent.intellijplugin.e2e.harness.ConfluentIde
import io.confluent.intellijplugin.e2e.harness.E2eConfig
import io.confluent.intellijplugin.e2e.harness.E2eCredentials
import io.confluent.intellijplugin.e2e.objects.ConfluentToolWindow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

class CCloudSignInTest {

    @Test
    fun `should list the test environment once after signing in through the browser`(testInfo: TestInfo) {
        val user = E2eCredentials.ccloudUser()
        val resources = CCloudResources.load()
        CCloudLogin.installBrowser()
        val reportsDir = E2eConfig.reportsDir(E2eConfig.testName(testInfo))

        ConfluentIde.run(testInfo, runTimeout = 8.minutes) {
            val toolWindow = ConfluentToolWindow(this)

            toolWindow.signIn(user, reportsDir)

            val names = toolWindow.environmentNames()
            // exact match: a name like intellij-test-env-2 must not count
            assertEquals(1, names.count { it == resources.environmentName }, "environments listed: $names")
        }
    }
}
