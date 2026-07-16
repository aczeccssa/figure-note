@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.lestere.figurenote.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js

actual fun createPlatformHttpClient(): HttpClient = ApiClient.createClient(Js.create())

actual fun platformNetworkConfiguration(platformContext: Any?) = PlatformNetworkConfiguration(
    apiBaseUrl = "/v1",
    clientMode = "browser",
    oauthReturnUri = "${browserOrigin()}/auth/google",
)

@JsFun("() => globalThis.location?.origin ?? 'http://127.0.0.1:8080'")
private external fun browserOrigin(): String
