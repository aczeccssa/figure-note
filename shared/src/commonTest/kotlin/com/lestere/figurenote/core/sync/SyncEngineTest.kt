package com.lestere.figurenote.core.sync

import com.lestere.figurenote.core.database.InMemoryLocalDatabase
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SyncEngineTest {
    @Test
    fun concurrentTriggersShareOneSerializedRun() = runTest {
        val database = InMemoryLocalDatabase()
        var pushes = 0
        val transport = object : SyncTransport {
            override suspend fun push(operations: List<OutboxOperation>): List<PushResult> {
                pushes += 1
                delay(10)
                return operations.map {
                    PushResult.Acknowledged(it.operationId, revision = 1, syncVersion = 2)
                }
            }

            override suspend fun pull(cursor: String?): PullPage = PullPage(nextCursor = "2")
        }
        val note = note()
        database.saveNoteAndQueue(
            note,
            OutboxOperation.UpsertNote("op-1", note, 0, "fp", 10),
        )
        val engine = SyncEngine(database, transport)

        val first = async { engine.sync(SyncReason.Manual) }
        val second = async { engine.sync(SyncReason.NetworkRecovered) }

        assertIs<SyncResult.Success>(first.await())
        assertIs<SyncResult.Success>(second.await())
        assertEquals(1, pushes)
        assertTrue(database.outbox.value.isEmpty())
        assertEquals("2", database.syncCursor("user-1"))
    }

    @Test
    fun noteConflictKeepsRemoteCanonicalAndCreatesPrivateLocalCopy() = runTest {
        val database = InMemoryLocalDatabase()
        val local = note(markdown = "local")
        val remote = local.copy(markdown = "remote", revision = 3, syncVersion = 8)
        val generatedIds = ArrayDeque(listOf("conflict-id", "conflict-operation-id"))
        database.saveNoteAndQueue(
            local,
            OutboxOperation.UpsertNote("op-1", local, 1, "fp", 10),
        )
        val transport = object : SyncTransport {
            override suspend fun push(operations: List<OutboxOperation>) = listOf(
                PushResult.NoteConflict("op-1", remote),
            )

            override suspend fun pull(cursor: String?) = PullPage()
        }

        SyncEngine(database, transport, idGenerator = { generatedIds.removeFirst() }, now = { 100 })
            .sync(SyncReason.Manual)

        val notes = database.notes.value.associateBy(Note::id)
        assertEquals("remote", notes.getValue("note-1").markdown)
        assertEquals("local", notes.getValue("conflict-id").markdown)
        assertEquals(NoteVisibility.Private, notes.getValue("conflict-id").visibility)
        val retry = assertIs<OutboxOperation.UpsertNote>(database.outbox.value.single())
        assertEquals("conflict-operation-id", retry.operationId)
        assertEquals("conflict-id", retry.note.id)
        assertEquals(0, retry.baseRevision)
        assertEquals(64, retry.fingerprint.length)
    }

    @Test
    fun dependentOperationsUseTheRevisionAcknowledgedByThePreviousOperation() = runTest {
        val database = InMemoryLocalDatabase()
        val private = note().copy(revision = 0, syncVersion = 0)
        database.saveNoteAndQueue(
            private,
            OutboxOperation.UpsertNote("upsert", private, 0, "fp", 10),
        )
        val public = private.copy(
            visibility = NoteVisibility.Public,
            publishedAt = 20,
            updatedAt = 20,
        )
        database.saveNoteAndQueue(
            public,
            OutboxOperation.PublishNote("publish", public.ownerId, public.id, 0, 20),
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

        val result = SyncEngine(database, transport, ownerId = private.ownerId)
            .sync(SyncReason.LocalWrite)

        assertIs<SyncResult.Success>(result)
        assertEquals(listOf(0L, 1L), suppliedRevisions)
        assertEquals(2L, database.notes.value.single().revision)
        assertTrue(database.outbox.value.isEmpty())
    }

    private fun note(markdown: String = "body") = Note(
        id = "note-1",
        ownerId = "user-1",
        title = "Title",
        markdown = markdown,
        visibility = NoteVisibility.Private,
        revision = 1,
        syncVersion = 1,
        createdAt = 1,
        updatedAt = 2,
    )
}
