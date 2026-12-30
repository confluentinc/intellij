package io.confluent.intellijplugin.ccloud.auth

import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.SimpleListCellRenderer
import io.confluent.intellijplugin.ccloud.client.CCloudRestClient
import io.confluent.intellijplugin.ccloud.config.CloudConfig
import io.confluent.intellijplugin.ccloud.fetcher.ControlPlaneFetcherImpl
import io.confluent.intellijplugin.ccloud.model.Organization
import io.confluent.intellijplugin.telemetry.CCloudAuthenticationEvent
import io.confluent.intellijplugin.telemetry.logUsage
import io.confluent.intellijplugin.telemetry.logUser
import io.confluent.intellijplugin.util.KafkaMessagesBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.BindException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Why the session ended, used for notification routing and telemetry. */
enum class SignOutReason(val value: String) {
    /** User clicked sign-out. */
    USER_INITIATED("user_initiated"),
    /** Session reached its end-of-lifetime. */
    SESSION_EXPIRED("session_expired"),
    /** Token refresh exhausted all retry attempts. */
    REFRESH_FAILED("refresh_failed");

    val isSessionExpiry get() = this == SESSION_EXPIRED || this == REFRESH_FAILED
}

/** Where a sign-in or sign-out was triggered from, recorded in telemetry events. */
enum class InvokedPlace(val value: String) {
    WELCOME_PANEL("welcome_panel"),
    SETTINGS_PANEL("settings_panel"),
    TOOL_WINDOW_ACTION("tool_window_action"),
    SESSION_EXPIRED_NOTIFICATION("session_expired_notification"),
    ORGANIZATION_SWITCH("organization_switch"),
}

/**
 * Application-level service for Confluent Cloud authentication.
 * Manages the complete OAuth flow, token management, and background refresh.
 *
 * Usage:
 *  ```
 *  CCloudAuthService.getInstance().signIn(InvokedPlace.WELCOME_PANEL)
 *  CCloudAuthService.getInstance().signOut()
 *  ```
 *
 * @see CCloudOAuthContext
 * @see CCloudTokenRefreshBean
 * @see CCloudTokenStorage
 */
@Service(Service.Level.APP)
class CCloudAuthService(private val scope: CoroutineScope) : Disposable {
    private val logger = thisLogger()

    internal var context: CCloudOAuthContext? = null
    internal var refreshBean: CCloudTokenRefreshBean? = null

    /** Organizations the signed-in user belongs to; empty until [loadOrganizations] completes. */
    @Volatile
    private var organizations: List<Organization> = emptyList()

    /** Callback server for the in-flight sign-in, if any; cleared when that flow ends. */
    @Volatile
    internal var activeCallbackServer: CCloudOAuthCallbackServer? = null

    /** OAuth context of the in-flight sign-in, so a repeated request can reopen the same sign-in URL. */
    private var activeSignInContext: CCloudOAuthContext? = null

    /** Where the in-flight sign-in was triggered from, for the timeout's telemetry. */
    private var activeInvokedPlace: InvokedPlace? = null

    /** The visible "sign-in already in progress" notification, so repeat clicks don't stack copies of it. */
    private var inProgressNotification: Notification? = null

    /** Fires if the in-flight sign-in isn't completed in the browser within [signInTimeout]. */
    @Volatile
    internal var signInTimeoutJob: Job? = null
        private set

    /** Max time to wait for the user to finish signing in via the browser. */
    internal var signInTimeout: Duration = SIGN_IN_TIMEOUT

    internal val authStateListeners = CopyOnWriteArrayList<AuthStateListener>()

    /**
     * Listener for authentication state changes. Callbacks are invoked on the EDT.
     */
    interface AuthStateListener {
        fun onSignedIn(email: String) {}
        fun onSignedOut(reason: SignOutReason) {}

        /** The organization list was loaded, or an organization switch ended (successfully or not). */
        fun onOrganizationsUpdated() {}

