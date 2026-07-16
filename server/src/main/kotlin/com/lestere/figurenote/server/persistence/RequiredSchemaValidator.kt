package com.lestere.figurenote.server.persistence

import io.smallrye.mutiny.Uni
import org.hibernate.reactive.mutiny.Mutiny

internal class RequiredSchemaValidator(
    private val sessionFactory: Mutiny.SessionFactory,
) {
    fun validate(): Uni<Void> = sessionFactory.withSession { session ->
        session.createNativeQuery(
            """
            SELECT columns.table_name || '.' || columns.column_name
            FROM information_schema.tables AS tables
            JOIN information_schema.columns AS columns
              ON columns.table_schema = tables.table_schema
             AND columns.table_name = tables.table_name
            WHERE tables.table_schema = current_schema()
              AND tables.table_type = 'BASE TABLE'
            """.trimIndent(),
            String::class.java,
        ).resultList.invoke(::validateObservedColumns)
    }.replaceWithVoid()

    private fun validateObservedColumns(observedIdentifiers: List<String>) {
        val observedColumnsByTable = observedIdentifiers
            .groupBy(
                keySelector = { it.substringBefore('.') },
                valueTransform = { it.substringAfter('.') },
            )
            .mapValues { (_, columns) -> columns.toSet() }
        val missingIdentifiers = RequiredSchema.missingIdentifiers(observedColumnsByTable)
        if (missingIdentifiers.isNotEmpty()) {
            throw SchemaMismatchException(missingIdentifiers)
        }
    }
}

class SchemaMismatchException internal constructor(
    missingIdentifiers: Set<String>,
) : IllegalStateException(
    "Required database schema is incomplete: ${missingIdentifiers.sorted().joinToString()}",
) {
    val missingIdentifiers: Set<String> = missingIdentifiers.toSortedSet()
}

internal object RequiredSchema {
    val columnsByTable: Map<String, Set<String>> = linkedMapOf(
        "users" to setOf("id", "email", "handle", "display_name", "avatar_url"),
        "password_credentials" to setOf("user_id", "password_hash"),
        "external_identities" to setOf("user_id", "provider", "provider_subject"),
        "refresh_sessions" to setOf(
            "user_id",
            "family_id",
            "token_hash",
            "replacement_token_hash",
            "expires_at",
            "revoked_at",
        ),
        "oauth_transactions" to setOf(
            "state_hash",
            "nonce",
            "code_verifier",
            "completion_challenge",
            "return_uri",
            "link_user_id",
            "completion_code_hash",
            "expires_at",
            "completed_at",
        ),
        "notes" to setOf(
            "owner_id",
            "content_fingerprint",
            "visibility",
            "revision",
            "sync_version",
            "deleted_at",
            "published_at",
        ),
        "tags" to setOf(
            "owner_id",
            "normalized_name",
            "revision",
            "sync_version",
            "deleted_at",
        ),
        "note_tags" to setOf("owner_id", "note_id", "tag_id"),
        "processed_operations" to setOf("owner_id", "operation_id", "response_json"),
        "note_activity_daily" to setOf(
            "owner_id",
            "activity_date",
            "private_edit_count",
            "public_edit_count",
            "created_count",
            "published_count",
        ),
    )

    fun missingIdentifiers(observedColumnsByTable: Map<String, Set<String>>): Set<String> =
        buildSet {
            columnsByTable.forEach { (table, requiredColumns) ->
                val observedColumns = observedColumnsByTable[table]
                if (observedColumns == null) {
                    add("table.$table")
                } else {
                    (requiredColumns - observedColumns).forEach { column ->
                        add("column.$table.$column")
                    }
                }
            }
        }.toSortedSet()
}
