package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuthServiceTest {
    private val now = Instant.parse("2026-07-17T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun registrationNormalizesEmailAndCreatesPasswordAndSession() = runBlocking {
        val repository = InMemoryCredentials()
        val hasher = FakePasswordHasher()
        val service = service(repository, hasher)

        val session = service.register(
            RegisterRequest(
                email = "  Writer@Example.COM ",
                password = "a secure password",
                handle = "  Quiet-Writer ",
                displayName = " Quiet Writer ",
            ),
            RefreshClient("test", "127.0.0.1"),
        )

        val saved = assertNotNull(repository.loginByEmail["writer@example.com"])
        assertEquals("writer@example.com", saved.user.email)
        assertEquals("quiet-writer", saved.user.handle)
        assertEquals("Quiet Writer", saved.user.displayName)
        assertTrue(saved.passwordHash.startsWith("hash:"))
        assertEquals(saved.user.id.toString(), session.user.id)
        assertNotNull(session.refreshToken)
        assertEquals(900, session.expiresInSeconds)
    }

    @Test
    fun duplicateEmailAndHandleAreTypedSafeConflicts() = runBlocking {
        val repository = InMemoryCredentials()
        val service = service(repository)
        service.register(validRegistration(), RefreshClient(null, null))

        val emailConflict = assertFailsWith<DuplicateEmailException> {
            service.register(
                validRegistration().copy(handle = "second-handle"),
                RefreshClient(null, null),
            )
        }
        assertEquals("EMAIL_ALREADY_REGISTERED", emailConflict.code)
        val handleConflict = assertFailsWith<DuplicateHandleException> {
            service.register(
                validRegistration().copy(email = "second@example.com"),
                RefreshClient(null, null),
            )
        }
        assertEquals("HANDLE_UNAVAILABLE", handleConflict.code)
    }

    @Test
    fun unknownEmailAndWrongPasswordHaveTheSameInvalidCredentialsResponse() = runBlocking {
        val repository = InMemoryCredentials()
        val hasher = FakePasswordHasher()
        val service = service(repository, hasher)
        service.register(validRegistration(), RefreshClient(null, null))

        val unknown = assertFailsWith<InvalidCredentialsException> {
            service.login(
                LoginRequest("missing@example.com", "wrong password"),
                RefreshClient(null, null),
            )
        }
        val wrong = assertFailsWith<InvalidCredentialsException> {
            service.login(
                LoginRequest("writer@example.com", "wrong password"),
                RefreshClient(null, null),
            )
        }

        assertEquals(unknown.status, wrong.status)
        assertEquals(unknown.code, wrong.code)
        assertEquals(unknown.safeMessage, wrong.safeMessage)
        assertTrue(hasher.verifiedHashes.contains(AuthService.INVALID_CREDENTIAL_HASH))
    }

    @Test
    fun registrationReportsFieldErrorsWithoutEchoingPassword() = runBlocking {
        val failure = assertFailsWith<com.lestere.figurenote.server.http.ClientInputException> {
            service(InMemoryCredentials()).register(
                RegisterRequest("bad", "short", "x", ""),
                RefreshClient(null, null),
            )
        }

        assertEquals(setOf("email", "password", "handle", "displayName"), failure.fieldErrors.keys)
        assertTrue(failure.fieldErrors.values.none { it.contains("short") })
    }

    private fun service(
        credentials: CredentialRepository,
        hasher: FakePasswordHasher = FakePasswordHasher(),
    ): AuthService {
        val refreshRepository = IssueOnlyRefreshRepository()
        return AuthService(
            repository = credentials,
            passwordHasher = hasher,
            refreshTokens = RefreshTokenService(
                repository = refreshRepository,
                refreshTtl = Duration.ofDays(30),
                tokenGenerator = OpaqueTokenGenerator { "A".repeat(43) },
                clock = clock,
            ),
            accessTokens = FakeAccessTokens(),
            clock = clock,
        )
    }

    private fun validRegistration() = RegisterRequest(
        email = "writer@example.com",
        password = "a secure password",
        handle = "quiet-writer",
        displayName = "Quiet Writer",
    )

    private class FakePasswordHasher : PasswordHasher {
        val verifiedHashes = mutableListOf<String>()

        override suspend fun hash(password: CharArray): String = "hash:${password.concatToString()}"

        override suspend fun verify(encodedHash: String, password: CharArray): Boolean {
            verifiedHashes += encodedHash
            return encodedHash == "hash:${password.concatToString()}"
        }
    }

    private class FakeAccessTokens : AccessTokenProvider {
        override val accessTtl: Duration = Duration.ofMinutes(15)

        override fun issueAccessToken(userId: UUID, sessionId: UUID): String =
            "access:$userId:$sessionId"

        override suspend fun verifyAccessToken(token: String): AccessTokenClaims =
            error("Not used")
    }

    private class InMemoryCredentials : CredentialRepository {
        val loginByEmail = linkedMapOf<String, PasswordLogin>()

        override suspend fun registerPasswordUser(registration: NewPasswordUser): PasswordRegistration {
            if (registration.user.email in loginByEmail) return PasswordRegistration.EmailConflict
            if (loginByEmail.values.any { it.user.handle == registration.user.handle }) {
                return PasswordRegistration.HandleConflict
            }
            val login = PasswordLogin(registration.user, registration.passwordHash)
            loginByEmail[registration.user.email] = login
            return PasswordRegistration.Created(registration.user)
        }

        override suspend fun findPasswordLogin(normalizedEmail: String): PasswordLogin? =
            loginByEmail[normalizedEmail]

        override suspend fun findUser(userId: UUID): AuthUser? =
            loginByEmail.values.firstOrNull { it.user.id == userId }?.user
    }

    private class IssueOnlyRefreshRepository : RefreshSessionRepository {
        override suspend fun createRefreshSession(session: RefreshSessionRecord) = Unit

        override suspend fun rotateRefreshSession(command: RotateRefreshSession): RefreshRotation =
            RefreshRotation.Invalid

        override suspend fun revokeRefreshFamily(
            presentedTokenHash: String,
            revokedAt: Instant,
        ): Boolean = false
    }
}
