package com.lestere.figurenote.core.network

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString

class ApiClient(
    private val client: HttpClient,
    private val baseUrl: String,
    private val clientName: String,
    private val accessToken: () -> String?,
    private val authenticator: SessionAuthenticator? = null,
) {
    init {
        require(baseUrl.isNotBlank()) { "baseUrl must not be blank" }
        require(clientName.isNotBlank()) { "clientName must not be blank" }
    }

    suspend inline fun <reified Response : Any> get(
        path: String,
        parameters: Map<String, String?> = emptyMap(),
        authenticated: Boolean = true,
    ): Response = execute(
        method = HttpMethod.Get,
        path = path,
        parameters = parameters,
        authenticated = authenticated,
    ).body()

    suspend inline fun <reified Request : Any, reified Response : Any> post(
        path: String,
        request: Request,
        authenticated: Boolean = true,
    ): Response = execute(
        method = HttpMethod.Post,
        path = path,
        authenticated = authenticated,
    ) {
        contentType(ContentType.Application.Json)
        setBody(request)
    }.body()

    suspend inline fun <reified Request : Any> postNoContent(
        path: String,
        request: Request,
        authenticated: Boolean = true,
    ) {
        execute(
            method = HttpMethod.Post,
            path = path,
            authenticated = authenticated,
        ) {
            contentType(ContentType.Application.Json)
            setBody(request)
        }.bodyAsText()
    }

    @PublishedApi
    internal suspend fun execute(
        method: HttpMethod,
        path: String,
        parameters: Map<String, String?> = emptyMap(),
        authenticated: Boolean,
        configure: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse {
        val currentToken = accessToken().takeUnless { it.isNullOrBlank() }
        val firstResponse = executeOnce(
            method = method,
            path = path,
            parameters = parameters,
            token = currentToken,
            authenticated = authenticated,
            configure = configure,
        )
        if (firstResponse.status.isSuccess()) return firstResponse

        val firstFailure = firstResponse.toRequestException()
        if (
            authenticated &&
            firstResponse.status == HttpStatusCode.Unauthorized &&
            authenticator != null
        ) {
            val refreshedToken = authenticator.refreshSingleFlight(currentToken)
                ?.takeIf(String::isNotBlank)
            if (refreshedToken != null) {
                val retryResponse = executeOnce(
                    method = method,
                    path = path,
                    parameters = parameters,
                    token = refreshedToken,
                    authenticated = true,
                    configure = configure,
                )
                if (retryResponse.status.isSuccess()) return retryResponse
                throw retryResponse.toRequestException()
            }
        }
        throw firstFailure
    }

    private suspend fun executeOnce(
        method: HttpMethod,
        path: String,
        parameters: Map<String, String?>,
        token: String?,
        authenticated: Boolean,
        configure: HttpRequestBuilder.() -> Unit,
    ): HttpResponse = client.request(baseUrl.trimEnd('/') + "/" + path.trimStart('/')) {
        this.method = method
        expectSuccess = false
        accept(ContentType.Application.Json)
        if (!clientName.equals(BROWSER_CLIENT, ignoreCase = true)) {
            header(CLIENT_HEADER, clientName)
        }
        parameters.forEach { (name, value) ->
            value?.let { parameter(name, it) }
        }
        if (authenticated) token?.let(::bearerAuth)
        configure()
    }

    private suspend fun HttpResponse.toRequestException(): ApiRequestException {
        val responseBody = bodyAsText()
        val apiError = try {
            ContractJson.decodeFromString<ApiErrorDto>(responseBody)
        } catch (_: SerializationException) {
            null
        }
        return ApiRequestException(
            status = status,
            apiError = apiError,
            requestId = apiError?.requestId ?: headers[REQUEST_ID_HEADER],
        )
    }

    companion object {
        const val CLIENT_HEADER = "X-Figure-Note-Client"
        const val REQUEST_ID_HEADER = "X-Request-Id"
        private const val BROWSER_CLIENT = "browser"

        fun createClient(engine: HttpClientEngine): HttpClient = HttpClient(engine) {
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 20_000
            }
            install(ContentNegotiation) {
                json(ContractJson)
            }
        }
    }
}

class ApiRequestException(
    val status: HttpStatusCode,
    val apiError: ApiErrorDto?,
    val requestId: String?,
) : RuntimeException(apiError?.message ?: "Request failed with HTTP ${status.value}")

class SessionAuthenticator(
    private val refresh: suspend () -> String?,
) {
    private val mutex = Mutex()
    private var latestToken: String? = null

    suspend fun refreshSingleFlight(currentToken: String?): String? = mutex.withLock {
        latestToken?.takeIf { it != currentToken } ?: refresh().also { latestToken = it }
    }

    fun updateToken(value: String?) {
        latestToken = value
    }
}
