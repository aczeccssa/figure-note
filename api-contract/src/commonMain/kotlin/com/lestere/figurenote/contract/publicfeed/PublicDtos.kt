package com.lestere.figurenote.contract.publicfeed

import com.lestere.figurenote.contract.activity.PublicActivityDto
import kotlinx.serialization.Serializable

@Serializable
data class PublicAuthorDto(
    val handle: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

@Serializable
data class PublicNoteDto(
    val id: String,
    val author: PublicAuthorDto,
    val title: String,
    val markdown: String,
    val tags: List<String>,
    val publishedAt: String,
    val updatedAt: String,
)

@Serializable
data class ActivityDayDto(
    val date: String,
    val count: Int,
)

@Serializable
data class PublicFeedItemDto(
    val noteId: String,
    val authorHandle: String,
    val authorDisplayName: String,
    val title: String,
    val excerpt: String,
    val tags: List<String>,
    val publishedAt: String,
)

@Serializable
data class PublicFeedPageDto(
    val items: List<PublicFeedItemDto>,
    val nextCursor: String?,
)

@Serializable
data class PublicAuthorProfileDto(
    val author: PublicAuthorDto,
    val activity: PublicActivityDto,
)
