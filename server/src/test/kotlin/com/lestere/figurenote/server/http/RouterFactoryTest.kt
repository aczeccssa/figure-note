package com.lestere.figurenote.server.http

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import io.vertx.core.Vertx
import io.vertx.core.http.HttpHeaders
import io.vertx.core.http.HttpMethod
import io.vertx.core.http.HttpServer
import io.vertx.ext.web.Router
import org.junit.After
import org.junit.Before
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RouterFactoryTest {
    private lateinit var vertx: Vertx
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val client = HttpClient.newHttpClient()

    @Before
    fun startServer() {
        vertx = Vertx.vertx()
        startRouter()
    }

    @After
    fun stopServer() {
        server.close().toCompletionStage().toCompletableFuture().get()
        vertx.close().toCompletionStage().toCompletableFuture().get()
    }

    @Test
    fun healthEndpointsReturnJsonAndGeneratedRequestIds() {
        val live = send("/health/live")
        val ready = send("/health/ready")

        assertEquals(200, live.statusCode())
        assertEquals("application/json", live.headers().firstValue("content-type").get())
        assertEquals("{\"status\":\"up\"}", live.body())
        UUID.fromString(live.requestId())
        assertEquals(200, ready.statusCode())
        assertEquals("application/json", ready.headers().firstValue("content-type").get())
        assertEquals("{\"status\":\"ready\"}", ready.body())
        UUID.fromString(ready.requestId())
        assertNotEquals(live.requestId(), ready.requestId())
    }

    @Test
    fun requestIdsArePreservedWhenSafeAndRegeneratedWhenInvalid() {
        val supplied = send("/v1/missing", requestId = "client-request_123")
        val suppliedError = supplied.apiError()

        assertEquals("client-request_123", supplied.requestId())
        assertEquals(supplied.requestId(), suppliedError.requestId)

        val invalid = send("/v1/missing", requestId = "x".repeat(129))
        val invalidError = invalid.apiError()
        UUID.fromString(invalid.requestId())
        assertEquals(invalid.requestId(), invalidError.requestId)
    }

    @Test
    fun readinessReturnsServiceUnavailableForFalseAndExceptions() {
        restartRouter(readinessProbe = { false })
        val unavailable = send("/health/ready")
        val unavailableError = unavailable.apiError()

        assertEquals(503, unavailable.statusCode())
        assertEquals("application/json", unavailable.headers().firstValue("content-type").get())
        assertEquals("SERVICE_UNAVAILABLE", unavailableError.code)
        assertEquals(unavailable.requestId(), unavailableError.requestId)

        restartRouter(readinessProbe = { error("database-password-must-not-leak") })
        val failed = send("/health/ready")
        val failedError = failed.apiError()

        assertEquals(503, failed.statusCode())
        assertEquals("SERVICE_UNAVAILABLE", failedError.code)
        assertEquals(failed.requestId(), failedError.requestId)
        assertFalse(failed.body().contains("database-password-must-not-leak"))
    }

    @Test
    fun missingRoutesUseUniformSafeApiErrors() {
        val response = send("/v1/missing")
        val error = response.apiError()

        assertEquals(404, response.statusCode())
        assertEquals("application/json", response.headers().firstValue("content-type").get())
        assertEquals("NOT_FOUND", error.code)
        assertEquals(response.requestId(), error.requestId)
        assertFalse(error.message.contains("/v1/missing"))
        assertFalse(response.body().contains("/v1/missing"))
    }

    @Test
    fun unsupportedMethodsUseUniformApiErrors() {
        val response = send(path = "/health/live", method = HttpMethod.POST)
        val error = response.apiError()

        assertEquals(405, response.statusCode())
        assertEquals("METHOD_NOT_ALLOWED", error.code)
        assertEquals(response.requestId(), error.requestId)
    }

    @Test
    fun unauthorizedAndForbiddenFailuresUseCanonicalSafeApiErrors() {
        restartRouter(
            installers = listOf { router ->
                router.get("/v1/unauthorized").handler { context ->
                    context.fail(401, IllegalStateException("private bearer token"))
                }
                router.get("/v1/forbidden").handler { context ->
                    context.fail(403, IllegalStateException("private note title"))
                }
            },
        )

        val unauthorized = send(
            path = "/v1/unauthorized",
            requestId = "auth-request-401",
        )
        val unauthorizedError = unauthorized.apiError()
        assertEquals(401, unauthorized.statusCode())
        assertEquals("UNAUTHORIZED", unauthorizedError.code)
        assertEquals("Authentication required", unauthorizedError.message)
        assertEquals("auth-request-401", unauthorized.requestId())
        assertEquals(unauthorized.requestId(), unauthorizedError.requestId)
        assertFalse(unauthorized.body().contains("private bearer token"))

        val forbidden = send(
            path = "/v1/forbidden",
            requestId = "auth-request-403",
        )
        val forbiddenError = forbidden.apiError()
        assertEquals(403, forbidden.statusCode())
        assertEquals("FORBIDDEN", forbiddenError.code)
        assertEquals("Access denied", forbiddenError.message)
        assertEquals("auth-request-403", forbidden.requestId())
        assertEquals(forbidden.requestId(), forbiddenError.requestId)
        assertFalse(forbidden.body().contains("private note title"))
    }

    @Test
    fun corsAllowsConfiguredOriginsOnly() {
        val allowed = send(
            path = "/health/live",
            origin = "https://notes.example.com",
        )
        val denied = send(
            path = "/health/live",
            origin = "https://attacker.example",
        )

        assertEquals(
            "https://notes.example.com",
            allowed.headers().firstValue("access-control-allow-origin").get(),
        )
        assertFalse(denied.headers().firstValue("access-control-allow-origin").isPresent)
    }

    @Test
    fun oversizedBodiesUseUniformApiErrors() {
        restartRouter(
            installers = listOf { router ->
                router.post("/v1/body").handler { context ->
                    context.response()
                        .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                        .end("{\"status\":\"accepted\"}")
                }
            },
        )

        val response = send(
            path = "/v1/body",
            method = HttpMethod.POST,
            body = "x".repeat(540_673),
            contentType = "application/json",
        )
        val error = response.apiError()

        assertEquals(413, response.statusCode())
        assertEquals("PAYLOAD_TOO_LARGE", error.code)
        assertEquals(response.requestId(), error.requestId)
    }

    @Test
    fun badRequestsAndUnexpectedExceptionsAreRedacted() {
        restartRouter(
            installers = listOf { router ->
                router.get("/v1/bad-request").handler { context ->
                    context.fail(IllegalArgumentException("secret note validation detail"))
                }
                router.get("/v1/crash").handler {
                    error("secret note at /private/notes/42")
                }
            },
        )

        val badRequest = send("/v1/bad-request")
        val badRequestError = badRequest.apiError()
        assertEquals(400, badRequest.statusCode())
        assertEquals("BAD_REQUEST", badRequestError.code)
        assertFalse(badRequest.body().contains("secret note validation detail"))

        val crash = send("/v1/crash")
        val crashError = crash.apiError()
        assertEquals(500, crash.statusCode())
        assertEquals("INTERNAL_ERROR", crashError.code)
        assertEquals("Internal server error", crashError.message)
        assertEquals(crash.requestId(), crashError.requestId)
        assertFalse(crash.body().contains("secret note"))
        assertFalse(crash.body().contains("/private/notes/42"))
    }

    private fun restartRouter(
        readinessProbe: suspend () -> Boolean = { true },
        installers: List<(Router) -> Unit> = emptyList(),
    ) {
        server.close().toCompletionStage().toCompletableFuture().get()
        startRouter(readinessProbe, installers)
    }

    private fun startRouter(
        readinessProbe: suspend () -> Boolean = { true },
        installers: List<(Router) -> Unit> = emptyList(),
    ) {
        val router = RouterFactory(
            vertx = vertx,
            allowedOrigins = setOf("https://notes.example.com"),
            readinessProbe = readinessProbe,
            installers = installers,
        ).create()
        server = vertx.createHttpServer()
            .requestHandler(router)
            .listen(0, "127.0.0.1")
            .toCompletionStage()
            .toCompletableFuture()
            .get()
        baseUrl = "http://127.0.0.1:${server.actualPort()}"
    }

    private fun send(
        path: String,
        method: HttpMethod = HttpMethod.GET,
        body: String? = null,
        origin: String? = null,
        requestId: String? = null,
        contentType: String? = null,
    ): HttpResponse<String> {
        val publisher = body?.let(HttpRequest.BodyPublishers::ofString)
            ?: HttpRequest.BodyPublishers.noBody()
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .method(method.name(), publisher)
            .header(HttpHeaders.ACCEPT.toString(), "application/json")
        origin?.let { builder.header(HttpHeaders.ORIGIN.toString(), it) }
        requestId?.let { builder.header("X-Request-Id", it) }
        contentType?.let { builder.header(HttpHeaders.CONTENT_TYPE.toString(), it) }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.requestId(): String =
        headers().firstValue("x-request-id").get()

    private fun HttpResponse<String>.apiError(): ApiErrorDto =
        ContractJson.decodeFromString(body())
}
