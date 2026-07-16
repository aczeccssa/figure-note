package com.lestere.figurenote.core.sync

import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface OutboxOperation {
    val operationId: String
    val ownerId: String
    val entityId: String
    val baseRevision: Long
    val createdAt: Long

    @Serializable
    @SerialName("upsert_note")
    data class UpsertNote(
        override val operationId: String,
        val note: Note,
        override val baseRevision: Long,
        val fingerprint: String,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val ownerId: String get() = note.ownerId
        override val entityId: String get() = note.id
    }

    @Serializable
    @SerialName("delete_note")
    data class DeleteNote(
        override val operationId: String,
        override val ownerId: String,
        val noteId: String,
        override val baseRevision: Long,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val entityId: String get() = noteId
    }

    @Serializable
    @SerialName("publish_note")
    data class PublishNote(
        override val operationId: String,
        override val ownerId: String,
        val noteId: String,
        override val baseRevision: Long,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val entityId: String get() = noteId
    }

    @Serializable
    @SerialName("unpublish_note")
    data class UnpublishNote(
        override val operationId: String,
        override val ownerId: String,
        val noteId: String,
        override val baseRevision: Long,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val entityId: String get() = noteId
    }

    @Serializable
    @SerialName("upsert_tag")
    data class UpsertTag(
        override val operationId: String,
        val tag: Tag,
        override val baseRevision: Long,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val ownerId: String get() = tag.ownerId
        override val entityId: String get() = tag.id
    }

    @Serializable
    @SerialName("delete_tag")
    data class DeleteTag(
        override val operationId: String,
        override val ownerId: String,
        val tagId: String,
        override val baseRevision: Long,
        override val createdAt: Long,
    ) : OutboxOperation {
        override val entityId: String get() = tagId
    }
}
