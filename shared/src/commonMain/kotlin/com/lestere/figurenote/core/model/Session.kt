package com.lestere.figurenote.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Account(
    val id: String,
    val email: String,
    val handle: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val googleConnected: Boolean = false,
)

@Serializable
data class Session(
    val account: Account,
    val accessToken: String,
    val accessTokenExpiresAt: Long,
)
