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
)

@Serializable
data class GoogleAuthorizeResponse(
    val authorizationUrl: String,
    val transactionId: String,
)

@Serializable
sealed interface GoogleCompleteRequest {
    @Serializable
    @SerialName("callback")
    data class Callback(
        val transactionId: String,
        val completionCode: String,
        val completionVerifier: String,
    ) : GoogleCompleteRequest

    @Serializable
    @SerialName("onboarding")
    data class Onboarding(
        val onboardingToken: String,
        val handle: String,
        val displayName: String,
    ) : GoogleCompleteRequest
}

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
sealed interface GoogleLinkRequest {
    @Serializable
    @SerialName("authorize")
    data class Authorize(
        val returnUri: String,
        val completionChallenge: String,
    ) : GoogleLinkRequest

    @Serializable
    @SerialName("complete")
    data class Complete(
        val transactionId: String,
        val completionCode: String,
        val completionVerifier: String,
    ) : GoogleLinkRequest
}

@Serializable
sealed interface GoogleLinkResponse {
    @Serializable
    @SerialName("authorization_required")
    data class AuthorizationRequired(
        val authorizationUrl: String,
        val transactionId: String,
    ) : GoogleLinkResponse

    @Serializable
    @SerialName("linked")
    data class Linked(
        val user: UserDto,
    ) : GoogleLinkResponse
}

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
