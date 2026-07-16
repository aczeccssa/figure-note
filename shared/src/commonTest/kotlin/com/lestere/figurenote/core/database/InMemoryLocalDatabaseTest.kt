package com.lestere.figurenote.core.database

import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.sync.OutboxOperation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryLocalDatabaseTest {
    @Test
    fun noteAndOutboxAreCommittedTogetherAndEditsCoalesce() = runTest {
        val database = InMemoryLocalDatabase()
        val note = note(markdown = "first")
        val first = OutboxOperation.UpsertNote(
            operationId = "op-1",
            note = note,
            baseRevision = 0,
            fingerprint = "fingerprint-1",
            createdAt = 10,
        )
        database.saveNoteAndQueue(note, first)

        val edited = note(markdown = "second", updatedAt = 20)
        database.saveNoteAndQueue(
            edited,
            first.copy(
                operationId = "op-2",
                note = edited,
                fingerprint = "fingerprint-2",
                createdAt = 20,
            ),
        )

        assertEquals(listOf(edited), database.notes.value)
        assertEquals(listOf("op-2"), database.outbox.value.map { it.operationId })
    }

    @Test
    fun accountClearCannotDeleteAnotherAccountsData() = runTest {
        val database = InMemoryLocalDatabase()
        database.saveNoteAndQueue(
            note(ownerId = "user-a"),
            OutboxOperation.UpsertNote(
                operationId = "op-a",
                note = note(ownerId = "user-a"),
                baseRevision = 0,
                fingerprint = "a",
                createdAt = 10,
            ),
        )
        database.saveNoteAndQueue(
            note(id = "note-b", ownerId = "user-b"),
            OutboxOperation.UpsertNote(
                operationId = "op-b",
                note = note(id = "note-b", ownerId = "user-b"),
                baseRevision = 0,
                fingerprint = "b",
                createdAt = 10,
            ),
        )

        database.clearAccount("user-a")

        assertEquals(listOf("note-b"), database.notes.value.map(Note::id))
        assertEquals(listOf("op-b"), database.outbox.value.map { it.operationId })
    }

    private fun note(
        id: String = "note-1",
        ownerId: String = "user-1",
        markdown: String = "body",
        updatedAt: Long = 10,
    ) = Note(
        id = id,
        ownerId = ownerId,
        title = "Title",
        markdown = markdown,
        visibility = NoteVisibility.Private,
        revision = 0,
        syncVersion = 0,
        createdAt = 10,
        updatedAt = updatedAt,
    )
}
