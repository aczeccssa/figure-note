package com.lestere.figurenote.core.data

import com.lestere.figurenote.core.database.LocalDatabase
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.model.Tag
import com.lestere.figurenote.core.platform.OkioContentDigest
import com.lestere.figurenote.core.sync.OutboxOperation
import kotlinx.coroutines.flow.StateFlow

class NoteRepository(
    private val database: LocalDatabase,
    private val idGenerator: () -> String,
    private val now: () -> Long,
) {
    val notes: StateFlow<List<Note>> = database.notes

    suspend fun quickCreate(ownerId: String): Note {
        val timestamp = now()
        val note = Note(
            id = idGenerator(),
            ownerId = ownerId,
            title = "Untitled note",
            markdown = "",
            createdAt = timestamp,
            updatedAt = timestamp,
        )
        save(note)
        return note
    }

    suspend fun save(note: Note): Note {
        val updated = note.copy(updatedAt = now())
        database.saveNoteAndQueue(
            updated,
            OutboxOperation.UpsertNote(
                operationId = idGenerator(),
                note = updated,
                baseRevision = note.revision,
                fingerprint = OkioContentDigest.noteFingerprint(
                    title = updated.title,
                    markdown = updated.markdown,
                    visibility = updated.visibility,
                    tagIds = updated.tagIds,
                ),
                createdAt = updated.updatedAt,
            ),
        )
        return updated
    }

    suspend fun saveWithTagNames(note: Note, tagNames: Collection<String>): Note {
        val normalizedNames = tagNames
            .asSequence()
            .map { it.trim().removePrefix("#").lowercase() }
            .filter(String::isNotBlank)
            .distinct()
            .take(Note.MAX_TAGS)
            .toList()
        val existingByName = database.tags.value
            .filter { it.ownerId == note.ownerId && it.deletedAt == null }
            .associateBy(Tag::normalizedName)
            .toMutableMap()
        val timestamp = now()
        val tagIds = normalizedNames.mapTo(linkedSetOf()) { name ->
            val existing = existingByName[name]
            if (existing != null) {
                existing.id
            } else {
                val tag = Tag(
                    id = stableTagId(note.ownerId, name),
                    ownerId = note.ownerId,
                    name = name,
                    createdAt = timestamp,
                    updatedAt = timestamp,
                )
                database.saveTagAndQueue(
                    tag,
                    OutboxOperation.UpsertTag(
                        operationId = idGenerator(),
                        tag = tag,
                        baseRevision = 0,
                        createdAt = timestamp,
                    ),
                )
                existingByName[name] = tag
                tag.id
            }
        }
        return save(note.copy(tagIds = tagIds))
    }

    suspend fun publish(note: Note): Note {
        val timestamp = now()
        val published = note.copy(
            visibility = NoteVisibility.Public,
            publishedAt = note.publishedAt ?: timestamp,
            updatedAt = timestamp,
        )
        database.saveNoteAndQueue(
            published,
            OutboxOperation.PublishNote(
                operationId = idGenerator(),
                ownerId = note.ownerId,
                noteId = note.id,
                baseRevision = note.revision,
                createdAt = timestamp,
            ),
        )
        return published
    }

    suspend fun unpublish(note: Note): Note {
        val timestamp = now()
        val private = note.copy(
            visibility = NoteVisibility.Private,
            updatedAt = timestamp,
        )
        database.saveNoteAndQueue(
            private,
            OutboxOperation.UnpublishNote(
                operationId = idGenerator(),
                ownerId = note.ownerId,
                noteId = note.id,
                baseRevision = note.revision,
                createdAt = timestamp,
            ),
        )
        return private
    }

    suspend fun delete(note: Note) {
        val timestamp = now()
        val deleted = note.copy(deletedAt = timestamp, updatedAt = timestamp)
        database.saveNoteAndQueue(
            deleted,
            OutboxOperation.DeleteNote(
                operationId = idGenerator(),
                ownerId = note.ownerId,
                noteId = note.id,
                baseRevision = note.revision,
                createdAt = timestamp,
            ),
        )
    }

    private fun stableTagId(ownerId: String, normalizedName: String): String {
        val hex = OkioContentDigest.sha256("$ownerId\u0000$normalizedName")
        return buildString(36) {
            append(hex, 0, 8)
            append('-')
            append(hex, 8, 12)
            append("-5")
            append(hex, 13, 16)
            append("-a")
            append(hex, 17, 20)
            append('-')
            append(hex, 20, 32)
        }
    }
}
