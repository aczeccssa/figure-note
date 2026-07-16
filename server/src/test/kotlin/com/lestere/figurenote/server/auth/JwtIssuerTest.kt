package com.lestere.figurenote.server.auth

import io.vertx.core.Vertx
import kotlinx.coroutines.runBlocking
import java.security.KeyPairGenerator
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JwtIssuerTest {
    private val vertx = Vertx.vertx()
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val privatePem = pem("PRIVATE KEY", keyPair.private.encoded)
    private val publicPem = pem("PUBLIC KEY", keyPair.public.encoded)

    @AfterTest
    fun closeVertx() {
        vertx.close().await()
    }

    @Test
    fun accessTokenContainsRequiredClaimsAndVerifies() = runBlocking {
        val now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val issuer = issuer(now = now)
        val userId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val token = issuer.issueAccessToken(userId, sessionId)
        val claims = issuer.verifyAccessToken(token)

        assertEquals(userId, claims.userId)
        assertEquals(sessionId, claims.sessionId)
        assertEquals("figure-note", claims.issuer)
        assertEquals(setOf("figure-note-clients"), claims.audience)
        assertEquals(now, claims.issuedAt)
        assertEquals(now.plusSeconds(900), claims.expiresAt)
    }

    @Test
    fun verifierRejectsExpiredWrongIssuerAndWrongAudienceTokens() = runBlocking {
        val now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val expired = issuer(now.minusSeconds(3_600), ttl = Duration.ofSeconds(60))
            .issueAccessToken(UUID.randomUUID(), UUID.randomUUID())
        assertFailsWith<InvalidAccessTokenException> { issuer(now).verifyAccessToken(expired) }

        val valid = issuer(now).issueAccessToken(UUID.randomUUID(), UUID.randomUUID())
        assertFailsWith<InvalidAccessTokenException> {
            issuer(now, issuerName = "another-issuer").verifyAccessToken(valid)
        }
        assertFailsWith<InvalidAccessTokenException> {
            issuer(now, audience = "another-audience").verifyAccessToken(valid)
        }
        Unit
    }

    @Test
    fun tokenUsesRs256RatherThanAKeylessOrSymmetricAlgorithm() {
        val token = issuer(Instant.now()).issueAccessToken(UUID.randomUUID(), UUID.randomUUID())
        val header = String(Base64.getUrlDecoder().decode(token.substringBefore('.')))

        assertTrue(header.contains("\"alg\":\"RS256\""))
    }

    private fun issuer(
        now: Instant,
        ttl: Duration = Duration.ofMinutes(15),
        issuerName: String = "figure-note",
        audience: String = "figure-note-clients",
    ): JwtIssuer = JwtIssuer(
        vertx = vertx,
        privateKeyPem = privatePem,
        publicKeyPem = publicPem,
        issuer = issuerName,
        audience = audience,
        accessTtl = ttl,
        clock = Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun pem(label: String, bytes: ByteArray): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)
        return "-----BEGIN $label-----\n$body\n-----END $label-----"
    }
}
