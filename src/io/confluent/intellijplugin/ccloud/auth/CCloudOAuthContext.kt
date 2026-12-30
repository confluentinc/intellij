package io.confluent.intellijplugin.ccloud.auth

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.util.io.HttpRequests
import io.confluent.intellijplugin.ccloud.auth.CCloudOAuthHttpClient.HttpResponseWithHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * OAuth-based authentication flow with Confluent Cloud API.
 * Manages refresh token, control plane token, and data plane token.
 *
 * @property targetOrganizationId Resource ID of the organization to sign in to, or null for the user's default one
 * @param connection Identity provider connection to sign in with, or null to let the login page decide
 */
class CCloudOAuthContext(
    val targetOrganizationId: String? = null,
    private val connection: String? = null
) {

    val oauthState: String = randomBase64(OAUTH_STATE_LENGTH)
    val codeVerifier: String = randomBase64(CODE_VERIFIER_LENGTH)
    val codeChallenge: String = sha256Base64(codeVerifier)

    companion object {
        private const val CODE_VERIFIER_LENGTH = 32
        private const val OAUTH_STATE_LENGTH = 32
        private const val UNKNOWN_EMAIL = "UNKNOWN"

        private val secureRandom = SecureRandom()
        private val base64Encoder = Base64.getUrlEncoder().withoutPadding()

        private fun randomBase64(bytes: Int): String =
            ByteArray(bytes).also { secureRandom.nextBytes(it) }.let { base64Encoder.encodeToString(it) }

        private fun sha256Base64(input: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.US_ASCII))
                .let { base64Encoder.encodeToString(it) }
    }

    /** Immutable snapshot; readers take one `get()` and need no lock. */
    private val tokens = AtomicReference(Tokens())

    /**
     * Serializes the suspend operations that talk to the token endpoints (sign-in, refresh,
     * auth-status check), so a refresh token is never used by two exchanges at once. A coroutine
     * [Mutex] rather than a thread-owned lock because these calls suspend into `Dispatchers.IO` and
     * may resume on another thread. Not reentrant: a guarded method must not call another one.
     * [withLock] releases it if the caller is cancelled (e.g. a sign-in that times out).
     */
    private val exchangeMutex = Mutex()

    private val logger = thisLogger()

    // Public accessors
    fun getRefreshToken(): Token? = tokens.get().refreshToken
    fun getControlPlaneToken(): Token? = tokens.get().controlPlaneToken
    fun getDataPlaneToken(): Token? = tokens.get().dataPlaneToken
    fun getEndOfLifetime(): Instant? = tokens.get().endOfLifetime
    fun getUser(): UserDetails? = tokens.get().user
    fun getCurrentOrganization(): OrganizationDetails? = tokens.get().organization
    fun getErrors(): AuthErrors = tokens.get().errors
    fun getFailedTokenRefreshAttempts(): Int = tokens.get().failedTokenRefreshAttempts

    fun getUserEmail(): String = getUser()?.email ?: UNKNOWN_EMAIL

    /**
     * Earliest token expiry. Refreshes are scheduled from each token's earlier [Token.refreshAt].
     * @return The earliest token expiry time, or null if no tokens are present.
     */
    fun expiresAt(): Instant? = tokens.get().expiresAt()

    /**
     * Earliest token refresh point (70 to 90% of its lifetime, see [Token.issued]).
     * @return The earliest refresh point, or null if no tokens are present.
     */
    fun refreshAt(): Instant? = tokens.get().refreshAt()

    fun hasReachedEndOfLifetime(): Boolean = tokens.get().hasReachedEndOfLifetime()

    fun hasNonTransientError(): Boolean = tokens.get().errors.hasNonTransientErrors()

    /**
     * True when the last refresh failed, or when a token's refresh point (70 to 90% of its lifetime,
     * see [Token.issued]) falls before the next scheduled check, unless the session has ended or hit a
     * non-transient error.
     *
     * A failed refresh stays due on its own, because a refresh can fail partway: after the control-plane
     * token is replaced and the data-plane exchange fails, no refresh point may be near, and the retry
     * would otherwise wait minutes instead of following the backoff. Refreshing on the check before a
     * refresh point, not the one after, means a refresh never starts later than 90% of the lifetime.
     */
    fun shouldAttemptTokenRefresh(): Boolean = shouldAttemptTokenRefresh(Instant.now())

    /** [shouldAttemptTokenRefresh] as of [now] (visible for tests). */
    internal fun shouldAttemptTokenRefresh(now: Instant): Boolean {
        val snapshot = tokens.get()
        val nextExecution = now.plusSeconds(CCloudOAuthConfig.CHECK_TOKEN_EXPIRATION_INTERVAL.inWholeSeconds)

        return (snapshot.failedTokenRefreshAttempts > 0 || snapshot.isRefreshDueBefore(nextExecution))
                && !snapshot.hasReachedEndOfLifetime(now)
                && !snapshot.errors.hasNonTransientErrors()
    }

    fun getSignInUri(): String = buildString {
        append(CCloudOAuthConfig.CCLOUD_OAUTH_AUTHORIZE_URI)
        append("?response_type=code")
        append("&code_challenge_method=S256")
        append("&code_challenge=$codeChallenge")
        append("&state=$oauthState")
        append("&client_id=${CCloudOAuthConfig.CCLOUD_OAUTH_CLIENT_ID}")
        append("&redirect_uri=${encode(CCloudOAuthConfig.CCLOUD_OAUTH_REDIRECT_URI)}")
        append("&scope=${encode(CCloudOAuthConfig.CCLOUD_OAUTH_SCOPE)}")
        connection?.let { append("&connection=${encode(it)}") }
    }

    // Token Exchange Methods

    /**
     * Creates a fully authenticated CCloudOAuthContext using the authorization code passed from the redirect_uri callback.
     * @param authorizationCode The authorization code received from Confluent Cloud
     * @param organizationId The Confluent Cloud organization ID
     * @return If successful, returns a CCloudOAuthContext with up-to-date refresh, control plane,
     * and data plane tokens. If not successful, returns a failed Result holding the cause of the failure.
     */
    suspend fun createTokensFromAuthorizationCode(
        authorizationCode: String,
        organizationId: String? = targetOrganizationId
    ): Result<CCloudOAuthContext> = exchangeMutex.withLock {
        runCatchingNonCancellation {
            // Set absolute lifetime on fresh sign-in
            tokens.updateAndGet { oldTokens ->
                oldTokens.withEndOfLifetime(
                    Instant.now()
                        .plusSeconds(CCloudOAuthConfig.CCLOUD_REFRESH_TOKEN_ABSOLUTE_LIFETIME.inWholeSeconds)
                )
            }

            processTokenExchangeResponse(exchangeAuthorizationCode(authorizationCode), organizationId)
            targetOrganizationId?.let { checkCurrentOrganization(it) }
        }.onSuccess {
            // Reset any existing errors and the refresh failure count (and so the backoff)
            tokens.updateAndGet { oldTokens ->
                oldTokens.withSuccessfulTokenRefreshAttempt().let {
                    it.withErrors(it.errors.withoutSignIn())
                }
            }
        }.onFailure { failure ->
            tokens.updateAndGet { oldTokens ->
                oldTokens.withErrors(oldTokens.errors.withSignIn(failure.message ?: "Unknown error"))
            }
        }.map { this }
    }

    /**
     * Refreshes all tokens using refresh_token (refresh token, control plane
     * token, and data plane token). Starts by exchanging the refresh token for an ID token, which then gets
     * exchanged for the control plane token, and finally for the data plane token. The refresh token implicitly gets
     * invalidated when exchanging for the ID token, and a new refresh token is returned.
     * @param organizationId The Confluent Cloud organization ID; defaults to the current organization, since
     * Confluent Cloud would otherwise issue tokens for the user's default one
     * @return If successful, returns a CCloudOAuthContext with up-to-date refresh, control plane,
     * and data plane tokens. If not successful, returns a failed Result holding the cause of the failure.
     */
    suspend fun refresh(organizationId: String? = null): Result<CCloudOAuthContext> = exchangeMutex.withLock {
        runCatchingNonCancellation {
            processTokenExchangeResponse(
                createTokensFromRefreshToken(),
                organizationId ?: getCurrentOrganization()?.resourceId
            )
        }.onSuccess {
            // Reset failed attempts counter on success
            tokens.updateAndGet { it.withSuccessfulTokenRefreshAttempt() }
        }.onFailure { failure ->
            // Track failed attempt - becomes non-transient after MAX_TOKEN_REFRESH_ATTEMPTS
            tokens.updateAndGet {
                it.withFailedTokenRefreshAttempt(
                    failure,
                    CCloudOAuthConfig.MAX_TOKEN_REFRESH_ATTEMPTS
                )
            }
        }.map { this }
    }

    /**
     * Exchanges the refresh token for tokens of another organization the user belongs to.
     *
     * Unlike [refresh], a failure is not counted as a failed refresh: being refused by the target organization
     * (e.g. it requires its own SSO) must not end the session, so the current organization's tokens stay in use.
     * The refresh token is kept even then, because the exchange has already invalidated the previous one.
     * @param organizationId Resource ID of the organization to switch to
     */
    suspend fun switchOrganization(organizationId: String): Result<CCloudOAuthContext> = exchangeMutex.withLock {
        val previous = tokens.get()
        runCatchingNonCancellation {
            processTokenExchangeResponse(createTokensFromRefreshToken(), organizationId)
            checkCurrentOrganization(organizationId)
        }.onSuccess {
            tokens.updateAndGet { it.withSuccessfulTokenRefreshAttempt() }
        }.onFailure {
            tokens.updateAndGet {
                it.copy(
                    controlPlaneToken = previous.controlPlaneToken,
                    dataPlaneToken = previous.dataPlaneToken,
                    user = previous.user,
                    organization = previous.organization
                )
            }
        }.map { this }
    }

    /**
     * Clear all tokens and errors. Not guarded by [exchangeMutex] (it is not a suspend function);
     * a refresh still in flight could write tokens back afterwards. Only tests call it today:
     * sign-out drops the whole context instead.
     */
    fun reset() {
        tokens.set(Tokens())
    }

    // Internal Exchange Methods

    /**
     * Exchanges the authorization code for an ID token.
     * @param authorizationCode The authorization code received from Confluent Cloud
     * @return The raw `oauth/token` response
     */
    private suspend fun exchangeAuthorizationCode(authorizationCode: String): HttpResponseWithHeaders {
        val formData = mapOf(
            "grant_type" to "authorization_code",
            "client_id" to CCloudOAuthConfig.CCLOUD_OAUTH_CLIENT_ID,
            "code" to authorizationCode,
            "code_verifier" to codeVerifier,
            "redirect_uri" to CCloudOAuthConfig.CCLOUD_OAUTH_REDIRECT_URI
        )

        return postOAuthToken(formData)
    }

    private suspend fun createTokensFromRefreshToken(): HttpResponseWithHeaders {
        val refreshToken = tokens.get().refreshToken
        if (isTokenMissing(refreshToken)) {
            throw MissingRefreshTokenException()
        }

        val formData = mapOf(
            "grant_type" to "refresh_token",
            "client_id" to CCloudOAuthConfig.CCLOUD_OAUTH_CLIENT_ID,
            "refresh_token" to refreshToken!!.token,
            "redirect_uri" to CCloudOAuthConfig.CCLOUD_OAUTH_REDIRECT_URI
        )

        return postOAuthToken(formData)
    }

    /** POST [formData] to `oauth/token`, with 5xx typed as a [TokenEndpointException]. */
    private suspend fun postOAuthToken(formData: Map<String, String>): HttpResponseWithHeaders =
        withServerErrorsTyped(TokenEndpoint.OAUTH_TOKEN) {
            CCloudOAuthHttpClient.postFormWithHeaders(
                url = CCloudOAuthConfig.CCLOUD_OAUTH_TOKEN_URI,
                formData = formData
            )
        }


    /**
     * Processes the response of Confluent Cloud's oauth/token endpoint, which includes the ID
     * token, exchanges the ID token for a control plane token, and exchanges the control plane for a data plane token.
     * @param oauthTokenResponse The raw response of the oauth/token endpoint holding the ID token
     * @param organizationId The Confluent Cloud organization ID
     * @return If successful, updates the CCloudOAuthContext with up-to-date refresh, control plane,
     * and data plane tokens. If not successful, throws at the first point of failure; endpoint errors
     * are a [TokenEndpointException] (an [OAuthErrorException] for oauth/token errors).
     */
    private suspend fun processTokenExchangeResponse(
        oauthTokenResponse: HttpResponseWithHeaders,
        organizationId: String?
    ) {
        // Part 1 - Validate and store refresh token
        val idTokenResponse = parseIdTokenResponse(oauthTokenResponse)

        val now = Instant.now()

        tokens.updateAndGet { oldTokens ->
            oldTokens.withRefreshToken(
                Token(
                    idTokenResponse.refreshToken ?: throw IllegalStateException("No refresh token"),
                    now.plusSeconds(idTokenResponse.expiresIn ?: 86400)
                )
            )
        }

        // Part 2 - Exchange ID token for control plane token
        val cpResponse = exchangeControlPlaneToken(
            idTokenResponse.idToken ?: throw IllegalStateException("No ID token"),
            organizationId
        )

        // Built outside updateAndGet, which may re-run its function: the refresh point is drawn once
        val controlPlaneToken = issuedToken(
            cpResponse.token ?: throw IllegalStateException("No control plane token"), now, "control-plane"
        )
        tokens.updateAndGet { oldTokens ->
            oldTokens
                .withControlPlaneToken(controlPlaneToken)
                .let { if (cpResponse.user != null) it.withUser(cpResponse.user) else it }
                .let { if (cpResponse.organization != null) it.withOrganization(cpResponse.organization) else it }
        }

        // Part 3 - Exchange control plane token for data plane token
        val dpResponse = exchangeDataPlaneToken(cpResponse.token)

        val dataPlaneToken = issuedToken(
            dpResponse.token ?: throw IllegalStateException("No data plane token"), now, "data-plane"
        )
        tokens.updateAndGet { it.withDataPlaneToken(dataPlaneToken) }
    }

    /**
     * A control- or data-plane token issued at [issuedAt]. Its lifetime comes from the JWT's
     * `exp`/`iat`, or from [CCloudOAuthConfig.CCLOUD_TOKEN_FALLBACK_LIFETIME] (with a warning) when
     * the token has no usable claims. [issuedAt] is taken before the exchange calls, so the
     * computed expiry is slightly early, never late.
     */
    private fun issuedToken(token: String, issuedAt: Instant, name: String): Token {
        val lifetime = CCloudJwt.lifetime(token)
            ?: CCloudOAuthConfig.CCLOUD_TOKEN_FALLBACK_LIFETIME.also {
                logger.warn("CCloud $name token has no usable exp/iat claims; assuming a ${it.inWholeSeconds}s lifetime")
            }
        return Token.issued(token, issuedAt, lifetime)
    }

    /**
     * Exchange ID token for control plane token. The control plane token is returned in the Set-Cookie header, not the response body.
     * @param idToken Confluent Cloud ID token from exchanging the authorization code
     * @param organizationId The Confluent Cloud organization ID
     * @return The control plane token exchange response
     */
    private suspend fun exchangeControlPlaneToken(
        idToken: String,
        organizationId: String?
    ): ControlPlaneTokenExchangeResponse {
        val request = ControlPlaneTokenExchangeRequest(
            idToken = idToken,
            organizationId = organizationId
        )
        val jsonBody = CCloudOAuthHttpClient.json.encodeToString(request)

        val response = withServerErrorsTyped(TokenEndpoint.CONTROL_PLANE) {
            CCloudOAuthHttpClient.postJsonWithHeaders(
                url = CCloudOAuthConfig.CCLOUD_CONTROL_PLANE_TOKEN_EXCHANGE_URI,
                jsonBody = jsonBody
            )
        }

        val cpResponse = decodeTokenEndpointResponse<ControlPlaneTokenExchangeResponse>(
            TokenEndpoint.CONTROL_PLANE, response, "Retrieving control plane token failed"
        ) { it.error }

        // Extract token from Set-Cookie header
        val authToken = CCloudOAuthHttpClient.extractCookie(response.headers, "auth_token")
            ?: throw IllegalStateException("No auth_token cookie in response")

        return cpResponse.withToken(authToken)
    }

    /**
     * Exchange control plane token for data plane token.
     * @param controlPlaneToken The Confluent Cloud control plane token
     * @return The data plane token exchange response
     */
    private suspend fun exchangeDataPlaneToken(
        controlPlaneToken: String
    ): DataPlaneTokenExchangeResponse {
        val response = withServerErrorsTyped(TokenEndpoint.DATA_PLANE) {
            CCloudOAuthHttpClient.postJsonWithHeaders(
                url = CCloudOAuthConfig.CCLOUD_DATA_PLANE_TOKEN_EXCHANGE_URI,
                jsonBody = "{}",
                bearerToken = controlPlaneToken
            )
        }

        return decodeTokenEndpointResponse<DataPlaneTokenExchangeResponse>(
            TokenEndpoint.DATA_PLANE, response, "Retrieving data plane token failed"
        ) { it.error }
    }

    /**
     * [CCloudOAuthHttpClient.readResponseBody] throws [HttpRequests.HttpStatusException] for 5xx
     * before the caller sees the response. Re-throw it as a [TokenEndpointException] so every
     * endpoint failure carries its step and status (the message is unchanged).
     */
    private inline fun <T> withServerErrorsTyped(endpoint: TokenEndpoint, block: () -> T): T =
        try {
            block()
        } catch (e: HttpRequests.HttpStatusException) {
            throw TokenEndpointException(
                endpoint = endpoint,
                httpStatusCode = e.statusCode,
                message = e.message ?: "Server error",
                cause = e
            )
        }

    /**
     * Parse the oauth/token response. An OAuth error body becomes an [OAuthErrorException]; any
     * other non-2xx response becomes a [TokenEndpointException]. Both keep the HTTP status.
     */
    private fun parseIdTokenResponse(response: HttpResponseWithHeaders): IdTokenExchangeResponse {
        val parsed = runCatching {
            CCloudOAuthHttpClient.json.decodeFromString<IdTokenExchangeResponse>(response.body)
        }

        parsed.getOrNull()?.error?.let { errorCode ->
            throw OAuthErrorException(
                errorCode = errorCode,
                errorDescription = parsed.getOrNull()?.errorDescription?.toString(),
                httpStatusCode = response.statusCode,
                retryAfterHeader = response.retryAfterHeader
            )
        }
        if (!response.isSuccessful) {
            throw TokenEndpointException(
                endpoint = TokenEndpoint.OAUTH_TOKEN,
                httpStatusCode = response.statusCode,
                retryAfterHeader = response.retryAfterHeader,
                message = "Retrieving ID token failed: HTTP ${response.statusCode}"
            )
        }
        return parsed.getOrThrow()
    }

    /**
     * Decode a CCloud token endpoint body, throwing a [TokenEndpointException] that carries the
     * status if the response is not 2xx (whether or not the body parses), or if it is 2xx but
     * [bodyError] finds an error in the decoded body.
     */
    private inline fun <reified T> decodeTokenEndpointResponse(
        endpoint: TokenEndpoint,
        response: HttpResponseWithHeaders,
        failurePrefix: String,
        bodyError: (T) -> JsonElement?
    ): T {
        if (!response.isSuccessful) {
            throw TokenEndpointException(
                endpoint = endpoint,
                httpStatusCode = response.statusCode,
                retryAfterHeader = response.retryAfterHeader,
                // Body left out on purpose: the message reaches logs and telemetry
                message = "$failurePrefix: HTTP ${response.statusCode}"
            )
        }
        val decoded = CCloudOAuthHttpClient.json.decodeFromString<T>(response.body)
        bodyError(decoded)?.takeIf { it !is JsonNull }?.let { error ->
            throw TokenEndpointException(
                endpoint = endpoint,
                httpStatusCode = response.statusCode,
                message = "$failurePrefix: $error"
            )
        }
        return decoded
    }

    // Helpers

    /**
     * [runCatching] that lets cancellation through, so a cancelled sign-in or refresh (e.g. the
     * refresh loop stopped, or a sign-in that timed out) propagates as cancellation instead of
     * being recorded as a failed attempt or a sign-in error.
     *
     * Checking for [CancellationException] alone is not enough: if the blocking HTTP call inside
     * `withContext(Dispatchers.IO)` throws its own exception (a 5xx, an I/O error) after the caller
     * was cancelled, that exception wins over the cancellation, and on the same-dispatcher path
     * (the refresh bean runs on IO) nothing re-checks on resume. So check the job here too.
     */
    private suspend inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> =
        runCatching(block)
            .onFailure { if (it is CancellationException) throw it }
            .also { currentCoroutineContext().ensureActive() }

    private fun checkCurrentOrganization(organizationId: String) =
        check(getCurrentOrganization()?.resourceId == organizationId) {
            "Confluent Cloud returned tokens for a different organization"
        }

    private fun isTokenMissing(token: Token?): Boolean =
        token == null || token.token.isEmpty()

    private fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
}
