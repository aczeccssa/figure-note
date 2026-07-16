package com.lestere.figurenote.server.auth

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.http.ClientInputException
import java.time.Clock
import java.util.Locale
import java.util.UUID

class DuplicateEmailException : ApiStatusException(
    status = 409,
    code = "EMAIL_ALREADY_REGISTERED",
    safeMessage = "An account with this email already exists",
    fieldErrors = mapOf("email" to "Email is already registered"),
)

class DuplicateHandleException : ApiStatusException(
    status = 409,
    code = "HANDLE_UNAVAILABLE",
    safeMessage = "Handle is unavailable",
    fieldErrors = mapOf("handle" to "Handle is unavailable"),
)

class InvalidCredentialsException : ApiStatusException(
    status = 401,
    code = "INVALID_CREDENTIALS",
    safeMessage = "Email or password is incorrect",
)

class InvalidRefreshTokenException : ApiStatusException(
    status = 401,
    code = "INVALID_REFRESH_TOKEN",
    safeMessage = "Session is invalid",
)

class RefreshSessionExpiredException : ApiStatusException(
    status = 401,
    code = "SESSION_EXPIRED",
    safeMessage = "Session has expired",
)

class RefreshSessionRevokedException : ApiStatusException(
    status = 401,
    code = "SESSION_REVOKED",
    safeMessage = "Session has been revoked",
)

interface AuthSessionFactory {
    suspend fun createSession(user: AuthUser, client: RefreshClient): AuthSessionDto

    fun userDto(user: AuthUser): UserDto
}

interface AuthOperations : AuthSessionFactory {
    suspend fun register(request: RegisterRequest, client: RefreshClient): AuthSessionDto

    suspend fun login(request: LoginRequest, client: RefreshClient): AuthSessionDto

    suspend fun refresh(token: String, client: RefreshClient): AuthSessionDto

    suspend fun logout(token: String): Boolean
}

class AuthService(
    private val repository: CredentialRepository,
    private val passwordHasher: PasswordHasher,
    private val refreshTokens: RefreshTokenService,
    private val accessTokens: AccessTokenProvider,
    private val clock: Clock = Clock.systemUTC(),
) : AuthOperations {
    override suspend fun register(request: RegisterRequest, client: RefreshClient): AuthSessionDto {
        val input = validateRegistration(request)
        val material = input.password.toCharArray()
        val passwordHash = try {
            passwordHasher.hash(material)
        } finally {
            material.fill('\u0000')
        }
        val user = AuthUser(
            id = UUID.randomUUID(),
            email = input.email,
            handle = input.handle,
            displayName = input.displayName,
            avatarUrl = null,
            googleConnected = false,
            createdAt = clock.instant(),
        )
        return when (
            val result = repository.registerPasswordUser(
                NewPasswordUser(user = user, passwordHash = passwordHash),
            )
        ) {
            is PasswordRegistration.Created -> createSession(result.user, client)
            PasswordRegistration.EmailConflict -> throw DuplicateEmailException()
            PasswordRegistration.HandleConflict -> throw DuplicateHandleException()
        }
    }

    override suspend fun login(request: LoginRequest, client: RefreshClient): AuthSessionDto {
        val email = normalizeEmail(request.email)
        val login = repository.findPasswordLogin(email)
        val encodedHash = login?.passwordHash ?: INVALID_CREDENTIAL_HASH
        val material = request.password.toCharArray()
        val verified = try {
            passwordHasher.verify(encodedHash, material)
        } finally {
            material.fill('\u0000')
        }
        if (!verified || login == null) throw InvalidCredentialsException()
        return createSession(login.user, client)
    }

    override suspend fun refresh(token: String, client: RefreshClient): AuthSessionDto =
        when (val result = refreshTokens.rotate(token, client)) {
            is RefreshResult.Rotated -> {
                val user = repository.findUser(result.grant.userId)
                    ?: throw InvalidRefreshTokenException()
                session(user, result.grant)
            }
            RefreshResult.Invalid -> throw InvalidRefreshTokenException()
            RefreshResult.Expired -> throw RefreshSessionExpiredException()
            RefreshResult.SessionRevoked -> throw RefreshSessionRevokedException()
        }

    override suspend fun logout(token: String): Boolean = refreshTokens.logout(token)

    override suspend fun createSession(user: AuthUser, client: RefreshClient): AuthSessionDto =
        session(user, refreshTokens.issue(user.id, client))

    override fun userDto(user: AuthUser): UserDto = UserDto(
        id = user.id.toString(),
        email = user.email,
        handle = user.handle,
        displayName = user.displayName,
        googleConnected = user.googleConnected,
        createdAt = user.createdAt.toString(),
        avatarUrl = user.avatarUrl,
    )

    private fun session(user: AuthUser, refresh: RefreshGrant): AuthSessionDto = AuthSessionDto(
        user = userDto(user),
        accessToken = accessTokens.issueAccessToken(user.id, refresh.sessionId),
        refreshToken = refresh.token,
        expiresInSeconds = accessTokens.accessTtl.seconds,
    )

    private fun validateRegistration(request: RegisterRequest): ValidRegistration {
        val email = normalizeEmail(request.email)
        val handle = request.handle.trim().lowercase(Locale.ROOT)
        val displayName = request.displayName.trim()
        val errors = linkedMapOf<String, String>()
        if (email.length !in MIN_EMAIL_LENGTH..MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matches(email)) {
            errors["email"] = "Enter a valid email address"
        }
        if (request.password.length !in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) {
            errors["password"] = "Password must be between $MIN_PASSWORD_LENGTH and $MAX_PASSWORD_LENGTH characters"
        }
        if (!HANDLE_PATTERN.matches(handle)) {
            errors["handle"] = "Handle must be 3–30 lowercase letters, numbers, or hyphens"
        }
        if (displayName.length !in 1..MAX_DISPLAY_NAME_LENGTH) {
            errors["displayName"] = "Display name must be between 1 and $MAX_DISPLAY_NAME_LENGTH characters"
        }
        if (errors.isNotEmpty()) {
            throw ClientInputException(
                code = "VALIDATION_FAILED",
                safeMessage = "Registration details are invalid",
                fieldErrors = errors,
            )
        }
        return ValidRegistration(email, request.password, handle, displayName)
    }

    private fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

    private data class ValidRegistration(
        val email: String,
        val password: String,
        val handle: String,
        val displayName: String,
    )

    companion object {
        internal const val INVALID_CREDENTIAL_HASH =
            "\$argon2id\$v=19\$m=65536,t=3,p=1\$Bc/GgkoyEZuk70j7S39eQQ\$DgaYpRmqoVQEvcrzrS7vG9Y70jcdE2aHUXG/HW/D/Jk"
        private const val MIN_EMAIL_LENGTH = 3
        private const val MAX_EMAIL_LENGTH = 320
        private const val MIN_PASSWORD_LENGTH = 12
        private const val MAX_PASSWORD_LENGTH = 128
        private const val MAX_DISPLAY_NAME_LENGTH = 80
        private val EMAIL_PATTERN = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
        private val HANDLE_PATTERN = Regex("^[a-z0-9](?:[a-z0-9-]{1,28}[a-z0-9])$")
    }
}
