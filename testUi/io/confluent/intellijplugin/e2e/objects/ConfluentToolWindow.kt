package io.confluent.intellijplugin.e2e.objects

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.toolwindows.StripeButtonUi
import com.intellij.driver.sdk.ui.components.elements.JComboBoxUiComponent
import com.intellij.driver.sdk.ui.components.elements.comboBox
import javax.swing.JButton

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

    /** The environment names, or null while the selector isn't shown; doesn't wait for it to appear. */
    fun environmentNamesIfShown(): List<String>? = environmentCombo().takeIf { it.present() }?.listValues()

    /** The error panel the signed-in view shows when loading CCloud resources fails. */
    fun connectionProblem(): UiComponent = frame { x { contains(byVisibleText(CONNECTION_PROBLEM)) } }

    private fun <T> frame(block: IdeaFrameUI.() -> T): T = driver.ideFrame().block()

    private companion object {
        const val STRIPE_NAME = "Confluent"
        const val SIGN_IN_TITLE = "Connect to Confluent Cloud"
        const val SIGN_IN_BUTTON = "Sign in"
        const val TOOL_WINDOW_DECORATOR = "com.intellij.toolWindow.InternalDecoratorImpl"
        const val ENVIRONMENT_LABEL = "Environment:"
        const val COMBO_BOX = "com.intellij.openapi.ui.ComboBox"
        const val CONNECTION_PROBLEM = "Connection problem."
    }
}