        /** The session now belongs to another organization, so resources of the previous one are stale. */
        fun onOrganizationSwitched() {}
    }

    fun addAuthStateListener(listener: AuthStateListener) {
        authStateListeners.add(listener)
    }

    fun removeAuthStateListener(listener: AuthStateListener) {
        authStateListeners.remove(listener)
    }

    /**
     * Start the OAuth sign-in flow.
     * Opens browser for authentication, shows notifications, and notifies listeners on completion.
     *
     * @param invokedPlace telemetry identifier for where sign-in was triggered from
     */
    fun signIn(invokedPlace: InvokedPlace? = null) = startSignIn(CCloudOAuthContext(), invokedPlace)

    /**
     * Start the sign-in described by [oauthContext]. A session that is already active stays in use until this
     * sign-in succeeds, and is kept if it doesn't.
     */
    @Synchronized
    private fun startSignIn(oauthContext: CCloudOAuthContext, invokedPlace: InvokedPlace?) {
        // First attempt wins: replacing the server would invalidate the state of the tab already opened by
        // an earlier click (e.g. a double-click). Don't open another tab either: each visit to the sign-in URL
        // starts a new login transaction that invalidates the older tabs ("Invalid state" on the login page).
        if (activeCallbackServer != null && activeSignInContext != null) {
            logger.info("Sign-in already in progress")
            // The user is clearly still trying, so give them a fresh window to finish in the browser.
            restartSignInTimeout()
            showSignInInProgressNotification()
            return
        }

        logger.info("Starting OAuth sign-in flow")

        lateinit var server: CCloudOAuthCallbackServer
        server = createCallbackServer(
            oauthContext,
            { authenticatedContext ->
                if (!finishIfActive(server)) return@createCallbackServer
                completeSignIn(authenticatedContext)

                // Telemetry: identify user and track sign-in
                val user = authenticatedContext.getUser()
                val domain = user?.email?.substringAfter("@", "")?.ifEmpty { null }

                user?.let {
                    logUser(buildMap {
                        domain?.let { put("ccloudDomain", it) }
                        it.socialConnection?.let { put("ccloudSocialConnection", it) }
                        it.resourceId?.let { put("ccloudUserId", it) }
                    })
                }
                logUsage(CCloudAuthenticationEvent.SignedIn(ccloudUserId = user?.resourceId , ccloudDomain = domain, invokedPlace = invokedPlace?.value))

                notifySignedIn(authenticatedContext.getUserEmail())
                val switchedOrganization = authenticatedContext.targetOrganizationId != null
                if (switchedOrganization) notifyOrganizationSwitched(authenticatedContext)
                loadOrganizations(offerChoice = !switchedOrganization)
            },
            { error ->
                if (!finishIfActive(server)) return@createCallbackServer
                logger.error("Sign-in failed: $error")
                reportSignInFailure(error, error, invokedPlace)
            }
        )

        try {
            server.start()
        } catch (e: BindException) {
            // Expected and user-recoverable (something else holds the port), so warn rather than
            // error to keep it out of Sentry.
            logger.warn("OAuth callback port ${CCloudOAuthConfig.CALLBACK_PORT} already in use", e)
            reportSignInFailure(
                errorType = "Callback port in use: ${e.message}",
                notificationText = KafkaMessagesBundle.message(
                    "confluent.cloud.notification.sign.in.failure.port.in.use",
                    CCloudOAuthConfig.CALLBACK_PORT.toString()
                ),
                invokedPlace = invokedPlace
            )
            return
        } catch (e: Exception) {
            val error = "Failed to start callback server: ${e.message}"
            logger.error(error, e)
            reportSignInFailure(error, error, invokedPlace)
            return
        }
        activeCallbackServer = server
        activeSignInContext = oauthContext
        activeInvokedPlace = invokedPlace
        restartSignInTimeout()
        openBrowser(oauthContext.getSignInUri())
    }

