@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.lestere.figurenote.core.sync

import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.notes.TagMutationDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.core.data.SyncRemoteDataSource
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.model.Tag
import kotlin.time.Instant

class NetworkSyncTransport(
    private val remote: SyncRemoteDataSource,
) : SyncTransport {
    override suspend fun push(operations: List<OutboxOperation>): List<PushResult> =
        remote.push(SyncPushRequest(operations.map { operation -> operation.toDto() }))
            .results
            .map { result -> result.toDomain() }

    override suspend fun pull(cursor: String?): PullPage {
        val response = remote.pull(cursor)
        val changeCount = response.notes.size + response.tags.size +
            response.noteTombstones.size + response.tagTombstones.size
        return PullPage(
            notes = response.notes.map { note -> note.toDomain() },
            tags = response.tags.map { tag -> tag.toDomain() },
            noteTombstones = response.noteTombstones.mapTo(mutableSetOf()) { it.id },
            tagTombstones = response.tagTombstones.mapTo(mutableSetOf()) { it.id },
            nextCursor = response.nextCursor,
            hasMore = changeCount >= PULL_PAGE_SIZE &&
                response.nextCursor != null &&
                response.nextCursor != cursor,
        )
    }

    private fun OutboxOperation.toDto(): SyncOperationDto = when (this) {
        is OutboxOperation.UpsertNote -> SyncOperationDto.UpsertNote(
            operationId = operationId,
            baseRevision = baseRevision,
            mutation = NoteMutationDto(
                id = note.id,
                title = note.title,
                markdown = note.markdown,
                tagIds = note.tagIds.sorted(),
            ),
        )
        is OutboxOperation.DeleteNote -> SyncOperationDto.DeleteNote(
            operationId = operationId,
            baseRevision = baseRevision,
            noteId = noteId,
        )
        is OutboxOperation.PublishNote -> SyncOperationDto.PublishNote(
            operationId = operationId,
            baseRevision = baseRevision,
            noteId = noteId,
        )
        is OutboxOperation.UnpublishNote -> SyncOperationDto.UnpublishNote(
            operationId = operationId,
            baseRevision = baseRevision,
            noteId = noteId,
        )
        is OutboxOperation.UpsertTag -> SyncOperationDto.UpsertTag(
            operationId = operationId,
            baseRevision = baseRevision,
            mutation = TagMutationDto(id = tag.id, name = tag.name),
        )
        is OutboxOperation.DeleteTag -> SyncOperationDto.DeleteTag(
            operationId = operationId,
            baseRevision = baseRevision,
            tagId = tagId,
        )
    }

    private fun SyncOperationResultDto.toDomain(): PushResult = when (this) {
        is SyncOperationResultDto.Acknowledged -> PushResult.Acknowledged(
            operationId = operationId,
            revision = revision,
            syncVersion = syncVersion,
        )
        is SyncOperationResultDto.NoteConflict -> PushResult.NoteConflict(
            operationId = operationId,
            remote = remoteNote.toDomain(),
        )
        is SyncOperationResultDto.TagConflict -> PushResult.TagConflict(
            operationId = operationId,
            remote = remoteTag.toDomain(),
        )
        is SyncOperationResultDto.Rejected -> PushResult.Rejected(
            operationId = operationId,
            code = code,
        )
    }

    private fun NoteDto.toDomain(): Note = Note(
        id = id,
        ownerId = ownerId,
        title = title,
        markdown = markdown,
        tagIds = tagIds.toSet(),
        visibility = when (visibility) {
            com.lestere.figurenote.contract.notes.NoteVisibility.PUBLIC -> NoteVisibility.Public
            else -> NoteVisibility.Private
        },
        revision = revision,
        syncVersion = syncVersion,
        createdAt = createdAt.epochMillis(),
        updatedAt = updatedAt.epochMillis(),
        publishedAt = publishedAt?.epochMillis(),
        deletedAt = deletedAt?.epochMillis(),
    )

    private fun TagDto.toDomain(): Tag = Tag(
        id = id,
        ownerId = ownerId,
        name = name,
        revision = revision,
        syncVersion = syncVersion,
        createdAt = createdAt.epochMillis(),
        updatedAt = updatedAt.epochMillis(),
        deletedAt = deletedAt?.epochMillis(),
    )

    private fun String.epochMillis(): Long = Instant.parse(this).toEpochMilliseconds()

    private companion object {
        const val PULL_PAGE_SIZE = 100
    }
}
