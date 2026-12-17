package io.confluent.intellijplugin.e2e.objects

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.toolwindows.StripeButtonUi
import javax.swing.JButton

/** The Confluent tool window: its stripe button and the Confluent Cloud sign-in panel. */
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

    private fun <T> frame(block: IdeaFrameUI.() -> T): T = driver.ideFrame().block()

    private companion object {
        const val STRIPE_NAME = "Confluent"
        const val SIGN_IN_TITLE = "Connect to Confluent Cloud"
        const val SIGN_IN_BUTTON = "Sign in (temporary break)"
        const val TOOL_WINDOW_DECORATOR = "com.intellij.toolWindow.InternalDecoratorImpl"
    }
}