    /** (Re)start the timer for the in-flight attempt; a no-op when there isn't one. */
    @Synchronized
    private fun restartSignInTimeout() {
        val server = activeCallbackServer ?: return
        val invokedPlace = activeInvokedPlace
        cancelSignInTimeout()
        signInTimeoutJob = scope.launch {
            delay(signInTimeout)
            onSignInTimeout(server, invokedPlace)
        }
    }

    /** The user abandoned the browser flow: release the callback port and tell them. */
    internal fun onSignInTimeout(server: CCloudOAuthCallbackServer, invokedPlace: InvokedPlace?) {
        // Claiming the attempt also stops the server, under the same lock as signIn(), so a retry can't slip
        // in between and find the expired listener still holding the callback port.
        if (!finishIfActive(server, fromTimeout = true)) return
        // Expected and user-recoverable, so warn rather than error to keep it out of Sentry.
        logger.warn("Sign-in timed out after $signInTimeout; callback server stopped")
        reportSignInFailure(
            errorType = "Sign-in timed out",
            notificationText = KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.failure.timed.out"),
            invokedPlace = invokedPlace
        )
    }

    internal fun createCallbackServer(
        oauthContext: CCloudOAuthContext,
        onSuccess: (CCloudOAuthContext) -> Unit,
        onError: (String) -> Unit
    ): CCloudOAuthCallbackServer = CCloudOAuthCallbackServer(oauthContext, onSuccess, onError)

    internal fun openBrowser(url: String) = BrowserUtil.browse(url)

    @Synchronized
    private fun stopActiveCallbackServer() {
        cancelSignInTimeout()
        activeCallbackServer?.stop()
        activeCallbackServer = null
        activeSignInContext = null
        activeInvokedPlace = null
        expireInProgressNotification()
    }

    private fun cancelSignInTimeout() {
        signInTimeoutJob?.cancel()
        signInTimeoutJob = null
    }

    /**
     * Stop tracking [server] and release its port if it is still the active attempt. Returns false for a server that was stopped
     * (e.g. on dispose), whose late result must be ignored so it can't sign in (leaking a refresh loop) or
     * report a stale failure.
     *
     * @param fromTimeout true when called by the timeout job itself: it only drops its reference, since
     * cancelling the job that is running this code would make any later suspension throw.
     */
    @Synchronized
    private fun finishIfActive(server: CCloudOAuthCallbackServer, fromTimeout: Boolean = false): Boolean {
        if (activeCallbackServer !== server) {
            logger.info("Ignoring result from inactive sign-in attempt")
            return false
        }
        activeCallbackServer = null
        activeSignInContext = null
        activeInvokedPlace = null
        expireInProgressNotification()
        if (fromTimeout) signInTimeoutJob = null else cancelSignInTimeout()
        // Release the port in the same step that stops tracking the attempt. Otherwise a sign-in started
        // while the result is still being handled (e.g. while the session is saved) finds no active attempt
        // but the old server still bound, and fails with "port in use".
        server.stop()
        return true
    }

    private fun reportSignInFailure(errorType: String, notificationText: String, invokedPlace: InvokedPlace?) {
        logUsage(CCloudAuthenticationEvent.AuthenticationFailed(errorType = errorType, invokedPlace = invokedPlace?.value))
        ApplicationManager.getApplication().invokeLater({
            showSignInFailureNotification(notificationText)
        }, ModalityState.any())
    }

    /**
     * Complete sign-in with an authenticated context.
     * Saves session and starts background refresh.
     * @param authenticatedContext The authenticated context to sign in with
     */
    private fun completeSignIn(authenticatedContext: CCloudOAuthContext) {
        // Signing in to another organization replaces a session that is still being refreshed
        refreshBean?.stop()
        context = authenticatedContext
        organizations = emptyList()
        CCloudTokenStorage.saveSession(authenticatedContext)
        refreshBean = CCloudTokenRefreshBean(
            context = authenticatedContext,
            parentDisposable = this,
            onTerminal = { reason -> signOut(reason = reason) }
        ).also { it.start() }

        logger.info("Signed in as ${authenticatedContext.getUserEmail()}")
    }

