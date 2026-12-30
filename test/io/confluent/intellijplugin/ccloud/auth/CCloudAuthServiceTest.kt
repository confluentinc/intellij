package io.confluent.intellijplugin.ccloud.auth

import com.github.tomakehurst.wiremock.client.WireMock
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.Notifications
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import io.confluent.intellijplugin.ccloud.model.Organization
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import io.confluent.intellijplugin.testutil.wireMockExtension
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.timeout
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.net.BindException
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@TestApplication
class CCloudAuthServiceTest {

    companion object {
        @JvmField
        @RegisterExtension
        val wireMock = wireMockExtension()

        @JvmStatic
        @AfterAll
        fun tearDownAll() {
            clearTokenEndpointProperties()
            System.clearProperty("ccloud.login-realm-uri")
        }
    }

    private lateinit var parentDisposable: Disposable
    private lateinit var authService: CCloudAuthService

    @BeforeEach
    fun setUp() {
        parentDisposable = Disposer.newDisposable("test")
        authService = CCloudAuthService(CoroutineScope(SupervisorJob()))
    }

    @AfterEach
    fun tearDown() {
        authService.dispose()
        Disposer.dispose(parentDisposable)
    }

    @Nested
    @DisplayName("signOut")
    inner class SignOut {

        @Test
        fun `should clear context when signing out`() {
            authService.context = createMockAuthenticatedContext()

            authService.signOut()

            assertNull(authService.getContext())
            assertFalse(authService.isSignedIn())
        }

        @Test
        fun `should stop refresh bean when signing out`() {
            val mockRefreshBean = mock<CCloudTokenRefreshBean> {
                on { isRunning() } doReturn true
            }
            authService.context = createMockAuthenticatedContext()
            authService.refreshBean = mockRefreshBean

            authService.signOut()

            verify(mockRefreshBean).stop()
            assertNull(authService.refreshBean)
        }

        @Test
        fun `should be idempotent when called multiple times`() {
            authService.context = createMockAuthenticatedContext()

            authService.signOut()
            authService.signOut()

            assertNull(authService.getContext())
            assertFalse(authService.isSignedIn())
        }
    }

    @Nested
    @DisplayName("isSignedIn")
    inner class IsSignedIn {

        @Test
        fun `should return false when context is null`() {
            assertFalse(authService.isSignedIn())
        }

        @Test
        fun `should return false when control plane token is null`() {
            val mockContext = mock<CCloudOAuthContext> {
                on { getControlPlaneToken() } doReturn null
            }
            authService.context = mockContext

            assertFalse(authService.isSignedIn())
        }

        @Test
        fun `should return true when control plane token exists`() {
            val mockToken = Token("test_token", Instant.now().plusSeconds(3600))
            val mockContext = mock<CCloudOAuthContext> {
                on { getControlPlaneToken() } doReturn mockToken
            }
            authService.context = mockContext

            assertTrue(authService.isSignedIn())
        }
    }

