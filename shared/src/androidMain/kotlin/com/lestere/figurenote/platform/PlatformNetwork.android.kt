package com.lestere.figurenote.core.network

import android.content.Context
import android.content.pm.PackageManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

actual fun createPlatformHttpClient(): HttpClient = ApiClient.createClient(OkHttp.create())

actual fun platformNetworkConfiguration(platformContext: Any?): PlatformNetworkConfiguration {
    val context = requireNotNull(platformContext as? Context) {
        "Android network configuration requires an application Context"
    }
    @Suppress("DEPRECATION")
    val metadata = context.packageManager.getApplicationInfo(
        context.packageName,
        PackageManager.GET_META_DATA,
    ).metaData
    return nativePlatformNetworkConfiguration(
        configuredApiBaseUrl = metadata?.getString(API_BASE_URL_KEY),
        localDevelopmentApiBaseUrl = null,
        allowInsecureLocalApi = metadata?.getBoolean(ALLOW_INSECURE_LOCAL_API_KEY, false)
            ?: false,
    )
}

private const val API_BASE_URL_KEY = "com.lestere.figurenote.API_BASE_URL"
private const val ALLOW_INSECURE_LOCAL_API_KEY =
    "com.lestere.figurenote.ALLOW_INSECURE_LOCAL_API"
