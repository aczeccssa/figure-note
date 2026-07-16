package com.lestere.figurenote.core.database.room

import androidx.room3.ConstructedBy
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "local_notes")
data class RoomNoteEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val title: String,
    val markdown: String,
    val tagIdsJson: String,
    val visibility: String,
    val revision: Long,
    val syncVersion: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val publishedAt: Long?,
    val deletedAt: Long?,
)

@Entity(tableName = "local_tags")
data class RoomTagEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val name: String,
    val revision: Long,
    val syncVersion: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "local_outbox")
data class RoomOutboxEntity(
    @PrimaryKey val operationId: String,
    val ownerId: String,
    val entityId: String,
    val operationJson: String,
    val createdAt: Long,
)

@Entity(tableName = "local_sync_cursors")
data class RoomSyncCursorEntity(
    @PrimaryKey val ownerId: String,
    val cursor: String?,
)

@Dao
interface RoomNoteDao {
    @Query("SELECT * FROM local_notes ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<RoomNoteEntity>>

    @Query("SELECT * FROM local_notes WHERE ownerId = :ownerId ORDER BY updatedAt DESC")
    fun observe(ownerId: String): Flow<List<RoomNoteEntity>>

    @Upsert
    suspend fun upsert(note: RoomNoteEntity)

    @Upsert
    suspend fun upsert(notes: List<RoomNoteEntity>)

    @Query("UPDATE local_notes SET revision = :revision, syncVersion = :syncVersion WHERE ownerId = :ownerId AND id = :noteId")
    suspend fun acknowledge(ownerId: String, noteId: String, revision: Long, syncVersion: Long)

    @Query("DELETE FROM local_notes WHERE ownerId = :ownerId AND id IN (:noteIds)")
    suspend fun delete(ownerId: String, noteIds: List<String>)

    @Query("DELETE FROM local_notes WHERE ownerId = :ownerId")
    suspend fun clear(ownerId: String)
}

@Dao
interface RoomTagDao {
    @Query("SELECT * FROM local_tags ORDER BY name")
    fun observeAll(): Flow<List<RoomTagEntity>>

    @Query("SELECT * FROM local_tags WHERE ownerId = :ownerId ORDER BY name")
    fun observe(ownerId: String): Flow<List<RoomTagEntity>>

    @Upsert
    suspend fun upsert(tags: List<RoomTagEntity>)

    @Upsert
    suspend fun upsert(tag: RoomTagEntity)

    @Query("UPDATE local_tags SET revision = :revision, syncVersion = :syncVersion WHERE ownerId = :ownerId AND id = :tagId")
    suspend fun acknowledge(ownerId: String, tagId: String, revision: Long, syncVersion: Long)

    @Query("DELETE FROM local_tags WHERE ownerId = :ownerId AND id IN (:tagIds)")
    suspend fun delete(ownerId: String, tagIds: List<String>)

    @Query("DELETE FROM local_tags WHERE ownerId = :ownerId")
    suspend fun clear(ownerId: String)
}

@Dao
interface RoomOutboxDao {
    @Query("SELECT * FROM local_outbox ORDER BY createdAt")
    fun observeAll(): Flow<List<RoomOutboxEntity>>

    @Query("SELECT * FROM local_outbox WHERE ownerId = :ownerId ORDER BY createdAt LIMIT :limit")
    suspend fun pending(ownerId: String, limit: Int): List<RoomOutboxEntity>

    @Upsert
    suspend fun upsert(operation: RoomOutboxEntity)

    @Query("SELECT * FROM local_outbox WHERE operationId = :operationId")
    suspend fun operation(operationId: String): RoomOutboxEntity?

    @Query("SELECT * FROM local_outbox WHERE ownerId = :ownerId AND entityId = :entityId ORDER BY createdAt")
    suspend fun forEntity(ownerId: String, entityId: String): List<RoomOutboxEntity>

    @Query("DELETE FROM local_outbox WHERE operationId IN (:operationIds)")
    suspend fun delete(operationIds: List<String>)

    @Query("DELETE FROM local_outbox WHERE operationId = :operationId")
    suspend fun acknowledge(operationId: String)

