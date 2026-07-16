package com.lestere.figurenote.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoteTest {
    @Test
    fun conflictCopyIsAlwaysPrivateAndDetachedFromRemoteRevision() {
        val source = Note(
            id = "note-1",
            ownerId = "user-1",
            title = "Public draft",
            markdown = "# Hello",
            tagIds = setOf("tag-1"),
            visibility = NoteVisibility.Public,
            revision = 7,
            syncVersion = 42,
            createdAt = 10,
            updatedAt = 20,
            publishedAt = 15,
        )

        val copy = Note.conflictCopyOf(source, id = "conflict-1", now = 30)

        assertEquals(NoteVisibility.Private, copy.visibility)
        assertNull(copy.publishedAt)
        assertEquals(0, copy.revision)
        assertEquals(0, copy.syncVersion)
        assertTrue(copy.title.endsWith("(conflict)"))
        assertEquals("# Hello", copy.markdown)
    }
}
