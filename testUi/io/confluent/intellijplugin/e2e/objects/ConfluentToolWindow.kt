package io.confluent.intellijplugin.e2e.objects

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.replaceIdeBrowser
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.toolwindows.StripeButtonUi
import com.intellij.driver.sdk.ui.components.elements.JComboBoxUiComponent
import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
import com.intellij.driver.sdk.ui.components.elements.comboBox
import com.intellij.driver.sdk.ui.components.elements.tree
import com.intellij.driver.sdk.ui.notPresent
import com.intellij.driver.sdk.ui.present
import com.intellij.driver.sdk.ui.shouldBe
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitNotNull
import io.confluent.intellijplugin.e2e.harness.CCloudLogin
import io.confluent.intellijplugin.e2e.harness.CCloudUser
import io.confluent.intellijplugin.e2e.harness.E2eConfig
import io.confluent.intellijplugin.e2e.harness.isNewSignInUrl
import org.junit.jupiter.api.Assertions.assertFalse
import java.nio.file.Path
import javax.swing.JButton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The Confluent tool window: its stripe button, the Confluent Cloud sign-in panel, and the signed-in view. */
class ConfluentToolWindow(private val driver: Driver) {

    fun stripeButton(): StripeButtonUi = frame { leftToolWindowToolbar.stripeButton(STRIPE_NAME) }

    fun openViaStripe() {
        stripeButton().click()
    }

    fun signInTitle(): UiComponent = frame { x { byVisibleText(SIGN_IN_TITLE) } }

    fun signInButton(): UiComponent = frame {
        // the tool window that holds the sign-in title; toolbar actions also read "Sign in", but aren't JButtons
        x { componentWithChild(byType(TOOL_WINDOW_DECORATOR), byVisibleText(SIGN_IN_TITLE)) }
            .x { and(byType(JButton::class.java), byVisibleText(SIGN_IN_BUTTON)) }
    }

    /** The signed-in view's environment selector; its label is a separate component, so find it by its panel. */
    private fun environmentCombo(): JComboBoxUiComponent = frame {
        x { componentWithChild(byType(TOOL_WINDOW_DECORATOR), byVisibleText(ENVIRONMENT_LABEL)) }
            .comboBox { byType(COMBO_BOX) }
    }

    fun environmentNames(): List<String> = environmentCombo().listValues()

    fun selectEnvironment(name: String) = environmentCombo().selectItem(name)

    /** The environment names, or null while the selector isn't shown; doesn't wait for it to appear. */
    private fun environmentNamesIfShown(): List<String>? = environmentCombo().takeIf { it.present() }?.listValues()

    /** The error panel the signed-in view shows when loading CCloud resources fails. */
    private fun connectionProblem(): UiComponent = frame { x { contains(byVisibleText(CONNECTION_PROBLEM)) } }

    /**
     * Opens the tool window, signs [user] in through the CCloud page in headless Chromium, and waits for the
     * environment list. Fails on "Connection problem." at once, since that panel stays until the next refresh.
     */
    fun signIn(user: CCloudUser, reportsDir: Path) {
        val wait = E2eConfig.timeout(30.seconds)
        stripeButton().shouldBe("Confluent stripe button shown", present, wait)
        openViaStripe()
        signInButton().shouldBe("Sign in button shown", present, wait)
        // the plugin opens the sign-in page through this instead of a real browser
        val browser = driver.replaceIdeBrowser()
        val before = browser.getLatestUrl()

        signInButton().click()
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

        signInTitle().shouldBe("sign-in panel gone after signing in", notPresent, wait)
        var lastNames: List<String>? = null
        waitFor(
            "environments listed or a connection problem shown",
            timeout = E2eConfig.timeout(5.minutes),
            errorMessage = { "Environment list last showed: ${lastNames ?: "no list"}" },
        ) {
            lastNames = environmentNamesIfShown()
            connectionProblem().present() || !lastNames.isNullOrEmpty()
        }
        assertFalse(connectionProblem().present(), "the tool window showed \"Connection problem.\" after signing in")
    }

    /**
     * The selected environment's clusters and their topics; the signed-in view has no environment node. Found by its
     * panel, since the Project view's tree has the same class.
     */
    fun resourceTree(): JTreeUiComponent = frame {
        x { componentWithChild(byType(TOOL_WINDOW_DECORATOR), byVisibleText(ENVIRONMENT_LABEL)) }
            .tree("//div[@class='$RESOURCE_TREE']")
    }

    /** Expands the cluster whose node starts with [cluster]; the node also shows its cloud and region. */
    fun expandCluster(cluster: String) = resourceTree().expandPath(cluster, fullMatch = false)

    // the cluster node reads "<name> <cloud> / <region>", so the name must end at a space or a separator
    fun topicListed(cluster: String, topic: String): Boolean = resourceTree().collectExpandedPathsAsStrings().any {
        (it.startsWith("$cluster ") || it.startsWith("$cluster/")) && it.endsWith("/$topic")
    }

    fun selectTopic(cluster: String, topic: String) = resourceTree().clickPath(cluster, topic, fullMatch = false)

    /** The toolbar's Consumer action, which opens a Consumer editor for the selected topic. */
    fun consumerButton(): UiComponent = frame { x("//div[@myaction='$CONSUMER_ACTION']") }

    private fun <T> frame(block: IdeaFrameUI.() -> T): T = driver.ideFrame().block()

    private companion object {
        const val STRIPE_NAME = "Confluent"
        const val SIGN_IN_TITLE = "Connect to Confluent Cloud"
        const val SIGN_IN_BUTTON = "Sign in"
        const val TOOL_WINDOW_DECORATOR = "com.intellij.toolWindow.InternalDecoratorImpl"
        const val ENVIRONMENT_LABEL = "Environment:"
        const val COMBO_BOX = "com.intellij.openapi.ui.ComboBox"
        const val CONNECTION_PROBLEM = "Connection problem."
        const val RESOURCE_TREE = "ProjectViewTree"
        // the action's text and description, as Driver names an action button
        const val CONSUMER_ACTION =
            "Consumer (Configure and launch a Consumer to subscribe to topics and process messages from the Kafka cluster)"
    }
}
