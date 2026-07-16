package com.lestere.figurenote.server.auth

import java.time.Instant
import java.util.UUID

data class AuthUser(
    val id: UUID,
    val email: String,
    val handle: String,
    val displayName: String,
    val avatarUrl: String?,
    val googleConnected: Boolean,
    val createdAt: Instant,
)

data class PasswordLogin(
    val user: AuthUser,
    val passwordHash: String,
)

sealed interface PasswordRegistration {
    data class Created(val user: AuthUser) : PasswordRegistration

    data object EmailConflict : PasswordRegistration

    data object HandleConflict : PasswordRegistration
}

data class NewPasswordUser(
    val user: AuthUser,
    val passwordHash: String,
)

interface CredentialRepository {
    /** Atomically inserts both users and password_credentials rows. */
    suspend fun registerPasswordUser(registration: NewPasswordUser): PasswordRegistration

    suspend fun findPasswordLogin(normalizedEmail: String): PasswordLogin?

    suspend fun findUser(userId: UUID): AuthUser?
}

data class RefreshSessionRecord(
    val id: UUID,
    val userId: UUID,
    val familyId: UUID,
    val tokenHash: String,
    val replacementTokenHash: String?,
    val createdAt: Instant,
    val expiresAt: Instant,
    val lastUsedAt: Instant?,
    val revokedAt: Instant?,
    val userAgent: String?,
    val ipAddress: String?,
)

data class RotateRefreshSession(
    val presentedTokenHash: String,
    val replacement: RefreshSessionRecord,
    val rotatedAt: Instant,
)

sealed interface RefreshRotation {
    data class Rotated(val replacement: RefreshSessionRecord) : RefreshRotation

    data object Replayed : RefreshRotation

    data object Expired : RefreshRotation

    data object Invalid : RefreshRotation
}

interface RefreshSessionRepository {
    suspend fun createRefreshSession(session: RefreshSessionRecord)

    /** Locks the presented row and rotates or revokes its family in one transaction. */
    suspend fun rotateRefreshSession(command: RotateRefreshSession): RefreshRotation

    /** Resolves the presented hash and revokes every row in its family in one transaction. */
    suspend fun revokeRefreshFamily(presentedTokenHash: String, revokedAt: Instant): Boolean
}

data class OAuthTransaction(
    val id: UUID,
    val stateHash: String,
    val nonce: String,
    val codeVerifier: String,
    val completionChallenge: String,
    val returnUri: String,
    val linkUserId: UUID?,
    val completionCodeHash: String?,
    val createdAt: Instant,
    val expiresAt: Instant,
    val completedAt: Instant?,
)

sealed interface OAuthCallbackResult {
    data class Accepted(val transaction: OAuthTransaction) : OAuthCallbackResult

    data object Invalid : OAuthCallbackResult

    data object Expired : OAuthCallbackResult

    data object AlreadyUsed : OAuthCallbackResult
}

sealed interface OAuthCompletionResult {
    data class Claimed(val transaction: OAuthTransaction) : OAuthCompletionResult

    data object Invalid : OAuthCompletionResult

    data object Expired : OAuthCompletionResult
}

data class ExternalIdentity(
    val id: UUID,
    val userId: UUID,
    val provider: String,
    val providerSubject: String,
    val providerEmail: String?,
    val createdAt: Instant,
)

sealed interface GoogleUserCreation {
    data class Created(val user: AuthUser) : GoogleUserCreation

    data class ExistingIdentity(val user: AuthUser) : GoogleUserCreation

    data object EmailConflict : GoogleUserCreation

    data object HandleConflict : GoogleUserCreation
}

sealed interface GoogleLinking {
    data class Linked(val user: AuthUser) : GoogleLinking

    data object IdentityOwnedByAnotherUser : GoogleLinking

    data object UserAlreadyHasDifferentGoogleIdentity : GoogleLinking

    data object UserNotFound : GoogleLinking
}

interface OidcRepository {
    suspend fun createOAuthTransaction(transaction: OAuthTransaction)

    /** Atomically consumes state and records a hash of the provider authorization code. */
    suspend fun completeOAuthCallback(
        stateHash: String,
        completionCodeHash: String,
        completedAt: Instant,
    ): OAuthCallbackResult

    suspend fun findOAuthCompletion(
        transactionId: UUID,
        completionCodeHash: String,
    ): OAuthTransaction?

    /** Atomically removes a completed transaction so completion cannot be replayed. */
    suspend fun claimOAuthCompletion(
        transactionId: UUID,
        completionCodeHash: String,
        claimedAt: Instant,
    ): OAuthCompletionResult

    suspend fun findGoogleIdentity(providerSubject: String): Pair<ExternalIdentity, AuthUser>?

    suspend fun findUserByEmail(normalizedEmail: String): AuthUser?

    /** Atomically inserts users and external_identities, rechecking all uniqueness rules. */
    suspend fun createGoogleUser(user: AuthUser, identity: ExternalIdentity): GoogleUserCreation

    /** Atomically checks ownership and inserts the external_identities row. */
    suspend fun linkGoogleIdentity(userId: UUID, identity: ExternalIdentity): GoogleLinking
}

interface AuthRepository : CredentialRepository, RefreshSessionRepository, OidcRepository
