package com.lestere.figurenote.server.auth

import io.vertx.core.MultiMap
import io.vertx.core.buffer.Buffer
import io.vertx.ext.web.client.WebClient
import io.vertx.kotlin.coroutines.coAwait
import java.net.URI
import java.time.Instant

class GoogleTokenExchangeRequest(
    val clientId: String,
    val clientSecret: String,
    val redirectUri: String,
    val authorizationCode: String,
    val codeVerifier: String,
) {
    val grantType: String = "authorization_code"

    override fun toString(): String =
        "GoogleTokenExchangeRequest(clientId=<redacted>, clientSecret=<redacted>, " +
            "redirectUri=$redirectUri, authorizationCode=<redacted>, " +
            "codeVerifier=<redacted>, grantType=$grantType)"
}

class GoogleProviderHttpResponse(
    val statusCode: Int,
    body: ByteArray,
) {
    val body: ByteArray = body.copyOf()

    override fun toString(): String =
        "GoogleProviderHttpResponse(statusCode=$statusCode, bodyBytes=${body.size})"
}

interface GoogleOidcExchangeTransport {
    suspend fun exchange(request: GoogleTokenExchangeRequest): GoogleProviderHttpResponse

    suspend fun tokenInfo(idToken: String): GoogleProviderHttpResponse
}

data class GoogleProviderEndpoints(
    val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    val tokenInfoEndpoint: String = "https://oauth2.googleapis.com/tokeninfo",
) {
    init {
        requireSecureEndpoint(tokenEndpoint, "Google token endpoint")
        requireSecureEndpoint(tokenInfoEndpoint, "Google tokeninfo endpoint")
    }

    private companion object {
        fun requireSecureEndpoint(value: String, label: String) {
            val uri = runCatching { URI(value) }.getOrNull()
                ?: throw IllegalArgumentException(
                    "$label must be an absolute HTTPS URL without credentials, query, or fragment",
                )
            require(
                uri.scheme.equals("https", ignoreCase = true) &&
                    !uri.host.isNullOrBlank() &&
                    uri.userInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null,
            ) { "$label must be an absolute HTTPS URL without credentials, query, or fragment" }
        }
    }
}

class VertxWebClientGoogleOidcTransport(
    private val webClient: WebClient,
    private val endpoints: GoogleProviderEndpoints = GoogleProviderEndpoints(),
    private val requestTimeoutMillis: Long = 10_000,
) : GoogleOidcExchangeTransport {
    init {
        require(requestTimeoutMillis > 0) { "Google request timeout must be positive" }
    }

    override suspend fun exchange(
        request: GoogleTokenExchangeRequest,
    ): GoogleProviderHttpResponse {
        val form = MultiMap.caseInsensitiveMultiMap()
            .add("client_id", request.clientId)
            .add("client_secret", request.clientSecret)
            .add("redirect_uri", request.redirectUri)
            .add("grant_type", request.grantType)
            .add("code", request.authorizationCode)
            .add("code_verifier", request.codeVerifier)
        val response = webClient.postAbs(endpoints.tokenEndpoint)
            .followRedirects(false)
            .timeout(requestTimeoutMillis)
            .sendForm(form)
            .coAwait()
        return response.toProviderResponse()
    }

    override suspend fun tokenInfo(idToken: String): GoogleProviderHttpResponse {
        val response = webClient.getAbs(endpoints.tokenInfoEndpoint)
            .followRedirects(false)
            .timeout(requestTimeoutMillis)
            .addQueryParam("id_token", idToken)
            .send()
            .coAwait()
        return response.toProviderResponse()
    }

    private fun io.vertx.ext.web.client.HttpResponse<Buffer>.toProviderResponse() =
        GoogleProviderHttpResponse(
            statusCode = statusCode(),
            body = bodyAsBuffer()?.bytes ?: ByteArray(0),
        )
}

