package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleAuthorizeResponse
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkRequest
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RefreshRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.http.ClientInputException
import io.vertx.core.Handler
import io.vertx.core.http.Cookie
import io.vertx.core.http.CookieSameSite
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import io.vertx.kotlin.coroutines.vertxFuture
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.time.Duration
import java.util.Locale
import java.util.UUID

data class AuthenticatedPrincipal(
    val userId: UUID,
    val sessionId: UUID,
)

class AuthenticationRequiredException : ApiStatusException(
    status = 401,
    code = "AUTHENTICATION_REQUIRED",
    safeMessage = "Authentication required",
)

class AuthMiddleware(
    private val accessTokens: AccessTokenProvider,
) {
    fun handler(): Handler<RoutingContext> = Handler { context ->
        val authorization = context.request().getHeader(HttpHeaders.AUTHORIZATION)
        val token = authorization
            ?.takeIf { it.length <= MAX_AUTHORIZATION_LENGTH }
            ?.split(' ', limit = 2)
            ?.takeIf { parts ->
                parts.size == 2 && parts[0].equals("Bearer", ignoreCase = true)
            }
            ?.get(1)
            ?.takeIf(String::isNotBlank)
        if (token == null) {
            context.fail(AuthenticationRequiredException())
            return@Handler
        }
        vertxFuture(context.vertx()) { accessTokens.verifyAccessToken(token) }
            .onSuccess { claims ->
                context.put(
                    PRINCIPAL_CONTEXT_KEY,
                    AuthenticatedPrincipal(claims.userId, claims.sessionId),
                )
                context.next()
            }
            .onFailure { context.fail(AuthenticationRequiredException()) }
    }

    companion object {
        private const val MAX_AUTHORIZATION_LENGTH = 16_400
        internal const val PRINCIPAL_CONTEXT_KEY = "figure-note.auth.principal"
    }
}

object AuthContext {
    fun principal(context: RoutingContext): AuthenticatedPrincipal? =
        context.get(AuthMiddleware.PRINCIPAL_CONTEXT_KEY)

    fun requirePrincipal(context: RoutingContext): AuthenticatedPrincipal =
        principal(context) ?: throw AuthenticationRequiredException()

    fun requireUserId(context: RoutingContext): UUID = requirePrincipal(context).userId
}

enum class AuthClientMode {
    NATIVE,
    BROWSER,
}

fun interface AuthClientModeResolver {
    fun resolve(context: RoutingContext): AuthClientMode
}

