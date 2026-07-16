package com.lestere.figurenote.contract.activity

import kotlinx.serialization.Serializable

@Serializable
data class PrivateActivityDayDto(
    val date: String,
    val privateEdits: Int,
    val publicEdits: Int,
    val created: Int,
    val published: Int,
)

@Serializable
data class PrivateActivityDto(
    val days: List<PrivateActivityDayDto>,
)

@Serializable
data class PublicActivityDayDto(
    val date: String,
    val publicEdits: Int,
    val published: Int,
)

@Serializable
data class PublicActivityDto(
    val days: List<PublicActivityDayDto>,
)
