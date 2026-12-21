package io.confluent.intellijplugin.e2e.harness

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.PlaywrightException
import com.microsoft.playwright.impl.driver.Driver
import com.microsoft.playwright.options.WaitForSelectorState
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How the sign-in ended: the IDE's callback page said so, the sign-in page refused the email or password, or what
 * showed was gone before it could be read.
 */
internal enum class SignInOutcome { COMPLETE, FAILED, REFUSED, UNREADABLE }

/**
 * Completes the CCloud sign-in page in headless Chromium. Playwright's errors quote the values a step typed,
 * so every step's failure is replaced by one that names only the step.
 */
object CCloudLogin {
    // login.confluent.io's own pages; not scaled, since the agent's speed doesn't change theirs
    private val PAGE_TIMEOUT = 60.seconds
    // the callback page appears only after the IDE's token exchange, which can take minutes
    private val CALLBACK_TIMEOUT = 4.minutes
    private val INSTALL_TIMEOUT = 10.minutes
    private const val SCREENSHOT = "login-failure.png"
    // its own, since the page default is whatever the last step set, up to the callback wait
    private val SCREENSHOT_TIMEOUT = 10.seconds
    private const val COMPLETE = "Authentication Complete"
    private const val FAILED = "Authentication Failed"
    // login.confluent.io's own message for a wrong email or password; its field-level error stays empty
    private const val REFUSED = "Sign in failed"

    // DEBUG=pw:api would echo typed values to stderr
    fun playwrightOptions(): Playwright.CreateOptions = Playwright.CreateOptions().setEnv(mapOf("DEBUG" to ""))

    /**
     * Downloads Chromium's headless shell if needed, before an IDE starts so the download doesn't eat into its
     * run time. The testUi task sets PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD, which stops `Playwright.create()` from
     * installing every browser (about 1.3 GB instead of 0.3 GB). Runs once per JVM; a failed install is retried
     * on the next call.
     */
    fun installBrowser(): Unit = browserInstalled

    private val browserInstalled: Unit by lazy {
        val timeout = E2eConfig.capAtDeadline(INSTALL_TIMEOUT, "the Chromium install")
        val install = Driver.ensureDriverInstalled(emptyMap(), false).createProcessBuilder()
            .apply { command() += listOf("install", "--only-shell", "chromium") }
            .inheritIO()
            .start()
        if (!install.waitFor(timeout.inWholeSeconds, TimeUnit.SECONDS)) {
            install.destroyForcibly()
            error("Chromium install timed out")
        }
        check(install.exitValue() == 0) { "Chromium install failed with exit code ${install.exitValue()}" }
    }

    /**
     * Signs [user] in at [authorizeUrl]; on failure saves a masked screenshot in [reportsDir]. After a refusal,
     * later calls in this JVM fail without trying.
     */
    fun signIn(authorizeUrl: String, user: CCloudUser, reportsDir: Path, env: Map<String, String> = System.getenv()) {
        RejectedLogin.checkNotRejected()
        Playwright.create(playwrightOptions()).use { playwright ->
            playwright.chromium().launch().use { browser ->
                browser.newContext().use { context ->
                    val page = context.newPage()
                    try {
                        completeSignIn(page, authorizeUrl, user, env)
                    } catch (e: Throwable) {
                        // AssertionError is an Error, but not one like OutOfMemoryError that a screenshot can't help
                        if (e is Exception || e is AssertionError) {
                            saveScreenshot(page, user, reportsDir)?.let(e::addSuppressed)
                        }
                        throw e
                    }
                }
            }
        }
    }

    private fun completeSignIn(page: Page, authorizeUrl: String, user: CCloudUser, env: Map<String, String>) {
        // each step gets its budget, or less when the CI job's deadline is nearer, but never 0, which Playwright reads
        // as no timeout
        fun <T> pageStep(name: String, budget: Duration = PAGE_TIMEOUT, block: (timeout: Duration) -> T): T {
            val timeout = E2eConfig.capAtDeadline(budget, "the sign-in step '$name'", env, minimum = 1.seconds)
            page.setDefaultTimeout(timeout.millis)
            return step(name) { block(timeout) }
        }
        pageStep("open the sign-in page") { page.navigate(authorizeUrl) }
        pageStep("enter the email") { page.fill("[name=email]", user.username) }
        pageStep("submit the email") { page.click("[type=submit]") }
        pageStep("enter the password") { page.fill("[name=password]", user.password) }
        // the callback holds its response until the IDE's token exchange ends, so don't wait for that navigation here
        pageStep("submit the password") { page.click("[type=submit]", Page.ClickOptions().setNoWaitAfter(true)) }
        val outcome = pageStep("wait for the IDE's callback page", E2eConfig.timeout(CALLBACK_TIMEOUT, env)) { timeout ->
            awaitOutcome(page, timeout)
        }
        when (outcome) {
            SignInOutcome.COMPLETE -> Unit
            SignInOutcome.FAILED -> throw AssertionError("the IDE's callback page says \"$FAILED\"; see $SCREENSHOT")
            SignInOutcome.REFUSED -> {
                RejectedLogin.record()
                throw AssertionError("the CCloud sign-in page refused the test user's email or password; see $SCREENSHOT")
            }
            SignInOutcome.UNREADABLE -> {
                // it may have been the refusal, and retrying a refused password risks locking the account
                RejectedLogin.record()
                throw AssertionError("the sign-in outcome was gone before it could be read; see $SCREENSHOT")
            }
        }
    }

    /** Waits for the callback page's heading or the sign-in page's refusal, whichever shows first. */
    internal fun awaitOutcome(page: Page, timeout: Duration): SignInOutcome {
        // a hidden match, such as a pre-rendered alert, would otherwise hold the wait until it times out
        val visible = Locator.FilterOptions().setVisible(true)
        val complete = page.locator("h1", Page.LocatorOptions().setHasText(COMPLETE)).filter(visible)
        val failed = page.locator("h1", Page.LocatorOptions().setHasText(FAILED)).filter(visible)
        val refused = page.getByText(REFUSED).filter(visible)
        complete.or(failed).or(refused).first()
            .waitFor(Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(timeout.millis))
        return when {
            refused.count() > 0 -> SignInOutcome.REFUSED
            complete.count() > 0 -> SignInOutcome.COMPLETE
            failed.count() > 0 -> SignInOutcome.FAILED
            else -> SignInOutcome.UNREADABLE
        }
    }

    /** Runs [block], replacing a Playwright failure with one that keeps only its class: no cause, no typed value. */
    internal fun <T> step(name: String, block: () -> T): T =
        try {
            block()
        } catch (e: PlaywrightException) {
            throw AssertionError("CCloud login failed at step '$name' (${e.javaClass.simpleName}); see $SCREENSHOT")
        }

    // returns a value-free failure
    private fun saveScreenshot(page: Page, user: CCloudUser, reportsDir: Path): Throwable? = runCatching {
        page.screenshot(
            Page.ScreenshotOptions()
                .setPath(reportsDir.resolve(SCREENSHOT))
                .setFullPage(true)
                .setTimeout(SCREENSHOT_TIMEOUT.millis)
                .setMask(screenshotMask(page, user)),
        )
    }.exceptionOrNull()?.let { AssertionError("could not save $SCREENSHOT: ${it.javaClass.simpleName}") }

    // both inputs, since the email field may still hold the address, and the email where the page shows it as text
    internal fun screenshotMask(page: Page, user: CCloudUser): List<Locator> =
        listOf(page.locator("[name=email]"), page.locator("[name=password]"), page.getByText(user.username))

    private val Duration.millis: Double get() = inWholeMilliseconds.toDouble()
}
