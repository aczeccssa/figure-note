package com.lestere.figurenote.contract.notes

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = NoteVisibilitySerializer::class)
enum class NoteVisibility {
    PRIVATE,
    PUBLIC,
    UNKNOWN,
}

object NoteVisibilitySerializer : KSerializer<NoteVisibility> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(
        "com.lestere.figurenote.contract.notes.NoteVisibility",
        PrimitiveKind.STRING,
    )

    override fun serialize(encoder: Encoder, value: NoteVisibility) {
        encoder.encodeString(
            when (value) {
                NoteVisibility.PRIVATE -> "private"
                NoteVisibility.PUBLIC -> "public"
                NoteVisibility.UNKNOWN -> "unknown"
            },
        )
    }

    override fun deserialize(decoder: Decoder): NoteVisibility = when (decoder.decodeString()) {
        "private" -> NoteVisibility.PRIVATE
        "public" -> NoteVisibility.PUBLIC
        else -> NoteVisibility.UNKNOWN
    }
}

@Serializable
data class NoteMutationDto(
    val id: String,
    val title: String,
    val markdown: String,
    val tagIds: List<String> = emptyList(),
)

@Serializable
data class TagMutationDto(
    val id: String,
    val name: String,
)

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
