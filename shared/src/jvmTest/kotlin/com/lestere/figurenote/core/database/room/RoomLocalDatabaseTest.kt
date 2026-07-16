package com.lestere.figurenote.core.database.room

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.lestere.figurenote.core.database.LocalDatabase
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.sync.OutboxOperation
import com.lestere.figurenote.core.sync.PullPage
import com.lestere.figurenote.core.sync.PushResult
import com.lestere.figurenote.core.sync.SyncEngine
import com.lestere.figurenote.core.sync.SyncReason
import com.lestere.figurenote.core.sync.SyncTransport
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RoomLocalDatabaseTest {
    @Test
    fun nativeRoomAdapterPersistsNotesAndOutboxAcrossReopen() = runBlocking {
        val directory = Files.createTempDirectory("figure-note-room-test")
        val path = directory.resolve("notes.db").toString()
        try {
            val first = RoomLocalDatabase(open(path))
            val note = Note(
                id = "11111111-1111-4111-8111-111111111111",
                ownerId = "22222222-2222-4222-8222-222222222222",
                title = "Persistent note",
                markdown = "# Saved offline",
                createdAt = 1,
                updatedAt = 2,
            )
            first.saveNoteAndQueue(
                note,
                OutboxOperation.UpsertNote("operation-1", note, 0, "fingerprint", 2),
            )
            withTimeout(5_000) { first.notes.first { it.singleOrNull()?.id == note.id } }
            first.close()

            val reopened = RoomLocalDatabase(open(path))
            val restoredNotes = withTimeout(5_000) { reopened.notes.first { it.isNotEmpty() } }
            val restoredOutbox = withTimeout(5_000) { reopened.outbox.first { it.isNotEmpty() } }

            assertEquals(note, restoredNotes.single())
            assertEquals("operation-1", restoredOutbox.single().operationId)
            reopened.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun consecutiveSaveAndPublishUseTheRevisionAcknowledgedInTheSameSyncRun() = runBlocking {
        val directory = Files.createTempDirectory("figure-note-room-sync-test")
        val path = directory.resolve("notes.db").toString()
        try {
            val database = RoomLocalDatabase(open(path))
            val private = note()
            database.saveNoteAndQueue(
                private,
                OutboxOperation.UpsertNote("operation-upsert", private, 0, "fingerprint", 10),
            )
            val public = private.copy(
                visibility = NoteVisibility.Public,
                publishedAt = 20,
                updatedAt = 20,
            )
            database.saveNoteAndQueue(
                public,
                OutboxOperation.PublishNote("operation-publish", public.ownerId, public.id, 0, 20),
            )
            val suppliedRevisions = mutableListOf<Long>()
            val transport = object : SyncTransport {
                override suspend fun push(operations: List<OutboxOperation>): List<PushResult> {
                    val operation = operations.single()
                    suppliedRevisions += operation.baseRevision
                    val revision = suppliedRevisions.size.toLong()
                    return listOf(PushResult.Acknowledged(operation.operationId, revision, revision))
                }

                override suspend fun pull(cursor: String?) = PullPage()
            }
            val delayedRoomObservations = object : LocalDatabase by database {
                override val notes = MutableStateFlow<List<Note>>(emptyList())
                override val tags = MutableStateFlow<List<Tag>>(emptyList())
            }

            SyncEngine(delayedRoomObservations, transport, ownerId = private.ownerId)
                .sync(SyncReason.LocalWrite)

            assertEquals(listOf(0L, 1L), suppliedRevisions)
            assertEquals(2L, database.notes.first { it.isNotEmpty() }.single().revision)
            assertEquals(emptyList(), database.pendingOperations(private.ownerId))
            database.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun noteConflictPersistsRemoteCopyAndRetryOperationTogether() = runBlocking {
        val directory = Files.createTempDirectory("figure-note-room-conflict-test")
        val path = directory.resolve("notes.db").toString()
        try {
            val first = RoomLocalDatabase(open(path))
            val local = note(markdown = "local")
            val remote = local.copy(markdown = "remote", revision = 3, syncVersion = 8)
            first.saveNoteAndQueue(
                local,
                OutboxOperation.UpsertNote("operation-conflicted", local, 0, "fingerprint", 10),
            )
            val generatedIds = ArrayDeque(
                listOf(
                    "33333333-3333-4333-8333-333333333333",
                    "44444444-4444-4444-8444-444444444444",
                ),
            )
            val transport = object : SyncTransport {
                override suspend fun push(operations: List<OutboxOperation>) = listOf(
                    PushResult.NoteConflict(operations.single().operationId, remote),
                )

                override suspend fun pull(cursor: String?) = PullPage()
            }

            SyncEngine(
                first,
                transport,
                ownerId = local.ownerId,
                idGenerator = { generatedIds.removeFirst() },
                now = { 100 },
            ).sync(SyncReason.Manual)

            val queuedRetry = assertIs<OutboxOperation.UpsertNote>(
                first.pendingOperations(local.ownerId).single(),
            )
            assertEquals("33333333-3333-4333-8333-333333333333", queuedRetry.entityId)
            first.close()

            val reopened = RoomLocalDatabase(open(path))
            val restoredNotes = withTimeout(5_000) { reopened.notes.first { it.size == 2 } }
                .associateBy(Note::id)
            val restoredRetry = withTimeout(5_000) { reopened.outbox.first { it.size == 1 } }
            assertEquals("remote", restoredNotes.getValue(local.id).markdown)
            assertEquals("local", restoredNotes.getValue(queuedRetry.entityId).markdown)
            assertEquals(queuedRetry, restoredRetry.single())
            reopened.close()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun note(
        markdown: String = "# Saved offline",
    ) = Note(
        id = "11111111-1111-4111-8111-111111111111",
        ownerId = "22222222-2222-4222-8222-222222222222",
        title = "Persistent note",
        markdown = markdown,
        createdAt = 1,
        updatedAt = 2,
    )

    private fun open(path: String): FigureRoomDatabase =
        Room.databaseBuilder<FigureRoomDatabase>(path)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
}
