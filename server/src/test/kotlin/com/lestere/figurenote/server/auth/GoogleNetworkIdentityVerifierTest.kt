package com.lestere.figurenote.server.auth

import kotlinx.coroutines.runBlocking
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GoogleNetworkIdentityVerifierTest {
    @Test
    fun exchangesCodeAndParsesOnlyRequiredTokenInfoClaims() = runBlocking {
        val transport = FakeTransport(
            exchangeResponse = response(200, """{"id_token":"signed-id-token"}"""),
            tokenInfoResponse = response(
                200,
                """{
                    "iss":"https://accounts.google.com",
                    "aud":"google-client-id",
                    "sub":"google-subject",
                    "email":"writer@example.com",
                    "email_verified":"true",
                    "name":"Quiet Writer",
                    "picture":"https://images.example.com/writer.png",
                    "nonce":"expected-nonce",
                    "exp":"1784250000",
                    "ignored":"not-copied"
                }""".trimIndent(),
            ),
        )
        val verifier = verifier(transport)

        val identity = verifier.verify("authorization-code", validCodeVerifier())

        assertEquals("google-subject", identity.subject)
        assertEquals("writer@example.com", identity.email)
        assertTrue(identity.emailVerified)
        assertEquals("Quiet Writer", identity.displayName)
        assertEquals("https://images.example.com/writer.png", identity.avatarUrl)
        assertEquals("https://accounts.google.com", identity.issuer)
        assertEquals(setOf("google-client-id"), identity.audience)
        assertEquals("expected-nonce", identity.nonce)
        assertEquals(Instant.ofEpochSecond(1_784_250_000), identity.expiresAt)

        val request = transport.exchangeRequests.single()
        assertEquals("google-client-id", request.clientId)
        assertEquals("top-secret-client-secret", request.clientSecret)
        assertEquals("https://api.example.com/v1/auth/google/callback", request.redirectUri)
        assertEquals("authorization-code", request.authorizationCode)
        assertEquals("authorization_code", request.grantType)
        assertEquals(validCodeVerifier(), request.codeVerifier)
        assertEquals(listOf("signed-id-token"), transport.tokenInfoRequests)
    }

    @Test
    fun providerAndTransportErrorsAreRedacted() = runBlocking {
        val secret = "top-secret-client-secret"
        val providerFailure = verifier(
            FakeTransport(
                exchangeResponse = response(
                    400,
                    """{"error":"invalid_client","error_description":"$secret"}""",
                ),
                tokenInfoResponse = response(200, "{}"),
            ),
        )

        val first = assertFailsWith<InvalidGoogleIdentityException> {
            providerFailure.verify("authorization-code", validCodeVerifier())
        }
        assertFalse(first.toString().contains(secret))
        assertFalse(first.safeMessage.contains(secret))

        val transportFailure = verifier(
            FakeTransport(
                exchangeResponse = response(200, "{}"),
                tokenInfoResponse = response(200, "{}"),
                failure = IllegalStateException("network failed with $secret"),
            ),
        )
        val second = assertFailsWith<InvalidGoogleIdentityException> {
            transportFailure.verify("authorization-code", validCodeVerifier())
        }
        assertFalse(second.toString().contains(secret))
        assertFalse(second.stackTraceToString().contains(secret))
        assertFalse(
            GoogleTokenExchangeRequest(
                clientId = "client",
                clientSecret = secret,
                redirectUri = "https://api.example.com/callback",
                authorizationCode = "private-code",
                codeVerifier = "private-verifier",
            ).toString().contains(secret),
        )
    }

    @Test
    fun rejectsNonSuccessMissingMalformedAndOversizedProviderResponses() = runBlocking {
        val validClaims = validClaims()
        val cases = listOf(
            FakeTransport(response(503, "provider unavailable"), response(200, validClaims)),
            FakeTransport(response(200, "{}"), response(200, validClaims)),
            FakeTransport(response(200, "not-json"), response(200, validClaims)),
            FakeTransport(response(200, """{"id_token":"token"}"""), response(401, "invalid")),
            FakeTransport(response(200, """{"id_token":"token"}"""), response(200, "{")),
            FakeTransport(
                GoogleProviderHttpResponse(200, ByteArray(GoogleNetworkIdentityVerifier.MAX_RESPONSE_BYTES + 1)),
                response(200, validClaims),
            ),
            FakeTransport(
                response(200, """{"id_token":"token"}"""),
                GoogleProviderHttpResponse(200, ByteArray(GoogleNetworkIdentityVerifier.MAX_RESPONSE_BYTES + 1)),
            ),
        )

        cases.forEach { transport ->
            assertFailsWith<InvalidGoogleIdentityException> {
                verifier(transport).verify("authorization-code", validCodeVerifier())
            }
        }
    }

    @Test
    fun rejectsMissingWrongTypeAndOversizedClaims() = runBlocking {
        val malformedClaims = listOf(
            validClaims().replace("\"sub\":\"google-subject\",", ""),
            validClaims().replace("\"email_verified\":true", "\"email_verified\":1"),
            validClaims().replace("\"exp\":1784250000", "\"exp\":\"not-a-time\""),
            validClaims().replace("google-subject", "s".repeat(256)),
            validClaims().replace("writer@example.com", "e".repeat(321)),
            validClaims().replace("expected-nonce", "n".repeat(256)),
            validClaims().replace("Quiet Writer", "n".repeat(513)),
            validClaims().replace(
                "https://images.example.com/writer.png",
                "https://images.example.com/${"a".repeat(2_100)}",
            ),
        )

        malformedClaims.forEach { claims ->
            val transport = FakeTransport(
                response(200, """{"id_token":"signed-id-token"}"""),
                response(200, claims),
            )
            assertFailsWith<InvalidGoogleIdentityException> {
                verifier(transport).verify("authorization-code", validCodeVerifier())
            }
        }
    }

    private fun verifier(transport: GoogleOidcExchangeTransport) = GoogleNetworkIdentityVerifier(
        config = GoogleOidcConfig(
            clientId = "google-client-id",
            redirectUri = "https://api.example.com/v1/auth/google/callback",
        ),
        clientSecret = "top-secret-client-secret",
        transport = transport,
    )

    private fun validClaims(): String = """{
        "iss":"https://accounts.google.com",
        "aud":"google-client-id",
        "sub":"google-subject",
        "email":"writer@example.com",
        "email_verified":true,
        "name":"Quiet Writer",
        "picture":"https://images.example.com/writer.png",
        "nonce":"expected-nonce",
        "exp":1784250000
    }""".trimIndent()

    private fun validCodeVerifier(): String = "v".repeat(64)

    private fun response(status: Int, body: String) = GoogleProviderHttpResponse(
        statusCode = status,
        body = body.toByteArray(Charsets.UTF_8),
    )

    private class FakeTransport(
        private val exchangeResponse: GoogleProviderHttpResponse,
        private val tokenInfoResponse: GoogleProviderHttpResponse,
        private val failure: Throwable? = null,
    ) : GoogleOidcExchangeTransport {
        val exchangeRequests = mutableListOf<GoogleTokenExchangeRequest>()
        val tokenInfoRequests = mutableListOf<String>()

        override suspend fun exchange(request: GoogleTokenExchangeRequest): GoogleProviderHttpResponse {
            failure?.let { throw it }
            exchangeRequests += request
            return exchangeResponse
        }

        override suspend fun tokenInfo(idToken: String): GoogleProviderHttpResponse {
            tokenInfoRequests += idToken
            return tokenInfoResponse
        }
    }
}
