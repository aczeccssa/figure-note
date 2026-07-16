package com.lestere.figurenote.server.sync

import com.lestere.figurenote.server.activity.ActivityDelta
import com.lestere.figurenote.server.notes.NoteEntity
import com.lestere.figurenote.server.notes.NoteSnapshot
import com.lestere.figurenote.server.notes.TagEntity
import java.time.Instant
import java.util.UUID

interface SyncRepository {
    suspend fun <T> withOperation(
        ownerId: UUID,
        operationId: UUID,
        block: suspend SyncOperationContext.() -> T,
    ): T

    suspend fun pull(ownerId: UUID, afterSyncVersion: Long, limit: Int): SyncChangeBatch
}

interface SyncOperationContext {
    val ownerId: UUID

    suspend fun replayResultJson(): String?
    suspend fun storeResultJson(responseJson: String)
    suspend fun findNote(noteId: UUID): NoteEntity?
    suspend fun findTag(tagId: UUID): TagEntity?
    suspend fun findActiveTagByNormalizedName(normalizedName: String): TagEntity?
    suspend fun findActiveTags(tagIds: Set<UUID>): List<TagEntity>
    suspend fun saveNote(note: NoteEntity, isNew: Boolean)
    suspend fun saveTag(tag: TagEntity, isNew: Boolean)
    suspend fun noteTagIds(noteId: UUID): List<UUID>
    suspend fun noteIdsForTag(tagId: UUID): List<UUID>
    suspend fun replaceNoteTags(noteId: UUID, tagIds: Set<UUID>)
    suspend fun removeTagLinks(tagId: UUID)
    suspend fun nextSyncVersion(): Long
    suspend fun recordActivity(delta: ActivityDelta, at: Instant)
}

data class SyncChangeBatch(
    val notes: List<NoteSnapshot>,
    val tags: List<TagEntity>,
)
