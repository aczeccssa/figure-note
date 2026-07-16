package com.lestere.figurenote.core.database.room

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.core.database.LocalDatabase
import com.lestere.figurenote.core.model.ActivityDay
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.sync.OutboxOperation
import com.lestere.figurenote.core.sync.OutboxCodec
import com.lestere.figurenote.core.sync.PullPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

class RoomLocalDatabase(
    private val database: FigureRoomDatabase,
) : LocalDatabase, AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val writeMutex = Mutex()

    override val notes: StateFlow<List<Note>> = database.notes().observeAll()
        .map { rows -> rows.map(RoomNoteEntity::toDomain) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val tags: StateFlow<List<Tag>> = database.tags().observeAll()
        .map { rows -> rows.map(RoomTagEntity::toDomain) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val outbox: StateFlow<List<OutboxOperation>> = database.outbox().observeAll()
        .map { rows -> rows.mapNotNull(RoomOutboxEntity::toDomainOrNull) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val activity: StateFlow<List<ActivityDay>> = MutableStateFlow(emptyList())

    override suspend fun saveNoteAndQueue(note: Note, operation: OutboxOperation) =
        writeMutex.withLock {
            require(note.ownerId == operation.ownerId && note.id == operation.entityId)
            database.saveNoteAndQueue(
                note = note.toRoom(),
                supersededOperationIds = supersededOperationIds(operation),
                operation = operation.toRoom(),
            )
        }

    override suspend fun saveTagAndQueue(tag: Tag, operation: OutboxOperation) =
        writeMutex.withLock {
            require(tag.ownerId == operation.ownerId && tag.id == operation.entityId)
            database.saveTagAndQueue(
                tag = tag.toRoom(),
                supersededOperationIds = supersededOperationIds(operation),
                operation = operation.toRoom(),
            )
        }

    override suspend fun pendingOperations(ownerId: String, limit: Int): List<OutboxOperation> =
        database.outbox().pending(ownerId, limit).mapNotNull(RoomOutboxEntity::toDomainOrNull)

    override suspend fun acknowledge(operationId: String, revision: Long, syncVersion: Long) {
        writeMutex.withLock {
            val operation = database.outbox().operation(operationId)?.toDomainOrNull()
                ?: return@withLock
            when (operation) {
                is OutboxOperation.UpsertNote,
                is OutboxOperation.DeleteNote,
                is OutboxOperation.PublishNote,
                is OutboxOperation.UnpublishNote,
                -> database.acknowledgeNote(
                    operationId,
                    operation.ownerId,
                    operation.entityId,
                    revision,
                    syncVersion,
                )
                is OutboxOperation.UpsertTag,
                is OutboxOperation.DeleteTag,
                -> database.acknowledgeTag(
                    operationId,
                    operation.ownerId,
                    operation.entityId,
                    revision,
                    syncVersion,
                )
            }
        }
    }

    override suspend fun resolveNoteConflict(
        operationId: String,
        remote: Note,
        conflictCopy: Note,
        conflictOperation: OutboxOperation.UpsertNote,
    ) {
        writeMutex.withLock {
            require(
                conflictCopy.ownerId == conflictOperation.ownerId &&
                    conflictCopy.id == conflictOperation.entityId,
            )
            database.resolveNoteConflict(
                operationId,
                remote.toRoom(),
                conflictCopy.toRoom(),
                conflictOperation.toRoom(),
            )
        }
    }

    override suspend fun resolveTagConflict(operationId: String, remote: Tag) {
        writeMutex.withLock { database.resolveTagConflict(operationId, remote.toRoom()) }
    }

    override suspend fun reject(operationId: String) {
        writeMutex.withLock { database.outbox().acknowledge(operationId) }
    }

    override suspend fun applyPull(ownerId: String, page: PullPage) {
        writeMutex.withLock {
            database.applyPull(
                ownerId = ownerId,
                pulledNotes = page.notes.filter { it.ownerId == ownerId }.map(Note::toRoom),
                pulledTags = page.tags.filter { it.ownerId == ownerId }.map(Tag::toRoom),
                noteTombstones = page.noteTombstones.toList(),
                tagTombstones = page.tagTombstones.toList(),
            )
        }
    }

    override suspend fun updateSyncCursor(ownerId: String, cursor: String?) {
        writeMutex.withLock {
            database.cursors().upsert(RoomSyncCursorEntity(ownerId, cursor))
        }
    }

    override suspend fun syncCursor(ownerId: String): String? = database.cursors().cursor(ownerId)

    override suspend fun clearAccount(ownerId: String) {
        writeMutex.withLock { database.clearAccount(ownerId) }
    }

    override fun close() {
        scope.cancel()
        database.close()
    }

    private suspend fun supersededOperationIds(incoming: OutboxOperation): List<String> {
        val current = database.outbox().forEntity(incoming.ownerId, incoming.entityId)
            .mapNotNull(RoomOutboxEntity::toDomainOrNull)
        return when (incoming) {
            is OutboxOperation.UpsertNote -> current.filterIsInstance<OutboxOperation.UpsertNote>()
            is OutboxOperation.DeleteNote -> current
            is OutboxOperation.PublishNote,
            is OutboxOperation.UnpublishNote,
            -> current.filter {
                it is OutboxOperation.PublishNote || it is OutboxOperation.UnpublishNote
            }
            is OutboxOperation.UpsertTag -> current.filterIsInstance<OutboxOperation.UpsertTag>()
            is OutboxOperation.DeleteTag -> current
        }.map(OutboxOperation::operationId)
    }
}

private fun Note.toRoom() = RoomNoteEntity(
    id = id,
    ownerId = ownerId,
    title = title,
    markdown = markdown,
    tagIdsJson = ContractJson.encodeToString(
        ListSerializer(String.serializer()),
        tagIds.sorted(),
    ),
    visibility = visibility.name,
    revision = revision,
    syncVersion = syncVersion,
    createdAt = createdAt,
    updatedAt = updatedAt,
    publishedAt = publishedAt,
    deletedAt = deletedAt,
)

private fun RoomNoteEntity.toDomain() = Note(
    id = id,
    ownerId = ownerId,
    title = title,
    markdown = markdown,
    tagIds = runCatching {
        ContractJson.decodeFromString(ListSerializer(String.serializer()), tagIdsJson).toSet()
    }.getOrDefault(emptySet()),
    visibility = runCatching { NoteVisibility.valueOf(visibility) }
        .getOrDefault(NoteVisibility.Private),
    revision = revision,
    syncVersion = syncVersion,
    createdAt = createdAt,
    updatedAt = updatedAt,
    publishedAt = publishedAt,
    deletedAt = deletedAt,
)

private fun Tag.toRoom() = RoomTagEntity(
    id = id,
    ownerId = ownerId,
    name = name,
    revision = revision,
    syncVersion = syncVersion,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun RoomTagEntity.toDomain() = Tag(
    id = id,
    ownerId = ownerId,
    name = name,
    revision = revision,
    syncVersion = syncVersion,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
)

private fun OutboxOperation.toRoom() = RoomOutboxEntity(
    operationId = operationId,
    ownerId = ownerId,
    entityId = entityId,
    operationJson = OutboxCodec.encode(this),
    createdAt = createdAt,
)

private fun RoomOutboxEntity.toDomainOrNull(): OutboxOperation? = runCatching {
    OutboxCodec.decode(operationJson)
}.getOrNull()
