package com.lestere.figurenote.contract.common

import kotlinx.serialization.Serializable

@Serializable
data class ApiErrorDto(
    val code: String,
    val message: String,
    val fieldErrors: Map<String, String> = emptyMap(),
    val requestId: String,
)

object ApiErrorCode {
    const val ACCOUNT_LINK_REQUIRED = "ACCOUNT_LINK_REQUIRED"
}
