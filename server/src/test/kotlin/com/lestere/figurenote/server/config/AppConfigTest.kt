package com.lestere.figurenote.server.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppConfigTest {
    @Test
    fun configRequiresDatabaseJwtAndPublicOrigins() {
        val error = assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(emptyMap())
        }

        assertTrue(error.message.orEmpty().contains("FIGURE_NOTE_DATABASE_URL"))
        assertTrue(error.message.orEmpty().contains("FIGURE_NOTE_JWT_PRIVATE_KEY"))
        assertTrue(error.message.orEmpty().contains("FIGURE_NOTE_ALLOWED_ORIGINS"))
        assertTrue(error.message.orEmpty().contains("FIGURE_NOTE_CURSOR_HMAC_SECRET"))
    }

    @Test
    fun configParsesDefaultsAndCommaSeparatedOrigins() {
        val config = AppConfig.fromEnvironment(validEnvironment())

        assertEquals(8080, config.httpPort)
        assertEquals("0.0.0.0", config.httpHost)
        assertEquals(
            setOf("https://notes.example.com", "http://localhost:8081"),
            config.allowedOrigins,
        )
        assertEquals(15, config.accessTokenMinutes)
        assertEquals(30, config.refreshTokenDays)
    }

    @Test
    fun configRejectsInvalidNumbersAndNonHttpOrigins() {
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() + ("FIGURE_NOTE_HTTP_PORT" to "70000"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() + ("FIGURE_NOTE_HTTP_PORT" to "not-a-port"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() + ("FIGURE_NOTE_ALLOWED_ORIGINS" to "file:///tmp/note"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() + ("FIGURE_NOTE_PUBLIC_WEB_URL" to "file:///tmp/note"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() + ("FIGURE_NOTE_GOOGLE_REDIRECT_URI" to "mailto:user@example.com"),
            )
        }
    }

    @Test
    fun configRejectsBlankHostAndInvalidTokenDurations() {
        listOf(
            "FIGURE_NOTE_HTTP_HOST" to "   ",
            "FIGURE_NOTE_ACCESS_TOKEN_MINUTES" to "0",
            "FIGURE_NOTE_ACCESS_TOKEN_MINUTES" to "not-a-duration",
            "FIGURE_NOTE_REFRESH_TOKEN_DAYS" to "-1",
            "FIGURE_NOTE_REFRESH_TOKEN_DAYS" to "not-a-duration",
        ).forEach { override ->
            assertFailsWith<IllegalArgumentException> {
                AppConfig.fromEnvironment(validEnvironment() + override)
            }
        }
    }

    @Test
    fun configRequiresAHighEntropyCursorSecret() {
        val config = AppConfig.fromEnvironment(validEnvironment())

        assertEquals("0123456789abcdef0123456789abcdef", config.cursorHmacSecret)
        assertFalse(config.toString().contains(config.cursorHmacSecret))

        listOf("", "too-short", "密钥太短").forEach { invalidSecret ->
            assertFailsWith<IllegalArgumentException> {
                AppConfig.fromEnvironment(
                    validEnvironment() + ("FIGURE_NOTE_CURSOR_HMAC_SECRET" to invalidSecret),
                )
            }
        }
    }

    @Test
    fun configAllowsExplicitNativeOauthReturnUrisAlongsideWebOrigins() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_PUBLIC_WEB_URL" to "https://app.figure.note/editor") +
                ("FIGURE_NOTE_OAUTH_RETURN_URIS" to
                    "figurenote://auth, https://desktop.figure.note/oauth/complete"),
        )

        assertEquals(
            setOf(
                "https://notes.example.com",
                "http://localhost:8081",
                "https://app.figure.note",
                "figurenote://auth",
                "https://desktop.figure.note/oauth/complete",
            ),
            config.oauthReturnUris,
        )

        listOf("relative/path", "figurenote://user:secret@auth", "figurenote://auth#token")
            .forEach { invalidUri ->
                assertFailsWith<IllegalArgumentException> {
                    AppConfig.fromEnvironment(
                        validEnvironment() + ("FIGURE_NOTE_OAUTH_RETURN_URIS" to invalidUri),
                    )
                }
            }
    }

    @Test
    fun configNormalizesJdbcPostgresUrlWithoutExposingSecrets() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_DATABASE_URL" to "jdbc:postgresql://localhost:5432/figure_note"),
        )

        assertEquals("postgresql://localhost:5432/figure_note", config.hibernateDatabaseUrl)
        assertFalse(config.toString().contains("secret"))
        assertFalse(config.toString().contains("private-key"))
        assertFalse(config.toString().contains("google-client-secret"))
    }

    @Test
    fun configCanonicalizesDatabaseSchemesAndRejectsInvalidDatabaseUrls() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_DATABASE_URL" to "JDBC:POSTGRESQL://localhost:5432/figure_note"),
        )

        assertEquals("postgresql://localhost:5432/figure_note", config.hibernateDatabaseUrl)

        listOf(
            "POSTGRESQL://localhost:70000/figure_note",
            "postgresql://localhost",
            "postgresql://localhost/",
        ).forEach { invalidUrl ->
            assertFailsWith<IllegalArgumentException> {
                AppConfig.fromEnvironment(
                    validEnvironment() + ("FIGURE_NOTE_DATABASE_URL" to invalidUrl),
                )
            }
        }
    }

    @Test
    fun configCanonicalizesStrictCorsOrigins() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_ALLOWED_ORIGINS" to
                    "HTTPS://NOTES.EXAMPLE.COM:8443/, http://localhost:8081/") +
                ("FIGURE_NOTE_PUBLIC_WEB_URL" to "https://notes.example.com/app/index.html"),
        )

        assertEquals(
            setOf("https://notes.example.com:8443", "http://localhost:8081"),
            config.allowedOrigins,
        )
        assertEquals("https://notes.example.com/app/index.html", config.publicWebUrl)
    }

    @Test
    fun configTreatsExplicitDefaultCorsPortsAsImplicit() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_ALLOWED_ORIGINS" to
                    "https://notes.example.com:443,http://localhost:80"),
        )

        assertEquals(
            setOf("https://notes.example.com", "http://localhost"),
            config.allowedOrigins,
        )
    }

    @Test
    fun configRejectsCorsOriginsWithNonOriginComponents() {
        listOf(
            "https://user@notes.example.com",
            "https://notes.example.com/path",
            "https://notes.example.com?source=test",
            "https://notes.example.com#fragment",
            "https://notes.example.com:70000",
        ).forEach { invalidOrigin ->
            assertFailsWith<IllegalArgumentException> {
                AppConfig.fromEnvironment(
                    validEnvironment() + ("FIGURE_NOTE_ALLOWED_ORIGINS" to invalidOrigin),
                )
            }
        }
    }

    @Test
    fun configRejectsExplicitEmptyPorts() {
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() +
                    ("FIGURE_NOTE_DATABASE_URL" to
                        "postgresql://localhost:/figure_note"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AppConfig.fromEnvironment(
                validEnvironment() +
                    ("FIGURE_NOTE_ALLOWED_ORIGINS" to "https://notes.example.com:"),
            )
        }
    }

    @Test
    fun configRejectsCredentialsAndOauthRedirectFragments() {
        listOf(
            "FIGURE_NOTE_PUBLIC_WEB_URL" to "https://writer:secret@notes.example.com",
            "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
                "https://writer:secret@api.example.com/v1/auth/google/callback",
            "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
                "https://api.example.com/v1/auth/google/callback#access-token",
        ).forEach { override ->
            assertFailsWith<IllegalArgumentException> {
                AppConfig.fromEnvironment(validEnvironment() + override)
            }
        }
    }

    @Test
    fun configToStringOmitsUrlQueriesAndFragments() {
        val config = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_PUBLIC_WEB_URL" to
                    "https://notes.example.com/app?invite=public-secret#landing") +
                ("FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
                    "https://api.example.com/v1/auth/google/callback?tenant=private-secret"),
        )

        val text = config.toString()

        assertTrue(text.contains("https://notes.example.com/app"))
        assertTrue(text.contains("https://api.example.com/v1/auth/google/callback"))
        assertFalse(text.contains("public-secret"))
        assertFalse(text.contains("private-secret"))
        assertFalse(text.contains("invite="))
        assertFalse(text.contains("tenant="))
    }

    @Test
    fun configAllowsAbsentPortsAndValidIpv6Ports() {
        val withoutPorts = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_DATABASE_URL" to "postgresql://localhost/figure_note") +
                ("FIGURE_NOTE_ALLOWED_ORIGINS" to "https://notes.example.com"),
        )
        assertEquals("postgresql://localhost/figure_note", withoutPorts.hibernateDatabaseUrl)

        val ipv6 = AppConfig.fromEnvironment(
            validEnvironment() +
                ("FIGURE_NOTE_DATABASE_URL" to "postgresql://[::1]:5432/figure_note") +
                ("FIGURE_NOTE_ALLOWED_ORIGINS" to "https://[::1]:8443/"),
        )
        assertEquals("postgresql://[::1]:5432/figure_note", ipv6.hibernateDatabaseUrl)
        assertEquals(setOf("https://[::1]:8443"), ipv6.allowedOrigins)
    }

    private fun validEnvironment() = mapOf(
        "FIGURE_NOTE_DATABASE_URL" to "postgresql://localhost:5432/figure_note",
        "FIGURE_NOTE_DATABASE_USER" to "figure_note",
        "FIGURE_NOTE_DATABASE_PASSWORD" to "secret",
        "FIGURE_NOTE_JWT_PRIVATE_KEY" to "private-key",
        "FIGURE_NOTE_JWT_PUBLIC_KEY" to "public-key",
        "FIGURE_NOTE_ALLOWED_ORIGINS" to
            "https://notes.example.com, http://localhost:8081,https://notes.example.com",
        "FIGURE_NOTE_PUBLIC_WEB_URL" to "https://notes.example.com",
        "FIGURE_NOTE_GOOGLE_CLIENT_ID" to "google-client-id",
        "FIGURE_NOTE_GOOGLE_CLIENT_SECRET" to "google-client-secret",
        "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to "https://api.example.com/v1/auth/google/callback",
        "FIGURE_NOTE_CURSOR_HMAC_SECRET" to "0123456789abcdef0123456789abcdef",
    )
}
