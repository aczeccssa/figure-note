package com.lestere.figurenote.server.auth

import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RefreshTokenServiceTest {
    @Test
    fun secureGeneratorProducesOpaqueTokensWith256BitsOfEntropyMaterial() {
        val generator = SecureOpaqueTokenGenerator()

        val first = generator.generate()
        val second = generator.generate()

        assertEquals(32, Base64.getUrlDecoder().decode(first).size)
        assertEquals(32, Base64.getUrlDecoder().decode(second).size)
        assertNotEquals(first, second)
    }

    @Test
    fun rotationReplacesTheTokenAndReplayRevokesTheEntireFamily() = runBlocking {
        val clock = MutableClock(Instant.parse("2026-07-17T00:00:00Z"))
        val repository = InMemoryRefreshRepository()
        val service = RefreshTokenService(repository, Duration.ofDays(30), clock = clock)
        val userId = UUID.randomUUID()
        val original = service.issue(userId, RefreshClient("unit-test", "127.0.0.1"))

        clock.advance(Duration.ofSeconds(1))
        val rotation = assertIs<RefreshResult.Rotated>(
            service.rotate(original.token, RefreshClient("unit-test", "127.0.0.1")),
        )
        assertNotEquals(original.token, rotation.grant.token)

        val replay = service.rotate(original.token, RefreshClient(null, null))
        assertIs<RefreshResult.SessionRevoked>(replay)
        assertTrue(repository.family(original.familyId).all { it.revokedAt != null })
        assertIs<RefreshResult.SessionRevoked>(
            service.rotate(rotation.grant.token, RefreshClient(null, null)),
        )
        assertEquals(3, repository.rotationTransactions)
    }

    @Test
    fun expiredTokenCannotRotate() = runBlocking {
        val clock = MutableClock(Instant.parse("2026-07-17T00:00:00Z"))
        val repository = InMemoryRefreshRepository()
        val service = RefreshTokenService(repository, Duration.ofMinutes(10), clock = clock)
        val grant = service.issue(UUID.randomUUID(), RefreshClient(null, null))

        clock.advance(Duration.ofMinutes(11))

        assertIs<RefreshResult.Expired>(service.rotate(grant.token, RefreshClient(null, null)))
        Unit
    }

    @Test
    fun logoutRevokesTheFamilyAndOnlyHashesReachPersistence() = runBlocking {
        val clock = MutableClock(Instant.parse("2026-07-17T00:00:00Z"))
        val repository = InMemoryRefreshRepository()
        val service = RefreshTokenService(repository, Duration.ofDays(30), clock = clock)
        val grant = service.issue(UUID.randomUUID(), RefreshClient(null, null))

        assertTrue(repository.seenHashes.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(repository.seenHashes.none { it == grant.token || it.contains(grant.token) })
        assertTrue(service.logout(grant.token))
        assertIs<RefreshResult.SessionRevoked>(
            service.rotate(grant.token, RefreshClient(null, null)),
        )
        Unit
    }

    private class MutableClock(private var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("UTC")

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(duration: Duration) {
            current = current.plus(duration)
        }
    }

    private class InMemoryRefreshRepository : RefreshSessionRepository {
        private val records = linkedMapOf<String, RefreshSessionRecord>()
        val seenHashes = mutableListOf<String>()
        var rotationTransactions = 0

        override suspend fun createRefreshSession(session: RefreshSessionRecord) {
            seenHashes += session.tokenHash
            records[session.tokenHash] = session
        }

        override suspend fun rotateRefreshSession(command: RotateRefreshSession): RefreshRotation {
            rotationTransactions += 1
            seenHashes += command.presentedTokenHash
            seenHashes += command.replacement.tokenHash
            val current = records[command.presentedTokenHash] ?: return RefreshRotation.Invalid
            if (current.revokedAt != null || current.replacementTokenHash != null) {
                revokeFamily(current.familyId, command.rotatedAt)
                return RefreshRotation.Replayed
            }
            if (!current.expiresAt.isAfter(command.rotatedAt)) {
                revokeFamily(current.familyId, command.rotatedAt)
                return RefreshRotation.Expired
            }
            val replacement = command.replacement.copy(
                userId = current.userId,
                familyId = current.familyId,
            )
            records[replacement.tokenHash] = replacement
            records[current.tokenHash] = current.copy(
                replacementTokenHash = replacement.tokenHash,
                lastUsedAt = command.rotatedAt,
                revokedAt = command.rotatedAt,
            )
            return RefreshRotation.Rotated(replacement)
        }

        override suspend fun revokeRefreshFamily(
            presentedTokenHash: String,
            revokedAt: Instant,
        ): Boolean {
            seenHashes += presentedTokenHash
            val record = records[presentedTokenHash] ?: return false
            revokeFamily(record.familyId, revokedAt)
            return true
        }

        fun family(familyId: UUID): List<RefreshSessionRecord> =
            records.values.filter { it.familyId == familyId }

        private fun revokeFamily(familyId: UUID, revokedAt: Instant) {
            records.replaceAll { _, record ->
                if (record.familyId == familyId && record.revokedAt == null) {
                    record.copy(revokedAt = revokedAt)
                } else {
                    record
                }
            }
        }
    }
}