    /**
     * Sign out, clear current session and stop refresh.
     * PasswordSafe I/O runs on a background thread; listeners are notified on EDT.
     *
     * @param reason why the session ended — determines which notification is shown:
     *   [SignOutReason.SESSION_EXPIRED] or [SignOutReason.REFRESH_FAILED] show the session-expired notification,
     *   [SignOutReason.USER_INITIATED] (default) shows the standard sign-out notification
     * @param invokedPlace where the user triggered sign-out from; only meaningful for [SignOutReason.USER_INITIATED]
     */
    fun signOut(reason: SignOutReason = SignOutReason.USER_INITIATED, invokedPlace: InvokedPlace? = null) {
        val wasSignedIn = isSignedIn()
        logger.info("Signing out (reason=$reason, wasSignedIn=$wasSignedIn)")

        if (wasSignedIn) {
            logUsage(CCloudAuthenticationEvent.SignedOut(reason = reason.value, invokedPlace = invokedPlace?.value))
        }

        refreshBean?.stop()
        refreshBean = null
        context = null
        organizations = emptyList()

        // PasswordSafe access is a slow operation — run off EDT
        scope.launch(Dispatchers.IO) {
            CCloudTokenStorage.clearSession()
        }

        if (wasSignedIn) {
            // Dispatch to EDT so UI updates work even when triggered from a modal dialog (from Settings)
            ApplicationManager.getApplication().invokeLater({
                authStateListeners.toList().forEach { it.onSignedOut(reason) }
                if (reason.isSessionExpiry) {
                    showSessionExpiredNotification()
                } else {
                    showSignOutNotification()
                }
            }, ModalityState.any())
        }
    }

    /**
     * Load the organizations the signed-in user belongs to, then notify listeners.
     * @param offerChoice whether to offer switching when there is more than one, as Confluent Cloud always
     * signs the user in to their default organization
     */
    fun loadOrganizations(offerChoice: Boolean = false) {
        val activeContext = context ?: return
        scope.launch(Dispatchers.IO) {
            val loaded = try {
                fetchOrganizations()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to load Confluent Cloud organizations: ${e.message}")
                return@launch
            }
            onEdtIfActive(activeContext) {
                organizations = loaded
                authStateListeners.toList().forEach { it.onOrganizationsUpdated() }
                if (offerChoice && loaded.size > 1) showChooseOrganizationNotification()
            }
        }
    }

    internal suspend fun fetchOrganizations(): List<Organization> = ControlPlaneFetcherImpl(
        CCloudRestClient(
            baseUrl = CloudConfig.CONTROL_PLANE_BASE_URL,
            authType = CCloudRestClient.AuthType.CONTROL_PLANE,
            authService = this
        )
    ).getOrganizations()

    /**
     * Switch the session to [organization]. If that fails, the session stays in the current organization. An
     * organization with its own SSO refuses the current login, so signing in to it separately is offered then.
     */
    fun switchOrganization(organization: Organization) {
        val activeContext = context ?: return
        if (organization.id == getOrganizationId()) return

        scope.launch(Dispatchers.IO) {
            val result = activeContext.switchOrganization(organization.id)
            // Signed out in the meantime: don't bring the cleared session back
            if (context !== activeContext) return@launch
            // Even a failed switch may have replaced the refresh token
            CCloudTokenStorage.saveSession(activeContext)

            onEdtIfActive(activeContext) {
                authStateListeners.toList().forEach { it.onOrganizationsUpdated() }
                result.onSuccess {
                    authStateListeners.toList().forEach { it.onOrganizationSwitched() }
                }.onFailure { error ->
                    logger.warn("Failed to switch Confluent Cloud organization: ${error.message}")
                    if (isLoginRefused(error)) {
                        showOrganizationSignInNotification(organization)
                    } else {
                        showSwitchOrganizationFailureNotification(organization, error.message.orEmpty())
                    }
                }
            }
        }
    }

