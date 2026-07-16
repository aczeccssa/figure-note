package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.UserDto
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleOidcServiceTest {
    private val now = Instant.parse("2026-07-17T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun authorizationPersistsHashedStateNonceAndProviderPkce() = runBlocking {
        val repository = InMemoryOidcRepository()
        val service = service(repository)
        val completionVerifier = "c".repeat(64)

        val result = service.authorize(
            GoogleAuthorizeRequest(
                returnUri = "figurenote://auth/google",
                completionChallenge = TokenDigests.pkceChallenge(completionVerifier),
            ),
        )

        val query = queryParameters(result.authorizationUrl)
        val transaction = assertNotNull(repository.transactions[UUID.fromString(result.transactionId)])
        val rawState = assertNotNull(query["state"])
        assertNotEquals(rawState, transaction.stateHash)
        assertEquals(TokenDigests.sha256Hex(rawState), transaction.stateHash)
        assertEquals(transaction.nonce, query["nonce"])
        assertEquals(TokenDigests.pkceChallenge(transaction.codeVerifier), query["code_challenge"])
        assertEquals("S256", query["code_challenge_method"])
        assertEquals("openid email profile", query["scope"])
        assertNull(transaction.completionCodeHash)
    }

    @Test
    fun callbackStateAndCompletionCanOnlyBeUsedOnce() = runBlocking {
        val repository = InMemoryOidcRepository()
        val service = service(repository)
        val verifier = "v".repeat(64)
        val authorization = service.authorize(request(verifier))
        val state = queryParameters(authorization.authorizationUrl).getValue("state")

        val callback = service.acceptCallback(state, "provider-code")

        assertEquals("provider-code", callback.completionCode)
        assertTrue(callback.redirectUri.startsWith("figurenote://auth/google"))
        assertFailsWith<InvalidOAuthTransactionException> {
            service.acceptCallback(state, "second-code")
        }
        assertIs<GoogleCompleteResponse.OnboardingRequired>(
            service.completeLogin(
                GoogleCompleteRequest.Callback(
                    transactionId = authorization.transactionId,
                    completionCode = callback.completionCode,
                    completionVerifier = verifier,
                ),
                RefreshClient(null, null),
            ),
        )
        assertFailsWith<InvalidOAuthTransactionException> {
            service.completeLogin(
                GoogleCompleteRequest.Callback(
                    authorization.transactionId,
                    callback.completionCode,
                    verifier,
                ),
                RefreshClient(null, null),
            )
        }
        Unit
    }

    @Test
    fun firstGoogleLoginRequiresOnboardingAndCreatesUniqueHandle() = runBlocking {
        val repository = InMemoryOidcRepository()
        val tokenCodec = InMemoryOnboardingTokens()
        val service = service(repository, tokenCodec = tokenCodec)
        val verifier = "v".repeat(64)
        val authorization = service.authorize(request(verifier))
        val callback = service.acceptCallback(
            queryParameters(authorization.authorizationUrl).getValue("state"),
            "provider-code",
        )

        val onboarding = assertIs<GoogleCompleteResponse.OnboardingRequired>(
            service.completeLogin(
                GoogleCompleteRequest.Callback(
                    authorization.transactionId,
                    callback.completionCode,
                    verifier,
                ),
                RefreshClient(null, null),
            ),
        )
        assertEquals("writer@example.com", onboarding.email)
        val authenticated = assertIs<GoogleCompleteResponse.Authenticated>(
            service.completeOnboarding(
                GoogleCompleteRequest.Onboarding(
                    onboardingToken = onboarding.onboardingToken,
                    handle = " Quiet-Writer ",
                    displayName = " Quiet Writer ",
                ),
                RefreshClient(null, null),
            ),
        )
        assertEquals("quiet-writer", authenticated.session.user.handle)
        assertTrue(authenticated.session.user.googleConnected)

        val secondToken = tokenCodec.issue(
            identity(repository, subject = "google-subject-2").copy(email = "second@example.com"),
        )
        assertFailsWith<DuplicateHandleException> {
            service.completeOnboarding(
                GoogleCompleteRequest.Onboarding(secondToken, "quiet-writer", "Second"),
                RefreshClient(null, null),
            )
        }
        Unit
    }

    @Test
    fun matchingEmailNeverAutoMergesAndRequiresExplicitLink() = runBlocking {
        val repository = InMemoryOidcRepository()
        val existing = user(email = "writer@example.com", googleConnected = false)
        repository.users[existing.id] = existing
        val service = service(repository)
        val verifier = "v".repeat(64)
        val authorization = service.authorize(request(verifier))
        val callback = service.acceptCallback(
            queryParameters(authorization.authorizationUrl).getValue("state"),
            "provider-code",
        )

        val failure = assertFailsWith<AccountLinkRequiredException> {
            service.completeLogin(
                GoogleCompleteRequest.Callback(
                    authorization.transactionId,
                    callback.completionCode,
                    verifier,
                ),
                RefreshClient(null, null),
            )
        }

        assertEquals("ACCOUNT_LINK_REQUIRED", failure.code)
        assertTrue(repository.identities.isEmpty())
        assertFalse(repository.users.getValue(existing.id).googleConnected)
    }

    @Test
    fun authenticatedUserCanExplicitlyLinkButCannotTakeAnotherUsersIdentity() = runBlocking {
        val repository = InMemoryOidcRepository()
        val owner = user(email = "owner@example.com", googleConnected = false)
        repository.users[owner.id] = owner
        val service = service(repository)
        val verifier = "v".repeat(64)
        val authorization = service.authorize(request(verifier), linkUserId = owner.id)
        val callback = service.acceptCallback(
            queryParameters(authorization.authorizationUrl).getValue("state"),
            "provider-code",
        )

        val linked = assertIs<GoogleLinkResponse.Linked>(
            service.completeLink(
                transactionId = authorization.transactionId,
                completionCode = callback.completionCode,
                completionVerifier = verifier,
                authenticatedUserId = owner.id,
            ),
        )
        assertTrue(linked.user.googleConnected)

        val other = user(email = "other@example.com", googleConnected = false)
        repository.users[other.id] = other
        val secondAuthorization = service.authorize(request(verifier), linkUserId = other.id)
        val secondCallback = service.acceptCallback(
            queryParameters(secondAuthorization.authorizationUrl).getValue("state"),
            "provider-code-2",
        )
        assertFailsWith<GoogleIdentityOwnedException> {
            service.completeLink(
                secondAuthorization.transactionId,
                secondCallback.completionCode,
                verifier,
                other.id,
            )
        }
        Unit
    }

    @Test
    fun completionRejectsUntrustedIssuerAudienceNonceExpiryAndUnverifiedEmail() = runBlocking {
        val invalidIdentities = listOf<(GoogleIdentityClaims) -> GoogleIdentityClaims>(
            { it.copy(issuer = "https://evil.example") },
            { it.copy(audience = setOf("another-client")) },
            { it.copy(nonce = "wrong-nonce") },
            { it.copy(expiresAt = now) },
            { it.copy(emailVerified = false) },
        )

        invalidIdentities.forEachIndexed { index, mutate ->
            val repository = InMemoryOidcRepository()
            val service = service(repository, identityMutation = mutate)
            val completionVerifier = "v".repeat(64)
            val authorization = service.authorize(request(completionVerifier))
            val callback = service.acceptCallback(
                queryParameters(authorization.authorizationUrl).getValue("state"),
                "provider-code-$index",
            )

            assertFailsWith<InvalidGoogleIdentityException> {
                service.completeLogin(
                    GoogleCompleteRequest.Callback(
                        authorization.transactionId,
                        callback.completionCode,
                        completionVerifier,
                    ),
                    RefreshClient(null, null),
                )
            }
        }
    }

    private fun service(
        repository: InMemoryOidcRepository,
        tokenCodec: GoogleOnboardingTokenCodec = InMemoryOnboardingTokens(),
        identityMutation: (GoogleIdentityClaims) -> GoogleIdentityClaims = { it },
    ): GoogleOidcService {
        val verifier = GoogleIdentityVerifier { _, _ ->
            identityMutation(identity(repository))
        }
        return GoogleOidcService(
            repository = repository,
            identityVerifier = verifier,
            onboardingTokens = tokenCodec,
            sessions = FakeSessionFactory(),
            returnUriPolicy = AllowedReturnUriPolicy(setOf("figurenote://auth/google")),
            config = GoogleOidcConfig(
                clientId = "figure-note-google-client",
                redirectUri = "https://api.example.com/v1/auth/google/callback",
            ),
            clock = clock,
        )
    }

    private fun identity(
        repository: InMemoryOidcRepository,
        subject: String = "google-subject",
    ): GoogleIdentityClaims = GoogleIdentityClaims(
        subject = subject,
        email = "writer@example.com",
        emailVerified = true,
        displayName = "Quiet Writer",
        avatarUrl = "https://images.example.com/writer.png",
        issuer = "https://accounts.google.com",
        audience = setOf("figure-note-google-client"),
        nonce = repository.transactions.values.lastOrNull()?.nonce ?: "onboarding-nonce",
        expiresAt = now.plusSeconds(300),
    )

    private fun request(verifier: String) = GoogleAuthorizeRequest(
        returnUri = "figurenote://auth/google",
        completionChallenge = TokenDigests.pkceChallenge(verifier),
    )

    private fun queryParameters(url: String): Map<String, String> =
        URI(url).rawQuery.split('&').associate { part ->
            val (name, value) = part.split('=', limit = 2)
            URLDecoder.decode(name, StandardCharsets.UTF_8) to
                URLDecoder.decode(value, StandardCharsets.UTF_8)
        }

    private fun user(
        email: String,
        googleConnected: Boolean,
        id: UUID = UUID.randomUUID(),
    ) = AuthUser(
        id = id,
        email = email,
        handle = email.substringBefore('@').replace('.', '-').take(30),
        displayName = email.substringBefore('@'),
        avatarUrl = null,
        googleConnected = googleConnected,
        createdAt = now,
    )

    private class FakeSessionFactory : AuthSessionFactory {
        override suspend fun createSession(user: AuthUser, client: RefreshClient): AuthSessionDto =
            AuthSessionDto(
                user = userDto(user),
                accessToken = "access-${user.id}",
                refreshToken = "refresh-${user.id}",
                expiresInSeconds = 900,
            )

        override fun userDto(user: AuthUser): UserDto = UserDto(
            id = user.id.toString(),
            email = user.email,
            handle = user.handle,
            displayName = user.displayName,
            googleConnected = user.googleConnected,
            createdAt = user.createdAt.toString(),
            avatarUrl = user.avatarUrl,
        )
    }

    private class InMemoryOnboardingTokens : GoogleOnboardingTokenCodec {
        private val identities = linkedMapOf<String, GoogleIdentityClaims>()

        override fun issue(identity: GoogleIdentityClaims): String {
            val token = "onboarding-${identities.size + 1}"
            identities[token] = identity
            return token
        }

        override suspend fun verify(token: String): GoogleIdentityClaims? = identities[token]
    }

    private class InMemoryOidcRepository : OidcRepository {
        val transactions = linkedMapOf<UUID, OAuthTransaction>()
        val users = linkedMapOf<UUID, AuthUser>()
        val identities = linkedMapOf<String, Pair<ExternalIdentity, UUID>>()

        override suspend fun createOAuthTransaction(transaction: OAuthTransaction) {
            transactions[transaction.id] = transaction
        }

        override suspend fun completeOAuthCallback(
            stateHash: String,
            completionCodeHash: String,
            completedAt: Instant,
        ): OAuthCallbackResult {
            val transaction = transactions.values.firstOrNull { it.stateHash == stateHash }
                ?: return OAuthCallbackResult.Invalid
            if (!transaction.expiresAt.isAfter(completedAt)) return OAuthCallbackResult.Expired
            if (transaction.completedAt != null) return OAuthCallbackResult.AlreadyUsed
            val completed = transaction.copy(
                completionCodeHash = completionCodeHash,
                completedAt = completedAt,
            )
            transactions[transaction.id] = completed
            return OAuthCallbackResult.Accepted(completed)
        }

        override suspend fun findOAuthCompletion(
            transactionId: UUID,
            completionCodeHash: String,
        ): OAuthTransaction? = transactions[transactionId]?.takeIf {
            it.completionCodeHash == completionCodeHash && it.completedAt != null
        }

        override suspend fun claimOAuthCompletion(
            transactionId: UUID,
            completionCodeHash: String,
            claimedAt: Instant,
        ): OAuthCompletionResult {
            val transaction = findOAuthCompletion(transactionId, completionCodeHash)
                ?: return OAuthCompletionResult.Invalid
            if (!transaction.expiresAt.isAfter(claimedAt)) return OAuthCompletionResult.Expired
            transactions.remove(transactionId)
            return OAuthCompletionResult.Claimed(transaction)
        }

        override suspend fun findGoogleIdentity(providerSubject: String): Pair<ExternalIdentity, AuthUser>? {
            val (identity, userId) = identities[providerSubject] ?: return null
            return identity to users.getValue(userId)
        }

        override suspend fun findUserByEmail(normalizedEmail: String): AuthUser? =
            users.values.firstOrNull { it.email == normalizedEmail }

        override suspend fun createGoogleUser(
            user: AuthUser,
            identity: ExternalIdentity,
        ): GoogleUserCreation {
            identities[identity.providerSubject]?.let { (_, ownerId) ->
                return GoogleUserCreation.ExistingIdentity(users.getValue(ownerId))
            }
            if (users.values.any { it.email == user.email }) return GoogleUserCreation.EmailConflict
            if (users.values.any { it.handle == user.handle }) return GoogleUserCreation.HandleConflict
            val connected = user.copy(googleConnected = true)
            users[user.id] = connected
            identities[identity.providerSubject] = identity.copy(userId = user.id) to user.id
            return GoogleUserCreation.Created(connected)
        }

        override suspend fun linkGoogleIdentity(
            userId: UUID,
            identity: ExternalIdentity,
        ): GoogleLinking {
            val user = users[userId] ?: return GoogleLinking.UserNotFound
            identities[identity.providerSubject]?.let { (_, ownerId) ->
                return if (ownerId == userId) {
                    GoogleLinking.Linked(user.copy(googleConnected = true))
                } else {
                    GoogleLinking.IdentityOwnedByAnotherUser
                }
            }
            if (identities.values.any { (_, ownerId) -> ownerId == userId }) {
                return GoogleLinking.UserAlreadyHasDifferentGoogleIdentity
            }
            val connected = user.copy(googleConnected = true)
            users[userId] = connected
            identities[identity.providerSubject] = identity.copy(userId = userId) to userId
            return GoogleLinking.Linked(connected)
        }
    }
}
