package com.lestere.figurenote.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class NoteVisibility {
    Private,
    Public,
}

@Serializable
data class Note(
    val id: String,
    val ownerId: String,
    val title: String,
    val markdown: String,
    val tagIds: Set<String> = emptySet(),
    val visibility: NoteVisibility = NoteVisibility.Private,
    val revision: Long = 0,
    val syncVersion: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val publishedAt: Long? = null,
    val deletedAt: Long? = null,
) {
    init {
        require(title.length <= 160) { "A note title cannot exceed 160 characters" }
        require(markdown.encodeToByteArray().size <= MAX_MARKDOWN_BYTES) {
            "A note cannot exceed 512 KiB"
        }
        require(tagIds.size <= MAX_TAGS) { "A note cannot contain more than 20 tags" }
        require(revision >= 0) { "revision cannot be negative" }
        require(syncVersion >= 0) { "syncVersion cannot be negative" }
        require(visibility == NoteVisibility.Private || publishedAt != null) {
            "A public note requires a publication time"
        }
    }

    val isDeleted: Boolean
        get() = deletedAt != null

    companion object {
        const val MAX_MARKDOWN_BYTES = 512 * 1024
        const val MAX_TAGS = 20

        fun conflictCopyOf(source: Note, id: String, now: Long): Note = source.copy(
            id = id,
            title = source.title.removeSuffix(" (conflict)") + " (conflict)",
            visibility = NoteVisibility.Private,
            revision = 0,
            syncVersion = 0,
            createdAt = now,
            updatedAt = now,
            publishedAt = null,
            deletedAt = null,
        )
    }
}
