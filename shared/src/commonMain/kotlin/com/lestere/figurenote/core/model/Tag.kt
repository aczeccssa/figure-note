package com.lestere.figurenote.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Tag(
    val id: String,
    val ownerId: String,
    val name: String,
    val revision: Long = 0,
    val syncVersion: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
) {
    init {
        require(name.trim() == name && name.length in 1..32) {
            "A tag name must contain 1 to 32 trimmed characters"
        }
    }

    val normalizedName: String
        get() = name.lowercase()
}
