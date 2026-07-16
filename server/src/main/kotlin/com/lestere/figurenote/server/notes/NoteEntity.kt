package com.lestere.figurenote.server.notes

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class NoteVisibilityEntity {
    PRIVATE,
    PUBLIC,
}

@Entity(name = "NoteEntity")
@Table(name = "notes")
open class NoteEntity(
    @field:Id
    @field:Column(name = "id", nullable = false, updatable = false)
    open var id: UUID = UUID(0, 0),

    @field:Column(name = "owner_id", nullable = false, updatable = false)
    open var ownerId: UUID = UUID(0, 0),

    @field:Column(name = "title", nullable = false, length = 160)
    open var title: String = "",

    @field:Column(name = "markdown", nullable = false, columnDefinition = "text")
    open var markdown: String = "",

    @field:Column(
        name = "content_fingerprint",
        nullable = false,
        length = 64,
        columnDefinition = "char(64)",
    )
    open var contentFingerprint: String = "0".repeat(64),

    @field:Enumerated(EnumType.STRING)
    @field:Column(name = "visibility", nullable = false, length = 7)
    open var visibility: NoteVisibilityEntity = NoteVisibilityEntity.PRIVATE,

    @field:Column(name = "revision", nullable = false)
    open var revision: Long = 0,

    @field:Column(name = "sync_version", nullable = false)
    open var syncVersion: Long = 0,

    @field:Column(name = "created_at", nullable = false, updatable = false)
    open var createdAt: Instant = Instant.EPOCH,

    @field:Column(name = "updated_at", nullable = false)
    open var updatedAt: Instant = Instant.EPOCH,

    @field:Column(name = "published_at")
    open var publishedAt: Instant? = null,

    @field:Column(name = "deleted_at")
    open var deletedAt: Instant? = null,
)

data class NoteSnapshot(
    val note: NoteEntity,
    val tagIds: List<UUID>,
)

object NotesMappings {
    val annotatedClasses: List<Class<*>> = listOf(NoteEntity::class.java, TagEntity::class.java)
}