class GoogleNetworkIdentityVerifier(
    private val config: GoogleOidcConfig,
    private val clientSecret: String,
    private val transport: GoogleOidcExchangeTransport,
) : GoogleIdentityVerifier {
    constructor(
        webClient: WebClient,
        config: GoogleOidcConfig,
        clientSecret: String,
        endpoints: GoogleProviderEndpoints = GoogleProviderEndpoints(),
        requestTimeoutMillis: Long = 10_000,
    ) : this(
        config = config,
        clientSecret = clientSecret,
        transport = VertxWebClientGoogleOidcTransport(
            webClient = webClient,
            endpoints = endpoints,
            requestTimeoutMillis = requestTimeoutMillis,
        ),
    )

    init {
        require(clientSecret.isNotBlank()) { "Google client secret must not be blank" }
        require(clientSecret.length <= MAX_CLIENT_SECRET_LENGTH) { "Google client secret is too long" }
    }

    override suspend fun verify(
        authorizationCode: String,
        pkceCodeVerifier: String,
    ): GoogleIdentityClaims {
        if (
            authorizationCode.isBlank() ||
            authorizationCode.length > MAX_AUTHORIZATION_CODE_LENGTH ||
            pkceCodeVerifier.length !in MIN_CODE_VERIFIER_LENGTH..MAX_CODE_VERIFIER_LENGTH ||
            !PKCE_VERIFIER_PATTERN.matches(pkceCodeVerifier)
        ) {
            throw InvalidGoogleIdentityException()
        }
        return try {
            val exchangeResponse = transport.exchange(
                GoogleTokenExchangeRequest(
                    clientId = config.clientId,
                    clientSecret = clientSecret,
                    redirectUri = config.redirectUri,
                    authorizationCode = authorizationCode,
                    codeVerifier = pkceCodeVerifier,
                ),
            )
            val idToken = try {
                exchangeResponse.requireSuccessfulJson()
                    .requiredString("id_token", MAX_ID_TOKEN_LENGTH)
                    .also { token ->
                        if (token.any(Char::isWhitespace)) throw InvalidGoogleIdentityException()
                    }
            } finally {
                exchangeResponse.body.fill(0)
            }

            val tokenInfoResponse = transport.tokenInfo(idToken)
            try {
                tokenInfoResponse.requireSuccessfulJson().toIdentityClaims()
            } finally {
                tokenInfoResponse.body.fill(0)
            }
        } catch (failure: InvalidGoogleIdentityException) {
            throw failure
        } catch (_: Throwable) {
            // Provider and transport messages can contain authorization material. Never propagate them.
            throw InvalidGoogleIdentityException()
        }
    }

    private fun GoogleProviderHttpResponse.requireSuccessfulJson(): io.vertx.core.json.JsonObject {
        if (statusCode !in 200..299 || body.size > MAX_RESPONSE_BYTES || body.isEmpty()) {
            throw InvalidGoogleIdentityException()
        }
        return try {
            io.vertx.core.json.JsonObject(String(body, Charsets.UTF_8))
        } catch (_: Throwable) {
            throw InvalidGoogleIdentityException()
        }
    }

    private fun io.vertx.core.json.JsonObject.toIdentityClaims(): GoogleIdentityClaims {
        val email = requiredString("email", MAX_EMAIL_LENGTH)
        return GoogleIdentityClaims(
            subject = requiredString("sub", MAX_SUBJECT_LENGTH),
            email = email,
            emailVerified = requiredBoolean("email_verified"),
            displayName = optionalString("name", MAX_DISPLAY_NAME_LENGTH)
                ?: email.substringBefore('@').take(MAX_DISPLAY_NAME_LENGTH),
            avatarUrl = optionalString("picture", MAX_AVATAR_URL_LENGTH),
            issuer = requiredString("iss", MAX_ISSUER_LENGTH),
            audience = requiredAudience(),
            nonce = requiredString("nonce", MAX_NONCE_LENGTH),
            expiresAt = Instant.ofEpochSecond(requiredEpochSecond("exp")),
        )
    }

    private fun io.vertx.core.json.JsonObject.requiredString(name: String, maxLength: Int): String {
        val value = getValue(name) as? String ?: throw InvalidGoogleIdentityException()
        if (value.isBlank() || value.length > maxLength) throw InvalidGoogleIdentityException()
        return value
    }

    private fun io.vertx.core.json.JsonObject.optionalString(name: String, maxLength: Int): String? {
        val raw = getValue(name) ?: return null
        val value = raw as? String ?: throw InvalidGoogleIdentityException()
        if (value.length > maxLength) throw InvalidGoogleIdentityException()
        return value.takeIf(String::isNotBlank)
    }

    private fun io.vertx.core.json.JsonObject.requiredBoolean(name: String): Boolean =
        when (val value = getValue(name)) {
            is Boolean -> value
            is String -> when (value) {
                "true" -> true
                "false" -> false
                else -> throw InvalidGoogleIdentityException()
            }
            else -> throw InvalidGoogleIdentityException()
        }

    private fun io.vertx.core.json.JsonObject.requiredAudience(): Set<String> =
        when (val value = getValue("aud")) {
            is String -> setOf(value.validAudience())
            is io.vertx.core.json.JsonArray -> {
                if (value.isEmpty || value.size() > MAX_AUDIENCE_VALUES) {
                    throw InvalidGoogleIdentityException()
                }
                value.map { audience ->
                    (audience as? String)?.validAudience() ?: throw InvalidGoogleIdentityException()
                }.toSet()
            }
            else -> throw InvalidGoogleIdentityException()
        }

    private fun String.validAudience(): String {
        if (isBlank() || length > MAX_AUDIENCE_LENGTH) throw InvalidGoogleIdentityException()
        return this
    }

    private fun io.vertx.core.json.JsonObject.requiredEpochSecond(name: String): Long {
        val value = when (val raw = getValue(name)) {
            is Byte -> raw.toLong()
            is Short -> raw.toLong()
            is Int -> raw.toLong()
            is Long -> raw
            is String -> raw.takeIf { it.length <= 12 && it.all(Char::isDigit) }?.toLongOrNull()
            else -> null
        } ?: throw InvalidGoogleIdentityException()
        if (value <= 0) throw InvalidGoogleIdentityException()
        return value
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 65_536
        private const val MAX_CLIENT_SECRET_LENGTH = 4_096
        private const val MAX_AUTHORIZATION_CODE_LENGTH = 4_096
        private const val MIN_CODE_VERIFIER_LENGTH = 43
        private const val MAX_CODE_VERIFIER_LENGTH = 128
        private const val MAX_ID_TOKEN_LENGTH = 16_384
        private const val MAX_SUBJECT_LENGTH = 255
        private const val MAX_EMAIL_LENGTH = 320
        private const val MAX_DISPLAY_NAME_LENGTH = 512
        private const val MAX_AVATAR_URL_LENGTH = 2_048
        private const val MAX_ISSUER_LENGTH = 255
        private const val MAX_AUDIENCE_LENGTH = 512
        private const val MAX_AUDIENCE_VALUES = 8
        private const val MAX_NONCE_LENGTH = 255
        private val PKCE_VERIFIER_PATTERN = Regex("^[A-Za-z0-9._~-]+$")
    }
}
