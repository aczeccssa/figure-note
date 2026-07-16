package com.lestere.figurenote.server.sync

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.notes.TagMutationDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.contract.sync.SyncPushResponse
import com.lestere.figurenote.contract.sync.SyncTombstoneDto
import com.lestere.figurenote.server.activity.ActivityDelta
import com.lestere.figurenote.server.http.ClientInputException
import com.lestere.figurenote.server.notes.NoteEntity
import com.lestere.figurenote.server.notes.NoteSnapshot
import com.lestere.figurenote.server.notes.NoteVisibilityEntity
import com.lestere.figurenote.server.notes.TagEntity
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.encodeToString

class SyncService(
    private val repository: SyncRepository,
    private val cursorCodec: SyncCursorCodec,
    private val clock: Clock = Clock.systemUTC(),
    private val maxPushBatch: Int = DEFAULT_MAX_PUSH_BATCH,
    private val pullPageSize: Int = DEFAULT_PULL_PAGE_SIZE,
) {
    init {
        require(maxPushBatch > 0)
        require(pullPageSize > 0)
    }

    suspend fun push(ownerId: UUID, request: SyncPushRequest): SyncPushResponse {
        if (request.operations.size > maxPushBatch) {
            throw ClientInputException(
                code = "SYNC_BATCH_TOO_LARGE",
                safeMessage = "Sync batch exceeds the maximum size",
            )
        }
        return SyncPushResponse(request.operations.map { operation -> process(ownerId, operation) })
    }

    suspend fun pull(ownerId: UUID, cursor: String?): SyncPullResponse {
        val afterSyncVersion = when (cursor) {
            null -> 0
            else -> try {
                cursorCodec.decode(cursor, ownerId)
            } catch (_: InvalidCursorException) {
                throw ClientInputException(
                    code = "INVALID_CURSOR",
                    safeMessage = "Cursor is invalid",
                )
            }
        }
        val changes = repository.pull(ownerId, afterSyncVersion, pullPageSize)
        val liveNotes = changes.notes
            .filter { it.note.deletedAt == null }
            .sortedBy { it.note.syncVersion }
            .map(::noteDto)
        val deletedNotes = changes.notes
            .filter { it.note.deletedAt != null }
            .sortedBy { it.note.syncVersion }
            .map { snapshot -> snapshot.note.toTombstone() }
        val liveTags = changes.tags
            .filter { it.deletedAt == null }
            .sortedBy(TagEntity::syncVersion)
            .map(TagEntity::toDto)
        val deletedTags = changes.tags
            .filter { it.deletedAt != null }
            .sortedBy(TagEntity::syncVersion)
            .map(TagEntity::toTombstone)
        val highWaterMark = sequenceOf(
            changes.notes.asSequence().map { it.note.syncVersion },
            changes.tags.asSequence().map { it.syncVersion },
        ).flatten().maxOrNull()

        return SyncPullResponse(
            notes = liveNotes,
            tags = liveTags,
            noteTombstones = deletedNotes,
            tagTombstones = deletedTags,
            nextCursor = highWaterMark?.let { cursorCodec.encode(ownerId, it) } ?: cursor,
        )
    }

    private suspend fun process(
        ownerId: UUID,
        operation: SyncOperationDto,
    ): SyncOperationResultDto {
        val operationId = operation.operationId.asUuidOrNull()
            ?: return rejected(operation.operationId, "INVALID_OPERATION_ID", "Operation ID is invalid")
        return repository.withOperation(ownerId, operationId) {
            replayResultJson()?.let { serialized ->
                return@withOperation ContractJson.decodeFromString(
                    SyncOperationResultDto.serializer(),
                    serialized,
                )
            }
            val result = if (operation.baseRevision < 0) {
                rejected(operation.operationId, "INVALID_BASE_REVISION", "Base revision is invalid")
            } else {
                applyOperation(operation, clock.instant())
            }
            storeResultJson(
                ContractJson.encodeToString(SyncOperationResultDto.serializer(), result),
            )
            result
        }
    }

    private suspend fun SyncOperationContext.applyOperation(
        operation: SyncOperationDto,
        now: Instant,
    ): SyncOperationResultDto = when (operation) {
        is SyncOperationDto.UpsertNote -> upsertNote(operation, now)
        is SyncOperationDto.DeleteNote -> deleteNote(operation, now)
        is SyncOperationDto.UpsertTag -> upsertTag(operation, now)
        is SyncOperationDto.DeleteTag -> deleteTag(operation, now)
        is SyncOperationDto.PublishNote -> setPublished(operation, now, publish = true)
        is SyncOperationDto.UnpublishNote -> setPublished(operation, now, publish = false)
    }

    private suspend fun SyncOperationContext.upsertNote(
        operation: SyncOperationDto.UpsertNote,
        now: Instant,
    ): SyncOperationResultDto {
        val noteId = operation.mutation.id.asUuidOrNull()
            ?: return rejected(operation.operationId, "INVALID_NOTE_ID", "Note ID is invalid")
        val note = findNote(noteId)
        if (note == null && operation.baseRevision != 0L) {
            return rejected(operation.operationId, "NOTE_NOT_FOUND", "Note was not found")
        }
        if (note != null && note.revision != operation.baseRevision) {
            return noteConflict(operation.operationId, note)
        }
        if (note?.deletedAt != null) {
            return rejected(operation.operationId, "NOTE_DELETED", "Note is deleted")
        }
        validateNoteMutation(operation.mutation)?.let { return it.withOperationId(operation.operationId) }
        val tagIds = operation.mutation.tagIds.mapNotNull(String::asUuidOrNull).toSet()
        if (tagIds.size != operation.mutation.tagIds.size) {
            return rejected(operation.operationId, "INVALID_TAGS", "Note tags are invalid")
        }
        if (tagIds.size > MAX_TAGS_PER_NOTE) {
            return rejected(operation.operationId, "TOO_MANY_TAGS", "A note can have at most 20 tags")
        }
        if (findActiveTags(tagIds).size != tagIds.size) {
            return rejected(operation.operationId, "INVALID_TAGS", "Note tags are invalid")
        }

        if (note == null) {
            val syncVersion = nextSyncVersion()
            val created = NoteEntity(
                id = noteId,
                ownerId = ownerId,
                title = operation.mutation.title,
                markdown = operation.mutation.markdown,
                contentFingerprint = noteFingerprint(
                    operation.mutation,
                    NoteVisibilityEntity.PRIVATE,
                    tagIds,
                ),
                visibility = NoteVisibilityEntity.PRIVATE,
                revision = 1,
                syncVersion = syncVersion,
                createdAt = now,
                updatedAt = now,
            )
            saveNote(created, isNew = true)
            replaceNoteTags(noteId, tagIds)
            recordActivity(ActivityDelta(privateEdits = 1, created = 1), now)
            return acknowledged(operation.operationId, created)
        }
        note.title = operation.mutation.title
        note.markdown = operation.mutation.markdown
        note.revision += 1
        note.syncVersion = nextSyncVersion()
        note.updatedAt = now
        note.contentFingerprint = noteFingerprint(operation.mutation, note.visibility, tagIds)
        saveNote(note, isNew = false)
        replaceNoteTags(noteId, tagIds)
        recordActivity(note.editDelta(), now)
        return acknowledged(operation.operationId, note)
    }

    private suspend fun SyncOperationContext.deleteNote(
        operation: SyncOperationDto.DeleteNote,
        now: Instant,
    ): SyncOperationResultDto {
        val noteId = operation.noteId.asUuidOrNull()
            ?: return rejected(operation.operationId, "INVALID_NOTE_ID", "Note ID is invalid")
        val note = findNote(noteId)
            ?: return rejected(operation.operationId, "NOTE_NOT_FOUND", "Note was not found")
        if (note.revision != operation.baseRevision) return noteConflict(operation.operationId, note)
        if (note.deletedAt != null) {
            return rejected(operation.operationId, "NOTE_DELETED", "Note is deleted")
        }

        note.deletedAt = now
        note.revision += 1
        note.syncVersion = nextSyncVersion()
        note.updatedAt = now
        saveNote(note, isNew = false)
        replaceNoteTags(noteId, emptySet())
        recordActivity(note.editDelta(), now)
        return acknowledged(operation.operationId, note)
    }

    private suspend fun SyncOperationContext.upsertTag(
        operation: SyncOperationDto.UpsertTag,
        now: Instant,
    ): SyncOperationResultDto {
        val tagId = operation.mutation.id.asUuidOrNull()
            ?: return rejected(operation.operationId, "INVALID_TAG_ID", "Tag ID is invalid")
        val tag = findTag(tagId)
        if (tag == null && operation.baseRevision != 0L) {
            return rejected(operation.operationId, "TAG_NOT_FOUND", "Tag was not found")
        }
        if (tag != null && tag.revision != operation.baseRevision) {
            return tagConflict(operation.operationId, tag)
        }
        if (tag?.deletedAt != null) {
            return rejected(operation.operationId, "TAG_DELETED", "Tag is deleted")
        }
        val canonicalName = operation.mutation.name.trim()
        if (canonicalName.isEmpty() || canonicalName.length > MAX_TAG_NAME_CHARS) {
            return rejected(operation.operationId, "INVALID_TAG_NAME", "Tag name is invalid")
        }
        val normalizedName = canonicalName.lowercase()
        val duplicate = findActiveTagByNormalizedName(normalizedName)
        if (duplicate != null && duplicate.id != tagId) {
            return rejected(operation.operationId, "TAG_NAME_TAKEN", "Tag name is already in use")
        }

        if (tag == null) {
            val created = TagEntity(
                id = tagId,
                ownerId = ownerId,
                name = canonicalName,
                normalizedName = normalizedName,
                revision = 1,
                syncVersion = nextSyncVersion(),
                createdAt = now,
                updatedAt = now,
            )
            saveTag(created, isNew = true)
            return acknowledged(operation.operationId, created)
        }
        tag.name = canonicalName
        tag.normalizedName = normalizedName
        tag.revision += 1
        tag.syncVersion = nextSyncVersion()
        tag.updatedAt = now
        saveTag(tag, isNew = false)
        return acknowledged(operation.operationId, tag)
    }

    private suspend fun SyncOperationContext.deleteTag(
        operation: SyncOperationDto.DeleteTag,
        now: Instant,
    ): SyncOperationResultDto {
        val tagId = operation.tagId.asUuidOrNull()
            ?: return rejected(operation.operationId, "INVALID_TAG_ID", "Tag ID is invalid")
        val tag = findTag(tagId)
            ?: return rejected(operation.operationId, "TAG_NOT_FOUND", "Tag was not found")
        if (tag.revision != operation.baseRevision) return tagConflict(operation.operationId, tag)
        if (tag.deletedAt != null) {
            return rejected(operation.operationId, "TAG_DELETED", "Tag is deleted")
        }

        tag.deletedAt = now
        tag.revision += 1
        tag.syncVersion = nextSyncVersion()
        tag.updatedAt = now
        saveTag(tag, isNew = false)
        val affectedNoteIds = noteIdsForTag(tagId)
        removeTagLinks(tagId)
        affectedNoteIds.forEach { noteId ->
            val note = findNote(noteId) ?: return@forEach
            if (note.deletedAt != null) return@forEach
            val remainingTagIds = noteTagIds(noteId).toSet()
            note.revision += 1
            note.syncVersion = nextSyncVersion()
            note.updatedAt = now
            note.contentFingerprint = noteFingerprint(
                NoteMutationDto(
                    id = note.id.toString(),
                    title = note.title,
                    markdown = note.markdown,
                    tagIds = remainingTagIds.map(UUID::toString),
                ),
                note.visibility,
                remainingTagIds,
            )
            saveNote(note, isNew = false)
            recordActivity(note.editDelta(), now)
        }
        return acknowledged(operation.operationId, tag)
    }

    private suspend fun SyncOperationContext.setPublished(
        operation: SyncOperationDto,
        now: Instant,
        publish: Boolean,
    ): SyncOperationResultDto {
        val noteId = when (operation) {
            is SyncOperationDto.PublishNote -> operation.noteId
            is SyncOperationDto.UnpublishNote -> operation.noteId
            else -> error("Publication operation required")
        }.asUuidOrNull() ?: return rejected(operation.operationId, "INVALID_NOTE_ID", "Note ID is invalid")
        val note = findNote(noteId)
            ?: return rejected(operation.operationId, "NOTE_NOT_FOUND", "Note was not found")
        if (note.revision != operation.baseRevision) return noteConflict(operation.operationId, note)
        if (note.deletedAt != null) {
            return rejected(operation.operationId, "NOTE_DELETED", "Note is deleted")
        }
        if (publish && note.visibility == NoteVisibilityEntity.PUBLIC) {
            return rejected(operation.operationId, "ALREADY_PUBLISHED", "Note is already published")
        }
        if (!publish && note.visibility == NoteVisibilityEntity.PRIVATE) {
            return rejected(operation.operationId, "ALREADY_PRIVATE", "Note is already private")
        }

        note.visibility = if (publish) NoteVisibilityEntity.PUBLIC else NoteVisibilityEntity.PRIVATE
        if (publish && note.publishedAt == null) note.publishedAt = now
        note.revision += 1
        note.syncVersion = nextSyncVersion()
        note.updatedAt = now
        val tagIds = noteTagIds(note.id).toSet()
        note.contentFingerprint = noteFingerprint(
            NoteMutationDto(note.id.toString(), note.title, note.markdown, tagIds.map(UUID::toString)),
            note.visibility,
            tagIds,
        )
        saveNote(note, isNew = false)
        if (publish) recordActivity(ActivityDelta(published = 1), now)
        return acknowledged(operation.operationId, note)
    }

    private suspend fun SyncOperationContext.noteConflict(
        operationId: String,
        note: NoteEntity,
    ): SyncOperationResultDto.NoteConflict = SyncOperationResultDto.NoteConflict(
        operationId = operationId,
        remoteNote = noteDto(NoteSnapshot(note, noteTagIds(note.id))),
        message = "Remote note revision changed",
    )

    private fun tagConflict(
        operationId: String,
        tag: TagEntity,
    ): SyncOperationResultDto.TagConflict = SyncOperationResultDto.TagConflict(
        operationId = operationId,
        remoteTag = tag.toDto(),
        message = "Remote tag revision changed",
    )

    private fun validateNoteMutation(mutation: NoteMutationDto): PendingRejection? = when {
        mutation.title.length > MAX_TITLE_CHARS -> PendingRejection("TITLE_TOO_LONG", "Note title is too long")
        mutation.markdown.encodeToByteArray().size > MAX_MARKDOWN_BYTES ->
            PendingRejection("MARKDOWN_TOO_LARGE", "Note body is too large")
        else -> null
    }

    private data class PendingRejection(val code: String, val message: String) {
        fun withOperationId(operationId: String): SyncOperationResultDto.Rejected =
            rejected(operationId, code, message)
    }

    companion object {
        const val DEFAULT_MAX_PUSH_BATCH = 100
        const val DEFAULT_PULL_PAGE_SIZE = 100
        const val MAX_TAGS_PER_NOTE = 20
        const val MAX_TITLE_CHARS = 160
        const val MAX_MARKDOWN_BYTES = 512 * 1024
        const val MAX_TAG_NAME_CHARS = 32
    }
}

