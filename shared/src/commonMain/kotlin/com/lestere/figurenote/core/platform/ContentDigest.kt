package com.lestere.figurenote.core.platform

import com.lestere.figurenote.core.model.NoteVisibility
import okio.ByteString.Companion.encodeUtf8

object OkioContentDigest : ContentDigest {
    override fun sha256(value: String): String = value.encodeUtf8().sha256().hex()

    fun noteFingerprint(
        title: String,
        markdown: String,
        visibility: NoteVisibility,
        tagIds: Collection<String>,
    ): String = sha256(
        buildString {
            append(title.trimEnd())
            append('\u0000')
            append(markdown.replace("\r\n", "\n"))
            append('\u0000')
            append(visibility.name.lowercase())
            append('\u0000')
            append(tagIds.sorted().joinToString("\u0000"))
        },
    )
}
