package com.lestere.figurenote.server.sync

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class SyncCursorCodecTest {
    private val codec = SyncCursorCodec("s".repeat(32).encodeToByteArray())
    private val owner = UUID.fromString("10000000-0000-0000-0000-000000000001")

    @Test
    fun cursorRoundTripsOwnerAndMonotonicSyncVersion() {
        val first = codec.encode(owner, 41)
        val second = codec.encode(owner, 42)

        assertEquals(41, codec.decode(first, owner))
        assertEquals(42, codec.decode(second, owner))
        assertNotEquals(first, second)
    }

    @Test
    fun cursorCannotBeReusedByAnotherOwner() {
        val cursor = codec.encode(owner, 42)

        assertFailsWith<InvalidCursorException> {
            codec.decode(
                cursor,
                UUID.fromString("20000000-0000-0000-0000-000000000002"),
            )
        }
    }

    @Test
    fun tamperedCursorFailsClosed() {
        val cursor = codec.encode(owner, 42)
        val replacement = if (cursor.last() == 'A') 'B' else 'A'
        val tampered = cursor.dropLast(1) + replacement

        assertFailsWith<InvalidCursorException> {
            codec.decode(tampered, owner)
        }
    }
}
