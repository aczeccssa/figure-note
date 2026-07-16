package com.lestere.figurenote.contract.sync

import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.TagDto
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
        val note: NoteDto,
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
        val tag: TagDto,
    ) : SyncOperationDto

    @Serializable
    @SerialName("delete_tag")
    data class DeleteTag(
        override val operationId: String,
        override val baseRevision: Long,
        val tagId: String,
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
    @SerialName("conflict")
    data class Conflict(
        override val operationId: String,
        val remoteNote: NoteDto? = null,
        val message: String,
        val remoteTag: TagDto? = null,
    ) : SyncOperationResultDto {
        init {
            require((remoteNote == null) xor (remoteTag == null)) {
                "A conflict must contain exactly one remote entity"
            }
        }
    }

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
    val deletedNoteIds: List<String>,
    val deletedTagIds: List<String>,
    val nextCursor: String?,
    val hasMore: Boolean,
    val noteTombstones: List<SyncTombstoneDto> = emptyList(),
    val tagTombstones: List<SyncTombstoneDto> = emptyList(),
)
