package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleAuthorizeResponse
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.server.http.RouterFactory
import io.vertx.core.Vertx
import io.vertx.core.http.HttpServer
import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuthRoutesTest {
    private var vertx: Vertx? = null
    private var server: HttpServer? = null
    private lateinit var baseUrl: String
    private lateinit var auth: FakeAuthOperations
    private val client = HttpClient.newHttpClient()

    @BeforeTest
    fun start() {
        val ownedVertx = Vertx.vertx()
        vertx = ownedVertx
        auth = FakeAuthOperations()
        val routes = AuthRoutes(
            auth = auth,
            google = FakeGoogleOperations(),
            authMiddleware = AuthMiddleware(FakeAccessTokens()),
            refreshCookieMaxAge = Duration.ofDays(30),
        )
        val router = RouterFactory(
            vertx = ownedVertx,
            allowedOrigins = setOf("https://notes.example.com"),
            readinessProbe = { true },
            installers = listOf(routes::install),
        ).create()
        server = ownedVertx.createHttpServer()
            .requestHandler(router)
            .listen(0, "127.0.0.1")
            .toCompletionStage().toCompletableFuture().get()
        baseUrl = "http://127.0.0.1:${server?.actualPort()}"
    }

    @AfterTest
    fun stop() {
        server?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
        vertx?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
    }

    @Test
    fun nativeRegistrationIncludesRefreshToken() {
        val response = post(
            "/v1/auth/register",
            ContractJson.encodeToString(
                RegisterRequest("writer@example.com", "a secure password", "writer", "Writer"),
            ),
        )

        assertEquals(201, response.statusCode())
        assertEquals("raw-refresh-token", response.session().refreshToken)
        assertFalse(response.headers().firstValue("set-cookie").isPresent)
    }

    @Test
    fun browserRegistrationUsesSecureHttpOnlySameSiteCookieAndOmitsJsonToken() {
        val response = post(
            "/v1/auth/register",
            ContractJson.encodeToString(
                RegisterRequest("writer@example.com", "a secure password", "writer", "Writer"),
            ),
            headers = mapOf(AuthRoutes.CLIENT_MODE_HEADER to "browser"),
        )

        assertEquals(201, response.statusCode())
        assertEquals(null, response.session().refreshToken)
        val cookie = response.headers().firstValue("set-cookie").orElseThrow().lowercase()
        assertTrue(cookie.contains("${AuthRoutes.REFRESH_COOKIE_NAME}=raw-refresh-token"))
        assertTrue(cookie.contains("secure"))
        assertTrue(cookie.contains("httponly"))
        assertTrue(cookie.contains("samesite=lax"))
        assertTrue(cookie.contains("path=/v1/auth"))
    }

    @Test
    fun browserOriginOverridesNativeClientHeaderDuringRegistration() {
        val response = post(
            "/v1/auth/register",
            ContractJson.encodeToString(
                RegisterRequest("writer@example.com", "a secure password", "writer", "Writer"),
            ),
            headers = mapOf(
                AuthRoutes.CLIENT_MODE_HEADER to "native",
                "Origin" to "https://notes.example.com",
            ),
        )

        assertEquals(201, response.statusCode())
        assertEquals(null, response.session().refreshToken)
        assertTrue(
            response.headers().firstValue("set-cookie").orElseThrow()
                .contains("${AuthRoutes.REFRESH_COOKIE_NAME}=raw-refresh-token"),
        )
    }

    @Test
    fun secFetchSignalOverridesNativeClientHeaderDuringLogin() {
        val response = post(
            "/v1/auth/login",
            ContractJson.encodeToString(LoginRequest("writer@example.com", "a secure password")),
            headers = mapOf(
                AuthRoutes.CLIENT_MODE_HEADER to "native",
                "Sec-Fetch-Site" to "same-origin",
            ),
        )

        assertEquals(200, response.statusCode())
        assertEquals(null, response.session().refreshToken)
        assertTrue(
            response.headers().firstValue("set-cookie").orElseThrow()
                .contains("${AuthRoutes.REFRESH_COOKIE_NAME}=raw-refresh-token"),
        )
    }

    @Test
    fun browserRefreshReadsCookieRotatesItAndNeverReturnsRefreshMaterialInJson() {
        val response = post(
            "/v1/auth/refresh",
            "{}",
            headers = mapOf(
                AuthRoutes.CLIENT_MODE_HEADER to "browser",
                "Cookie" to "${AuthRoutes.REFRESH_COOKIE_NAME}=old-refresh-token",
            ),
        )

        assertEquals(200, response.statusCode())
        assertEquals("old-refresh-token", auth.lastRefreshToken)
        assertEquals(null, response.session().refreshToken)
        assertTrue(
            response.headers().firstValue("set-cookie").orElseThrow()
                .contains("${AuthRoutes.REFRESH_COOKIE_NAME}=raw-refresh-token"),
        )
    }

    @Test
    fun browserOriginOverridesNativeClientHeaderDuringRefresh() {
        val response = post(
            "/v1/auth/refresh",
            "{\"refreshToken\":\"old-refresh-token\"}",
            headers = mapOf(
                AuthRoutes.CLIENT_MODE_HEADER to "native",
                "Origin" to "https://notes.example.com",
            ),
        )

        assertEquals(200, response.statusCode())
        assertEquals("old-refresh-token", auth.lastRefreshToken)
        assertEquals(null, response.session().refreshToken)
        assertTrue(
            response.headers().firstValue("set-cookie").orElseThrow()
                .contains("${AuthRoutes.REFRESH_COOKIE_NAME}=raw-refresh-token"),
        )
    }

    @Test
    fun linkRouteRequiresValidBearerTokenAndPublishesPrincipalToHandler() {
        val body = """{"type":"authorize","returnUri":"figurenote://auth/google","completionChallenge":"challenge"}"""
        val missing = post("/v1/me/identities/google/link", body)
        assertEquals(401, missing.statusCode())
        assertEquals("AUTHENTICATION_REQUIRED", missing.error().code)

        val authenticated = post(
            "/v1/me/identities/google/link",
            body,
            headers = mapOf("Authorization" to "Bearer valid-access"),
        )
        assertEquals(200, authenticated.statusCode())
        assertTrue(authenticated.body().contains("authorization_required"))
    }

    private fun post(
        path: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        headers.forEach(builder::header)
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.session(): AuthSessionDto =
        ContractJson.decodeFromString(body())

    private fun HttpResponse<String>.error(): ApiErrorDto =
        ContractJson.decodeFromString(body())

    private class FakeAuthOperations : AuthOperations {
        var lastRefreshToken: String? = null

        override suspend fun register(
            request: RegisterRequest,
            client: RefreshClient,
        ): AuthSessionDto = session()

        override suspend fun login(request: LoginRequest, client: RefreshClient): AuthSessionDto = session()

        override suspend fun refresh(token: String, client: RefreshClient): AuthSessionDto {
            lastRefreshToken = token
            return session()
        }

        override suspend fun logout(token: String): Boolean = true

        override suspend fun createSession(user: AuthUser, client: RefreshClient): AuthSessionDto = session()

        override fun userDto(user: AuthUser): UserDto = session().user

        private fun session() = AuthSessionDto(
            user = UserDto(
                id = USER_ID.toString(),
                email = "writer@example.com",
                handle = "writer",
                displayName = "Writer",
                googleConnected = false,
                createdAt = "2026-07-17T08:00:00Z",
            ),
            accessToken = "access-token",
            refreshToken = "raw-refresh-token",
            expiresInSeconds = 900,
        )
    }

    private class FakeAccessTokens : AccessTokenProvider {
        override val accessTtl: Duration = Duration.ofMinutes(15)

        override fun issueAccessToken(userId: UUID, sessionId: UUID): String = "not-used"

        override suspend fun verifyAccessToken(token: String): AccessTokenClaims {
            if (token != "valid-access") throw InvalidAccessTokenException()
            return AccessTokenClaims(
                userId = USER_ID,
                sessionId = UUID.randomUUID(),
                issuer = "figure-note",
                audience = setOf("figure-note-clients"),
                issuedAt = Instant.parse("2026-07-17T08:00:00Z"),
                expiresAt = Instant.parse("2026-07-17T08:15:00Z"),
            )
        }
    }

    private class FakeGoogleOperations : GoogleOidcOperations {
        override suspend fun authorize(
            request: GoogleAuthorizeRequest,
            linkUserId: UUID?,
        ): GoogleAuthorizeResponse {
            assertNotNull(linkUserId)
            return GoogleAuthorizeResponse("https://accounts.google.com/auth", "transaction-id")
        }

        override suspend fun acceptCallback(state: String, authorizationCode: String): GoogleCallback =
            error("Not used")

        override suspend fun completeLogin(
            request: GoogleCompleteRequest.Callback,
            client: RefreshClient,
        ): GoogleCompleteResponse = error("Not used")

        override suspend fun completeOnboarding(
            request: GoogleCompleteRequest.Onboarding,
            client: RefreshClient,
        ): GoogleCompleteResponse.Authenticated = error("Not used")

        override suspend fun completeLink(
            transactionId: String,
            completionCode: String,
            completionVerifier: String,
            authenticatedUserId: UUID,
        ): GoogleLinkResponse.Linked = error("Not used")
    }

    private companion object {
        val USER_ID: UUID = UUID.fromString("a2b7a275-2f49-4f91-89f9-55f1904fdf34")
    }
}
