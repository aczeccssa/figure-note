package com.lestere.figurenote.server.notes

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class EntityMappingTest {
    @Test
    fun noteEntityMapsEveryPersistenceFieldToTheExistingSchema() {
        assertEquals("notes", NoteEntity::class.java.getAnnotation(Table::class.java).name)
        assertNotNull(NoteEntity::class.java.getAnnotation(Entity::class.java))
        assertEquals(
            mapOf(
                "id" to "id",
                "ownerId" to "owner_id",
                "title" to "title",
                "markdown" to "markdown",
                "contentFingerprint" to "content_fingerprint",
                "visibility" to "visibility",
                "revision" to "revision",
                "syncVersion" to "sync_version",
                "createdAt" to "created_at",
                "updatedAt" to "updated_at",
                "publishedAt" to "published_at",
                "deletedAt" to "deleted_at",
            ),
            NoteEntity::class.java.declaredFields
                .filter { it.isAnnotationPresent(Column::class.java) }
                .associate { field ->
                    field.name to field.getAnnotation(Column::class.java).name
                },
        )
    }

    @Test
    fun tagEntityMapsEveryPersistenceFieldToTheExistingSchema() {
        assertEquals("tags", TagEntity::class.java.getAnnotation(Table::class.java).name)
        assertNotNull(TagEntity::class.java.getAnnotation(Entity::class.java))
        assertEquals(
            mapOf(
                "id" to "id",
                "ownerId" to "owner_id",
                "name" to "name",
                "normalizedName" to "normalized_name",
                "revision" to "revision",
                "syncVersion" to "sync_version",
                "createdAt" to "created_at",
                "updatedAt" to "updated_at",
                "deletedAt" to "deleted_at",
            ),
            TagEntity::class.java.declaredFields
                .filter { it.isAnnotationPresent(Column::class.java) }
                .associate { field ->
                    field.name to field.getAnnotation(Column::class.java).name
                },
        )
    }
}
