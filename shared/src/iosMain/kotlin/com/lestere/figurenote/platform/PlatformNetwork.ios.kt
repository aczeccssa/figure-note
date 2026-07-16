package com.lestere.figurenote.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import platform.Foundation.NSBundle
import platform.Foundation.NSNumber

actual fun createPlatformHttpClient(): HttpClient = ApiClient.createClient(Darwin.create())

actual fun platformNetworkConfiguration(platformContext: Any?): PlatformNetworkConfiguration {
    val bundle = NSBundle.mainBundle
    val allowInsecureLocalApi = when (
        val value = bundle.objectForInfoDictionaryKey(ALLOW_INSECURE_LOCAL_API_KEY)
    ) {
        is NSNumber -> value.boolValue
        is String -> value.equals("true", ignoreCase = true) ||
            value.equals("yes", ignoreCase = true) ||
            value == "1"
        else -> false
    }
    return nativePlatformNetworkConfiguration(
        configuredApiBaseUrl = bundle.objectForInfoDictionaryKey(API_BASE_URL_KEY) as? String,
        localDevelopmentApiBaseUrl = null,
        allowInsecureLocalApi = allowInsecureLocalApi,
    )
}

private const val API_BASE_URL_KEY = "FigureNoteApiBaseUrl"
private const val ALLOW_INSECURE_LOCAL_API_KEY = "FigureNoteAllowInsecureLocalApi"
