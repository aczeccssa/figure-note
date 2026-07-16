package com.lestere.figurenote.server.persistence

import kotlin.test.Test
import kotlin.test.assertEquals

class RequiredSchemaValidatorTest {
    @Test
    fun requiredSchemaNamesTheTenCoreTablesAndCriticalColumns() {
        assertEquals(
            linkedMapOf(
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
            ),
            RequiredSchema.columnsByTable,
        )
    }

    @Test
    fun missingSchemaReportsAbsentTablesWithoutTheirColumnsAndAbsentColumnsOnPresentTables() {
        val observed = RequiredSchema.columnsByTable
            .mapValuesTo(linkedMapOf()) { (_, columns) -> columns.toMutableSet() }
        observed.remove("notes")
        observed.getValue("users").remove("avatar_url")

        assertEquals(
            sortedSetOf("column.users.avatar_url", "table.notes"),
            RequiredSchema.missingIdentifiers(observed),
        )
    }

    @Test
    fun mismatchExceptionContainsOnlySortedSchemaIdentifiers() {
        val mismatch = SchemaMismatchException(
            setOf("table.notes", "column.users.avatar_url"),
        )

        assertEquals(
            sortedSetOf("column.users.avatar_url", "table.notes"),
            mismatch.missingIdentifiers,
        )
        assertEquals(
            "Required database schema is incomplete: column.users.avatar_url, table.notes",
            mismatch.message,
        )
    }
}
