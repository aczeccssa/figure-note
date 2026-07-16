package com.lestere.figurenote.contract.notes

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class NoteVisibility {
    @SerialName("private")
    PRIVATE,

    @SerialName("public")
    PUBLIC,
}

@Serializable
data class TagDto(
    val id: String,
    val ownerId: String,
    val name: String,
    val normalizedName: String,
    val revision: Long,
    val syncVersion: Long,
    val createdAt: String,
    val updatedAt: String,
    val deletedAt: String? = null,
)

@Serializable
data class NoteDto(
    val id: String,
    val ownerId: String,
    val title: String,
    val markdown: String,
    val contentFingerprint: String,
    val tagIds: List<String> = emptyList(),
    val visibility: NoteVisibility = NoteVisibility.PRIVATE,
    val revision: Long,
    val syncVersion: Long,
    val createdAt: String,
    val updatedAt: String,
    val publishedAt: String? = null,
    val deletedAt: String? = null,
) {
    init {
        require(
            contentFingerprint.length == 64 &&
                contentFingerprint.all { it in '0'..'9' || it in 'a'..'f' },
        ) { "contentFingerprint must be 64 lowercase hexadecimal characters" }
    }

    val isDeleted: Boolean
        get() = deletedAt != null
}
