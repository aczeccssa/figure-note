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
    val cursorHmacSecret: String,
    val oauthReturnUris: Set<String>,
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
            "publicWebUrl=${safeUrlForLog(publicWebUrl)}, " +
            "googleRedirectUri=${safeUrlForLog(googleRedirectUri)}, " +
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
                "FIGURE_NOTE_CURSOR_HMAC_SECRET",
            )
            val missingKeys = requiredKeys.filter { environment[it].isNullOrBlank() }
            require(missingKeys.isEmpty()) {
                "Missing required environment variables: ${missingKeys.joinToString()}"
            }

            val originValues = environment.getValue("FIGURE_NOTE_ALLOWED_ORIGINS")
                .split(',')
                .map(String::trim)
            require(originValues.all(String::isNotEmpty)) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must not contain blank origins"
            }
            val origins = originValues
                .map(::canonicalOrigin)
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
            val cursorHmacSecret = environment.getValue("FIGURE_NOTE_CURSOR_HMAC_SECRET").trim()
            normalizeDatabaseUrl(databaseUrl)
            requireHttpUrl(publicWebUrl, "FIGURE_NOTE_PUBLIC_WEB_URL")
            requireHttpUrl(
                googleRedirectUri,
                "FIGURE_NOTE_GOOGLE_REDIRECT_URI",
                allowFragment = false,
            )
            require(cursorHmacSecret.encodeToByteArray().size >= 32) {
                "FIGURE_NOTE_CURSOR_HMAC_SECRET must contain at least 32 UTF-8 bytes"
            }
            val configuredReturnUris = environment["FIGURE_NOTE_OAUTH_RETURN_URIS"]
                ?.split(',')
                ?.map(String::trim)
                ?.also { values ->
                    require(values.all(String::isNotEmpty)) {
                        "FIGURE_NOTE_OAUTH_RETURN_URIS must not contain blank URIs"
                    }
                }
                .orEmpty()
            configuredReturnUris.forEach { uri ->
                requireReturnUri(uri, "FIGURE_NOTE_OAUTH_RETURN_URIS")
            }
            val oauthReturnUris = buildSet {
                addAll(origins)
                add(httpOrigin(publicWebUrl))
                addAll(configuredReturnUris)
            }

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
                cursorHmacSecret = cursorHmacSecret,
                oauthReturnUris = oauthReturnUris,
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
            val trimmed = value.trim()
            val withoutJdbc = if (trimmed.startsWith("jdbc:", ignoreCase = true)) {
                trimmed.substring("jdbc:".length)
            } else {
                trimmed
            }
            val uri = runCatching { URI(withoutJdbc) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            require(scheme in setOf("postgres", "postgresql") && !uri?.host.isNullOrBlank()) {
                "FIGURE_NOTE_DATABASE_URL must contain an absolute PostgreSQL URL"
            }
            require(uri.userInfo == null) {
                "FIGURE_NOTE_DATABASE_URL must not contain credentials"
            }
            require(hasValidPort(uri)) {
                "FIGURE_NOTE_DATABASE_URL must contain a valid port"
            }
            require(!uri.rawPath.isNullOrBlank() && uri.rawPath != "/") {
                "FIGURE_NOTE_DATABASE_URL must contain a database name"
            }
            return "$scheme:${withoutJdbc.substringAfter(':')}"
        }

        private fun canonicalOrigin(value: String): String {
            val uri = runCatching { URI(value) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            require(scheme in setOf("http", "https") && !uri?.host.isNullOrBlank()) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must contain absolute HTTP origins"
            }
            require(uri.userInfo == null) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must not contain credentials"
            }
            require(hasValidPort(uri)) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must contain valid ports"
            }
            require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
                "FIGURE_NOTE_ALLOWED_ORIGINS must not contain paths"
            }
            require(uri.rawQuery == null) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must not contain queries"
            }
            require(uri.rawFragment == null) {
                "FIGURE_NOTE_ALLOWED_ORIGINS must not contain fragments"
            }

            val host = uri.host.lowercase().let { canonicalHost ->
                if (':' in canonicalHost && !canonicalHost.startsWith('[')) {
                    "[$canonicalHost]"
                } else {
                    canonicalHost
                }
            }
            return buildString {
                append(scheme)
                append("://")
                append(host)
                val isDefaultPort =
                    (scheme == "http" && uri.port == 80) ||
                        (scheme == "https" && uri.port == 443)
                if (uri.port != -1 && !isDefaultPort) append(":${uri.port}")
            }
        }

        private fun requireHttpUrl(
            value: String,
            key: String,
            allowFragment: Boolean = true,
        ) {
            val uri = runCatching { URI(value) }.getOrNull()
            require(
                uri?.scheme?.lowercase() in setOf("http", "https") &&
                    !uri?.host.isNullOrBlank() &&
                    hasValidPort(uri) &&
                    uri.userInfo == null &&
                    (allowFragment || uri.rawFragment == null),
            ) {
                "$key must contain absolute HTTP URLs"
            }
        }

        private fun requireReturnUri(value: String, key: String) {
            val uri = runCatching { URI(value) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            val isHttp = scheme in setOf("http", "https")
            require(
                uri?.isAbsolute == true &&
                    !scheme.isNullOrBlank() &&
                    uri.userInfo == null &&
                    uri.rawFragment == null &&
                    (!isHttp || (!uri.host.isNullOrBlank() && hasValidPort(uri))),
            ) {
                "$key must contain absolute return URIs without credentials or fragments"
            }
        }

        private fun httpOrigin(value: String): String {
            val uri = URI(value)
            val host = uri.host.lowercase().let { canonicalHost ->
                if (':' in canonicalHost && !canonicalHost.startsWith('[')) {
                    "[$canonicalHost]"
                } else {
                    canonicalHost
                }
            }
            val scheme = uri.scheme.lowercase()
            val isDefaultPort =
                (scheme == "http" && uri.port == 80) ||
                    (scheme == "https" && uri.port == 443)
            return buildString {
                append(scheme)
                append("://")
                append(host)
                if (uri.port != -1 && !isDefaultPort) append(":${uri.port}")
            }
        }

        private fun safeUrlForLog(value: String): String {
            val uri = runCatching { URI(value) }.getOrNull() ?: return "<invalid>"
            val scheme = uri.scheme?.lowercase() ?: return "<invalid>"
            val host = uri.host?.lowercase()?.let { canonicalHost ->
                if (':' in canonicalHost && !canonicalHost.startsWith('[')) {
                    "[$canonicalHost]"
                } else {
                    canonicalHost
                }
            } ?: return "<invalid>"
            val isDefaultPort =
                (scheme == "http" && uri.port == 80) ||
                    (scheme == "https" && uri.port == 443)
            return buildString {
                append(scheme)
                append("://")
                append(host)
                if (uri.port != -1 && !isDefaultPort) append(":${uri.port}")
                append(uri.rawPath.orEmpty())
            }
        }

        private fun hasValidPort(uri: URI): Boolean = when {
            uri.port != -1 -> uri.port in 1..65535
            uri.rawAuthority?.endsWith(':') == true -> false
            else -> true
        }
    }
}
