package io.confluent.intellijplugin.e2e

import com.intellij.driver.sdk.ui.notPresent
import com.intellij.driver.sdk.ui.present
import com.intellij.driver.sdk.ui.shouldBe
import io.confluent.intellijplugin.e2e.harness.ConfluentIde
import io.confluent.intellijplugin.e2e.harness.E2eConfig
import io.confluent.intellijplugin.e2e.objects.ConfluentToolWindow
import io.confluent.intellijplugin.e2e.tags.Smoke
import io.confluent.intellijplugin.e2e.tags.ToolWindow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.seconds

@Smoke
@ToolWindow
class ConfluentToolWindowSmokeTest {

    @Test
    fun `should show the Confluent Cloud sign-in panel after clicking the stripe icon`(testInfo: TestInfo) =
        ConfluentIde.run(testInfo) {
            val toolWindow = ConfluentToolWindow(this)
            val wait = E2eConfig.timeout(30.seconds)
            toolWindow.signInTitle().shouldBe("sign-in panel hidden before the click", notPresent, wait)
            toolWindow.stripeButton().shouldBe("Confluent stripe button shown", present, wait)

            // toolWindow.openViaStripe()

            toolWindow.signInTitle().shouldBe("sign-in title shown", present, wait)
            toolWindow.signInButton().shouldBe("Sign in button shown", present, wait)
        }
}