internal fun noteDto(snapshot: NoteSnapshot): NoteDto = snapshot.note.let { note ->
    NoteDto(
        id = note.id.toString(),
        ownerId = note.ownerId.toString(),
        title = note.title,
        markdown = note.markdown,
        contentFingerprint = note.contentFingerprint,
        tagIds = snapshot.tagIds.map(UUID::toString).sorted(),
        visibility = when (note.visibility) {
            NoteVisibilityEntity.PRIVATE -> NoteVisibility.PRIVATE
            NoteVisibilityEntity.PUBLIC -> NoteVisibility.PUBLIC
        },
        revision = note.revision,
        syncVersion = note.syncVersion,
        createdAt = note.createdAt.toString(),
        updatedAt = note.updatedAt.toString(),
        publishedAt = note.publishedAt?.toString(),
        deletedAt = note.deletedAt?.toString(),
    )
}

internal fun TagEntity.toDto(): TagDto = TagDto(
    id = id.toString(),
    ownerId = ownerId.toString(),
    name = name,
    normalizedName = normalizedName,
    revision = revision,
    syncVersion = syncVersion,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
    deletedAt = deletedAt?.toString(),
)

private fun NoteEntity.toTombstone(): SyncTombstoneDto = SyncTombstoneDto(
    id = id.toString(),
    deletedAt = requireNotNull(deletedAt).toString(),
    syncVersion = syncVersion,
)

