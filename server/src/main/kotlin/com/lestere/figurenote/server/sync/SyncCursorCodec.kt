package com.lestere.figurenote.server.sync

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class InvalidCursorException : IllegalArgumentException("Cursor is invalid")

class SyncCursorCodec(secret: ByteArray) {
    private val secret = secret.copyOf()

    init {
        require(secret.size >= MIN_SECRET_BYTES) { "cursor secret must contain at least 32 bytes" }
    }

    fun encode(ownerId: UUID, syncVersion: Long): String {
        require(syncVersion >= 0) { "syncVersion must not be negative" }
        val payload = ByteBuffer.allocate(PAYLOAD_BYTES)
            .put(FORMAT_VERSION)
            .putLong(ownerId.mostSignificantBits)
            .putLong(ownerId.leastSignificantBits)
            .putLong(syncVersion)
            .array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload + sign(payload))
    }

    fun decode(cursor: String, expectedOwnerId: UUID): Long {
        val decoded = runCatching {
            Base64.getUrlDecoder().decode(cursor)
        }.getOrElse { throw InvalidCursorException() }
        if (decoded.size != PAYLOAD_BYTES + SIGNATURE_BYTES) throw InvalidCursorException()

        val payload = decoded.copyOfRange(0, PAYLOAD_BYTES)
        val suppliedSignature = decoded.copyOfRange(PAYLOAD_BYTES, decoded.size)
        if (!MessageDigest.isEqual(sign(payload), suppliedSignature)) throw InvalidCursorException()

        val buffer = ByteBuffer.wrap(payload)
        if (buffer.get() != FORMAT_VERSION) throw InvalidCursorException()
        val ownerId = UUID(buffer.long, buffer.long)
        val syncVersion = buffer.long
        if (ownerId != expectedOwnerId || syncVersion < 0) throw InvalidCursorException()
        return syncVersion
    }

    private fun sign(payload: ByteArray): ByteArray = Mac.getInstance(HMAC_ALGORITHM).run {
        init(SecretKeySpec(secret, HMAC_ALGORITHM))
        doFinal(payload)
    }

    private companion object {
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val MIN_SECRET_BYTES = 32
        const val PAYLOAD_BYTES = 1 + Long.SIZE_BYTES * 3
        const val SIGNATURE_BYTES = 32
        const val FORMAT_VERSION: Byte = 1
    }
}
