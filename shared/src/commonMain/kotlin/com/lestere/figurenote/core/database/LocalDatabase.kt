package com.lestere.figurenote.core.database

import com.lestere.figurenote.core.model.ActivityDay
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.sync.OutboxOperation
import com.lestere.figurenote.core.sync.PullPage
import kotlinx.coroutines.flow.StateFlow

interface LocalDatabase {
    val notes: StateFlow<List<Note>>
    val tags: StateFlow<List<Tag>>
    val outbox: StateFlow<List<OutboxOperation>>
    val activity: StateFlow<List<ActivityDay>>

    suspend fun saveNoteAndQueue(note: Note, operation: OutboxOperation)
    suspend fun saveTagAndQueue(tag: Tag, operation: OutboxOperation)
    suspend fun pendingOperations(ownerId: String, limit: Int = 50): List<OutboxOperation>
    suspend fun acknowledge(operationId: String, revision: Long, syncVersion: Long)
    suspend fun resolveNoteConflict(
        operationId: String,
        remote: Note,
        conflictCopy: Note,
        conflictOperation: OutboxOperation.UpsertNote,
    )

    suspend fun resolveTagConflict(operationId: String, remote: Tag)
    suspend fun reject(operationId: String)
    suspend fun applyPull(ownerId: String, page: PullPage)
    suspend fun updateSyncCursor(ownerId: String, cursor: String?)
    suspend fun syncCursor(ownerId: String): String?
    suspend fun clearAccount(ownerId: String)
}