private fun TagEntity.toTombstone(): SyncTombstoneDto = SyncTombstoneDto(
    id = id.toString(),
    deletedAt = requireNotNull(deletedAt).toString(),
    syncVersion = syncVersion,
)

private fun acknowledged(operationId: String, note: NoteEntity) =
    SyncOperationResultDto.Acknowledged(operationId, note.revision, note.syncVersion)

private fun acknowledged(operationId: String, tag: TagEntity) =
    SyncOperationResultDto.Acknowledged(operationId, tag.revision, tag.syncVersion)

private fun rejected(operationId: String, code: String, message: String) =
    SyncOperationResultDto.Rejected(operationId, code, message)

private fun String.asUuidOrNull(): UUID? = runCatching(UUID::fromString).getOrNull()

private fun NoteEntity.editDelta(): ActivityDelta = when (visibility) {
    NoteVisibilityEntity.PRIVATE -> ActivityDelta(privateEdits = 1)
    NoteVisibilityEntity.PUBLIC -> ActivityDelta(publicEdits = 1)
}

private fun noteFingerprint(
    mutation: NoteMutationDto,
    visibility: NoteVisibilityEntity,
    tagIds: Set<UUID>,
): String {
    val canonical = buildString {
        append(mutation.title.trimEnd())
        append('\u0000')
        append(mutation.markdown.replace("\r\n", "\n"))
        append('\u0000')
        append(visibility.name.lowercase())
        append('\u0000')
        append(tagIds.map(UUID::toString).sorted().joinToString("\u0000"))
    }
    return MessageDigest.getInstance("SHA-256")
        .digest(canonical.encodeToByteArray())
        .joinToString("") { byte -> "%02x".format(byte) }
}
