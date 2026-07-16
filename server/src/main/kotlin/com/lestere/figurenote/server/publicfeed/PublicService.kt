package com.lestere.figurenote.server.publicfeed

import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicAuthorProfileDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.server.activity.PublicActivityProvider
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.http.ClientInputException
import java.time.Instant
import java.util.UUID

interface PublicRepository {
    suspend fun feed(
        after: PublicFeedCursor?,
        limit: Int,
        normalizedTag: String?,
        authorHandle: String?,
    ): List<PublicFeedItemDto>

    suspend fun note(noteId: UUID): PublicNoteDto?
    suspend fun author(handle: String): PublicAuthorDto?
}

class PublicService(
    private val repository: PublicRepository,
    private val activityProvider: PublicActivityProvider,
    private val cursorCodec: PublicCursorCodec,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
) {
    init {
        require(pageSize in 1..MAX_PAGE_SIZE)
    }

    suspend fun feed(
        cursor: String?,
        tag: String?,
        authorHandle: String?,
    ): PublicFeedPageDto {
        val normalizedTag = normalizeTag(tag)
        val normalizedHandle = authorHandle?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
        val scope = cursorScope(normalizedTag, normalizedHandle)
        val after = cursor?.let {
            try {
                cursorCodec.decode(it, scope)
            } catch (_: InvalidPublicCursorException) {
                throw ClientInputException(code = "INVALID_CURSOR", safeMessage = "Cursor is invalid")
            }
        }
        val rows = repository.feed(
            after = after,
            limit = pageSize + 1,
            normalizedTag = normalizedTag,
            authorHandle = normalizedHandle,
        )
        val items = rows.take(pageSize)
        val nextCursor = if (rows.size > pageSize) {
            items.lastOrNull()?.let { item ->
                val publishedAt = runCatching { Instant.parse(item.publishedAt) }
                    .getOrElse { error("Public repository returned a malformed publication time") }
                val noteId = runCatching { UUID.fromString(item.noteId) }
                    .getOrElse { error("Public repository returned a malformed note ID") }
                cursorCodec.encode(PublicFeedCursor(publishedAt, noteId), scope)
            }
        } else {
            null
        }
        return PublicFeedPageDto(items = items, nextCursor = nextCursor)
    }

    suspend fun note(noteId: String): PublicNoteDto {
        val id = runCatching { UUID.fromString(noteId) }.getOrNull() ?: throw notFound()
        return repository.note(id) ?: throw notFound()
    }

    suspend fun authorProfile(handle: String): PublicAuthorProfileDto {
        val normalizedHandle = handle.trim().lowercase()
        val author = repository.author(normalizedHandle) ?: throw notFound()
        val activity = activityProvider.publicActivity(normalizedHandle) ?: throw notFound()
        return PublicAuthorProfileDto(author = author, activity = activity)
    }

    private fun normalizeTag(tag: String?): String? {
        if (tag == null) return null
        val normalized = tag.trim().lowercase()
        if (normalized.isEmpty() || normalized.length > MAX_TAG_LENGTH) {
            throw ClientInputException(code = "INVALID_TAG", safeMessage = "Tag filter is invalid")
        }
        return normalized
    }

    private fun cursorScope(tag: String?, authorHandle: String?): String =
        "author=${authorHandle ?: "*"};tag=${tag ?: "*"}"

    private fun notFound() = ApiStatusException(
        status = 404,
        code = "NOT_FOUND",
        safeMessage = "Resource not found",
    )

    companion object {
        const val DEFAULT_PAGE_SIZE = 20
        const val MAX_PAGE_SIZE = 100
        const val MAX_TAG_LENGTH = 32
    }
}
