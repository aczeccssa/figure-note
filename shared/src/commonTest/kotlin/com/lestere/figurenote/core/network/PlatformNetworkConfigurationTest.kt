package com.lestere.figurenote.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlatformNetworkConfigurationTest {
    @Test
    fun productionConfigurationAcceptsInjectedHttpsEndpoint() {
        val configuration = nativePlatformNetworkConfiguration(
            configuredApiBaseUrl = "  https://api.figure-note.example/v1/  ",
            localDevelopmentApiBaseUrl = null,
            allowInsecureLocalApi = false,
        )

        assertEquals("https://api.figure-note.example/v1", configuration.apiBaseUrl)
    }

    @Test
    fun productionConfigurationRejectsHttpEndpoint() {
        assertFailsWith<IllegalArgumentException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "http://api.figure-note.example/v1",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = false,
            )
        }
    }

    @Test
    fun developmentConfigurationAllowsOnlyExplicitLoopbackHttpEndpoint() {
        val configuration = nativePlatformNetworkConfiguration(
            configuredApiBaseUrl = null,
            localDevelopmentApiBaseUrl = "http://10.0.2.2:8088/v1",
            allowInsecureLocalApi = true,
        )

        assertEquals("http://10.0.2.2:8088/v1", configuration.apiBaseUrl)
        assertFailsWith<IllegalArgumentException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "http://192.168.1.20:8088/v1",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = true,
            )
        }
    }

    @Test
    fun developmentConfigurationRejectsLoopbackUserInfoSpoofing() {
        assertFailsWith<IllegalArgumentException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "http://127.0.0.1:8088@evil.example/v1",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = true,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "http://user:password@localhost:8088/v1",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = true,
            )
        }
    }

    @Test
    fun productionConfigurationRejectsCredentialsInHttpsEndpoint() {
        assertFailsWith<IllegalArgumentException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "https://user:password@api.figure-note.example/v1",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = false,
            )
        }
    }

    @Test
    fun missingProductionEndpointFailsClosed() {
        assertFailsWith<IllegalStateException> {
            nativePlatformNetworkConfiguration(
                configuredApiBaseUrl = "$(FIGURE_NOTE_API_BASE_URL)",
                localDevelopmentApiBaseUrl = null,
                allowInsecureLocalApi = false,
            )
        }
    }
}
