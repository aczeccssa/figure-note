package com.lestere.figurenote.server.notes

import kotlin.test.Test
import kotlin.test.assertTrue

class NoteRepositoryPolicyTest {
    @Test
    fun everyEntityLookupIsExplicitlyOwnerScoped() {
        listOf(
            HibernateNoteRepository.OWNER_SCOPED_NOTE_HQL,
            HibernateNoteRepository.OWNER_SCOPED_TAG_HQL,
            HibernateNoteRepository.OWNER_SCOPED_NORMALIZED_TAG_HQL,
        ).forEach { query ->
            assertTrue(query.contains("ownerId = :ownerId"), query)
        }
    }

    @Test
    fun pullSelectionIsOwnerScopedAndMonotonic() {
        val query = HibernateNoteRepository.PULL_CHANGE_KEYS_SQL.lowercase()

        assertTrue(query.count { it == ':' } >= 3)
        assertTrue(query.contains("owner_id = :ownerid"))
        assertTrue(query.contains("sync_version > :aftersyncversion"))
        assertTrue(query.contains("order by sync_version"))
    }
}
