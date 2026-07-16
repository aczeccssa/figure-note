package com.lestere.figurenote.core.network

import io.ktor.client.HttpClient
import io.ktor.http.URLProtocol
import io.ktor.http.Url

data class PlatformNetworkConfiguration(
    val apiBaseUrl: String,
    val clientMode: String,
    val oauthReturnUri: String,
) {
    init {
        require(
            apiBaseUrl.startsWith("/") ||
                apiBaseUrl.startsWith("http://") ||
                apiBaseUrl.startsWith("https://"),
        )
        require(clientMode == "native" || clientMode == "browser")
        require(oauthReturnUri.contains("://"))
    }
}

expect fun createPlatformHttpClient(): HttpClient

expect fun platformNetworkConfiguration(platformContext: Any? = null): PlatformNetworkConfiguration

internal fun nativePlatformNetworkConfiguration(
    configuredApiBaseUrl: String?,
    localDevelopmentApiBaseUrl: String?,
    allowInsecureLocalApi: Boolean,
): PlatformNetworkConfiguration {
    val configured = configuredApiBaseUrl
        ?.trim()
        ?.takeUnless { it.isEmpty() || it.contains("$(") }
    val baseUrl = (configured ?: localDevelopmentApiBaseUrl?.trim()?.takeUnless(String::isEmpty))
        ?: error(
            "Figure Note API base URL is missing. Configure an HTTPS endpoint for this build.",
        )
    val normalizedBaseUrl = baseUrl.trimEnd('/')
    val parsedUrl = try {
        Url(normalizedBaseUrl)
    } catch (cause: Throwable) {
        throw IllegalArgumentException("Figure Note API base URL is invalid", cause)
    }

    require(parsedUrl.user == null && parsedUrl.password == null) {
        "Figure Note API base URL must not contain user information"
    }
    require(
        parsedUrl.protocol == URLProtocol.HTTPS ||
            allowInsecureLocalApi &&
            parsedUrl.protocol == URLProtocol.HTTP &&
            parsedUrl.host.isLocalDevelopmentHost(),
    ) {
        "Native production API endpoints must use HTTPS; insecure HTTP is limited to explicit loopback development builds."
    }

    return PlatformNetworkConfiguration(
        apiBaseUrl = normalizedBaseUrl,
        clientMode = "native",
        oauthReturnUri = "figurenote://auth",
    )
}

private fun String.isLocalDevelopmentHost(): Boolean {
    val host = lowercase()
    return host == "localhost" ||
        host == "127.0.0.1" ||
        host == "::1" ||
        host == "10.0.2.2"
}
