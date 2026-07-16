package com.lestere.figurenote.core.sync

import com.lestere.figurenote.core.database.LocalDatabase
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.platform.OkioContentDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

enum class SyncReason { Startup, Foreground, NetworkRecovered, LocalWrite, Manual }

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data class Syncing(val reason: SyncReason) : SyncStatus
    data class Error(val message: String) : SyncStatus
}

sealed interface SyncResult {
    data class Success(val pushed: Int, val pulled: Int) : SyncResult
    data class Failure(val message: String) : SyncResult
}

sealed interface PushResult {
    val operationId: String

    data class Acknowledged(
        override val operationId: String,
        val revision: Long,
        val syncVersion: Long,
    ) : PushResult

    data class NoteConflict(
        override val operationId: String,
        val remote: Note,
    ) : PushResult

    data class TagConflict(
        override val operationId: String,
        val remote: Tag,
    ) : PushResult

    data class Rejected(
        override val operationId: String,
        val code: String,
    ) : PushResult
}

data class PullPage(
    val notes: List<Note> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val noteTombstones: Set<String> = emptySet(),
    val tagTombstones: Set<String> = emptySet(),
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
)

interface SyncTransport {
    suspend fun push(operations: List<OutboxOperation>): List<PushResult>
    suspend fun pull(cursor: String?): PullPage
}

class SyncEngine(
    private val database: LocalDatabase,
    private val transport: SyncTransport,
    private val ownerId: String? = null,
    private val idGenerator: () -> String = ::randomId,
    private val now: () -> Long = { 0L },
) {
    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = mutableStatus.asStateFlow()

    suspend fun sync(reason: SyncReason): SyncResult = mutex.withLock {
        mutableStatus.value = SyncStatus.Syncing(reason)
        val accountId = ownerId
            ?: database.outbox.value.firstOrNull()?.ownerId
            ?: database.notes.value.firstOrNull()?.ownerId
            ?: return@withLock SyncResult.Success(0, 0).also {
                mutableStatus.value = SyncStatus.Idle
            }
        try {
            val operations = database.pendingOperations(accountId)
            val operationsById = operations.associateBy(OutboxOperation::operationId)
            val acknowledgedRevisions = mutableMapOf<EntityKey, Long>()
            val results = mutableListOf<PushResult>()
            operations.forEach { operation ->
                val result = transport.push(
                    listOf(operation.withCurrentRevision(acknowledgedRevisions)),
                )
                    .singleOrNull()
                    ?: error("Sync transport must return one result per operation")
                results += result
                when (result) {
                    is PushResult.Acknowledged -> {
                        database.acknowledge(
                            result.operationId,
                            result.revision,
                            result.syncVersion,
                        )
                        acknowledgedRevisions[operation.entityKey()] = result.revision
                    }
                    is PushResult.NoteConflict -> {
                        val local = (operationsById[result.operationId] as? OutboxOperation.UpsertNote)
                            ?.note
                            ?: database.notes.value.firstOrNull { it.id == result.remote.id }
                        if (local == null) {
                            database.reject(result.operationId)
                        } else {
                            val conflictCopy = Note.conflictCopyOf(local, idGenerator(), now())
                            database.resolveNoteConflict(
                                result.operationId,
                                result.remote,
                                conflictCopy,
                                OutboxOperation.UpsertNote(
                                    operationId = idGenerator(),
                                    note = conflictCopy,
                                    baseRevision = 0,
                                    fingerprint = OkioContentDigest.noteFingerprint(
                                        title = conflictCopy.title,
                                        markdown = conflictCopy.markdown,
                                        visibility = conflictCopy.visibility,
                                        tagIds = conflictCopy.tagIds,
                                    ),
                                    createdAt = conflictCopy.updatedAt,
                                ),
                            )
                        }
                    }
                    is PushResult.TagConflict -> database.resolveTagConflict(
                        result.operationId,
                        result.remote,
                    )
                    is PushResult.Rejected -> database.reject(result.operationId)
                }
            }

            var cursor = database.syncCursor(accountId)
            var pulled = 0
            do {
                val page = transport.pull(cursor)
                database.applyPull(accountId, page)
                pulled += page.notes.size + page.tags.size +
                    page.noteTombstones.size + page.tagTombstones.size
                cursor = page.nextCursor
                database.updateSyncCursor(accountId, cursor)
            } while (page.hasMore)

            mutableStatus.value = SyncStatus.Idle
            SyncResult.Success(results.size, pulled)
        } catch (failure: Throwable) {
            val message = failure::class.simpleName ?: "Sync failed"
            mutableStatus.value = SyncStatus.Error(message)
            SyncResult.Failure(message)
        }
    }

    private fun OutboxOperation.withCurrentRevision(
        acknowledgedRevisions: Map<EntityKey, Long>,
    ): OutboxOperation {
        val acknowledgedRevision = acknowledgedRevisions[entityKey()]
        val noteRevision = database.notes.value
            .firstOrNull { it.ownerId == this.ownerId && it.id == entityId }
            ?.revision
        val tagRevision = database.tags.value
            .firstOrNull { it.ownerId == this.ownerId && it.id == entityId }
            ?.revision
        return when (this) {
            is OutboxOperation.UpsertNote -> copy(
                baseRevision = acknowledgedRevision ?: noteRevision ?: baseRevision,
            )
            is OutboxOperation.DeleteNote -> copy(
                baseRevision = acknowledgedRevision ?: noteRevision ?: baseRevision,
            )
            is OutboxOperation.PublishNote -> copy(
                baseRevision = acknowledgedRevision ?: noteRevision ?: baseRevision,
            )
            is OutboxOperation.UnpublishNote -> copy(
                baseRevision = acknowledgedRevision ?: noteRevision ?: baseRevision,
            )
            is OutboxOperation.UpsertTag -> copy(
                baseRevision = acknowledgedRevision ?: tagRevision ?: baseRevision,
            )
            is OutboxOperation.DeleteTag -> copy(
                baseRevision = acknowledgedRevision ?: tagRevision ?: baseRevision,
            )
        }
    }

    private fun OutboxOperation.entityKey(): EntityKey = EntityKey(
        ownerId = ownerId,
        entityId = entityId,
        kind = when (this) {
            is OutboxOperation.UpsertNote,
            is OutboxOperation.DeleteNote,
            is OutboxOperation.PublishNote,
            is OutboxOperation.UnpublishNote,
            -> EntityKind.Note
            is OutboxOperation.UpsertTag,
            is OutboxOperation.DeleteTag,
            -> EntityKind.Tag
        },
    )

    private data class EntityKey(
        val ownerId: String,
        val entityId: String,
        val kind: EntityKind,
    )

    private enum class EntityKind { Note, Tag }

    private companion object {
        fun randomId(): String = buildString(32) {
            repeat(32) { append(HEX[Random.nextInt(HEX.length)]) }
        }

        const val HEX = "0123456789abcdef"
    }
}
