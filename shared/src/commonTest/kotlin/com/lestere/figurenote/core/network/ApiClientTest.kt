package com.lestere.figurenote.core.network

import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ApiClientTest {
    @Test
    fun clientSerializesContractAndAddsBearerToken() = runTest {
        val engine = MockEngine { request ->
            assertEquals("Bearer access-token", request.headers[HttpHeaders.Authorization])
            assertEquals("desktop-test", request.headers[ApiClient.CLIENT_HEADER])
            assertEquals("https://api.figure.note/v1/auth/login", request.url.toString())
            respond(
                content = USER_JSON,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1",
            clientName = "desktop-test",
            accessToken = { "access-token" },
        )

        val user = api.post<LoginRequest, UserDto>(
            "auth/login",
            LoginRequest("writer@example.com", "password"),
        )

        assertEquals("writer", user.handle)
    }

    @Test
    fun anonymousGetEncodesQueryAndDoesNotSendBearerToken() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("cursor value", request.url.parameters["cursor"])
            assertEquals("kotlin/kmp", request.url.parameters["tag"])
            assertEquals("wasm-test", request.headers[ApiClient.CLIENT_HEADER])
            assertNull(request.headers[HttpHeaders.Authorization])
            respond(
                content = """{"items":[],"nextCursor":null}""",
                status = HttpStatusCode.OK,
                headers = JSON_HEADERS,
            )
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1/",
            clientName = "wasm-test",
            accessToken = { "must-not-be-sent" },
        )

        val page = api.get<PublicFeedPageDto>(
            path = "/public/notes",
            parameters = mapOf("cursor" to "cursor value", "tag" to "kotlin/kmp"),
            authenticated = false,
        )

        assertEquals(emptyList(), page.items)
        assertNull(page.nextCursor)
    }

    @Test
    fun browserClientDoesNotSendNativeModeHeader() = runTest {
        val engine = MockEngine { request ->
            assertNull(request.headers[ApiClient.CLIENT_HEADER])
            respond(
                content = """{"items":[],"nextCursor":null}""",
                status = HttpStatusCode.OK,
                headers = JSON_HEADERS,
            )
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1",
            clientName = "browser",
            accessToken = { null },
        )

        api.get<PublicFeedPageDto>("public/notes", authenticated = false)
    }

    @Test
    fun apiErrorsPreserveStatusRequestIdAndFieldErrors() = runTest {
        val engine = MockEngine {
            respond(
                content = ERROR_JSON,
                status = HttpStatusCode.UnprocessableEntity,
                headers = JSON_HEADERS,
            )
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1",
            clientName = "desktop-test",
            accessToken = { null },
        )

        val failure = assertFailsWith<ApiRequestException> {
            api.post<LoginRequest, UserDto>(
                path = "auth/login",
                request = LoginRequest("invalid", "password"),
                authenticated = false,
            )
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, failure.status)
        assertEquals("VALIDATION_FAILED", failure.apiError?.code)
        assertEquals("request-422", failure.requestId)
        assertEquals(mapOf("email" to "Invalid email"), failure.apiError?.fieldErrors)
    }

    @Test
    fun injectedClientCannotBypassStructuredErrorParsing() = runTest {
        val engine = MockEngine {
            respond(ERROR_JSON, HttpStatusCode.UnprocessableEntity, JSON_HEADERS)
        }
        val strictClient = HttpClient(engine) {
            expectSuccess = true
            install(ContentNegotiation) {
                json(ContractJson)
            }
        }
        val api = ApiClient(
            client = strictClient,
            baseUrl = "https://api.figure.note/v1",
            clientName = "desktop-test",
            accessToken = { null },
        )

        val failure = assertFailsWith<ApiRequestException> {
            api.get<UserDto>("me", authenticated = false)
        }

        assertEquals("VALIDATION_FAILED", failure.apiError?.code)
        assertEquals("request-422", failure.requestId)
    }

    @Test
    fun authenticatedRequestRefreshesAndReplaysOnlyOnce() = runTest {
        var requests = 0
        var refreshes = 0
        val engine = MockEngine { request ->
            requests += 1
            when (requests) {
                1 -> {
                    assertEquals("Bearer expired-token", request.headers[HttpHeaders.Authorization])
                    respond(ERROR_401_JSON, HttpStatusCode.Unauthorized, JSON_HEADERS)
                }

                else -> {
                    assertEquals("Bearer refreshed-token", request.headers[HttpHeaders.Authorization])
                    respond(USER_JSON, HttpStatusCode.OK, JSON_HEADERS)
                }
            }
        }
        val authenticator = SessionAuthenticator {
            refreshes += 1
            "refreshed-token"
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1",
            clientName = "desktop-test",
            accessToken = { "expired-token" },
            authenticator = authenticator,
        )

        val user = api.get<UserDto>("me")

        assertEquals("writer", user.handle)
        assertEquals(2, requests)
        assertEquals(1, refreshes)
    }

    @Test
    fun secondUnauthorizedResponseIsReturnedWithoutAnotherRefresh() = runTest {
        var requests = 0
        var refreshes = 0
        val engine = MockEngine {
            requests += 1
            respond(ERROR_401_JSON, HttpStatusCode.Unauthorized, JSON_HEADERS)
        }
        val api = ApiClient(
            client = ApiClient.createClient(engine),
            baseUrl = "https://api.figure.note/v1",
            clientName = "desktop-test",
            accessToken = { "expired-token" },
            authenticator = SessionAuthenticator {
                refreshes += 1
                "refreshed-token"
            },
        )

        val failure = assertFailsWith<ApiRequestException> {
            api.get<UserDto>("me")
        }

        assertEquals(HttpStatusCode.Unauthorized, failure.status)
        assertEquals("UNAUTHORIZED", failure.apiError?.code)
        assertEquals(2, requests)
        assertEquals(1, refreshes)
    }

    @Test
    fun concurrentUnauthorizedRequestsShareOneRefresh() = runTest {
        var refreshes = 0
        val authenticator = SessionAuthenticator {
            refreshes += 1
            "new-token"
        }
        authenticator.updateToken("old-token")

        val first = async { authenticator.refreshSingleFlight("old-token") }
        val second = async { authenticator.refreshSingleFlight("old-token") }

        assertEquals("new-token", first.await())
        assertEquals("new-token", second.await())
        assertEquals(1, refreshes)
    }

    private companion object {
        const val USER_JSON =
            """{"id":"user-1","email":"writer@example.com","handle":"writer","displayName":"Writer","googleConnected":false,"createdAt":"2026-07-16T00:00:00Z"}"""
        const val ERROR_JSON =
            """{"code":"VALIDATION_FAILED","message":"Request is invalid","fieldErrors":{"email":"Invalid email"},"requestId":"request-422"}"""
        const val ERROR_401_JSON =
            """{"code":"UNAUTHORIZED","message":"Authentication required","fieldErrors":{},"requestId":"request-401"}"""
        val JSON_HEADERS = headersOf(HttpHeaders.ContentType, "application/json")
    }
}
