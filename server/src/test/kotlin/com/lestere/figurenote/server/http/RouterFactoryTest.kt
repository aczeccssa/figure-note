package com.lestere.figurenote.server.http

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.server.auth.AuthRoutes
import io.vertx.core.Vertx
import io.vertx.core.http.HttpHeaders
import io.vertx.core.http.HttpMethod
import io.vertx.core.http.HttpServer
import io.vertx.ext.web.Router
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Validation
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import kotlinx.serialization.SerializationException
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator
import org.junit.After
import org.junit.Before
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouterFactoryTest {
    private var vertx: Vertx? = null
    private var server: HttpServer? = null
    private lateinit var baseUrl: String
    private val client = HttpClient.newHttpClient()

    @Before
    fun startServer() {
        vertx = Vertx.vertx()
        startRouter()
    }

    @After
    fun stopServer() {
        server?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
        server = null
        vertx?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
        vertx = null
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
    fun requestIdsContainingControlCharactersAreRegenerated() {
        val response = send("/v1/missing", requestId = "client-id\tinjected")
        val error = response.apiError()

        UUID.fromString(response.requestId())
        assertEquals(response.requestId(), error.requestId)
        assertNotEquals("client-id\tinjected", response.requestId())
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
        assertEquals("GET", response.headers().firstValue("allow").get())
        assertEquals(response.requestId(), error.requestId)
    }

    @Test
    fun recognizedHttpStatusesUseCanonicalSafeApiErrors() {
        val expected = mapOf(
            400 to ("BAD_REQUEST" to "Request is invalid"),
            401 to ("UNAUTHORIZED" to "Authentication required"),
            403 to ("FORBIDDEN" to "Access denied"),
            404 to ("NOT_FOUND" to "Resource not found"),
            405 to ("METHOD_NOT_ALLOWED" to "Method not allowed"),
            409 to ("CONFLICT" to "Resource conflict"),
            413 to ("PAYLOAD_TOO_LARGE" to "Payload too large"),
            415 to ("UNSUPPORTED_MEDIA_TYPE" to "Unsupported media type"),
            417 to ("EXPECTATION_FAILED" to "Request expectation could not be met"),
            422 to ("UNPROCESSABLE_ENTITY" to "Request could not be processed"),
            429 to ("TOO_MANY_REQUESTS" to "Too many requests"),
            503 to ("SERVICE_UNAVAILABLE" to "Service unavailable"),
        )
        restartRouter(
            installers = listOf { router ->
                expected.keys.forEach { status ->
                    router.get("/v1/status/$status").handler { context ->
                        context.fail(status, IllegalStateException("private-status-$status"))
                    }
                }
            },
        )

        expected.forEach { (status, canonical) ->
            val response = send("/v1/status/$status")
            val error = response.apiError()

            assertEquals(status, response.statusCode())
            assertEquals(canonical.first, error.code)
            assertEquals(canonical.second, error.message)
            assertEquals(response.requestId(), error.requestId)
            assertFalse(response.body().contains("private-status-$status"))
        }
    }

    @Test
    fun typedClientAndStatusFailuresUseOnlyExplicitSafeDetails() {
        restartRouter(
            installers = listOf { router ->
                router.post("/v1/client-input").handler { context ->
                    context.fail(
                        ClientInputException(
                            code = "INVALID_NOTE_INPUT",
                            safeMessage = "Note input is invalid",
                            fieldErrors = mapOf("title" to "Title is required"),
                        ),
                    )
                }
                router.post("/v1/conflict").handler { context ->
                    context.fail(
                        ApiStatusException(
                            status = 409,
                            code = "NOTE_CONFLICT",
                            safeMessage = "Note already exists",
                        ),
                    )
                }
            },
        )

        val clientInput = send(path = "/v1/client-input", method = HttpMethod.POST)
        val clientInputError = clientInput.apiError()
        assertEquals(400, clientInput.statusCode())
        assertEquals("INVALID_NOTE_INPUT", clientInputError.code)
        assertEquals("Note input is invalid", clientInputError.message)
        assertEquals(mapOf("title" to "Title is required"), clientInputError.fieldErrors)
        assertEquals(clientInput.requestId(), clientInputError.requestId)

        val conflict = send(path = "/v1/conflict", method = HttpMethod.POST)
        val conflictError = conflict.apiError()
        assertEquals(409, conflict.statusCode())
        assertEquals("NOTE_CONFLICT", conflictError.code)
        assertEquals("Note already exists", conflictError.message)
        assertEquals(conflict.requestId(), conflictError.requestId)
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
        assertEquals(
            "true",
            allowed.headers().firstValue("access-control-allow-credentials").get(),
        )
        assertEquals(403, denied.statusCode())
        assertFalse(denied.headers().firstValue("access-control-allow-origin").isPresent)
        assertEquals("FORBIDDEN", denied.apiError().code)
        assertEquals(denied.requestId(), denied.apiError().requestId)
        assertFalse(denied.body().contains("CORS Rejected"))
    }

    @Test
    fun corsPreflightIncludesConfiguredAllowHeaders() {
        val response = send(
            path = "/health/live",
            method = HttpMethod.OPTIONS,
            origin = "https://notes.example.com",
            accessControlRequestMethod = "GET",
            accessControlRequestHeaders =
                "Authorization, Content-Type, X-Request-Id",
        )

        assertEquals(204, response.statusCode())
        assertEquals("", response.body())
        assertEquals(
            "https://notes.example.com",
            response.headers().firstValue("access-control-allow-origin").get(),
        )
        assertEquals(
            "true",
            response.headers().firstValue("access-control-allow-credentials").get(),
        )
        val methods = response.headers().firstValue("access-control-allow-methods").get()
            .split(',')
            .map(String::trim)
            .toSet()
        val headers = response.headers().firstValue("access-control-allow-headers").get()
            .split(',')
            .map(String::lowercase)
            .toSet()
        assertTrue("GET" in methods)
        assertTrue("POST" in methods)
        assertEquals(
            setOf(
                "authorization",
                "content-type",
                "x-request-id",
            ),
            headers,
        )
        UUID.fromString(response.requestId())
    }

    @Test
    fun corsDoesNotAuthorizeNativeClientModeHeaderForBrowsers() {
        val response = send(
            path = "/health/live",
            method = HttpMethod.OPTIONS,
            origin = "https://notes.example.com",
            accessControlRequestMethod = "GET",
            accessControlRequestHeaders = AuthRoutes.CLIENT_MODE_HEADER,
        )

        assertEquals(204, response.statusCode())
        val allowedHeaders = response.headers()
            .firstValue("access-control-allow-headers")
            .orElse("")
            .lowercase()
        assertFalse(AuthRoutes.CLIENT_MODE_HEADER.lowercase() in allowedHeaders)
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
    fun bodiesAtTheExactLimitAreAccepted() {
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
            body = "x".repeat(RouterFactory.BODY_LIMIT_BYTES.toInt()),
            contentType = "application/json",
        )

        assertEquals(200, response.statusCode())
        assertEquals("{\"status\":\"accepted\"}", response.body())
    }

    @Test
    fun chunkedBodiesOverTheLimitUseUniformApiErrors() {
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
            body = "x".repeat(RouterFactory.BODY_LIMIT_BYTES.toInt() + 1),
            contentType = "application/json",
            chunked = true,
        )
        val error = response.apiError()

        assertEquals(413, response.statusCode())
        assertEquals("PAYLOAD_TOO_LARGE", error.code)
        assertEquals(response.requestId(), error.requestId)
    }

    @Test
    fun multipartBodiesAreRejectedBeforeRouteHandling() {
        val routeInvoked = AtomicBoolean(false)
        restartRouter(
            installers = listOf { router ->
                router.post("/v1/body").handler { context ->
                    routeInvoked.set(true)
                    context.response().end()
                }
            },
        )
        val boundary = "figure-note-boundary"
        val multipartBody =
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"private-note.txt\"\r\n" +
                "Content-Type: text/plain\r\n" +
                "\r\n" +
                "private multipart note\r\n" +
                "--$boundary--\r\n"

        val response = send(
            path = "/v1/body",
            method = HttpMethod.POST,
            body = multipartBody,
            contentType = "multipart/form-data; boundary=$boundary",
        )
        val error = response.apiError()

        assertEquals(415, response.statusCode())
        assertEquals("UNSUPPORTED_MEDIA_TYPE", error.code)
        assertEquals(response.requestId(), error.requestId)
        assertFalse(routeInvoked.get())
        assertFalse(response.body().contains("private multipart note"))
    }

    @Test
    fun formAttributesAreNotMergedIntoRequestParameters() {
        val mergedFormValue = AtomicReference<String?>()
        restartRouter(
            installers = listOf { router ->
                router.post("/v1/form").handler { context ->
                    mergedFormValue.set(context.request().getParam("title"))
                    context.response()
                        .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                        .end("{\"status\":\"accepted\"}")
                }
            },
        )

        val response = send(
            path = "/v1/form",
            method = HttpMethod.POST,
            body = "title=private-form-title",
            contentType = "application/x-www-form-urlencoded",
        )

        assertEquals(200, response.statusCode())
        assertNull(mergedFormValue.get())
    }

    @Test
    fun arbitraryArgumentSerializationAndRuntimeExceptionsAreInternalAndRedacted() {
        restartRouter(
            installers = listOf { router ->
                router.get("/v1/argument-error").handler { context ->
                    context.fail(IllegalArgumentException("secret note validation detail"))
                }
                router.get("/v1/serialization-error").handler { context ->
                    context.fail(SerializationException("secret response serialization detail"))
                }
                router.get("/v1/crash").handler {
                    error("secret note at /private/notes/42")
                }
            },
        )

        val argumentError = send("/v1/argument-error")
        assertEquals(500, argumentError.statusCode())
        assertEquals("INTERNAL_ERROR", argumentError.apiError().code)
        assertFalse(argumentError.body().contains("secret note validation detail"))

        val serializationError = send("/v1/serialization-error")
        assertEquals(500, serializationError.statusCode())
        assertEquals("INTERNAL_ERROR", serializationError.apiError().code)
        assertFalse(serializationError.body().contains("secret response serialization detail"))

        val crash = send("/v1/crash")
        val crashError = crash.apiError()
        assertEquals(500, crash.statusCode())
        assertEquals("INTERNAL_ERROR", crashError.code)
        assertEquals("Internal server error", crashError.message)
        assertEquals(crash.requestId(), crashError.requestId)
        assertFalse(crash.body().contains("secret note"))
        assertFalse(crash.body().contains("/private/notes/42"))
    }

    @Test
    fun constraintViolationsUseSafePropertyMessagesWithoutInvalidValues() {
        val validatorFactory = Validation.byDefaultProvider()
            .configure()
            .messageInterpolator(ParameterMessageInterpolator())
            .buildValidatorFactory()
        val violations = try {
            validatorFactory.validator.validate(
                InvalidPayload(
                    title = "private-invalid-title",
                    summary = "private-invalid-summary",
                ),
            )
        } finally {
            validatorFactory.close()
        }
        assertEquals(2, violations.size)
        restartRouter(
            installers = listOf { router ->
                router.post("/v1/validated").handler { context ->
                    context.fail(ConstraintViolationException(violations))
                }
            },
        )

        val response = send(path = "/v1/validated", method = HttpMethod.POST)
        val error = response.apiError()

        assertEquals(400, response.statusCode())
        assertEquals("BAD_REQUEST", error.code)
        assertEquals(
            mapOf(
                "summary" to "has invalid format",
                "title" to "must be at most 3 characters",
            ),
            error.fieldErrors,
        )
        assertEquals(response.requestId(), error.requestId)
        assertFalse(response.body().contains("private-invalid-title"))
        assertFalse(response.body().contains("private-invalid-summary"))
    }

    private fun restartRouter(
        readinessProbe: suspend () -> Boolean = { true },
        installers: List<(Router) -> Unit> = emptyList(),
    ) {
        server?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
        server = null
        startRouter(readinessProbe, installers)
    }

    private fun startRouter(
        readinessProbe: suspend () -> Boolean = { true },
        installers: List<(Router) -> Unit> = emptyList(),
    ) {
        val ownedVertx = checkNotNull(vertx)
        val router = RouterFactory(
            vertx = ownedVertx,
            allowedOrigins = setOf("https://notes.example.com"),
            readinessProbe = readinessProbe,
            installers = installers,
        ).create()
        server = ownedVertx.createHttpServer()
            .requestHandler(router)
            .listen(0, "127.0.0.1")
            .toCompletionStage()
            .toCompletableFuture()
            .get()
        baseUrl = "http://127.0.0.1:${checkNotNull(server).actualPort()}"
    }

    private fun send(
        path: String,
        method: HttpMethod = HttpMethod.GET,
        body: String? = null,
        origin: String? = null,
        requestId: String? = null,
        contentType: String? = null,
        accessControlRequestMethod: String? = null,
        accessControlRequestHeaders: String? = null,
        chunked: Boolean = false,
    ): HttpResponse<String> {
        val publisher = when {
            body == null -> HttpRequest.BodyPublishers.noBody()
            chunked -> HttpRequest.BodyPublishers.ofInputStream {
                ByteArrayInputStream(body.toByteArray())
            }
            else -> HttpRequest.BodyPublishers.ofString(body)
        }
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .method(method.name(), publisher)
            .header(HttpHeaders.ACCEPT.toString(), "application/json")
        origin?.let { builder.header(HttpHeaders.ORIGIN.toString(), it) }
        requestId?.let { builder.header("X-Request-Id", it) }
        contentType?.let { builder.header(HttpHeaders.CONTENT_TYPE.toString(), it) }
        accessControlRequestMethod?.let {
            builder.header("Access-Control-Request-Method", it)
        }
        accessControlRequestHeaders?.let {
            builder.header("Access-Control-Request-Headers", it)
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.requestId(): String =
        headers().firstValue("x-request-id").get()

    private fun HttpResponse<String>.apiError(): ApiErrorDto =
        ContractJson.decodeFromString(body())

    private data class InvalidPayload(
        @field:Size(max = 3, message = "must be at most 3 characters")
        val title: String,
        @field:Pattern(regexp = "public", message = "has invalid format")
        val summary: String,
    )
}
