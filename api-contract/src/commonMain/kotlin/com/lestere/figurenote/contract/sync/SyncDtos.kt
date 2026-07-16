package com.lestere.figurenote.contract.sync

import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.notes.TagMutationDto
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface SyncOperationDto {
    val operationId: String
    val baseRevision: Long

    @Serializable
    @SerialName("upsert_note")
    data class UpsertNote(
        override val operationId: String,
        override val baseRevision: Long,
        val mutation: NoteMutationDto,
    ) : SyncOperationDto

    @Serializable
    @SerialName("delete_note")
    data class DeleteNote(
        override val operationId: String,
        override val baseRevision: Long,
        val noteId: String,
    ) : SyncOperationDto

    @Serializable
    @SerialName("upsert_tag")
    data class UpsertTag(
        override val operationId: String,
        override val baseRevision: Long,
        val mutation: TagMutationDto,
    ) : SyncOperationDto

    @Serializable
    @SerialName("delete_tag")
    data class DeleteTag(
        override val operationId: String,
        override val baseRevision: Long,
        val tagId: String,
    ) : SyncOperationDto

    @Serializable
    @SerialName("publish_note")
    data class PublishNote(
        override val operationId: String,
        override val baseRevision: Long,
        val noteId: String,
    ) : SyncOperationDto

    @Serializable
    @SerialName("unpublish_note")
    data class UnpublishNote(
        override val operationId: String,
        override val baseRevision: Long,
        val noteId: String,
    ) : SyncOperationDto
}

@Serializable
data class SyncPushRequest(
    val operations: List<SyncOperationDto>,
)

@Serializable
sealed interface SyncOperationResultDto {
    val operationId: String

    @Serializable
    @SerialName("acknowledged")
    data class Acknowledged(
        override val operationId: String,
        val revision: Long,
        val syncVersion: Long,
    ) : SyncOperationResultDto

    @Serializable
    @SerialName("note_conflict")
    data class NoteConflict(
        override val operationId: String,
        val remoteNote: NoteDto,
        val message: String,
    ) : SyncOperationResultDto

    @Serializable
    @SerialName("tag_conflict")
    data class TagConflict(
        override val operationId: String,
        val remoteTag: TagDto,
        val message: String,
    ) : SyncOperationResultDto

    @Serializable
    @SerialName("rejected")
    data class Rejected(
        override val operationId: String,
        val code: String,
        val message: String,
    ) : SyncOperationResultDto
}

@Serializable
data class SyncPushResponse(
    val results: List<SyncOperationResultDto>,
)

@Serializable
data class SyncTombstoneDto(
    val id: String,
    val deletedAt: String,
    val syncVersion: Long,
)

@Serializable
data class SyncPullResponse(
    val notes: List<NoteDto>,
    val tags: List<TagDto>,
    val noteTombstones: List<SyncTombstoneDto>,
    val tagTombstones: List<SyncTombstoneDto>,
    val nextCursor: String? = null,
)
