package com.lestere.figurenote.server.publicfeed

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PublicCursorCodecTest {
    private val codec = PublicCursorCodec("p".repeat(32).encodeToByteArray())
    private val position = PublicFeedCursor(
        publishedAt = Instant.parse("2026-07-17T01:02:03.456Z"),
        noteId = UUID.fromString("30000000-0000-0000-0000-000000000003"),
    )

    @Test
    fun cursorRoundTripsForTheSameFeedScope() {
        val cursor = codec.encode(position, scope = "author=*;tag=kotlin")

        assertEquals(position, codec.decode(cursor, scope = "author=*;tag=kotlin"))
    }

    @Test
    fun cursorCannotMoveBetweenTagOrAuthorFilters() {
        val cursor = codec.encode(position, scope = "author=quiet;tag=kotlin")

        assertFailsWith<InvalidPublicCursorException> {
            codec.decode(cursor, scope = "author=quiet;tag=server")
        }
        assertFailsWith<InvalidPublicCursorException> {
            codec.decode(cursor, scope = "author=other;tag=kotlin")
        }
    }

    @Test
    fun tamperFailsClosed() {
        val cursor = codec.encode(position, scope = "author=*;tag=*")
        val tampered = cursor.replaceRange(3, 4, if (cursor[3] == 'A') "B" else "A")

        assertFailsWith<InvalidPublicCursorException> {
            codec.decode(tampered, scope = "author=*;tag=*")
        }
    }
}
