package com.lestere.figurenote.core.data

import com.lestere.figurenote.core.database.InMemoryLocalDatabase
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.sync.OutboxOperation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NoteRepositoryTagTest {
    @Test
    fun explicitTagNamesBecomeStableOwnerScopedTagsBeforeTheNoteOperation() = runTest {
        val database = InMemoryLocalDatabase()
        var id = 0
        val repository = NoteRepository(
            database = database,
            idGenerator = { "operation-${++id}" },
            now = { 100L },
        )
        val note = Note(
            id = "11111111-1111-4111-8111-111111111111",
            ownerId = "22222222-2222-4222-8222-222222222222",
            title = "Tagged note",
            markdown = "Body",
            createdAt = 90,
            updatedAt = 90,
        )

        val saved = repository.saveWithTagNames(
            note = note,
            tagNames = listOf(" Kotlin ", "#kotlin", "Compose"),
        )

        assertEquals(setOf("compose", "kotlin"), database.tags.value.map { it.name }.toSet())
        assertEquals(database.tags.value.map { it.id }.toSet(), saved.tagIds)
        assertTrue(saved.tagIds.all(UUID_PATTERN::matches))
        assertIs<OutboxOperation.UpsertTag>(database.outbox.value[0])
        assertIs<OutboxOperation.UpsertTag>(database.outbox.value[1])
        assertIs<OutboxOperation.UpsertNote>(database.outbox.value[2])

        repository.saveWithTagNames(saved, listOf("kotlin", "compose"))
        assertEquals(3, database.outbox.value.size)
    }

    private companion object {
        val UUID_PATTERN = Regex(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
        )
    }
}
