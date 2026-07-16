package com.lestere.figurenote.contract.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RegisterRequest(
    val email: String,
    val password: String,
    val handle: String,
    val displayName: String,
)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
)

@Serializable
data class RefreshRequest(
    val refreshToken: String? = null,
)

@Serializable
data class GoogleAuthorizeRequest(
    val returnUri: String,
    val completionChallenge: String,
    val linkAccount: Boolean = false,
)

@Serializable
data class GoogleAuthorizeResponse(
    val authorizationUrl: String,
    val transactionId: String,
)

@Serializable
data class GoogleCompleteRequest(
    val transactionId: String,
    val completionCode: String,
)

@Serializable
sealed interface GoogleCompleteResponse {
    @Serializable
    @SerialName("authenticated")
    data class Authenticated(
        val session: AuthSessionDto,
    ) : GoogleCompleteResponse

    @Serializable
    @SerialName("onboarding_required")
    data class OnboardingRequired(
        val onboardingToken: String,
        val email: String,
        val suggestedDisplayName: String,
        val avatarUrl: String? = null,
    ) : GoogleCompleteResponse
}

@Serializable
data class GoogleOnboardingRequest(
    val onboardingToken: String,
    val handle: String,
    val displayName: String,
)

@Serializable
data class GoogleOnboardingResponse(
    val session: AuthSessionDto,
)

@Serializable
data class GoogleLinkRequest(
    val transactionId: String,
    val completionCode: String,
)

@Serializable
data class GoogleLinkResponse(
    val user: UserDto,
)

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val handle: String,
    val displayName: String,
    val googleConnected: Boolean,
    val createdAt: String,
    val avatarUrl: String? = null,
)

@Serializable
data class AuthSessionDto(
    val user: UserDto,
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresInSeconds: Long,
)
