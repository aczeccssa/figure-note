package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleAuthorizeResponse
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.common.ApiErrorCode
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.http.ClientInputException
import io.vertx.core.json.JsonObject
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID

data class GoogleOidcConfig(
    val clientId: String,
    val redirectUri: String,
    val authorizationEndpoint: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val transactionTtl: Duration = Duration.ofMinutes(10),
    val onboardingTtl: Duration = Duration.ofMinutes(15),
    val allowedIssuers: Set<String> = setOf("https://accounts.google.com", "accounts.google.com"),
) {
    init {
        require(clientId.isNotBlank()) { "Google client ID must not be blank" }
        require(isAbsoluteHttpUri(redirectUri)) { "Google redirect URI must be an absolute HTTP URL" }
        require(isAbsoluteHttpUri(authorizationEndpoint)) {
            "Google authorization endpoint must be an absolute HTTP URL"
        }
        require(!transactionTtl.isZero && !transactionTtl.isNegative) {
            "OIDC transaction TTL must be positive"
        }
        require(!onboardingTtl.isZero && !onboardingTtl.isNegative) {
            "Onboarding token TTL must be positive"
        }
        require(allowedIssuers.isNotEmpty() && allowedIssuers.none(String::isBlank)) {
            "At least one Google issuer is required"
        }
    }

    private companion object {
        fun isAbsoluteHttpUri(value: String): Boolean {
            val uri = runCatching { URI(value) }.getOrNull() ?: return false
            return uri.isAbsolute &&
                uri.scheme.lowercase(Locale.ROOT) in setOf("http", "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null
        }
    }
}

data class GoogleIdentityClaims(
    val subject: String,
    val email: String,
    val emailVerified: Boolean,
    val displayName: String,
    val avatarUrl: String?,
    val issuer: String,
    val audience: Set<String>,
    val nonce: String,
    val expiresAt: Instant,
)

fun interface GoogleIdentityVerifier {
    /** Exchanges and validates the provider authorization response without trusting its claims. */
    suspend fun verify(authorizationCode: String, pkceCodeVerifier: String): GoogleIdentityClaims
}

interface GoogleOnboardingTokenCodec {
    fun issue(identity: GoogleIdentityClaims): String

    suspend fun verify(token: String): GoogleIdentityClaims?
}

class JwtGoogleOnboardingTokenCodec(
    private val jwtIssuer: JwtIssuer,
    private val ttl: Duration = Duration.ofMinutes(15),
) : GoogleOnboardingTokenCodec {
    override fun issue(identity: GoogleIdentityClaims): String = jwtIssuer.issuePurposeToken(
        subject = identity.subject,
        purpose = PURPOSE,
        ttl = ttl,
        claims = mapOf(
            EMAIL_CLAIM to identity.email,
            DISPLAY_NAME_CLAIM to identity.displayName,
            AVATAR_URL_CLAIM to identity.avatarUrl,
        ),
    )

    override suspend fun verify(token: String): GoogleIdentityClaims? {
        val claims = try {
            jwtIssuer.verifyPurposeToken(token, PURPOSE)
        } catch (_: InvalidAccessTokenException) {
            return null
        }
        val subject = claims.getString("sub")?.takeIf(String::isNotBlank) ?: return null
        val email = claims.getString(EMAIL_CLAIM)?.takeIf(String::isNotBlank) ?: return null
        val displayName = claims.getString(DISPLAY_NAME_CLAIM).orEmpty()
        return GoogleIdentityClaims(
            subject = subject,
            email = email,
            emailVerified = true,
            displayName = displayName,
            avatarUrl = claims.getString(AVATAR_URL_CLAIM),
            issuer = "verified-onboarding-token",
            audience = emptySet(),
            nonce = "verified-onboarding-token",
            expiresAt = Instant.MAX,
        )
    }

    private companion object {
        const val PURPOSE = "google-onboarding"
        const val EMAIL_CLAIM = "google_email"
        const val DISPLAY_NAME_CLAIM = "google_name"
        const val AVATAR_URL_CLAIM = "google_avatar"
    }
}

class AllowedReturnUriPolicy(allowedTargets: Set<String>) {
    private val targets: List<URI>

    init {
        require(allowedTargets.isNotEmpty()) { "At least one OAuth return URI must be allowed" }
        targets = allowedTargets.map { target ->
            val uri = parseReturnUri(target)
            require(uri != null) { "Allowed OAuth return URI is invalid" }
            uri
        }
    }

    fun requireAllowed(candidate: String): String {
        val uri = parseReturnUri(candidate)
            ?: throw ClientInputException(
                code = "INVALID_RETURN_URI",
                safeMessage = "Return URI is not allowed",
                fieldErrors = mapOf("returnUri" to "Return URI is not allowed"),
            )
        val allowed = targets.any { target ->
            if (target.scheme.lowercase(Locale.ROOT) in HTTP_SCHEMES) {
                target.scheme.equals(uri.scheme, ignoreCase = true) &&
                    target.host.equals(uri.host, ignoreCase = true) &&
                    effectivePort(target) == effectivePort(uri)
            } else {
                target == uri
            }
        }
        if (!allowed) {
            throw ClientInputException(
                code = "INVALID_RETURN_URI",
                safeMessage = "Return URI is not allowed",
                fieldErrors = mapOf("returnUri" to "Return URI is not allowed"),
            )
        }
        return uri.toASCIIString()
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    private companion object {
        val HTTP_SCHEMES = setOf("http", "https")

        fun parseReturnUri(value: String): URI? {
            if (value.isBlank() || value.length > 2_048) return null
            val uri = runCatching { URI(value) }.getOrNull() ?: return null
            if (!uri.isAbsolute || uri.scheme.isNullOrBlank() || uri.userInfo != null || uri.fragment != null) {
                return null
            }
            if (uri.scheme.lowercase(Locale.ROOT) in HTTP_SCHEMES && uri.host.isNullOrBlank()) return null
            return uri
        }
    }
}

data class GoogleCallback(
    val transactionId: String,
    val completionCode: String,
    val redirectUri: String,
)

class InvalidOAuthTransactionException : ApiStatusException(
    status = 400,
    code = "INVALID_OAUTH_TRANSACTION",
    safeMessage = "Google sign-in transaction is invalid or expired",
)

class InvalidGoogleIdentityException : ApiStatusException(
    status = 401,
    code = "INVALID_GOOGLE_IDENTITY",
    safeMessage = "Google identity could not be verified",
)

class AccountLinkRequiredException : ApiStatusException(
    status = 409,
    code = ApiErrorCode.ACCOUNT_LINK_REQUIRED,
    safeMessage = "Sign in to link this Google identity.",
)

class GoogleIdentityOwnedException : ApiStatusException(
    status = 409,
    code = "GOOGLE_IDENTITY_IN_USE",
    safeMessage = "This Google identity is already linked to another account",
)

class GoogleIdentityAlreadyLinkedException : ApiStatusException(
    status = 409,
    code = "GOOGLE_IDENTITY_ALREADY_LINKED",
    safeMessage = "This account already has a different Google identity",
)

class GoogleLinkAuthenticationException : ApiStatusException(
    status = 403,
    code = "GOOGLE_LINK_NOT_AUTHORIZED",
    safeMessage = "Google identity linking is not authorized",
)

interface GoogleOidcOperations {
    suspend fun authorize(
        request: GoogleAuthorizeRequest,
        linkUserId: UUID? = null,
    ): GoogleAuthorizeResponse

    suspend fun acceptCallback(state: String, authorizationCode: String): GoogleCallback

    suspend fun completeLogin(
        request: GoogleCompleteRequest.Callback,
        client: RefreshClient,
    ): GoogleCompleteResponse

    suspend fun completeOnboarding(
        request: GoogleCompleteRequest.Onboarding,
        client: RefreshClient,
    ): GoogleCompleteResponse.Authenticated

    suspend fun completeLink(
        transactionId: String,
        completionCode: String,
        completionVerifier: String,
        authenticatedUserId: UUID,
    ): GoogleLinkResponse.Linked
}

class GoogleOidcService(
    private val repository: OidcRepository,
    private val identityVerifier: GoogleIdentityVerifier,
    private val onboardingTokens: GoogleOnboardingTokenCodec,
    private val sessions: AuthSessionFactory,
    private val returnUriPolicy: AllowedReturnUriPolicy,
    private val config: GoogleOidcConfig,
    private val random: SecureRandom = SecureRandom(),
    private val clock: Clock = Clock.systemUTC(),
) : GoogleOidcOperations {
    override suspend fun authorize(
        request: GoogleAuthorizeRequest,
        linkUserId: UUID?,
    ): GoogleAuthorizeResponse {
        val returnUri = returnUriPolicy.requireAllowed(request.returnUri)
        requireCompletionChallenge(request.completionChallenge)
        val now = clock.instant()
        val rawState = randomToken(32)
        val transaction = OAuthTransaction(
            id = UUID.randomUUID(),
            stateHash = TokenDigests.sha256Hex(rawState),
            nonce = randomToken(32),
            codeVerifier = randomToken(64),
            completionChallenge = request.completionChallenge,
            returnUri = returnUri,
            linkUserId = linkUserId,
            completionCodeHash = null,
            createdAt = now,
            expiresAt = now.plus(config.transactionTtl),
            completedAt = null,
        )
        repository.createOAuthTransaction(transaction)
        return GoogleAuthorizeResponse(
            authorizationUrl = authorizationUrl(transaction, rawState),
            transactionId = transaction.id.toString(),
        )
    }

    override suspend fun acceptCallback(state: String, authorizationCode: String): GoogleCallback {
        if (!isPlausibleSecret(state) || authorizationCode.isBlank() || authorizationCode.length > 4_096) {
            throw InvalidOAuthTransactionException()
        }
        return when (
            val result = repository.completeOAuthCallback(
                stateHash = TokenDigests.sha256Hex(state),
                completionCodeHash = TokenDigests.sha256Hex(authorizationCode),
                completedAt = clock.instant(),
            )
        ) {
            is OAuthCallbackResult.Accepted -> GoogleCallback(
                transactionId = result.transaction.id.toString(),
                completionCode = authorizationCode,
                redirectUri = appendQuery(
                    result.transaction.returnUri,
                    mapOf(
                        "transactionId" to result.transaction.id.toString(),
                        "completionCode" to authorizationCode,
                    ),
                ),
            )
            OAuthCallbackResult.Invalid,
            OAuthCallbackResult.Expired,
            OAuthCallbackResult.AlreadyUsed,
            -> throw InvalidOAuthTransactionException()
        }
    }

    override suspend fun completeLogin(
        request: GoogleCompleteRequest.Callback,
        client: RefreshClient,
    ): GoogleCompleteResponse {
        val transaction = prepareCompletion(
            request.transactionId,
            request.completionCode,
            request.completionVerifier,
            expectedLinkUserId = null,
        )
        val identity = verifyIdentity(request.completionCode, transaction)
        claimCompletion(transaction, request.completionCode)

        repository.findGoogleIdentity(identity.subject)?.let { (_, user) ->
            return GoogleCompleteResponse.Authenticated(sessions.createSession(user, client))
        }
        val normalizedEmail = normalizeEmail(identity.email)
        if (repository.findUserByEmail(normalizedEmail) != null) throw AccountLinkRequiredException()
        val onboardingIdentity = identity.copy(
            email = normalizedEmail,
            displayName = identity.displayName.take(MAX_DISPLAY_NAME_LENGTH),
            avatarUrl = identity.avatarUrl?.takeIf { it.length <= MAX_AVATAR_URL_LENGTH },
        )
        return GoogleCompleteResponse.OnboardingRequired(
            onboardingToken = onboardingTokens.issue(onboardingIdentity),
            email = normalizedEmail,
            suggestedDisplayName = onboardingIdentity.displayName.ifBlank {
                normalizedEmail.substringBefore('@')
            },
            avatarUrl = onboardingIdentity.avatarUrl,
        )
    }

    override suspend fun completeOnboarding(
        request: GoogleCompleteRequest.Onboarding,
        client: RefreshClient,
    ): GoogleCompleteResponse.Authenticated {
        val identity = onboardingTokens.verify(request.onboardingToken)
            ?: throw InvalidOAuthTransactionException()
        val handle = normalizeAndValidateHandle(request.handle)
        val displayName = validateDisplayName(request.displayName)
        val now = clock.instant()
        val user = AuthUser(
            id = UUID.randomUUID(),
            email = normalizeEmail(identity.email),
            handle = handle,
            displayName = displayName,
            avatarUrl = identity.avatarUrl?.takeIf { it.length <= MAX_AVATAR_URL_LENGTH },
            googleConnected = true,
            createdAt = now,
        )
        val externalIdentity = identity.toExternalIdentity(user.id, now)
        return when (val result = repository.createGoogleUser(user, externalIdentity)) {
            is GoogleUserCreation.Created -> GoogleCompleteResponse.Authenticated(
                sessions.createSession(result.user, client),
            )
            is GoogleUserCreation.ExistingIdentity -> GoogleCompleteResponse.Authenticated(
                sessions.createSession(result.user, client),
            )
            GoogleUserCreation.EmailConflict -> throw AccountLinkRequiredException()
            GoogleUserCreation.HandleConflict -> throw DuplicateHandleException()
        }
    }

    override suspend fun completeLink(
        transactionId: String,
        completionCode: String,
        completionVerifier: String,
        authenticatedUserId: UUID,
    ): GoogleLinkResponse.Linked {
        val transaction = prepareCompletion(
            transactionId,
            completionCode,
            completionVerifier,
            expectedLinkUserId = authenticatedUserId,
        )
        val identity = verifyIdentity(completionCode, transaction)
        claimCompletion(transaction, completionCode)
        val externalIdentity = identity.toExternalIdentity(authenticatedUserId, clock.instant())
        return when (val result = repository.linkGoogleIdentity(authenticatedUserId, externalIdentity)) {
            is GoogleLinking.Linked -> GoogleLinkResponse.Linked(sessions.userDto(result.user))
            GoogleLinking.IdentityOwnedByAnotherUser -> throw GoogleIdentityOwnedException()
            GoogleLinking.UserAlreadyHasDifferentGoogleIdentity ->
                throw GoogleIdentityAlreadyLinkedException()
            GoogleLinking.UserNotFound -> throw GoogleLinkAuthenticationException()
        }
    }

    private suspend fun prepareCompletion(
        transactionId: String,
        completionCode: String,
        completionVerifier: String,
        expectedLinkUserId: UUID?,
    ): OAuthTransaction {
        val id = runCatching { UUID.fromString(transactionId) }.getOrNull()
            ?: throw InvalidOAuthTransactionException()
        if (completionCode.isBlank() || completionCode.length > 4_096) {
            throw InvalidOAuthTransactionException()
        }
        val transaction = repository.findOAuthCompletion(id, TokenDigests.sha256Hex(completionCode))
            ?: throw InvalidOAuthTransactionException()
        if (!transaction.expiresAt.isAfter(clock.instant())) throw InvalidOAuthTransactionException()
        if (transaction.linkUserId != expectedLinkUserId) throw GoogleLinkAuthenticationException()
        if (!TokenDigests.constantTimeEquals(
                transaction.completionChallenge,
                TokenDigests.pkceChallenge(completionVerifier),
            )
        ) {
            throw InvalidOAuthTransactionException()
        }
        return transaction
    }

    private suspend fun verifyIdentity(
        authorizationCode: String,
        transaction: OAuthTransaction,
    ): GoogleIdentityClaims {
        val identity = try {
            identityVerifier.verify(authorizationCode, transaction.codeVerifier)
        } catch (failure: InvalidGoogleIdentityException) {
            throw failure
        } catch (_: Throwable) {
            throw InvalidGoogleIdentityException()
        }
        val now = clock.instant()
        val normalizedEmail = normalizeEmail(identity.email)
        if (
            identity.issuer !in config.allowedIssuers ||
            config.clientId !in identity.audience ||
            !TokenDigests.constantTimeEquals(identity.nonce, transaction.nonce) ||
            !identity.expiresAt.isAfter(now) ||
            !identity.emailVerified ||
            identity.subject.isBlank() ||
            identity.subject.length > 255 ||
            normalizedEmail.length !in 3..320 ||
            !EMAIL_PATTERN.matches(normalizedEmail)
        ) {
            throw InvalidGoogleIdentityException()
        }
        return identity.copy(email = normalizedEmail)
    }

    private suspend fun claimCompletion(transaction: OAuthTransaction, completionCode: String) {
        when (
            repository.claimOAuthCompletion(
                transactionId = transaction.id,
                completionCodeHash = TokenDigests.sha256Hex(completionCode),
                claimedAt = clock.instant(),
            )
        ) {
            is OAuthCompletionResult.Claimed -> Unit
            OAuthCompletionResult.Invalid,
            OAuthCompletionResult.Expired,
            -> throw InvalidOAuthTransactionException()
        }
    }

    private fun authorizationUrl(transaction: OAuthTransaction, rawState: String): String = appendQuery(
        config.authorizationEndpoint,
        linkedMapOf(
            "client_id" to config.clientId,
            "redirect_uri" to config.redirectUri,
            "response_type" to "code",
            "scope" to "openid email profile",
            "state" to rawState,
            "nonce" to transaction.nonce,
            "code_challenge" to TokenDigests.pkceChallenge(transaction.codeVerifier),
            "code_challenge_method" to "S256",
        ),
    )

    private fun randomToken(bytes: Int): String {
        val material = ByteArray(bytes)
        return try {
            random.nextBytes(material)
            Base64.getUrlEncoder().withoutPadding().encodeToString(material)
        } finally {
            material.fill(0)
        }
    }

    private fun requireCompletionChallenge(challenge: String) {
        if (challenge.length != PKCE_CHALLENGE_LENGTH || !BASE64_URL_PATTERN.matches(challenge)) {
            throw ClientInputException(
                code = "VALIDATION_FAILED",
                safeMessage = "Google authorization request is invalid",
                fieldErrors = mapOf("completionChallenge" to "Completion challenge is invalid"),
            )
        }
    }

    private fun normalizeAndValidateHandle(value: String): String {
        val handle = value.trim().lowercase(Locale.ROOT)
        if (!HANDLE_PATTERN.matches(handle)) {
            throw ClientInputException(
                code = "VALIDATION_FAILED",
                safeMessage = "Onboarding details are invalid",
                fieldErrors = mapOf(
                    "handle" to "Handle must be 3–30 lowercase letters, numbers, or hyphens",
                ),
            )
        }
        return handle
    }

    private fun validateDisplayName(value: String): String {
        val displayName = value.trim()
        if (displayName.length !in 1..MAX_DISPLAY_NAME_LENGTH) {
            throw ClientInputException(
                code = "VALIDATION_FAILED",
                safeMessage = "Onboarding details are invalid",
                fieldErrors = mapOf(
                    "displayName" to "Display name must be between 1 and $MAX_DISPLAY_NAME_LENGTH characters",
                ),
            )
        }
        return displayName
    }

    private fun GoogleIdentityClaims.toExternalIdentity(userId: UUID, now: Instant) = ExternalIdentity(
        id = UUID.randomUUID(),
        userId = userId,
        provider = GOOGLE_PROVIDER,
        providerSubject = subject,
        providerEmail = email,
        createdAt = now,
    )

    private fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

    private fun isPlausibleSecret(value: String): Boolean =
        value.length in 32..512 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun appendQuery(base: String, parameters: Map<String, String>): String {
        val separator = if ('?' in base) '&' else '?'
        return base + separator + parameters.entries.joinToString("&") { (name, value) ->
            "${encode(name)}=${encode(value)}"
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    private companion object {
        const val GOOGLE_PROVIDER = "google"
        const val PKCE_CHALLENGE_LENGTH = 43
        const val MAX_DISPLAY_NAME_LENGTH = 80
        const val MAX_AVATAR_URL_LENGTH = 2_048
        val BASE64_URL_PATTERN = Regex("^[A-Za-z0-9_-]+$")
        val EMAIL_PATTERN = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
        val HANDLE_PATTERN = Regex("^[a-z0-9](?:[a-z0-9-]{1,28}[a-z0-9])$")
    }
}

object TokenDigests {
    fun sha256Hex(value: String): String {
        val material = value.toByteArray(StandardCharsets.UTF_8)
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(material)
            try {
                digest.joinToString(separator = "") { byte ->
                    "%02x".format(byte.toInt() and 0xff)
                }
            } finally {
                digest.fill(0)
            }
        } finally {
            material.fill(0)
        }
    }

    fun pkceChallenge(verifier: String): String {
        val material = verifier.toByteArray(StandardCharsets.US_ASCII)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(material),
            )
        } finally {
            material.fill(0)
        }
    }

    fun constantTimeEquals(first: String, second: String): Boolean {
        val firstBytes = first.toByteArray(StandardCharsets.UTF_8)
        val secondBytes = second.toByteArray(StandardCharsets.UTF_8)
        return try {
            MessageDigest.isEqual(firstBytes, secondBytes)
        } finally {
            firstBytes.fill(0)
            secondBytes.fill(0)
        }
    }
}
