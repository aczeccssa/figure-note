package com.lestere.figurenote.server.auth

import io.smallrye.mutiny.Uni
import io.vertx.core.Future
import io.vertx.kotlin.coroutines.coAwait
import jakarta.persistence.Tuple
import org.hibernate.reactive.mutiny.Mutiny
import java.time.Instant
import java.util.UUID

/**
 * Native mappings are intentional: schema.sql remains authoritative and Hibernate never generates DDL.
 * Every database operation stays on Hibernate Reactive/Vert.x and therefore never uses blocking JDBC.
 */
class HibernateReactiveAuthRepository(
    private val sessionFactory: Mutiny.SessionFactory,
) : AuthRepository {
    override suspend fun registerPasswordUser(
        registration: NewPasswordUser,
    ): PasswordRegistration = try {
        sessionFactory.withTransaction { session, _ ->
            session.mutation(
                INSERT_USER,
                mapOf(
                    "id" to registration.user.id,
                    "email" to registration.user.email,
                    "handle" to registration.user.handle,
                    "displayName" to registration.user.displayName,
                    "avatarUrl" to registration.user.avatarUrl,
                    "createdAt" to registration.user.createdAt,
                ),
            ).chain { _: Int ->
                session.mutation(
                    INSERT_PASSWORD_CREDENTIAL,
                    mapOf(
                        "userId" to registration.user.id,
                        "passwordHash" to registration.passwordHash,
                        "updatedAt" to registration.user.createdAt,
                    ),
                )
            }.map { _: Int -> PasswordRegistration.Created(registration.user) as PasswordRegistration }
        }.awaitResult()
    } catch (failure: Throwable) {
        when {
            failure.hasConstraint("users_email_unique") -> PasswordRegistration.EmailConflict
            failure.hasConstraint("users_handle_unique") -> PasswordRegistration.HandleConflict
            else -> throw failure
        }
    }

    override suspend fun findPasswordLogin(normalizedEmail: String): PasswordLogin? =
        sessionFactory.withSession { session ->
            session.selectOne(
                SELECT_PASSWORD_LOGIN,
                mapOf("email" to normalizedEmail),
            ).map { row -> row?.let(::passwordLogin) }
        }.awaitResult()

    override suspend fun findUser(userId: UUID): AuthUser? =
        sessionFactory.withSession { session ->
            session.selectOne(SELECT_USER_BY_ID, mapOf("userId" to userId))
                .map { row -> row?.let(::authUser) }
        }.awaitResult()

    override suspend fun createRefreshSession(session: RefreshSessionRecord) {
        sessionFactory.withTransaction { databaseSession, _ ->
            databaseSession.mutation(INSERT_REFRESH_SESSION, session.parameters())
                .replaceWithVoid()
        }.awaitResult()
    }

    override suspend fun rotateRefreshSession(command: RotateRefreshSession): RefreshRotation =
        sessionFactory.withTransaction { session, _ ->
            session.selectOne(
                SELECT_REFRESH_SESSION_FOR_UPDATE,
                mapOf("tokenHash" to command.presentedTokenHash),
            ).flatMap { row ->
                if (row == null) return@flatMap Uni.createFrom().item(RefreshRotation.Invalid)
                val current = refreshSession(row)
                when {
                    current.revokedAt != null || current.replacementTokenHash != null ->
                        session.revokeFamily(current.familyId, command.rotatedAt)
                            .replaceWith<RefreshRotation>(RefreshRotation.Replayed)
                    !current.expiresAt.isAfter(command.rotatedAt) ->
                        session.revokeFamily(current.familyId, command.rotatedAt)
                            .replaceWith<RefreshRotation>(RefreshRotation.Expired)
                    else -> {
                        val createdAt = maxOf(
                            command.replacement.createdAt,
                            current.createdAt.plusMillis(1),
                        )
                        val replacement = command.replacement.copy(
                            userId = current.userId,
                            familyId = current.familyId,
                            createdAt = createdAt,
                        )
                        session.mutation(INSERT_REFRESH_SESSION, replacement.parameters())
                            .chain { _: Int ->
                                session.mutation(
                                    LINK_REFRESH_REPLACEMENT,
                                    mapOf(
                                        "tokenHash" to current.tokenHash,
                                        "replacementTokenHash" to replacement.tokenHash,
                                        "rotatedAt" to command.rotatedAt,
                                    ),
                                )
                            }
                            .map { _: Int -> RefreshRotation.Rotated(replacement) as RefreshRotation }
                    }
                }
            }
        }.awaitResult()

    override suspend fun revokeRefreshFamily(
        presentedTokenHash: String,
        revokedAt: Instant,
    ): Boolean = sessionFactory.withTransaction { session, _ ->
        session.selectOne(
            SELECT_REFRESH_FAMILY_FOR_UPDATE,
            mapOf("tokenHash" to presentedTokenHash),
        ).flatMap { row ->
            if (row == null) {
                Uni.createFrom().item(false)
            } else {
                session.revokeFamily(row.uuid("family_id"), revokedAt).replaceWith(true)
            }
        }
    }.awaitResult()

    override suspend fun createOAuthTransaction(transaction: OAuthTransaction) {
        sessionFactory.withTransaction { session, _ ->
            session.mutation(INSERT_OAUTH_TRANSACTION, transaction.parameters())
                .replaceWithVoid()
        }.awaitResult()
    }

    override suspend fun completeOAuthCallback(
        stateHash: String,
        completionCodeHash: String,
        completedAt: Instant,
    ): OAuthCallbackResult = sessionFactory.withTransaction { session, _ ->
        session.selectOne(
            SELECT_OAUTH_BY_STATE_FOR_UPDATE,
            mapOf("stateHash" to stateHash),
        ).flatMap { row ->
            if (row == null) return@flatMap Uni.createFrom().item(OAuthCallbackResult.Invalid)
            val transaction = oauthTransaction(row)
            when {
                !transaction.expiresAt.isAfter(completedAt) ->
                    Uni.createFrom().item(OAuthCallbackResult.Expired)
                transaction.completedAt != null ->
                    Uni.createFrom().item(OAuthCallbackResult.AlreadyUsed)
                else -> {
                    val completed = transaction.copy(
                        completionCodeHash = completionCodeHash,
                        completedAt = completedAt,
                    )
                    session.mutation(
                        COMPLETE_OAUTH_CALLBACK,
                        mapOf(
                            "transactionId" to transaction.id,
                            "completionCodeHash" to completionCodeHash,
                            "completedAt" to completedAt,
                        ),
                    ).replaceWith<OAuthCallbackResult>(OAuthCallbackResult.Accepted(completed))
                }
            }
        }
    }.awaitResult()

    override suspend fun findOAuthCompletion(
        transactionId: UUID,
        completionCodeHash: String,
    ): OAuthTransaction? = sessionFactory.withSession { session ->
        session.selectOne(
            SELECT_OAUTH_COMPLETION,
            mapOf(
                "transactionId" to transactionId,
                "completionCodeHash" to completionCodeHash,
            ),
        ).map { row -> row?.let(::oauthTransaction) }
    }.awaitResult()

    override suspend fun claimOAuthCompletion(
        transactionId: UUID,
        completionCodeHash: String,
        claimedAt: Instant,
    ): OAuthCompletionResult = sessionFactory.withTransaction { session, _ ->
        session.selectOne(
            SELECT_OAUTH_COMPLETION_FOR_UPDATE,
            mapOf(
                "transactionId" to transactionId,
                "completionCodeHash" to completionCodeHash,
            ),
        ).flatMap { row ->
            if (row == null) return@flatMap Uni.createFrom().item(OAuthCompletionResult.Invalid)
            val transaction = oauthTransaction(row)
            if (!transaction.expiresAt.isAfter(claimedAt)) {
                return@flatMap Uni.createFrom().item(OAuthCompletionResult.Expired)
            }
            session.mutation(
                DELETE_OAUTH_TRANSACTION,
                mapOf("transactionId" to transaction.id),
            ).replaceWith<OAuthCompletionResult>(OAuthCompletionResult.Claimed(transaction))
        }
    }.awaitResult()

    override suspend fun findGoogleIdentity(
        providerSubject: String,
    ): Pair<ExternalIdentity, AuthUser>? = sessionFactory.withSession { session ->
        session.selectOne(
            SELECT_GOOGLE_IDENTITY,
            mapOf("providerSubject" to providerSubject),
        ).map { row ->
            row?.let { externalIdentity(it) to authUser(it) }
        }
    }.awaitResult()

    override suspend fun findUserByEmail(normalizedEmail: String): AuthUser? =
        sessionFactory.withSession { session ->
            session.selectOne(SELECT_USER_BY_EMAIL, mapOf("email" to normalizedEmail))
                .map { row -> row?.let(::authUser) }
        }.awaitResult()

    override suspend fun createGoogleUser(
        user: AuthUser,
        identity: ExternalIdentity,
    ): GoogleUserCreation = try {
        sessionFactory.withTransaction { session, _ ->
            session.mutation(
                INSERT_USER,
                mapOf(
                    "id" to user.id,
                    "email" to user.email,
                    "handle" to user.handle,
                    "displayName" to user.displayName,
                    "avatarUrl" to user.avatarUrl,
                    "createdAt" to user.createdAt,
                ),
            ).chain { _: Int ->
                session.mutation(INSERT_EXTERNAL_IDENTITY, identity.parameters())
            }.map { _: Int ->
                GoogleUserCreation.Created(user.copy(googleConnected = true)) as GoogleUserCreation
            }
        }.awaitResult()
    } catch (failure: Throwable) {
        when {
            failure.hasConstraint("users_email_unique") -> GoogleUserCreation.EmailConflict
            failure.hasConstraint("users_handle_unique") -> GoogleUserCreation.HandleConflict
            failure.hasConstraint("external_identities_provider_provider_subject_key") ||
                failure.hasConstraint("external_identities_provider_subject_key") -> {
                val existing = findGoogleIdentity(identity.providerSubject)
                if (existing == null) throw failure
                GoogleUserCreation.ExistingIdentity(existing.second)
            }
            else -> throw failure
        }
    }

    override suspend fun linkGoogleIdentity(
        userId: UUID,
        identity: ExternalIdentity,
    ): GoogleLinking {
        return try {
            sessionFactory.withTransaction { session, _ ->
                session.selectOne(
                    SELECT_IDENTITY_OWNER_FOR_UPDATE,
                    mapOf("providerSubject" to identity.providerSubject),
                ).flatMap { identityOwner ->
                    if (identityOwner != null) {
                        val ownerId = identityOwner.uuid("user_id")
                        if (ownerId != userId) {
                            return@flatMap Uni.createFrom().item(
                                GoogleLinking.IdentityOwnedByAnotherUser,
                            )
                        }
                        return@flatMap session.selectOne(
                            SELECT_USER_BY_ID,
                            mapOf("userId" to userId),
                        ).map { row ->
                            row?.let {
                                GoogleLinking.Linked(authUser(it).copy(googleConnected = true))
                            } ?: GoogleLinking.UserNotFound
                        }
                    }
                    session.selectOne(
                        SELECT_USER_BY_ID_FOR_UPDATE,
                        mapOf("userId" to userId),
                    ).flatMap { userRow ->
                        if (userRow == null) {
                            return@flatMap Uni.createFrom().item(GoogleLinking.UserNotFound)
                        }
                        session.selectOne(
                            SELECT_USER_GOOGLE_IDENTITY,
                            mapOf("userId" to userId),
                        ).flatMap { existingForUser ->
                            if (existingForUser != null) {
                                Uni.createFrom().item(
                                    GoogleLinking.UserAlreadyHasDifferentGoogleIdentity,
                                )
                            } else {
                                session.mutation(
                                    INSERT_EXTERNAL_IDENTITY,
                                    identity.copy(userId = userId).parameters(),
                                ).replaceWith<GoogleLinking>(
                                    GoogleLinking.Linked(
                                        authUser(userRow).copy(googleConnected = true),
                                    ),
                                )
                            }
                        }
                    }
                }
            }.awaitResult()
        } catch (failure: Throwable) {
            if (
                failure.hasConstraint("external_identities_provider_provider_subject_key") ||
                failure.hasConstraint("external_identities_provider_subject_key")
            ) {
                val owner = findGoogleIdentity(identity.providerSubject)
                if (owner != null && owner.second.id != userId) {
                    return GoogleLinking.IdentityOwnedByAnotherUser
                }
            }
            if (failure.hasConstraint("external_identities_user_id_provider_key")) {
                return GoogleLinking.UserAlreadyHasDifferentGoogleIdentity
            }
            throw failure
        }
    }

    private fun passwordLogin(row: Tuple): PasswordLogin = PasswordLogin(
        user = authUser(row),
        passwordHash = row.string("password_hash"),
    )

    private fun authUser(row: Tuple): AuthUser = AuthUser(
        id = row.uuid("user_id"),
        email = row.string("email"),
        handle = row.string("handle"),
        displayName = row.string("display_name"),
        avatarUrl = row.nullableString("avatar_url"),
        googleConnected = row.boolean("google_connected"),
        createdAt = row.instantFromMillis("user_created_at_ms"),
    )

    private fun refreshSession(row: Tuple): RefreshSessionRecord = RefreshSessionRecord(
        id = row.uuid("session_id"),
        userId = row.uuid("user_id"),
        familyId = row.uuid("family_id"),
        tokenHash = row.string("token_hash"),
        replacementTokenHash = row.nullableString("replacement_token_hash")?.trim(),
        createdAt = row.instantFromMillis("created_at_ms"),
        expiresAt = row.instantFromMillis("expires_at_ms"),
        lastUsedAt = row.nullableInstantFromMillis("last_used_at_ms"),
        revokedAt = row.nullableInstantFromMillis("revoked_at_ms"),
        userAgent = row.nullableString("user_agent"),
        ipAddress = row.nullableString("ip_address"),
    )

    private fun oauthTransaction(row: Tuple): OAuthTransaction = OAuthTransaction(
        id = row.uuid("transaction_id"),
        stateHash = row.string("state_hash").trim(),
        nonce = row.string("nonce"),
        codeVerifier = row.string("code_verifier"),
        completionChallenge = row.string("completion_challenge"),
        returnUri = row.string("return_uri"),
        linkUserId = row.nullableUuid("link_user_id"),
        completionCodeHash = row.nullableString("completion_code_hash")?.trim(),
        createdAt = row.instantFromMillis("created_at_ms"),
        expiresAt = row.instantFromMillis("expires_at_ms"),
        completedAt = row.nullableInstantFromMillis("completed_at_ms"),
    )

    private fun externalIdentity(row: Tuple): ExternalIdentity = ExternalIdentity(
        id = row.uuid("identity_id"),
        userId = row.uuid("user_id"),
        provider = row.string("provider"),
        providerSubject = row.string("provider_subject"),
        providerEmail = row.nullableString("provider_email"),
        createdAt = row.instantFromMillis("identity_created_at_ms"),
    )

    private fun RefreshSessionRecord.parameters(): Map<String, Any?> = mapOf(
        "id" to id,
        "userId" to userId,
        "familyId" to familyId,
        "tokenHash" to tokenHash,
        "replacementTokenHash" to replacementTokenHash,
        "createdAt" to createdAt,
        "expiresAt" to expiresAt,
        "lastUsedAt" to lastUsedAt,
        "revokedAt" to revokedAt,
        "userAgent" to userAgent,
        "ipAddress" to ipAddress,
    )

    private fun OAuthTransaction.parameters(): Map<String, Any?> = mapOf(
        "id" to id,
        "stateHash" to stateHash,
        "nonce" to nonce,
        "codeVerifier" to codeVerifier,
        "completionChallenge" to completionChallenge,
        "returnUri" to returnUri,
        "linkUserId" to linkUserId,
        "completionCodeHash" to completionCodeHash,
        "createdAt" to createdAt,
        "expiresAt" to expiresAt,
        "completedAt" to completedAt,
    )

    private fun ExternalIdentity.parameters(): Map<String, Any?> = mapOf(
        "id" to id,
        "userId" to userId,
        "provider" to provider,
        "providerSubject" to providerSubject,
        "providerEmail" to providerEmail,
        "createdAt" to createdAt,
    )

    private fun Mutiny.Session.selectOne(
        sql: String,
        parameters: Map<String, Any?>,
    ): Uni<Tuple?> {
        val query = createNativeQuery(sql, Tuple::class.java)
        parameters.forEach(query::setParameter)
        return query.getSingleResultOrNull()
    }

    private fun Mutiny.Session.mutation(
        sql: String,
        parameters: Map<String, Any?>,
    ): Uni<Int> {
        val query = createNativeMutationQuery(sql)
        parameters.forEach(query::setParameter)
        return query.executeUpdate()
    }

    private fun Mutiny.Session.revokeFamily(familyId: UUID, revokedAt: Instant): Uni<Int> =
        mutation(
            REVOKE_REFRESH_FAMILY,
            mapOf("familyId" to familyId, "revokedAt" to revokedAt),
        )

    private suspend fun <T> Uni<T>.awaitResult(): T =
        Future.fromCompletionStage(subscribeAsCompletionStage()).coAwait()

    private fun Tuple.string(alias: String): String =
        requireNotNull(get(alias)) { "Missing required column $alias" }.toString()

    private fun Tuple.nullableString(alias: String): String? = get(alias)?.toString()

    private fun Tuple.uuid(alias: String): UUID = UUID.fromString(string(alias))

    private fun Tuple.nullableUuid(alias: String): UUID? =
        nullableString(alias)?.let(UUID::fromString)

    private fun Tuple.boolean(alias: String): Boolean = when (val value = get(alias)) {
        is Boolean -> value
        else -> value.toString().toBooleanStrict()
    }

    private fun Tuple.instantFromMillis(alias: String): Instant =
        Instant.ofEpochMilli((get(alias) as Number).toLong())

    private fun Tuple.nullableInstantFromMillis(alias: String): Instant? =
        (get(alias) as? Number)?.toLong()?.let(Instant::ofEpochMilli)

    private fun Throwable.hasConstraint(constraint: String): Boolean =
        generateSequence(this) { it.cause }
            .take(12)
            .any { failure ->
                failure.message?.contains(constraint, ignoreCase = true) == true
            }

    private companion object {
        const val USER_COLUMNS = """
            u.id AS user_id,
            u.email AS email,
            u.handle AS handle,
            u.display_name AS display_name,
            u.avatar_url AS avatar_url,
            EXISTS (
                SELECT 1 FROM external_identities AS google_identity
                WHERE google_identity.user_id = u.id
                  AND google_identity.provider = 'google'
            ) AS google_connected,
            CAST(extract(epoch FROM u.created_at) * 1000 AS bigint) AS user_created_at_ms
        """

        const val INSERT_USER = """
            INSERT INTO users (
                id, email, handle, display_name, avatar_url, created_at, updated_at
            ) VALUES (
                :id, :email, :handle, :displayName, :avatarUrl, :createdAt, :createdAt
            )
        """

        const val INSERT_PASSWORD_CREDENTIAL = """
            INSERT INTO password_credentials (user_id, password_hash, updated_at)
            VALUES (:userId, :passwordHash, :updatedAt)
        """

        val SELECT_PASSWORD_LOGIN = """
            SELECT $USER_COLUMNS, pc.password_hash AS password_hash
            FROM users AS u
            JOIN password_credentials AS pc ON pc.user_id = u.id
            WHERE u.email = :email
        """

        val SELECT_USER_BY_ID = """
            SELECT $USER_COLUMNS
            FROM users AS u
            WHERE u.id = :userId
        """

        val SELECT_USER_BY_ID_FOR_UPDATE = """
            SELECT $USER_COLUMNS
            FROM users AS u
            WHERE u.id = :userId
            FOR UPDATE OF u
        """

        val SELECT_USER_BY_EMAIL = """
            SELECT $USER_COLUMNS
            FROM users AS u
            WHERE u.email = :email
        """

        const val INSERT_REFRESH_SESSION = """
            INSERT INTO refresh_sessions (
                id, user_id, family_id, token_hash, replacement_token_hash,
                created_at, expires_at, last_used_at, revoked_at, user_agent, ip_address
            ) VALUES (
                :id, :userId, :familyId, :tokenHash, :replacementTokenHash,
                :createdAt, :expiresAt, :lastUsedAt, :revokedAt, :userAgent, :ipAddress
            )
        """

        const val REFRESH_COLUMNS = """
            rs.id AS session_id,
            rs.user_id AS user_id,
            rs.family_id AS family_id,
            rs.token_hash AS token_hash,
            rs.replacement_token_hash AS replacement_token_hash,
            CAST(extract(epoch FROM rs.created_at) * 1000 AS bigint) AS created_at_ms,
            CAST(extract(epoch FROM rs.expires_at) * 1000 AS bigint) AS expires_at_ms,
            CAST(extract(epoch FROM rs.last_used_at) * 1000 AS bigint) AS last_used_at_ms,
            CAST(extract(epoch FROM rs.revoked_at) * 1000 AS bigint) AS revoked_at_ms,
            rs.user_agent AS user_agent,
            rs.ip_address AS ip_address
        """

        val SELECT_REFRESH_SESSION_FOR_UPDATE = """
            SELECT $REFRESH_COLUMNS
            FROM refresh_sessions AS rs
            WHERE rs.token_hash = :tokenHash
            FOR UPDATE OF rs
        """

        const val LINK_REFRESH_REPLACEMENT = """
            UPDATE refresh_sessions
            SET replacement_token_hash = :replacementTokenHash,
                last_used_at = :rotatedAt,
                revoked_at = :rotatedAt
            WHERE token_hash = :tokenHash
        """

        const val SELECT_REFRESH_FAMILY_FOR_UPDATE = """
            SELECT rs.family_id AS family_id
            FROM refresh_sessions AS rs
            WHERE rs.token_hash = :tokenHash
            FOR UPDATE OF rs
        """

        const val REVOKE_REFRESH_FAMILY = """
            UPDATE refresh_sessions
            SET revoked_at = COALESCE(revoked_at, :revokedAt)
            WHERE family_id = :familyId
        """

        const val INSERT_OAUTH_TRANSACTION = """
            INSERT INTO oauth_transactions (
                id, state_hash, nonce, code_verifier, completion_challenge,
                return_uri, link_user_id, completion_code_hash,
                created_at, expires_at, completed_at
            ) VALUES (
                :id, :stateHash, :nonce, :codeVerifier, :completionChallenge,
                :returnUri, :linkUserId, :completionCodeHash,
                :createdAt, :expiresAt, :completedAt
            )
        """

        const val OAUTH_COLUMNS = """
            ot.id AS transaction_id,
            ot.state_hash AS state_hash,
            ot.nonce AS nonce,
            ot.code_verifier AS code_verifier,
            ot.completion_challenge AS completion_challenge,
            ot.return_uri AS return_uri,
            ot.link_user_id AS link_user_id,
            ot.completion_code_hash AS completion_code_hash,
            CAST(extract(epoch FROM ot.created_at) * 1000 AS bigint) AS created_at_ms,
            CAST(extract(epoch FROM ot.expires_at) * 1000 AS bigint) AS expires_at_ms,
            CAST(extract(epoch FROM ot.completed_at) * 1000 AS bigint) AS completed_at_ms
        """

        val SELECT_OAUTH_BY_STATE_FOR_UPDATE = """
            SELECT $OAUTH_COLUMNS
            FROM oauth_transactions AS ot
            WHERE ot.state_hash = :stateHash
            FOR UPDATE OF ot
        """

        const val COMPLETE_OAUTH_CALLBACK = """
            UPDATE oauth_transactions
            SET completion_code_hash = :completionCodeHash,
                completed_at = :completedAt
            WHERE id = :transactionId
              AND completed_at IS NULL
        """

        val SELECT_OAUTH_COMPLETION = """
            SELECT $OAUTH_COLUMNS
            FROM oauth_transactions AS ot
            WHERE ot.id = :transactionId
              AND ot.completion_code_hash = :completionCodeHash
              AND ot.completed_at IS NOT NULL
        """

        val SELECT_OAUTH_COMPLETION_FOR_UPDATE = "$SELECT_OAUTH_COMPLETION FOR UPDATE OF ot"

        const val DELETE_OAUTH_TRANSACTION = """
            DELETE FROM oauth_transactions WHERE id = :transactionId
        """

        const val INSERT_EXTERNAL_IDENTITY = """
            INSERT INTO external_identities (
                id, user_id, provider, provider_subject, provider_email, created_at
            ) VALUES (
                :id, :userId, :provider, :providerSubject, :providerEmail, :createdAt
            )
        """

        val SELECT_GOOGLE_IDENTITY = """
            SELECT
                $USER_COLUMNS,
                ei.id AS identity_id,
                ei.provider AS provider,
                ei.provider_subject AS provider_subject,
                ei.provider_email AS provider_email,
                CAST(extract(epoch FROM ei.created_at) * 1000 AS bigint) AS identity_created_at_ms
            FROM external_identities AS ei
            JOIN users AS u ON u.id = ei.user_id
            WHERE ei.provider = 'google'
              AND ei.provider_subject = :providerSubject
        """

        const val SELECT_IDENTITY_OWNER_FOR_UPDATE = """
            SELECT ei.user_id AS user_id
            FROM external_identities AS ei
            WHERE ei.provider = 'google'
              AND ei.provider_subject = :providerSubject
            FOR UPDATE OF ei
        """

        const val SELECT_USER_GOOGLE_IDENTITY = """
            SELECT ei.id AS identity_id
            FROM external_identities AS ei
            WHERE ei.provider = 'google'
              AND ei.user_id = :userId
        """
    }
}
