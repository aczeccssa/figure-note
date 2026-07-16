package com.lestere.figurenote.core.database

import com.lestere.figurenote.core.model.ActivityDay
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.sync.OutboxOperation
import com.lestere.figurenote.core.sync.PullPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class InMemoryLocalDatabase : LocalDatabase {
    private val mutex = Mutex()
    private val mutableNotes = MutableStateFlow<List<Note>>(emptyList())
    private val mutableTags = MutableStateFlow<List<Tag>>(emptyList())
    private val mutableOutbox = MutableStateFlow<List<OutboxOperation>>(emptyList())
    private val mutableActivity = MutableStateFlow<List<ActivityDay>>(emptyList())
    private val cursors = mutableMapOf<String, String?>()

    override val notes: StateFlow<List<Note>> = mutableNotes.asStateFlow()
    override val tags: StateFlow<List<Tag>> = mutableTags.asStateFlow()
    override val outbox: StateFlow<List<OutboxOperation>> = mutableOutbox.asStateFlow()
    override val activity: StateFlow<List<ActivityDay>> = mutableActivity.asStateFlow()

    override suspend fun saveNoteAndQueue(note: Note, operation: OutboxOperation) = mutex.withLock {
        require(note.ownerId == operation.ownerId && note.id == operation.entityId)
        mutableNotes.value = mutableNotes.value.upsert(note, Note::id)
        mutableOutbox.value = coalesce(mutableOutbox.value, operation)
    }

    override suspend fun saveTagAndQueue(tag: Tag, operation: OutboxOperation) = mutex.withLock {
        require(tag.ownerId == operation.ownerId && tag.id == operation.entityId)
        mutableTags.value = mutableTags.value.upsert(tag, Tag::id)
        mutableOutbox.value = coalesce(mutableOutbox.value, operation)
    }

    override suspend fun pendingOperations(ownerId: String, limit: Int): List<OutboxOperation> =
        mutex.withLock {
            mutableOutbox.value.filter { it.ownerId == ownerId }.take(limit)
        }

    override suspend fun acknowledge(
        operationId: String,
        revision: Long,
        syncVersion: Long,
    ) = mutex.withLock {
        val operation = mutableOutbox.value.firstOrNull { it.operationId == operationId }
        mutableOutbox.value = mutableOutbox.value.filterNot { it.operationId == operationId }
        when (operation) {
            is OutboxOperation.UpsertNote,
            is OutboxOperation.DeleteNote,
            is OutboxOperation.PublishNote,
            is OutboxOperation.UnpublishNote,
            -> mutableNotes.value = mutableNotes.value.map { note ->
                if (note.id == operation.entityId && note.ownerId == operation.ownerId) {
                    note.copy(revision = revision, syncVersion = syncVersion)
                } else {
                    note
                }
            }

            is OutboxOperation.UpsertTag,
            is OutboxOperation.DeleteTag,
            -> mutableTags.value = mutableTags.value.map { tag ->
                if (tag.id == operation.entityId && tag.ownerId == operation.ownerId) {
                    tag.copy(revision = revision, syncVersion = syncVersion)
                } else {
                    tag
                }
            }

            null -> Unit
        }
    }

    override suspend fun resolveNoteConflict(
        operationId: String,
        remote: Note,
        conflictCopy: Note,
        conflictOperation: OutboxOperation.UpsertNote,
    ) = mutex.withLock {
        require(
            conflictCopy.ownerId == conflictOperation.ownerId &&
                conflictCopy.id == conflictOperation.entityId,
        )
        mutableNotes.value = mutableNotes.value
            .upsert(remote, Note::id)
            .upsert(conflictCopy, Note::id)
        mutableOutbox.value = coalesce(
            mutableOutbox.value.filterNot { it.operationId == operationId },
            conflictOperation,
        )
    }

    override suspend fun resolveTagConflict(operationId: String, remote: Tag) = mutex.withLock {
        mutableTags.value = mutableTags.value.upsert(remote, Tag::id)
        mutableOutbox.value = mutableOutbox.value.filterNot { it.operationId == operationId }
    }

    override suspend fun reject(operationId: String) = mutex.withLock {
        mutableOutbox.value = mutableOutbox.value.filterNot { it.operationId == operationId }
    }

    override suspend fun applyPull(ownerId: String, page: PullPage) = mutex.withLock {
        page.notes.filter { it.ownerId == ownerId }.forEach { note ->
            mutableNotes.value = mutableNotes.value.upsert(note, Note::id)
        }
        page.tags.filter { it.ownerId == ownerId }.forEach { tag ->
            mutableTags.value = mutableTags.value.upsert(tag, Tag::id)
        }
        if (page.noteTombstones.isNotEmpty()) {
            mutableNotes.value = mutableNotes.value.filterNot { note ->
                note.ownerId == ownerId && note.id in page.noteTombstones
            }
        }
        if (page.tagTombstones.isNotEmpty()) {
            mutableTags.value = mutableTags.value.filterNot { tag ->
                tag.ownerId == ownerId && tag.id in page.tagTombstones
            }
        }
    }

    override suspend fun updateSyncCursor(ownerId: String, cursor: String?) = mutex.withLock {
        cursors[ownerId] = cursor
    }

    override suspend fun syncCursor(ownerId: String): String? = mutex.withLock { cursors[ownerId] }

    override suspend fun clearAccount(ownerId: String) = mutex.withLock {
        mutableNotes.value = mutableNotes.value.filterNot { it.ownerId == ownerId }
        mutableTags.value = mutableTags.value.filterNot { it.ownerId == ownerId }
        mutableOutbox.value = mutableOutbox.value.filterNot { it.ownerId == ownerId }
        cursors.remove(ownerId)
        Unit
    }

    private fun coalesce(
        current: List<OutboxOperation>,
        incoming: OutboxOperation,
    ): List<OutboxOperation> {
        val sameEntity: (OutboxOperation) -> Boolean = {
            it.ownerId == incoming.ownerId && it.entityId == incoming.entityId
        }
        val retained = when (incoming) {
            is OutboxOperation.UpsertNote -> current.filterNot {
                sameEntity(it) && it is OutboxOperation.UpsertNote
            }
            is OutboxOperation.DeleteNote -> current.filterNot(sameEntity)
            is OutboxOperation.PublishNote,
            is OutboxOperation.UnpublishNote,
            -> current.filterNot {
                sameEntity(it) &&
                    (it is OutboxOperation.PublishNote || it is OutboxOperation.UnpublishNote)
            }
            is OutboxOperation.UpsertTag -> current.filterNot {
                sameEntity(it) && it is OutboxOperation.UpsertTag
            }
            is OutboxOperation.DeleteTag -> current.filterNot(sameEntity)
        }
        return retained + incoming
    }

    private fun <T> List<T>.upsert(value: T, id: (T) -> String): List<T> =
        filterNot { id(it) == id(value) } + value
}
