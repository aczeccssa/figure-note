package com.lestere.figurenote.core.data

import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.publicfeed.PublicAuthorProfileDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.core.network.ApiClient
import io.ktor.http.encodeURLPathPart

class PublicRemoteDataSource(
    private val apiClient: ApiClient,
) {
    suspend fun feed(
        cursor: String? = null,
        tag: String? = null,
    ): PublicFeedPageDto = apiClient.get(
        path = "public/notes",
        parameters = mapOf("cursor" to cursor, "tag" to tag),
        authenticated = false,
    )

    suspend fun detail(noteId: String): PublicNoteDto = apiClient.get(
        path = "public/notes/${noteId.encodeURLPathPart()}",
        authenticated = false,
    )

    suspend fun profile(handle: String): PublicAuthorProfileDto = apiClient.get(
        path = "public/authors/${handle.encodeURLPathPart()}",
        authenticated = false,
    )

    suspend fun activity(handle: String): PublicActivityDto = apiClient.get(
        path = "public/authors/${handle.encodeURLPathPart()}/activity",
        authenticated = false,
    )
}