    private fun isLoginRefused(error: Throwable): Boolean =
        error is TokenEndpointException && error.endpoint == TokenEndpoint.CONTROL_PLANE &&
            error.httpStatusCode in setOf(401, 403)

    /** Sign in to [organization] in the browser, with the identity provider connection it uses for this user. */
    internal fun signInToOrganization(organization: Organization) {
        val email = getUserEmail() ?: return
        scope.launch(Dispatchers.IO) {
            val connection = try {
                CCloudOAuthHttpClient.fetchLoginConnection(email, organization.id)
            } catch (e: IOException) {
                logger.warn("Failed to look up the organization's login connection: ${e.javaClass.simpleName}")
                showSwitchOrganizationFailureNotification(
                    organization,
                    KafkaMessagesBundle.message("confluent.cloud.notification.organization.sign.in.lookup.failure")
                )
                return@launch
            }
            startSignIn(CCloudOAuthContext(organization.id, connection), InvokedPlace.ORGANIZATION_SWITCH)
        }
    }

    private fun notifyOrganizationSwitched(activeContext: CCloudOAuthContext) = onEdtIfActive(activeContext) {
        authStateListeners.toList().forEach { it.onOrganizationSwitched() }
    }

    /** Run [action] on the EDT (also under a modal dialog), unless [activeContext]'s session has ended by then. */
    private fun onEdtIfActive(activeContext: CCloudOAuthContext, action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({
            if (context === activeContext) action()
        }, ModalityState.any())
    }

    internal fun notifySignedIn(email: String) {
        // Dispatch to EDT so UI updates work even when triggered from a modal dialog (from Settings)
        ApplicationManager.getApplication().invokeLater({
            authStateListeners.toList().forEach { it.onSignedIn(email) }
            showSignInSuccessNotification(email)
        }, ModalityState.any())
    }

