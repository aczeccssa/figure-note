package com.lestere.figurenote.server.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class RefreshClient(
    val userAgent: String?,
    val ipAddress: String?,
)

data class RefreshGrant(
    val token: String,
    val sessionId: UUID,
    val userId: UUID,
    val familyId: UUID,
    val expiresAt: Instant,
)

sealed interface RefreshResult {
    data class Rotated(val grant: RefreshGrant) : RefreshResult

    data object SessionRevoked : RefreshResult

    data object Expired : RefreshResult

    data object Invalid : RefreshResult
}

fun interface OpaqueTokenGenerator {
    fun generate(): String
}

class SecureOpaqueTokenGenerator(
    private val secureRandom: SecureRandom = SecureRandom(),
) : OpaqueTokenGenerator {
    override fun generate(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        return try {
            secureRandom.nextBytes(bytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private companion object {
        const val TOKEN_BYTES = 32
    }
}

class RefreshTokenService(
    private val repository: RefreshSessionRepository,
    private val refreshTtl: Duration,
    private val tokenGenerator: OpaqueTokenGenerator = SecureOpaqueTokenGenerator(),
    private val clock: Clock = Clock.systemUTC(),
) {
    init {
        require(!refreshTtl.isZero && !refreshTtl.isNegative) {
            "Refresh token TTL must be positive"
        }
    }

    suspend fun issue(userId: UUID, client: RefreshClient): RefreshGrant {
        val now = clock.instant()
        val token = tokenGenerator.generate()
        val record = RefreshSessionRecord(
            id = UUID.randomUUID(),
            userId = userId,
            familyId = UUID.randomUUID(),
            tokenHash = hashToken(token),
            replacementTokenHash = null,
            createdAt = now,
            expiresAt = now.plus(refreshTtl),
            lastUsedAt = null,
            revokedAt = null,
            userAgent = client.userAgent?.take(MAX_USER_AGENT_LENGTH),
            ipAddress = client.ipAddress?.take(MAX_IP_ADDRESS_LENGTH),
        )
        repository.createRefreshSession(record)
        return record.toGrant(token)
    }

    suspend fun rotate(token: String, client: RefreshClient): RefreshResult {
        if (!isPlausibleToken(token)) return RefreshResult.Invalid
        val now = clock.instant()
        val replacementToken = tokenGenerator.generate()
        val replacement = RefreshSessionRecord(
            id = UUID.randomUUID(),
            userId = ZERO_UUID,
            familyId = ZERO_UUID,
            tokenHash = hashToken(replacementToken),
            replacementTokenHash = null,
            createdAt = now,
            expiresAt = now.plus(refreshTtl),
            lastUsedAt = null,
            revokedAt = null,
            userAgent = client.userAgent?.take(MAX_USER_AGENT_LENGTH),
            ipAddress = client.ipAddress?.take(MAX_IP_ADDRESS_LENGTH),
        )
        return when (
            val rotation = repository.rotateRefreshSession(
                RotateRefreshSession(
                    presentedTokenHash = hashToken(token),
                    replacement = replacement,
                    rotatedAt = now,
                ),
            )
        ) {
            is RefreshRotation.Rotated -> RefreshResult.Rotated(
                rotation.replacement.toGrant(replacementToken),
            )
            RefreshRotation.Replayed -> RefreshResult.SessionRevoked
            RefreshRotation.Expired -> RefreshResult.Expired
            RefreshRotation.Invalid -> RefreshResult.Invalid
        }
    }

    suspend fun logout(token: String): Boolean =
        isPlausibleToken(token) && repository.revokeRefreshFamily(hashToken(token), clock.instant())

    internal fun hashToken(token: String): String {
        val bytes = token.toByteArray(Charsets.UTF_8)
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            try {
                digest.joinToString(separator = "") { byte ->
                    "%02x".format(byte.toInt() and 0xff)
                }
            } finally {
                digest.fill(0)
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun RefreshSessionRecord.toGrant(token: String) = RefreshGrant(
        token = token,
        sessionId = id,
        userId = userId,
        familyId = familyId,
        expiresAt = expiresAt,
    )

    private fun isPlausibleToken(token: String): Boolean =
        token.length == ENCODED_TOKEN_LENGTH && token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private companion object {
        const val ENCODED_TOKEN_LENGTH = 43
        const val MAX_USER_AGENT_LENGTH = 512
        const val MAX_IP_ADDRESS_LENGTH = 64
        val ZERO_UUID: UUID = UUID(0, 0)
    }
}
