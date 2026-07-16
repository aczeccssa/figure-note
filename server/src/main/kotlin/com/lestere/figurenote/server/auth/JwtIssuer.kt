package com.lestere.figurenote.server.auth

import io.vertx.core.Vertx
import io.vertx.core.json.JsonArray
import io.vertx.core.json.JsonObject
import io.vertx.ext.auth.JWTOptions
import io.vertx.ext.auth.PubSecKeyOptions
import io.vertx.ext.auth.authentication.TokenCredentials
import io.vertx.ext.auth.jwt.JWTAuth
import io.vertx.ext.auth.jwt.JWTAuthOptions
import io.vertx.kotlin.coroutines.coAwait
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class AccessTokenClaims(
    val userId: UUID,
    val sessionId: UUID,
    val issuer: String,
    val audience: Set<String>,
    val issuedAt: Instant,
    val expiresAt: Instant,
)

class InvalidAccessTokenException(cause: Throwable? = null) : RuntimeException(cause)

interface AccessTokenProvider {
    val accessTtl: Duration

    fun issueAccessToken(userId: UUID, sessionId: UUID): String

    suspend fun verifyAccessToken(token: String): AccessTokenClaims
}

class JwtIssuer(
    vertx: Vertx,
    privateKeyPem: String,
    publicKeyPem: String,
    private val issuer: String,
    private val audience: String,
    override val accessTtl: Duration,
    private val clock: Clock = Clock.systemUTC(),
) : AccessTokenProvider {
    private val signer: JWTAuth
    private val verifier: JWTAuth

    init {
        require(privateKeyPem.isNotBlank()) { "JWT private key must not be blank" }
        require(publicKeyPem.isNotBlank()) { "JWT public key must not be blank" }
        require(issuer.isNotBlank()) { "JWT issuer must not be blank" }
        require(audience.isNotBlank()) { "JWT audience must not be blank" }
        require(!accessTtl.isZero && !accessTtl.isNegative) { "Access token TTL must be positive" }

        signer = JWTAuth.create(
            vertx,
            JWTAuthOptions()
                .addPubSecKey(
                    PubSecKeyOptions()
                        .setAlgorithm(ALGORITHM)
                        .setBuffer(privateKeyPem),
                ),
        )
        verifier = JWTAuth.create(
            vertx,
            JWTAuthOptions()
                .addPubSecKey(
                    PubSecKeyOptions()
                        .setAlgorithm(ALGORITHM)
                        .setBuffer(publicKeyPem),
                ),
        )
    }

    override fun issueAccessToken(userId: UUID, sessionId: UUID): String = issueToken(
        subject = userId.toString(),
        ttl = accessTtl,
        additionalClaims = mapOf(SESSION_ID_CLAIM to sessionId.toString()),
    )

    override suspend fun verifyAccessToken(token: String): AccessTokenClaims {
        val claims = verifyToken(token)
        val userId = claims.string(SUBJECT_CLAIM).toUuidOrNull()
        val sessionId = claims.string(SESSION_ID_CLAIM).toUuidOrNull()
        if (userId == null || sessionId == null) throw InvalidAccessTokenException()
        return AccessTokenClaims(
            userId = userId,
            sessionId = sessionId,
            issuer = claims.string(ISSUER_CLAIM) ?: throw InvalidAccessTokenException(),
            audience = claims.audiences(),
            issuedAt = claims.instant(ISSUED_AT_CLAIM) ?: throw InvalidAccessTokenException(),
            expiresAt = claims.instant(EXPIRATION_CLAIM) ?: throw InvalidAccessTokenException(),
        )
    }

    internal fun issuePurposeToken(
        subject: String,
        purpose: String,
        ttl: Duration,
        claims: Map<String, Any?>,
    ): String {
        require(subject.isNotBlank()) { "Token subject must not be blank" }
        require(purpose.isNotBlank()) { "Token purpose must not be blank" }
        require(!ttl.isZero && !ttl.isNegative) { "Token TTL must be positive" }
        return issueToken(
            subject = subject,
            ttl = ttl,
            additionalClaims = claims + (PURPOSE_CLAIM to purpose),
        )
    }

    internal suspend fun verifyPurposeToken(token: String, purpose: String): JsonObject {
        val claims = verifyToken(token)
        if (claims.string(PURPOSE_CLAIM) != purpose) throw InvalidAccessTokenException()
        return claims
    }

    private fun issueToken(
        subject: String,
        ttl: Duration,
        additionalClaims: Map<String, Any?>,
    ): String {
        val issuedAt = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val expiresAt = issuedAt.plus(ttl)
        val claims = JsonObject()
            .put(SUBJECT_CLAIM, subject)
            .put(ISSUER_CLAIM, issuer)
            .put(AUDIENCE_CLAIM, JsonArray().add(audience))
            .put(ISSUED_AT_CLAIM, issuedAt.epochSecond)
            .put(EXPIRATION_CLAIM, expiresAt.epochSecond)
        additionalClaims.forEach { (name, value) ->
            require(name !in RESERVED_CLAIMS) { "Reserved JWT claim cannot be overridden" }
            claims.put(name, value)
        }
        return signer.generateToken(
            claims,
            JWTOptions()
                .setAlgorithm(ALGORITHM)
                .setNoTimestamp(true),
        )
    }

    private suspend fun verifyToken(token: String): JsonObject {
        if (token.isBlank() || token.length > MAX_TOKEN_LENGTH) throw InvalidAccessTokenException()
        try {
            verifier.authenticate(TokenCredentials(token)).coAwait()
        } catch (failure: Throwable) {
            throw InvalidAccessTokenException(failure)
        }
        val principal = try {
            val segments = token.split('.')
            if (segments.size != 3) throw IllegalArgumentException()
            JsonObject(String(Base64.getUrlDecoder().decode(segments[1]), Charsets.UTF_8))
        } catch (failure: Throwable) {
            throw InvalidAccessTokenException(failure)
        }
        val tokenIssuer = principal.string(ISSUER_CLAIM)
        val tokenAudience = principal.audiences()
        val issuedAt = principal.instant(ISSUED_AT_CLAIM)
        val expiresAt = principal.instant(EXPIRATION_CLAIM)
        val now = clock.instant()
        if (
            tokenIssuer != issuer ||
            audience !in tokenAudience ||
            issuedAt == null ||
            expiresAt == null ||
            !expiresAt.isAfter(now) ||
            issuedAt.isAfter(now.plusSeconds(ALLOWED_CLOCK_SKEW_SECONDS)) ||
            !expiresAt.isAfter(issuedAt)
        ) {
            throw InvalidAccessTokenException()
        }
        return principal
    }

    private fun JsonObject.string(name: String): String? = getValue(name) as? String

    private fun JsonObject.instant(name: String): Instant? {
        val seconds = (getValue(name) as? Number)?.toLong() ?: return null
        return runCatching { Instant.ofEpochSecond(seconds) }.getOrNull()
    }

    private fun JsonObject.audiences(): Set<String> = when (val value = getValue(AUDIENCE_CLAIM)) {
        is String -> setOf(value)
        is JsonArray -> value.filterIsInstance<String>().toSet()
        is Collection<*> -> value.filterIsInstance<String>().toSet()
        else -> emptySet()
    }

    private fun String?.toUuidOrNull(): UUID? =
        this?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private companion object {
        const val ALGORITHM = "RS256"
        const val SUBJECT_CLAIM = "sub"
        const val SESSION_ID_CLAIM = "sid"
        const val ISSUER_CLAIM = "iss"
        const val AUDIENCE_CLAIM = "aud"
        const val ISSUED_AT_CLAIM = "iat"
        const val EXPIRATION_CLAIM = "exp"
        const val PURPOSE_CLAIM = "purpose"
        const val MAX_TOKEN_LENGTH = 16_384
        const val ALLOWED_CLOCK_SKEW_SECONDS = 30L
        val RESERVED_CLAIMS = setOf(
            SUBJECT_CLAIM,
            ISSUER_CLAIM,
            AUDIENCE_CLAIM,
            ISSUED_AT_CLAIM,
            EXPIRATION_CLAIM,
        )
    }
}
