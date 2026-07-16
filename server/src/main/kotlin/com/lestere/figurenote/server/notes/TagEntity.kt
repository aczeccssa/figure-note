package com.lestere.figurenote.server.notes

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity(name = "TagEntity")
@Table(name = "tags")
open class TagEntity(
    @field:Id
    @field:Column(name = "id", nullable = false, updatable = false)
    open var id: UUID = UUID(0, 0),

    @field:Column(name = "owner_id", nullable = false, updatable = false)
    open var ownerId: UUID = UUID(0, 0),

    @field:Column(name = "name", nullable = false, length = 32)
    open var name: String = "",

    @field:Column(name = "normalized_name", nullable = false, length = 32)
    open var normalizedName: String = "",

    @field:Column(name = "revision", nullable = false)
    open var revision: Long = 0,

    @field:Column(name = "sync_version", nullable = false)
    open var syncVersion: Long = 0,

    @field:Column(name = "created_at", nullable = false, updatable = false)
    open var createdAt: Instant = Instant.EPOCH,

    @field:Column(name = "updated_at", nullable = false)
    open var updatedAt: Instant = Instant.EPOCH,

    @field:Column(name = "deleted_at")
    open var deletedAt: Instant? = null,
)
