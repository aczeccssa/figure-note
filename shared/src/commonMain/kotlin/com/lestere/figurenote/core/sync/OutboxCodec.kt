package com.lestere.figurenote.core.sync

import com.lestere.figurenote.contract.common.ContractJson

object OutboxCodec {
    fun encode(operation: OutboxOperation): String = when (operation) {
        is OutboxOperation.UpsertNote -> encode("upsert_note", OutboxOperation.UpsertNote.serializer(), operation)
        is OutboxOperation.DeleteNote -> encode("delete_note", OutboxOperation.DeleteNote.serializer(), operation)
        is OutboxOperation.PublishNote -> encode("publish_note", OutboxOperation.PublishNote.serializer(), operation)
        is OutboxOperation.UnpublishNote -> encode(
            "unpublish_note",
            OutboxOperation.UnpublishNote.serializer(),
            operation,
        )
        is OutboxOperation.UpsertTag -> encode("upsert_tag", OutboxOperation.UpsertTag.serializer(), operation)
        is OutboxOperation.DeleteTag -> encode("delete_tag", OutboxOperation.DeleteTag.serializer(), operation)
    }

    fun decode(encoded: String): OutboxOperation {
        val separator = encoded.indexOf('\n')
        require(separator in 1..<encoded.length) { "Stored outbox operation is invalid" }
        val type = encoded.substring(0, separator)
        val payload = encoded.substring(separator + 1)
        return when (type) {
            "upsert_note" -> ContractJson.decodeFromString(OutboxOperation.UpsertNote.serializer(), payload)
            "delete_note" -> ContractJson.decodeFromString(OutboxOperation.DeleteNote.serializer(), payload)
            "publish_note" -> ContractJson.decodeFromString(OutboxOperation.PublishNote.serializer(), payload)
            "unpublish_note" -> ContractJson.decodeFromString(
                OutboxOperation.UnpublishNote.serializer(),
                payload,
            )
            "upsert_tag" -> ContractJson.decodeFromString(OutboxOperation.UpsertTag.serializer(), payload)
            "delete_tag" -> ContractJson.decodeFromString(OutboxOperation.DeleteTag.serializer(), payload)
            else -> error("Stored outbox operation type is unsupported")
        }
    }

    private fun <T> encode(
        type: String,
        serializer: kotlinx.serialization.KSerializer<T>,
        value: T,
    ): String = "$type\n${ContractJson.encodeToString(serializer, value)}"
}