    internal fun showSignInSuccessNotification(email: String) {
        Notifications.Bus.notify(Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.success"),
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.success.text", email),
            NotificationType.INFORMATION
        ))
    }

    internal fun showChooseOrganizationNotification() {
        val notification = Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.organization.choose", getOrganizationName().orEmpty()),
            KafkaMessagesBundle.message("confluent.cloud.notification.organization.choose.text"),
            NotificationType.INFORMATION
        )
        notification.addAction(
            NotificationAction.create(
                KafkaMessagesBundle.message("confluent.cloud.notification.organization.choose.action")
            ) { _, n ->
                n.expire()
                showOrganizationChooser()
            }
        )
        Notifications.Bus.notify(notification)
    }

    private fun showOrganizationChooser() {
        val choices = organizations.ifEmpty { return }
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle(KafkaMessagesBundle.message("confluent.cloud.organization.chooser.title"))
            .setRenderer(SimpleListCellRenderer.create("") { it.displayName })
            .setNamerForFiltering { it.displayName }
            .setSelectedValue(choices.find { it.id == getOrganizationId() }, true)
            .setItemChosenCallback { switchOrganization(it) }
            .createPopup()
            .showInFocusCenter()
    }

    internal fun showOrganizationSignInNotification(organization: Organization) {
        val notification = Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.organization.sign.in", organization.displayName),
            KafkaMessagesBundle.message("confluent.cloud.notification.organization.sign.in.text"),
            NotificationType.WARNING
        )
        notification.addAction(
            NotificationAction.create(KafkaMessagesBundle.message("confluent.cloud.welcome.panel.cta")) { _, n ->
                n.expire()
                signInToOrganization(organization)
            }
        )
        Notifications.Bus.notify(notification)
    }

    internal fun showSwitchOrganizationFailureNotification(organization: Organization, error: String) {
        Notifications.Bus.notify(Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.organization.switch.failure", organization.displayName),
            error,
            NotificationType.ERROR
        ))
    }

    internal fun showSignInFailureNotification(error: String) {
        Notifications.Bus.notify(Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.failure"),
            error,
            NotificationType.ERROR
        ))
    }

    @Synchronized
    internal fun showSignInInProgressNotification() {
        inProgressNotification?.expire()
        val notification = Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.in.progress"),
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.in.progress.text"),
            NotificationType.INFORMATION
        )
        notification.addAction(
            NotificationAction.create(
                KafkaMessagesBundle.message("confluent.cloud.notification.sign.in.in.progress.action")
            ) { _, n ->
                n.expire()
                reopenSignInBrowser()
            }
        )
        inProgressNotification = notification
        Notifications.Bus.notify(notification)
    }

    /** The attempt it referred to is over, so its notification (and Reopen browser action) is stale. */
    private fun expireInProgressNotification() {
        inProgressNotification?.expire()
        inProgressNotification = null
    }

    /**
     * Open the in-flight sign-in URL again, for a user who lost the original tab. If that attempt has since
     * ended there is nothing to reopen: do nothing if it completed (already signed in), otherwise start a
     * fresh one (it failed or timed out). Reopening restarts the timeout, since the user is still signing in.
     */
    internal fun reopenSignInBrowser() {
        val inFlight = synchronized(this) {
            restartSignInTimeout()
            activeSignInContext
        }
        when {
            inFlight != null -> openBrowser(inFlight.getSignInUri())
            !isSignedIn() -> signIn()
        }
    }

    internal fun showSignOutNotification() {
        Notifications.Bus.notify(Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.sign.out"),
            "",
            NotificationType.INFORMATION
        ))
    }

    internal fun showSessionExpiredNotification() {
        val notification = Notification(
            "Kafka Notification",
            KafkaMessagesBundle.message("confluent.cloud.notification.session.expired"),
            KafkaMessagesBundle.message("confluent.cloud.notification.session.expired.text"),
            NotificationType.WARNING
        )
        notification.addAction(
            NotificationAction.create(
                KafkaMessagesBundle.message("confluent.cloud.notification.session.expired.action")
            ) { _, n ->
                n.expire() // Explicitly auto-close notification after sign-in is clicked
                signIn(InvokedPlace.SESSION_EXPIRED_NOTIFICATION)
            }
        )
        Notifications.Bus.notify(notification)
    }

    // State accessors

    fun isSignedIn(): Boolean = context?.getControlPlaneToken() != null

    fun getUserEmail(): String? = context?.getUserEmail()

    fun getOrganizationName(): String? = context?.getCurrentOrganization()?.name

    fun getOrganizationId(): String? = context?.getCurrentOrganization()?.resourceId

    fun getOrganizations(): List<Organization> = organizations

    fun getSessionEndOfLifetime(): Instant? = context?.getEndOfLifetime()

    fun isRefreshRunning(): Boolean = refreshBean?.isRunning() == true

    // Token accessors

    fun getControlPlaneToken(): String? = context?.getControlPlaneToken()?.token

    fun getDataPlaneToken(): String? = context?.getDataPlaneToken()?.token

    /**
     * Get the context for advanced operations (e.g., manual refresh).
     * Prefer using token accessors for normal use.
     */
    fun getContext(): CCloudOAuthContext? = context

    override fun dispose() {
        stopActiveCallbackServer()
        refreshBean?.stop()
        refreshBean = null
        context = null
        // scope is automatically cancelled by the platform when the service is disposed
    }

    companion object {
        private val SIGN_IN_TIMEOUT = 10.minutes

        fun getInstance(): CCloudAuthService = service()
    }
}
