@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.lestere.figurenote.core.database

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.core.model.ActivityDay
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.sync.OutboxOperation
import com.lestere.figurenote.core.sync.OutboxCodec
import com.lestere.figurenote.core.sync.PullPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** Browser-native persistent implementation of the common [LocalDatabase] PI. */
class WasmLocalDatabase : LocalDatabase {
    private val mutex = Mutex()
    private val initial = readSnapshot()
    private val mutableNotes = MutableStateFlow(initial.notes)
    private val mutableTags = MutableStateFlow(initial.tags)
    private val mutableOutbox = MutableStateFlow(
        initial.outbox.mapNotNull { encoded -> runCatching { OutboxCodec.decode(encoded) }.getOrNull() },
    )
    private val mutableActivity = MutableStateFlow(initial.activity)
    private val cursors = initial.cursors.toMutableMap()

    override val notes: StateFlow<List<Note>> = mutableNotes.asStateFlow()
    override val tags: StateFlow<List<Tag>> = mutableTags.asStateFlow()
    override val outbox: StateFlow<List<OutboxOperation>> = mutableOutbox.asStateFlow()
    override val activity: StateFlow<List<ActivityDay>> = mutableActivity.asStateFlow()

    override suspend fun saveNoteAndQueue(note: Note, operation: OutboxOperation) = mutex.withLock {
        require(note.ownerId == operation.ownerId && note.id == operation.entityId)
        mutableNotes.value = mutableNotes.value.upsert(note, Note::id)
        mutableOutbox.value = coalesce(mutableOutbox.value, operation)
        persist()
    }

    override suspend fun saveTagAndQueue(tag: Tag, operation: OutboxOperation) = mutex.withLock {
        require(tag.ownerId == operation.ownerId && tag.id == operation.entityId)
        mutableTags.value = mutableTags.value.upsert(tag, Tag::id)
        mutableOutbox.value = coalesce(mutableOutbox.value, operation)
        persist()
    }

    override suspend fun pendingOperations(ownerId: String, limit: Int): List<OutboxOperation> =
        mutex.withLock { mutableOutbox.value.filter { it.ownerId == ownerId }.take(limit) }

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
        persist()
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
        persist()
    }

    override suspend fun resolveTagConflict(operationId: String, remote: Tag) = mutex.withLock {
        mutableTags.value = mutableTags.value.upsert(remote, Tag::id)
        mutableOutbox.value = mutableOutbox.value.filterNot { it.operationId == operationId }
        persist()
    }

    override suspend fun reject(operationId: String) = mutex.withLock {
        mutableOutbox.value = mutableOutbox.value.filterNot { it.operationId == operationId }
        persist()
    }

    override suspend fun applyPull(ownerId: String, page: PullPage) = mutex.withLock {
        page.notes.filter { it.ownerId == ownerId }.forEach { note ->
            mutableNotes.value = mutableNotes.value.upsert(note, Note::id)
        }
        page.tags.filter { it.ownerId == ownerId }.forEach { tag ->
            mutableTags.value = mutableTags.value.upsert(tag, Tag::id)
        }
        mutableNotes.value = mutableNotes.value.filterNot { note ->
            note.ownerId == ownerId && note.id in page.noteTombstones
        }
        mutableTags.value = mutableTags.value.filterNot { tag ->
            tag.ownerId == ownerId && tag.id in page.tagTombstones
        }
        persist()
    }

    override suspend fun updateSyncCursor(ownerId: String, cursor: String?) = mutex.withLock {
        cursors[ownerId] = cursor
        persist()
    }

    override suspend fun syncCursor(ownerId: String): String? = mutex.withLock { cursors[ownerId] }

    override suspend fun clearAccount(ownerId: String) = mutex.withLock {
        mutableNotes.value = mutableNotes.value.filterNot { it.ownerId == ownerId }
        mutableTags.value = mutableTags.value.filterNot { it.ownerId == ownerId }
        mutableOutbox.value = mutableOutbox.value.filterNot { it.ownerId == ownerId }
        cursors.remove(ownerId)
        persist()
    }

    private fun persist() {
        val snapshot = WasmSnapshot(
            notes = mutableNotes.value,
            tags = mutableTags.value,
            outbox = mutableOutbox.value.map(OutboxCodec::encode),
            activity = mutableActivity.value,
            cursors = cursors.toMap(),
        )
        localStorageWrite(STORAGE_KEY, ContractJson.encodeToString(snapshot))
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

    private companion object {
        const val STORAGE_KEY = "figure-note.local-database.v1"

        fun readSnapshot(): WasmSnapshot = localStorageRead(STORAGE_KEY)
            ?.let { encoded ->
                runCatching { ContractJson.decodeFromString<WasmSnapshot>(encoded) }.getOrNull()
            }
            ?: WasmSnapshot()
    }
}

@Serializable
private data class WasmSnapshot(
    val notes: List<Note> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val outbox: List<String> = emptyList(),
    val activity: List<ActivityDay> = emptyList(),
    val cursors: Map<String, String?> = emptyMap(),
)

@JsFun("(key) => { try { return globalThis.localStorage?.getItem(key) ?? null; } catch (_) { return null; } }")
private external fun localStorageRead(key: String): String?

@JsFun("(key, value) => { try { globalThis.localStorage?.setItem(key, value); return true; } catch (_) { return false; } }")
private external fun localStorageWrite(key: String, value: String): Boolean