    @Query("DELETE FROM local_outbox WHERE ownerId = :ownerId")
    suspend fun clear(ownerId: String)
}

@Dao
interface RoomCursorDao {
    @Query("SELECT cursor FROM local_sync_cursors WHERE ownerId = :ownerId")
    suspend fun cursor(ownerId: String): String?

    @Upsert
    suspend fun upsert(cursor: RoomSyncCursorEntity)

    @Query("DELETE FROM local_sync_cursors WHERE ownerId = :ownerId")
    suspend fun clear(ownerId: String)
}

@Database(
    entities = [
        RoomNoteEntity::class,
        RoomTagEntity::class,
        RoomOutboxEntity::class,
        RoomSyncCursorEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@ConstructedBy(FigureRoomDatabaseConstructor::class)
abstract class FigureRoomDatabase : RoomDatabase() {
    abstract fun notes(): RoomNoteDao
    abstract fun tags(): RoomTagDao
    abstract fun outbox(): RoomOutboxDao
    abstract fun cursors(): RoomCursorDao

    @Transaction
    open suspend fun saveNoteAndQueue(
        note: RoomNoteEntity,
        supersededOperationIds: List<String>,
        operation: RoomOutboxEntity,
    ) {
        notes().upsert(note)
        if (supersededOperationIds.isNotEmpty()) outbox().delete(supersededOperationIds)
        outbox().upsert(operation)
    }

    @Transaction
    open suspend fun saveTagAndQueue(
        tag: RoomTagEntity,
        supersededOperationIds: List<String>,
        operation: RoomOutboxEntity,
    ) {
        tags().upsert(tag)
        if (supersededOperationIds.isNotEmpty()) outbox().delete(supersededOperationIds)
        outbox().upsert(operation)
    }

    @Transaction
    open suspend fun acknowledgeNote(
        operationId: String,
        ownerId: String,
        noteId: String,
        revision: Long,
        syncVersion: Long,
    ) {
        notes().acknowledge(ownerId, noteId, revision, syncVersion)
        outbox().acknowledge(operationId)
    }

    @Transaction
    open suspend fun acknowledgeTag(
        operationId: String,
        ownerId: String,
        tagId: String,
        revision: Long,
        syncVersion: Long,
    ) {
        tags().acknowledge(ownerId, tagId, revision, syncVersion)
        outbox().acknowledge(operationId)
    }

    @Transaction
    open suspend fun resolveNoteConflict(
        operationId: String,
        remote: RoomNoteEntity,
        conflictCopy: RoomNoteEntity,
        conflictOperation: RoomOutboxEntity,
    ) {
        notes().upsert(listOf(remote, conflictCopy))
        outbox().acknowledge(operationId)
        outbox().upsert(conflictOperation)
    }

    @Transaction
    open suspend fun resolveTagConflict(operationId: String, remote: RoomTagEntity) {
        tags().upsert(remote)
        outbox().acknowledge(operationId)
    }

    @Transaction
    open suspend fun applyPull(
        ownerId: String,
        pulledNotes: List<RoomNoteEntity>,
        pulledTags: List<RoomTagEntity>,
        noteTombstones: List<String>,
        tagTombstones: List<String>,
    ) {
        if (pulledNotes.isNotEmpty()) notes().upsert(pulledNotes)
        if (pulledTags.isNotEmpty()) tags().upsert(pulledTags)
        if (noteTombstones.isNotEmpty()) notes().delete(ownerId, noteTombstones)
        if (tagTombstones.isNotEmpty()) tags().delete(ownerId, tagTombstones)
    }

    @Transaction
    open suspend fun clearAccount(ownerId: String) {
        notes().clear(ownerId)
        tags().clear(ownerId)
        outbox().clear(ownerId)
        cursors().clear(ownerId)
    }
}

@Suppress("KotlinNoActualForExpect")
expect object FigureRoomDatabaseConstructor : RoomDatabaseConstructor<FigureRoomDatabase> {
    override fun initialize(): FigureRoomDatabase
}

expect fun buildFigureRoomDatabase(platformContext: Any? = null): FigureRoomDatabase?
