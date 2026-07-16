package com.lestere.figurenote.server.publicfeed

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class PublicFeedCursor(
    val publishedAt: Instant,
    val noteId: UUID,
)

class InvalidPublicCursorException : IllegalArgumentException("Cursor is invalid")

class PublicCursorCodec(secret: ByteArray) {
    private val secret = secret.copyOf()

    init {
        require(secret.size >= MIN_SECRET_BYTES) { "cursor secret must contain at least 32 bytes" }
    }

    fun encode(position: PublicFeedCursor, scope: String): String {
        val payload = ByteBuffer.allocate(PAYLOAD_BYTES)
            .put(FORMAT_VERSION)
            .putLong(position.publishedAt.epochSecond)
            .putInt(position.publishedAt.nano)
            .putLong(position.noteId.mostSignificantBits)
            .putLong(position.noteId.leastSignificantBits)
            .put(scopeDigest(scope))
            .array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload + sign(payload))
    }

    fun decode(cursor: String, scope: String): PublicFeedCursor {
        val decoded = runCatching { Base64.getUrlDecoder().decode(cursor) }
            .getOrElse { throw InvalidPublicCursorException() }
        if (decoded.size != PAYLOAD_BYTES + SIGNATURE_BYTES) throw InvalidPublicCursorException()
        val payload = decoded.copyOfRange(0, PAYLOAD_BYTES)
        val suppliedSignature = decoded.copyOfRange(PAYLOAD_BYTES, decoded.size)
        if (!MessageDigest.isEqual(sign(payload), suppliedSignature)) {
            throw InvalidPublicCursorException()
        }

        val buffer = ByteBuffer.wrap(payload)
        if (buffer.get() != FORMAT_VERSION) throw InvalidPublicCursorException()
        val epochSecond = buffer.long
        val nano = buffer.int
        val noteId = UUID(buffer.long, buffer.long)
        val encodedScope = ByteArray(SCOPE_DIGEST_BYTES).also(buffer::get)
        if (!MessageDigest.isEqual(encodedScope, scopeDigest(scope))) {
            throw InvalidPublicCursorException()
        }
        val publishedAt = runCatching { Instant.ofEpochSecond(epochSecond, nano.toLong()) }
            .getOrElse { throw InvalidPublicCursorException() }
        return PublicFeedCursor(publishedAt, noteId)
    }

    private fun scopeDigest(scope: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(scope.encodeToByteArray())

    private fun sign(payload: ByteArray): ByteArray = Mac.getInstance(HMAC_ALGORITHM).run {
        init(SecretKeySpec(secret, HMAC_ALGORITHM))
        doFinal(payload)
    }

    private companion object {
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val MIN_SECRET_BYTES = 32
        const val SCOPE_DIGEST_BYTES = 32
        const val PAYLOAD_BYTES = 1 + Long.SIZE_BYTES + Int.SIZE_BYTES + Long.SIZE_BYTES * 2 + SCOPE_DIGEST_BYTES
        const val SIGNATURE_BYTES = 32
        const val FORMAT_VERSION: Byte = 1
    }
}
