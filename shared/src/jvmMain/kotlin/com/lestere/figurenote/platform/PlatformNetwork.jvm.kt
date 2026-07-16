package com.lestere.figurenote.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO

actual fun createPlatformHttpClient(): HttpClient = ApiClient.createClient(CIO.create())

actual fun platformNetworkConfiguration(platformContext: Any?): PlatformNetworkConfiguration {
    val configuredApiBaseUrl = System.getProperty("figurenote.apiBaseUrl")
        ?: System.getenv("FIGURE_NOTE_API_BASE_URL")
    val allowLocalDevelopment = System.getProperty("figurenote.allowInsecureLocalApi")
        ?.toBooleanStrictOrNull()
        ?: System.getenv("FIGURE_NOTE_ALLOW_INSECURE_LOCAL_API")?.toBooleanStrictOrNull()
        ?: false
    return nativePlatformNetworkConfiguration(
        configuredApiBaseUrl = configuredApiBaseUrl,
        localDevelopmentApiBaseUrl = if (allowLocalDevelopment) {
            "http://127.0.0.1:8088/v1"
        } else {
            null
        },
        allowInsecureLocalApi = allowLocalDevelopment,
    )
}