    @Nested
    @DisplayName("getUserEmail")
    inner class GetUserEmail {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getUserEmail())
        }

        @Test
        fun `should return email from context when signed in`() {
            val mockContext = mock<CCloudOAuthContext> {
                on { getUserEmail() } doReturn "test@example.com"
            }
            authService.context = mockContext

            assertEquals("test@example.com", authService.getUserEmail())
        }
    }

    @Nested
    @DisplayName("getOrganizationName")
    inner class GetOrganizationName {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getOrganizationName())
        }

        @Test
        fun `should return null when organization is null`() {
            val mockContext = mock<CCloudOAuthContext> {
                on { getCurrentOrganization() } doReturn null
            }
            authService.context = mockContext

            assertNull(authService.getOrganizationName())
        }

        @Test
        fun `should return organization name when signed in`() {
            val mockOrg = OrganizationDetails(
                id = "org-123",
                name = "Test Organization",
                resourceId = "org-res-123",
                sso = SsoDetails(enabled = false, mode = "none", vendor = "none")
            )
            val mockContext = mock<CCloudOAuthContext> {
                on { getCurrentOrganization() } doReturn mockOrg
            }
            authService.context = mockContext

            assertEquals("Test Organization", authService.getOrganizationName())
        }
    }

    @Nested
    @DisplayName("isRefreshRunning")
    inner class IsRefreshRunning {

        @Test
        fun `should return false when refresh bean is null`() {
            assertFalse(authService.isRefreshRunning())
        }

        @Test
        fun `should return false when refresh bean is not running`() {
            val mockRefreshBean = mock<CCloudTokenRefreshBean> {
                on { isRunning() } doReturn false
            }
            authService.refreshBean = mockRefreshBean

            assertFalse(authService.isRefreshRunning())
        }

        @Test
        fun `should return true when refresh bean is running`() {
            val mockRefreshBean = mock<CCloudTokenRefreshBean> {
                on { isRunning() } doReturn true
            }
            authService.refreshBean = mockRefreshBean

            assertTrue(authService.isRefreshRunning())
        }
    }

    @Nested
    @DisplayName("getControlPlaneToken")
    inner class GetControlPlaneToken {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getControlPlaneToken())
        }

        @Test
        fun `should return null when token is null`() {
            val mockContext = mock<CCloudOAuthContext> {
                on { getControlPlaneToken() } doReturn null
            }
            authService.context = mockContext

            assertNull(authService.getControlPlaneToken())
        }

        @Test
        fun `should return token string when available`() {
            val mockToken = Token("cp_token_123", Instant.now().plusSeconds(3600))
            val mockContext = mock<CCloudOAuthContext> {
                on { getControlPlaneToken() } doReturn mockToken
            }
            authService.context = mockContext

            assertEquals("cp_token_123", authService.getControlPlaneToken())
        }
    }

    @Nested
    @DisplayName("getDataPlaneToken")
    inner class GetDataPlaneToken {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getDataPlaneToken())
        }

        @Test
        fun `should return null when token is null`() {
            val mockContext = mock<CCloudOAuthContext> {
                on { getDataPlaneToken() } doReturn null
            }
            authService.context = mockContext

            assertNull(authService.getDataPlaneToken())
        }

        @Test
        fun `should return token string when available`() {
            val mockToken = Token("dp_token_456", Instant.now().plusSeconds(3600))
            val mockContext = mock<CCloudOAuthContext> {
                on { getDataPlaneToken() } doReturn mockToken
            }
            authService.context = mockContext

            assertEquals("dp_token_456", authService.getDataPlaneToken())
        }
    }

    @Nested
    @DisplayName("getContext")
    inner class GetContext {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getContext())
        }

        @Test
        fun `should return context when signed in`() {
            val mockContext = createMockAuthenticatedContext()
            authService.context = mockContext

            assertNotNull(authService.getContext())
            assertEquals(mockContext, authService.getContext())
        }
    }

    @Nested
    @DisplayName("dispose")
    inner class Dispose {

        @Test
        fun `should stop refresh bean on dispose`() {
            val mockRefreshBean = mock<CCloudTokenRefreshBean>()
            authService.refreshBean = mockRefreshBean

            authService.dispose()

            verify(mockRefreshBean).stop()
        }

        @Test
        fun `should clear context on dispose`() {
            authService.context = createMockAuthenticatedContext()

            authService.dispose()

            assertNull(authService.context)
        }

        @Test
        fun `should clear refresh bean on dispose`() {
            val mockRefreshBean = mock<CCloudTokenRefreshBean>()
            authService.refreshBean = mockRefreshBean

            authService.dispose()

            assertNull(authService.refreshBean)
        }

        @Test
        fun `should be safe to dispose when nothing is initialized`() {
            authService.dispose()

            assertNull(authService.getContext())
            assertFalse(authService.isRefreshRunning())
        }
    }

    @Nested
    @DisplayName("getSessionEndOfLifetime")
    inner class GetSessionEndOfLifetime {

        @Test
        fun `should return null when not signed in`() {
            assertNull(authService.getSessionEndOfLifetime())
        }

        @Test
        fun `should return end of lifetime from context`() {
            val expectedInstant = Instant.now().plusSeconds(7200)
            val mockContext = mock<CCloudOAuthContext> {
                on { getEndOfLifetime() } doReturn expectedInstant
            }
            authService.context = mockContext

            assertEquals(expectedInstant, authService.getSessionEndOfLifetime())
        }
    }

    @Nested
    @DisplayName("addAuthStateListener / removeAuthStateListener")
    inner class AuthStateListenerRegistration {

        @Test
        fun `should add listener`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()

            authService.addAuthStateListener(listener)

            assertTrue(authService.authStateListeners.contains(listener))
        }

        @Test
        fun `should remove listener`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            authService.addAuthStateListener(listener)

            authService.removeAuthStateListener(listener)

            assertFalse(authService.authStateListeners.contains(listener))
        }

        @Test
        fun `should only remove specified listener`() {
            val listener1 = mock<CCloudAuthService.AuthStateListener>()
            val listener2 = mock<CCloudAuthService.AuthStateListener>()
            authService.addAuthStateListener(listener1)
            authService.addAuthStateListener(listener2)

            authService.removeAuthStateListener(listener1)

            assertFalse(authService.authStateListeners.contains(listener1))
            assertTrue(authService.authStateListeners.contains(listener2))
        }
    }

    @Nested
    @DisplayName("auth state listener and notification dispatch")
    inner class AuthStateListenerDispatch {

        private lateinit var spyService: CCloudAuthService

        @BeforeEach
        fun setUpSpy() {
            spyService = spy(CCloudAuthService(CoroutineScope(SupervisorJob())))
            doNothing().whenever(spyService).showSignOutNotification()
            doNothing().whenever(spyService).showSessionExpiredNotification()
            doNothing().whenever(spyService).showSignInSuccessNotification(any())
        }

        @AfterEach
        fun tearDownSpy() {
            spyService.dispose()
        }

        @Test
        fun `should notify listener and show notification on sign in`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)

            spyService.notifySignedIn("test@example.com")
            SwingUtilities.invokeAndWait {}

            verify(listener).onSignedIn("test@example.com")
            verify(spyService).showSignInSuccessNotification("test@example.com")
        }

        @Test
        fun `should notify listener and show notification on sign out`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut()
            SwingUtilities.invokeAndWait {}

            verify(listener).onSignedOut(any())
            verify(spyService).showSignOutNotification()
        }

        @Test
        fun `should not notify on sign out when not signed in`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)

            spyService.signOut()
            SwingUtilities.invokeAndWait {}

            verify(listener, never()).onSignedOut(any())
            verify(spyService, never()).showSignOutNotification()
        }

        @Test
        fun `should notify multiple listeners`() {
            val listener1 = mock<CCloudAuthService.AuthStateListener>()
            val listener2 = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener1)
            spyService.addAuthStateListener(listener2)
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut()
            SwingUtilities.invokeAndWait {}

            verify(listener1).onSignedOut(any())
            verify(listener2).onSignedOut(any())
        }

        @Test
        fun `should not notify removed listener on sign out`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)
            spyService.removeAuthStateListener(listener)
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut()
            SwingUtilities.invokeAndWait {}

            verify(listener, never()).onSignedOut(any())
        }

        @Test
        fun `should not notify removed listener on sign in`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)
            spyService.removeAuthStateListener(listener)

            spyService.notifySignedIn("test@example.com")
            SwingUtilities.invokeAndWait {}

            verify(listener, never()).onSignedIn(any())
        }

        @Test
        fun `should only notify once during idempotent sign out`() {
            val listener = mock<CCloudAuthService.AuthStateListener>()
            spyService.addAuthStateListener(listener)
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut()
            spyService.signOut()
            SwingUtilities.invokeAndWait {}

            verify(listener, times(1)).onSignedOut(any())
            verify(spyService, times(1)).showSignOutNotification()
        }

        @Test
        fun `should show session expired notification when reason is session_expired`() {
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut(reason = SignOutReason.SESSION_EXPIRED)
            SwingUtilities.invokeAndWait {}

            verify(spyService).showSessionExpiredNotification()
            verify(spyService, never()).showSignOutNotification()
        }

        @Test
        fun `should show session expired notification when reason is refresh_failed`() {
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut(reason = SignOutReason.REFRESH_FAILED)
            SwingUtilities.invokeAndWait {}

            verify(spyService).showSessionExpiredNotification()
            verify(spyService, never()).showSignOutNotification()
        }

        @Test
        fun `should show regular sign out notification for user initiated sign out`() {
            spyService.context = createMockAuthenticatedContext()

            spyService.signOut(reason = SignOutReason.USER_INITIATED)
            SwingUtilities.invokeAndWait {}

            verify(spyService).showSignOutNotification()
            verify(spyService, never()).showSessionExpiredNotification()
        }
    }

    @Nested
    @DisplayName("signIn idempotency / failure handling")
    inner class SignInIdempotencyAndFailureHandling {

        private lateinit var spyService: CCloudAuthService
        private val successCallbacks = mutableListOf<(CCloudOAuthContext) -> Unit>()
        private val errorCallbacks = mutableListOf<(String) -> Unit>()

        @BeforeEach
        fun setUpSpy() {
            spyService = spy(CCloudAuthService(CoroutineScope(SupervisorJob())))
            doNothing().whenever(spyService).openBrowser(any())
            doNothing().whenever(spyService).showSignInFailureNotification(any())
            runBlocking { doReturn(emptyList<Organization>()).whenever(spyService).fetchOrganizations() }
            doNothing().whenever(spyService).showSignInInProgressNotification()
        }

        @AfterEach
        fun tearDownSpy() {
            Disposer.dispose(spyService)
        }

        /** Make successive [CCloudAuthService.signIn] calls create [servers] in order, capturing their callbacks. */
        private fun stubServers(vararg servers: CCloudOAuthCallbackServer) {
            val queue = servers.toMutableList()
            doAnswer {
                successCallbacks.add(it.getArgument(1))
                errorCallbacks.add(it.getArgument(2))
                queue.removeAt(0)
            }.whenever(spyService).createCallbackServer(any(), any(), any())
        }

        @Test
        fun `should reuse the in-flight attempt without opening another browser tab on a repeated sign-in`() {
            val firstServer = mock<CCloudOAuthCallbackServer>()
            stubServers(firstServer, mock())

            spyService.signIn()
            spyService.signIn()
            spyService.signIn()

            // Replacing the server would invalidate the state of the first tab, and a second tab would
            // invalidate the first one's login transaction on the identity provider.
            verify(spyService, times(1)).createCallbackServer(any(), any(), any())
            verify(firstServer, never()).stop()
            assertEquals(firstServer, spyService.activeCallbackServer)
            verify(spyService, times(1)).openBrowser(any())
            verify(spyService, times(2)).showSignInInProgressNotification()
        }

        @Test
        fun `should reopen the original sign-in URL when asked to`() {
            stubServers(mock())

            spyService.signIn()
            spyService.reopenSignInBrowser()

            val urls = argumentCaptor<String>()
            verify(spyService, times(2)).openBrowser(urls.capture())
            assertEquals(urls.firstValue, urls.secondValue)
        }

        @Test
        fun `should sign in and clear the attempt when the active server reports success`() {
            val server = mock<CCloudOAuthCallbackServer>()
            stubServers(server)
            doNothing().whenever(spyService).notifySignedIn(any())
            val authenticated = createMockAuthenticatedContext()
            whenever(authenticated.getUser()).thenReturn(
                UserDetails(id = "u-1", email = "test@example.com", resourceId = "u-abc", socialConnection = "google-oauth2")
            )

            spyService.signIn()
            successCallbacks.first()(authenticated)

            assertEquals(authenticated, spyService.getContext())
            assertNotNull(spyService.refreshBean)
            assertNull(spyService.activeCallbackServer)
            // The port must be released as soon as the attempt is claimed, not after the result is handled.
            verify(server).stop()
            verify(spyService).notifySignedIn("test@example.com")
        }

        @Test
        fun `should report the failure and clear the attempt when the active server reports an error`() {
            stubServers(mock())

            spyService.signIn()
            LoggedErrorProcessor.executeAndReturnLoggedError { errorCallbacks.first()("access_denied") }
            SwingUtilities.invokeAndWait {}

            assertNull(spyService.activeCallbackServer)
            verify(spyService).showSignInFailureNotification("access_denied")
        }

        @Test
        fun `should post an in-progress notification whose action reopens the sign-in URL`() {
            stubServers(mock())
            doCallRealMethod().whenever(spyService).showSignInInProgressNotification()
            val posted = mutableListOf<Notification>()
            val connection = ApplicationManager.getApplication().messageBus.connect()
            connection.subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    posted.add(notification)
                }
            })

            try {
                spyService.signIn()
                spyService.signIn()
                val notification = posted.single { it.content.contains("browser window") }
                val action = notification.actions.single() as NotificationAction
                action.actionPerformed(TestActionEvent.createTestEvent(), notification)
            } finally {
                connection.disconnect()
            }

            verify(spyService, times(2)).openBrowser(any())
        }

        @Test
        fun `should show a single in-progress notification and expire it when the attempt ends`() {
            stubServers(mock())
            doNothing().whenever(spyService).notifySignedIn(any())
            doCallRealMethod().whenever(spyService).showSignInInProgressNotification()
            val posted = mutableListOf<Notification>()
            val connection = ApplicationManager.getApplication().messageBus.connect()
            connection.subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    posted.add(notification)
                }
            })

            try {
                spyService.signIn()
                spyService.signIn()
                spyService.signIn()
                val inProgress = posted.filter { it.content.contains("browser window") }
                assertEquals(2, inProgress.size)
                assertTrue(inProgress.first().isExpired, "a repeat click must replace the earlier notification")
                assertFalse(inProgress.last().isExpired)

                successCallbacks.first()(createMockAuthenticatedContext())

                assertTrue(inProgress.last().isExpired, "ending the attempt must expire the notification")
            } finally {
                connection.disconnect()
            }
        }

        @Test
        fun `should start a fresh attempt when asked to reopen after the attempt has ended`() {
            val secondServer = mock<CCloudOAuthCallbackServer>()
            stubServers(mock(), secondServer)

            spyService.signIn()
            LoggedErrorProcessor.executeAndReturnLoggedError { errorCallbacks.first()("denied") }
            SwingUtilities.invokeAndWait {}
            spyService.reopenSignInBrowser()

            assertEquals(secondServer, spyService.activeCallbackServer)
            verify(secondServer).start()
            verify(spyService, times(2)).openBrowser(any())
        }

        @Test
        fun `should do nothing when asked to reopen after sign-in has completed`() {
            stubServers(mock())
            doNothing().whenever(spyService).notifySignedIn(any())

            spyService.signIn()
            successCallbacks.first()(createMockAuthenticatedContext())
            spyService.reopenSignInBrowser()

            verify(spyService, times(1)).createCallbackServer(any(), any(), any())
            verify(spyService, times(1)).openBrowser(any())
        }

        @Test
        fun `should start a new attempt once the previous one has finished`() {
            val secondServer = mock<CCloudOAuthCallbackServer>()
            stubServers(mock(), secondServer)

            spyService.signIn()
            LoggedErrorProcessor.executeAndReturnLoggedError { errorCallbacks.first()("denied") }
            SwingUtilities.invokeAndWait {}
            spyService.signIn()

            assertEquals(secondServer, spyService.activeCallbackServer)
            verify(secondServer).start()
        }

        @Test
        fun `should open the sign-in URL in the browser after starting the server`() {
            stubServers(mock())

            spyService.signIn()

            verify(spyService).openBrowser(argThat { startsWith(CCloudOAuthConfig.CCLOUD_OAUTH_AUTHORIZE_URI) })
        }

        @Test
        fun `should show port-in-use notification and not open the browser when the port is taken`() {
            val server = mock<CCloudOAuthCallbackServer> {
                on { start() } doThrow BindException("Address already in use")
            }
            stubServers(server)

            // Logged at warn (not error), so this does not trip the test logger / Sentry.
            spyService.signIn()
            SwingUtilities.invokeAndWait {}

            assertNull(spyService.activeCallbackServer)
            verify(spyService, never()).openBrowser(any())
            verify(spyService).showSignInFailureNotification(
                argThat { contains(CCloudOAuthConfig.CALLBACK_PORT.toString()) }
            )
        }

        @Test
        fun `should ignore a late failure after the service is disposed`() {
            val server = mock<CCloudOAuthCallbackServer>()
            stubServers(server)

            spyService.signIn()
            spyService.dispose()
            errorCallbacks.first()("late")
            SwingUtilities.invokeAndWait {}

            verify(server).stop()
            assertNull(spyService.activeCallbackServer)
            verify(spyService, never()).showSignInFailureNotification(any())
        }

        @Test
        fun `should ignore a late success after the service is disposed`() {
            stubServers(mock())

            spyService.signIn()
            spyService.dispose()
            successCallbacks.first()(createMockAuthenticatedContext())

            assertNull(spyService.getContext(), "a stopped attempt must not sign in")
            assertNull(spyService.refreshBean)
        }

        @Test
        fun `should report failure and not open the browser when the server fails to start`() {
            val server = mock<CCloudOAuthCallbackServer> {
                on { start() } doThrow IllegalStateException("boom")
            }
            stubServers(server)

            // Unexpected startup failures are logged at error; swallow it so the test logger doesn't fail the test.
            LoggedErrorProcessor.executeAndReturnLoggedError { spyService.signIn() }
            SwingUtilities.invokeAndWait {}

            assertNull(spyService.activeCallbackServer)
            verify(spyService, never()).openBrowser(any())
            verify(spyService).showSignInFailureNotification(argThat { contains("boom") })
        }
    }

    @Nested
    @DisplayName("signIn timeout")
    inner class SignInTimeout {

        private lateinit var spyService: CCloudAuthService
        private val successCallbacks = mutableListOf<(CCloudOAuthContext) -> Unit>()

        // The real 10-minute timer stays armed in these tests; the expiry is driven through onSignInTimeout so
        // nothing depends on wall-clock timing.
        @BeforeEach
        fun setUpSpy() {
            spyService = spy(CCloudAuthService(CoroutineScope(SupervisorJob())))
            doNothing().whenever(spyService).openBrowser(any())
            doNothing().whenever(spyService).showSignInFailureNotification(any())
            runBlocking { doReturn(emptyList<Organization>()).whenever(spyService).fetchOrganizations() }
            doNothing().whenever(spyService).showSignInInProgressNotification()
        }

        @AfterEach
        fun tearDownSpy() {
            Disposer.dispose(spyService)
        }

        private fun stubServers(vararg servers: CCloudOAuthCallbackServer) {
            val queue = servers.toMutableList()
            doAnswer {
                successCallbacks.add(it.getArgument(1))
                queue.removeAt(0)
            }.whenever(spyService).createCallbackServer(any(), any(), any())
        }

        @Test
        fun `should arm the real timeout when sign-in starts`() {
            stubServers(mock())

            spyService.signIn()

            assertTrue(spyService.signInTimeoutJob?.isActive == true)
        }

        @Test
        fun `should fire the timeout after the configured delay`() {
            val server = mock<CCloudOAuthCallbackServer>()
            stubServers(server)
            spyService.signInTimeout = 50.milliseconds

            spyService.signIn()

            // Only waits for the timer to fire, so a slow runner can't make this fail.
            verify(spyService, timeout(5_000)).showSignInFailureNotification(argThat { contains("timed out") })
            verify(server).stop()
            assertNull(spyService.activeCallbackServer)
        }

        @Test
        fun `should stop the callback server once and show a timed-out notification on expiry`() {
            val server = mock<CCloudOAuthCallbackServer>()
            stubServers(server)
            spyService.signIn()

            spyService.onSignInTimeout(server, null)
            SwingUtilities.invokeAndWait {}

            verify(server, times(1)).stop()
            assertNull(spyService.activeCallbackServer)
            verify(spyService).showSignInFailureNotification(argThat { contains("timed out") })
        }

        @Test
        fun `should cancel the timeout when sign-in completes`() {
            stubServers(mock())
            doNothing().whenever(spyService).notifySignedIn(any())

            spyService.signIn()
            val job = spyService.signInTimeoutJob!!
            successCallbacks.first()(createMockAuthenticatedContext())

            assertTrue(job.isCancelled, "a finished attempt must not time out later")
            assertNull(spyService.signInTimeoutJob)
        }

        @Test
        fun `should restart the timeout when sign-in is requested again while in progress`() {
            stubServers(mock())

            spyService.signIn()
            val first = spyService.signInTimeoutJob!!
            spyService.signIn()

            assertTrue(first.isCancelled)
            assertTrue(spyService.signInTimeoutJob!!.isActive)
            assertNotSame(first, spyService.signInTimeoutJob)
        }

        @Test
        fun `should restart the timeout when the browser is reopened`() {
            stubServers(mock())

            spyService.signIn()
            val first = spyService.signInTimeoutJob!!
            spyService.reopenSignInBrowser()

            assertTrue(first.isCancelled)
            assertTrue(spyService.signInTimeoutJob!!.isActive)
        }

        @Test
        fun `should ignore a stale timeout from an attempt that already finished`() {
            val server = mock<CCloudOAuthCallbackServer>()
            stubServers(server)
            doNothing().whenever(spyService).notifySignedIn(any())
            spyService.signIn()
            successCallbacks.first()(createMockAuthenticatedContext())

            spyService.onSignInTimeout(server, null)
            SwingUtilities.invokeAndWait {}

            verify(spyService, never()).showSignInFailureNotification(any())
        }

        @Test
        fun `should start a fresh attempt when sign-in is retried after a timeout`() {
            val firstServer = mock<CCloudOAuthCallbackServer>()
            val secondServer = mock<CCloudOAuthCallbackServer>()
            stubServers(firstServer, secondServer)

            spyService.signIn()
            spyService.onSignInTimeout(firstServer, null)
            spyService.signIn()

            // The expired attempt must not be reused: its server is stopped and the port is free for a new one.
            verify(firstServer).stop()
            verify(secondServer).start()
            assertEquals(secondServer, spyService.activeCallbackServer)
        }
    }

    @Nested
    @DisplayName("organizations")
    inner class Organizations {

        private val currentOrg = Organization("org-res-123", "Test Org")
        private val otherOrg = Organization("org-res-456", "Other Org")
        private val listener = mock<CCloudAuthService.AuthStateListener>()
        private lateinit var spyService: CCloudAuthService
        private lateinit var context: CCloudOAuthContext

        @BeforeEach
        fun setUpSpy() {
            spyService = spy(CCloudAuthService(CoroutineScope(SupervisorJob())))
            doNothing().whenever(spyService).showSwitchOrganizationFailureNotification(any(), any())
            context = createMockAuthenticatedContext()
            spyService.context = context
            spyService.addAuthStateListener(listener)
        }

        @AfterEach
        fun tearDownSpy() {
            Disposer.dispose(spyService)
        }

        private fun stubOrganizations(vararg organizations: Organization) = runBlocking {
            doReturn(organizations.toList()).whenever(spyService).fetchOrganizations()
        }

        @Test
        fun `should load organizations and notify listeners`() {
            stubOrganizations(currentOrg, otherOrg)

            spyService.loadOrganizations()

            verify(listener, timeout(5_000)).onOrganizationsUpdated()
            assertEquals(listOf(currentOrg, otherOrg), spyService.getOrganizations())
        }

        @Test
        fun `should keep known organizations that a later login doesn't list`() {
            stubOrganizations(currentOrg, otherOrg)
            spyService.loadOrganizations()
            verify(listener, timeout(5_000)).onOrganizationsUpdated()

            stubOrganizations(otherOrg)
            spyService.loadOrganizations()

            verify(listener, timeout(5_000).times(2)).onOrganizationsUpdated()
            assertEquals(setOf(currentOrg, otherOrg), spyService.getOrganizations().toSet())
        }

        @Test
        fun `should clear organizations on sign out`() {
            stubOrganizations(currentOrg, otherOrg)
            spyService.loadOrganizations()
            verify(listener, timeout(5_000)).onOrganizationsUpdated()

            spyService.signOut()

            assertTrue(spyService.getOrganizations().isEmpty())
        }

        @Test
        fun `should notify listeners after a successful switch`() {
            val switched = realContextReturning("control-plane-session-other-org.json")
            spyService.context = switched

            spyService.switchOrganization(otherOrg)

            verify(listener, timeout(5_000)).onOrganizationSwitched()
            verify(listener).onOrganizationsUpdated()
            assertEquals("Other Org", spyService.getOrganizationName())
        }

        @Test
        fun `should report a failed switch and stay signed in`() {
            val refusing = realContextReturning("control-plane-session-success.json")
            spyService.context = refusing

            spyService.switchOrganization(otherOrg)

            verify(spyService, timeout(5_000)).showSwitchOrganizationFailureNotification(argThat { this == otherOrg }, any())
            verify(listener).onOrganizationsUpdated()
            verify(listener, never()).onOrganizationSwitched()
            assertTrue(spyService.isSignedIn())
            assertEquals("Test Org", spyService.getOrganizationName())
        }

        @Test
        fun `should ignore a switch to the current organization`() {
            spyService.switchOrganization(currentOrg)

            runBlocking { verify(context, never()).switchOrganization(any()) }
        }

        @Test
        fun `should open the browser when the organization refuses the current login`() {
            doNothing().whenever(spyService).signInToOrganization(any())
            spyService.context = realContextReturning("control-plane-session-success.json")
            wireMock.stubTokenEndpointFailure("/api/sessions", 403, "control-plane-unauthorized.json")

            spyService.switchOrganization(otherOrg)

            verify(spyService, timeout(5_000)).signInToOrganization(argThat { this == otherOrg })
            verify(spyService, never()).showSwitchOrganizationFailureNotification(any(), any())
            assertEquals("Test Org", spyService.getOrganizationName())
        }

        @Test
        fun `choosing another organization should replace an unfinished organization sign-in`() {
            doNothing().whenever(spyService).openBrowser(any())
            val first = mock<CCloudOAuthCallbackServer>()
            val second = mock<CCloudOAuthCallbackServer>()
            doReturn(first).doReturn(second).whenever(spyService).createCallbackServer(any(), any(), any())
            stubLoginRealm(200, "login-realm-sso.json")

            spyService.signInToOrganization(otherOrg)
            verify(second, never()).start()
            verify(first, timeout(5_000)).start()
            verify(spyService, timeout(5_000)).openBrowser(any())
            spyService.signInToOrganization(Organization("org-res-789", "Third Org"))

            verify(second, timeout(5_000)).start()
            verify(first).stop()
        }

        @Test
        fun `should sign in through the organization's connection and replace the session only on success`() {
            stubOrganizations(currentOrg, otherOrg)
            doNothing().whenever(spyService).openBrowser(any())
            doNothing().whenever(spyService).showSignInSuccessNotification(any())
            lateinit var signInContext: CCloudOAuthContext
            lateinit var onSuccess: (CCloudOAuthContext) -> Unit
            doAnswer {
                signInContext = it.getArgument(0)
                onSuccess = it.getArgument(1)
                mock<CCloudOAuthCallbackServer>()
            }.whenever(spyService).createCallbackServer(any(), any(), any())
            val oldBean = mock<CCloudTokenRefreshBean>()
            spyService.refreshBean = oldBean
            stubLoginRealm(200, "login-realm-sso.json")

            spyService.signInToOrganization(otherOrg)

            verify(spyService, timeout(5_000)).openBrowser(argThat { contains("&connection=other-org-sso") })
            assertEquals(otherOrg.id, signInContext.targetOrganizationId)
            assertEquals(context, spyService.getContext(), "the session must stay until the sign-in succeeds")
            verify(oldBean, never()).stop()

            onSuccess(createMockAuthenticatedContext(targetOrganizationId = otherOrg.id))

            verify(oldBean).stop()
            verify(listener, timeout(5_000)).onOrganizationSwitched()
            verify(listener, timeout(5_000)).onOrganizationsUpdated()
        }

        @Test
        fun `should not open the browser when the login connection lookup fails`() {
            stubLoginRealm(500, "login-realm-sso.json")

            spyService.signInToOrganization(otherOrg)

            verify(spyService, timeout(5_000)).showSwitchOrganizationFailureNotification(any(), any())
            verify(spyService, never()).openBrowser(any())
        }

        private fun stubLoginRealm(status: Int, fixture: String) {
            System.setProperty("ccloud.login-realm-uri", "${wireMock.baseUrl()}/api/login/realm")
            wireMock.stubFor(
                WireMock.get(WireMock.urlPathEqualTo("/api/login/realm"))
                    .withQueryParam("email", WireMock.equalTo("test@example.com"))
                    .withQueryParam("org_resource_id", WireMock.matching("org-res-.+"))
                    .willReturn(WireMock.aResponse().withStatus(status).withBody(ccloudAuthFixture(fixture)))
            )
        }

        /** A signed-in context whose next session exchange answers with [sessionFixture]. */
        private fun realContextReturning(sessionFixture: String): CCloudOAuthContext {
            wireMock.stubTokenEndpointsSuccess()
            pointTokenEndpointsAt(wireMock.baseUrl())
            val signedIn = CCloudOAuthContext()
            runBlocking { signedIn.createTokensFromAuthorizationCode("code") }
            wireMock.stubTokenEndpointsSuccess(sessionFixture = sessionFixture)
            return signedIn
        }
    }

    // Helper

    private fun createMockAuthenticatedContext(targetOrganizationId: String? = null): CCloudOAuthContext {
        val mockToken = Token("test_token", Instant.now().plusSeconds(3600))
        return mock {
            on { getControlPlaneToken() } doReturn mockToken
            on { getDataPlaneToken() } doReturn mockToken
            on { getUserEmail() } doReturn "test@example.com"
            on { this.targetOrganizationId } doReturn targetOrganizationId
            on { getCurrentOrganization() } doReturn OrganizationDetails(
                id = "org-123",
                name = "Test Org",
                resourceId = "org-res-123",
                sso = SsoDetails(enabled = false, mode = "none", vendor = "none")
            )
        }
    }
}
