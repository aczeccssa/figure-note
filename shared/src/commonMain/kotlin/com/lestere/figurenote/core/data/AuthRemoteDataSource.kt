package com.lestere.figurenote.core.data

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RefreshRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.core.network.ApiClient

class AuthRemoteDataSource(
    private val apiClient: ApiClient,
) {
    suspend fun register(request: RegisterRequest): AuthSessionDto =
        apiClient.post("auth/register", request, authenticated = false)

    suspend fun login(request: LoginRequest): AuthSessionDto =
        apiClient.post("auth/login", request, authenticated = false)

    suspend fun refresh(request: RefreshRequest = RefreshRequest()): AuthSessionDto =
        apiClient.post("auth/refresh", request, authenticated = false)

    suspend fun logout(request: RefreshRequest = RefreshRequest()) {
        apiClient.postNoContent("auth/logout", request, authenticated = true)
    }
}