class AuthRoutes(
    private val auth: AuthOperations,
    private val google: GoogleOidcOperations,
    private val authMiddleware: AuthMiddleware,
    private val refreshCookieMaxAge: Duration,
    private val clientModeResolver: AuthClientModeResolver = DEFAULT_CLIENT_MODE_RESOLVER,
) {
    init {
        require(!refreshCookieMaxAge.isZero && !refreshCookieMaxAge.isNegative) {
            "Refresh cookie max age must be positive"
        }
    }

    fun install(router: Router) {
        router.post("/v1/auth/register").handler { context ->
            context.suspending {
                val request = context.decode(RegisterRequest.serializer())
                val session = auth.register(request, context.refreshClient())
                context.respondSession(201, session)
            }
        }
        router.post("/v1/auth/login").handler { context ->
            context.suspending {
                val request = context.decode(LoginRequest.serializer())
                val session = auth.login(request, context.refreshClient())
                context.respondSession(200, session)
            }
        }
        router.post("/v1/auth/refresh").handler { context ->
            context.suspending {
                val request = context.decodeOptional(RefreshRequest.serializer()) { RefreshRequest() }
                val token = request.refreshToken
                    ?: context.request().getCookie(REFRESH_COOKIE_NAME)?.value
                    ?: throw InvalidRefreshTokenException()
                val session = auth.refresh(token, context.refreshClient())
                context.respondSession(200, session)
            }
        }
        router.post("/v1/auth/logout").handler { context ->
            context.suspending {
                val request = context.decodeOptional(RefreshRequest.serializer()) { RefreshRequest() }
                val token = request.refreshToken ?: context.request().getCookie(REFRESH_COOKIE_NAME)?.value
                if (token != null) auth.logout(token)
                if (context.clientMode() == AuthClientMode.BROWSER ||
                    context.request().getCookie(REFRESH_COOKIE_NAME) != null
                ) {
                    context.clearRefreshCookie()
                }
                context.response().setStatusCode(204).end()
            }
        }
        router.post("/v1/auth/google/authorize").handler { context ->
            context.suspending {
                val response = google.authorize(context.decode(GoogleAuthorizeRequest.serializer()))
                context.respondJson(200, GoogleAuthorizeResponse.serializer(), response)
            }
        }
        router.get("/v1/auth/google/callback").handler { context ->
            context.suspending {
                val state = context.singleQueryParameter("state")
                val code = context.singleQueryParameter("code")
                val callback = google.acceptCallback(state, code)
                context.redirect(callback.redirectUri)
            }
        }
        router.post("/v1/auth/google/complete").handler { context ->
            context.suspending {
                val response: GoogleCompleteResponse = when (
                    val request = context.decode(GoogleCompleteRequest.serializer())
                ) {
                    is GoogleCompleteRequest.Callback ->
                        google.completeLogin(request, context.refreshClient())
                    is GoogleCompleteRequest.Onboarding ->
                        google.completeOnboarding(request, context.refreshClient())
                }
                context.respondGoogleCompletion(response)
            }
        }
        router.post("/v1/me/identities/google/link")
            .handler(authMiddleware.handler())
            .handler { context ->
                context.suspending {
                    val userId = AuthContext.requireUserId(context)
                    val response: GoogleLinkResponse = when (
                        val request = context.decode(GoogleLinkRequest.serializer())
                    ) {
                        is GoogleLinkRequest.Authorize -> {
                            val authorization = google.authorize(
                                GoogleAuthorizeRequest(
                                    returnUri = request.returnUri,
                                    completionChallenge = request.completionChallenge,
                                ),
                                linkUserId = userId,
                            )
                            GoogleLinkResponse.AuthorizationRequired(
                                authorizationUrl = authorization.authorizationUrl,
                                transactionId = authorization.transactionId,
                            )
                        }
                        is GoogleLinkRequest.Complete -> google.completeLink(
                            transactionId = request.transactionId,
                            completionCode = request.completionCode,
                            completionVerifier = request.completionVerifier,
                            authenticatedUserId = userId,
                        )
                    }
                    context.respondJson(200, GoogleLinkResponse.serializer(), response)
                }
            }
    }

    fun installer(): (Router) -> Unit = ::install

    private fun RoutingContext.respondGoogleCompletion(response: GoogleCompleteResponse) {
        val safeResponse = if (response is GoogleCompleteResponse.Authenticated) {
            val mode = clientMode()
            if (mode == AuthClientMode.BROWSER) {
                val refreshToken = response.session.refreshToken
                    ?: throw IllegalStateException("Authenticated session omitted refresh material")
                setRefreshCookie(refreshToken)
                response.copy(session = response.session.copy(refreshToken = null))
            } else {
                response
            }
        } else {
            response
        }
        respondJson(200, GoogleCompleteResponse.serializer(), safeResponse)
    }

    private fun RoutingContext.respondSession(status: Int, session: AuthSessionDto) {
        val responseSession = if (clientMode() == AuthClientMode.BROWSER) {
            val refreshToken = session.refreshToken
                ?: throw IllegalStateException("Authenticated session omitted refresh material")
            setRefreshCookie(refreshToken)
            session.copy(refreshToken = null)
        } else {
            session
        }
        respondJson(status, AuthSessionDto.serializer(), responseSession)
    }

    private fun <T> RoutingContext.respondJson(status: Int, serializer: KSerializer<T>, value: T) {
        if (response().ended() || response().closed()) return
        response()
            .setStatusCode(status)
            .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .end(ContractJson.encodeToString(serializer, value))
    }

    private fun RoutingContext.setRefreshCookie(token: String) {
        response().addCookie(
            Cookie.cookie(REFRESH_COOKIE_NAME, token)
                .setPath(REFRESH_COOKIE_PATH)
                .setMaxAge(refreshCookieMaxAge.seconds)
                .setSecure(true)
                .setHttpOnly(true)
                .setSameSite(CookieSameSite.LAX),
        )
    }

    private fun RoutingContext.clearRefreshCookie() {
        response().addCookie(
            Cookie.cookie(REFRESH_COOKIE_NAME, "")
                .setPath(REFRESH_COOKIE_PATH)
                .setMaxAge(0)
                .setSecure(true)
                .setHttpOnly(true)
                .setSameSite(CookieSameSite.LAX),
        )
    }

    private fun RoutingContext.refreshClient(): RefreshClient = RefreshClient(
        userAgent = request().getHeader(HttpHeaders.USER_AGENT),
        ipAddress = request().remoteAddress()?.host(),
    )

    private fun RoutingContext.clientMode(): AuthClientMode = clientModeResolver.resolve(this)

    private fun <T> RoutingContext.decode(serializer: KSerializer<T>): T {
        val raw = body().asString()
        if (raw.isNullOrBlank()) throw malformedJson()
        return try {
            ContractJson.decodeFromString(serializer, raw)
        } catch (_: SerializationException) {
            throw malformedJson()
        } catch (_: IllegalArgumentException) {
            throw malformedJson()
        }
    }

    private fun <T> RoutingContext.decodeOptional(
        serializer: KSerializer<T>,
        defaultValue: () -> T,
    ): T = if (body().asString().isNullOrBlank()) defaultValue() else decode(serializer)

    private fun RoutingContext.singleQueryParameter(name: String): String {
        val values = queryParam(name)
        if (values.size != 1 || values.single().isBlank()) throw malformedOAuthCallback()
        return values.single()
    }

    private fun RoutingContext.suspending(block: suspend () -> Unit) {
        vertxFuture(vertx()) { block() }
            .onFailure { failure -> fail(failure) }
    }

    private fun malformedJson() = ClientInputException(
        code = "INVALID_JSON",
        safeMessage = "Request body is invalid",
    )

    private fun malformedOAuthCallback() = ClientInputException(
        code = "INVALID_OAUTH_CALLBACK",
        safeMessage = "Google callback is invalid",
    )

    companion object {
        const val CLIENT_MODE_HEADER = "X-Figure-Note-Client"
        const val REFRESH_COOKIE_NAME = "figure_note_refresh"
        private const val REFRESH_COOKIE_PATH = "/v1/auth"

        val DEFAULT_CLIENT_MODE_RESOLVER = AuthClientModeResolver { context ->
            val hasBrowserSignal =
                context.request().getHeader(HttpHeaders.ORIGIN) != null ||
                    context.request().headers().names().any { headerName ->
                        headerName.startsWith(SEC_FETCH_HEADER_PREFIX, ignoreCase = true)
                    }
            val explicitMode = context.request().getHeader(CLIENT_MODE_HEADER)
                ?.trim()
                ?.lowercase(Locale.ROOT)
            when {
                hasBrowserSignal -> AuthClientMode.BROWSER
                explicitMode == "browser" -> AuthClientMode.BROWSER
                explicitMode == "native" -> AuthClientMode.NATIVE
                else -> AuthClientMode.NATIVE
            }
        }

        private const val SEC_FETCH_HEADER_PREFIX = "Sec-Fetch-"
    }
}
