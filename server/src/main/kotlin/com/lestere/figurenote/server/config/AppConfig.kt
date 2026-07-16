package com.lestere.figurenote.server.config

import java.net.URI

data class AppConfig(
    val httpHost: String,
    val httpPort: Int,
    val databaseUrl: String,
    val databaseUser: String,
    val databasePassword: String,
    val jwtPrivateKey: String,
    val jwtPublicKey: String,
    val allowedOrigins: Set<String>,
    val publicWebUrl: String,
    val googleClientId: String,
    val googleClientSecret: String,
    val googleRedirectUri: String,
    val accessTokenMinutes: Int,
    val refreshTokenDays: Int,
) {
    val hibernateDatabaseUrl: String
        get() = normalizeDatabaseUrl(databaseUrl)

    override fun toString(): String =
        "AppConfig(" +
            "httpHost=$httpHost, " +
            "httpPort=$httpPort, " +
            "allowedOrigins=$allowedOrigins, " +
            "publicWebUrl=$publicWebUrl, " +
            "googleRedirectUri=$googleRedirectUri, " +
            "accessTokenMinutes=$accessTokenMinutes, " +
            "refreshTokenDays=$refreshTokenDays" +
            ")"

    companion object {
        fun fromEnvironment(environment: Map<String, String> = System.getenv()): AppConfig {
            val requiredKeys = listOf(
                "FIGURE_NOTE_DATABASE_URL",
                "FIGURE_NOTE_DATABASE_USER",
                "FIGURE_NOTE_DATABASE_PASSWORD",
                "FIGURE_NOTE_JWT_PRIVATE_KEY",
                "FIGURE_NOTE_JWT_PUBLIC_KEY",
                "FIGURE_NOTE_ALLOWED_ORIGINS",
                "FIGURE_NOTE_PUBLIC_WEB_URL",
                "FIGURE_NOTE_GOOGLE_CLIENT_ID",
                "FIGURE_NOTE_GOOGLE_CLIENT_SECRET",
                "FIGURE_NOTE_GOOGLE_REDIRECT_URI",
            )
            val missingKeys = requiredKeys.filter { environment[it].isNullOrBlank() }
            require(missingKeys.isEmpty()) {
                "Missing required environment variables: ${missingKeys.joinToString()}"
            }

            val origins = environment.getValue("FIGURE_NOTE_ALLOWED_ORIGINS")
                .split(',')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .onEach { requireHttpUrl(it, "FIGURE_NOTE_ALLOWED_ORIGINS") }
                .toSet()
            require(origins.isNotEmpty()) { "FIGURE_NOTE_ALLOWED_ORIGINS must not be empty" }

            val httpHost = environment["FIGURE_NOTE_HTTP_HOST"]?.trim() ?: "0.0.0.0"
            require(httpHost.isNotEmpty()) { "FIGURE_NOTE_HTTP_HOST must not be blank" }
            val port = parseInt(environment, "FIGURE_NOTE_HTTP_PORT", 8080)
            require(port in 1..65535) { "FIGURE_NOTE_HTTP_PORT must be between 1 and 65535" }
            val accessTokenMinutes = parseInt(
                environment,
                "FIGURE_NOTE_ACCESS_TOKEN_MINUTES",
                15,
            )
            val refreshTokenDays = parseInt(
                environment,
                "FIGURE_NOTE_REFRESH_TOKEN_DAYS",
                30,
            )
            require(accessTokenMinutes > 0) { "FIGURE_NOTE_ACCESS_TOKEN_MINUTES must be positive" }
            require(refreshTokenDays > 0) { "FIGURE_NOTE_REFRESH_TOKEN_DAYS must be positive" }

            val databaseUrl = environment.getValue("FIGURE_NOTE_DATABASE_URL")
            val publicWebUrl = environment.getValue("FIGURE_NOTE_PUBLIC_WEB_URL")
            val googleRedirectUri = environment.getValue("FIGURE_NOTE_GOOGLE_REDIRECT_URI")
            normalizeDatabaseUrl(databaseUrl)
            requireHttpUrl(publicWebUrl, "FIGURE_NOTE_PUBLIC_WEB_URL")
            requireHttpUrl(googleRedirectUri, "FIGURE_NOTE_GOOGLE_REDIRECT_URI")

            return AppConfig(
                httpHost = httpHost,
                httpPort = port,
                databaseUrl = databaseUrl,
                databaseUser = environment.getValue("FIGURE_NOTE_DATABASE_USER"),
                databasePassword = environment.getValue("FIGURE_NOTE_DATABASE_PASSWORD"),
                jwtPrivateKey = environment.getValue("FIGURE_NOTE_JWT_PRIVATE_KEY"),
                jwtPublicKey = environment.getValue("FIGURE_NOTE_JWT_PUBLIC_KEY"),
                allowedOrigins = origins,
                publicWebUrl = publicWebUrl,
                googleClientId = environment.getValue("FIGURE_NOTE_GOOGLE_CLIENT_ID"),
                googleClientSecret = environment.getValue("FIGURE_NOTE_GOOGLE_CLIENT_SECRET"),
                googleRedirectUri = googleRedirectUri,
                accessTokenMinutes = accessTokenMinutes,
                refreshTokenDays = refreshTokenDays,
            )
        }

        private fun parseInt(
            environment: Map<String, String>,
            key: String,
            default: Int,
        ): Int {
            val rawValue = environment[key] ?: return default
            return requireNotNull(rawValue.toIntOrNull()) { "$key must be an integer" }
        }

        private fun normalizeDatabaseUrl(value: String): String {
            val normalized = value.trim().removePrefix("jdbc:")
            val uri = runCatching { URI(normalized) }.getOrNull()
            require(
                uri?.scheme?.lowercase() in setOf("postgres", "postgresql") &&
                    !uri?.host.isNullOrBlank(),
            ) {
                "FIGURE_NOTE_DATABASE_URL must contain an absolute PostgreSQL URL"
            }
            require(uri.userInfo == null) {
                "FIGURE_NOTE_DATABASE_URL must not contain credentials"
            }
            return normalized
        }

        private fun requireHttpUrl(value: String, key: String) {
            val uri = runCatching { URI(value) }.getOrNull()
            require(uri?.scheme in setOf("http", "https") && !uri?.host.isNullOrBlank()) {
                "$key must contain absolute HTTP URLs"
            }
        }
    }
}
