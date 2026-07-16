package com.lestere.figurenote.server.persistence

import org.junit.AfterClass
import org.junit.BeforeClass
import org.postgresql.util.PSQLException
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaIntegrationTest {
    @Test
    fun schemaCreatesTheExactCoreTablesAndRequiredColumns() {
        connection().use { connection ->
            val tables = connection.createStatement().use { statement ->
                statement.executeQuery(
                    """
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = 'public'
                    """.trimIndent(),
                ).use { result ->
                    buildSet {
                        while (result.next()) add(result.getString("table_name"))
                    }
                }
            }

            assertEquals(
                setOf(
                    "users",
                    "password_credentials",
                    "external_identities",
                    "refresh_sessions",
                    "oauth_transactions",
                    "notes",
                    "tags",
                    "note_tags",
                    "processed_operations",
                    "note_activity_daily",
                ),
                tables,
            )
            assertTrue("avatar_url" in columns(connection, "users"))
            assertTrue("content_fingerprint" in columns(connection, "notes"))
            assertTrue("published_at" in columns(connection, "notes"))
            assertTrue("deleted_at" in columns(connection, "notes"))
            assertTrue("code_verifier" in columns(connection, "oauth_transactions"))
            assertEquals(
                setOf(
                    "owner_id",
                    "activity_date",
                    "private_edit_count",
                    "public_edit_count",
                    "created_count",
                    "published_count",
                    "updated_at",
                ),
                columns(connection, "note_activity_daily"),
            )
        }
    }

    @Test
    fun notesArePrivateByDefaultAndEntitySyncVersionsAreMonotonic() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "versions@example.com", "version-writer")
            val firstNoteId = insertNote(connection, ownerId, title = "First")
            val secondNoteId = insertNote(connection, ownerId, title = "Second")
            val tagId = insertTag(connection, ownerId, "Kotlin", "kotlin")

            connection.prepareStatement(
                """
                SELECT id, visibility, content_fingerprint, sync_version
                FROM notes
                WHERE id IN (?, ?)
                ORDER BY sync_version
                """.trimIndent(),
            ).use { statement ->
                statement.setObject(1, firstNoteId)
                statement.setObject(2, secondNoteId)
                statement.executeQuery().use { result ->
                    assertTrue(result.next())
                    assertEquals("PRIVATE", result.getString("visibility"))
                    assertEquals("a".repeat(64), result.getString("content_fingerprint"))
                    val firstVersion = result.getLong("sync_version")
                    assertTrue(firstVersion > 0)
                    assertTrue(result.next())
                    val secondVersion = result.getLong("sync_version")
                    assertTrue(secondVersion > firstVersion)

                    val tagVersion = connection.prepareStatement(
                        "SELECT sync_version FROM tags WHERE id = ?",
                    ).use { tagStatement ->
                        tagStatement.setObject(1, tagId)
                        tagStatement.executeQuery().use { tagResult ->
                            check(tagResult.next())
                            tagResult.getLong("sync_version")
                        }
                    }
                    assertTrue(tagVersion > secondVersion)
                }
            }
        }
    }

    @Test
    fun schemaEnforcesUserAndNoteContentLimits() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "limits@example.com", "limits-writer")

            assertFailsWith<PSQLException> {
                insertUser(connection, "LIMITS@example.com", "another-writer")
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                insertUser(connection, "other@example.com", "LIMITS-WRITER")
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                insertUser(connection, "short@example.com", "ab")
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                connection.prepareStatement(
                    """
                    INSERT INTO users (id, email, handle, display_name, avatar_url)
                    VALUES (?, 'avatar@example.com', 'avatar-writer', 'Avatar Writer', ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setString(2, "x".repeat(2049))
                    statement.executeUpdate()
                }
            }
            connection.rollback()

            insertNote(
                connection,
                ownerId,
                title = "x".repeat(160),
                markdown = "x".repeat(524_288),
            )
            assertFailsWith<PSQLException> {
                insertNote(connection, ownerId, title = "x".repeat(161))
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                insertNote(connection, ownerId, markdown = "x".repeat(524_289))
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                insertNote(connection, ownerId, contentFingerprint = "A".repeat(64))
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                connection.prepareStatement(
                    """
                    INSERT INTO notes (
                        id, owner_id, title, markdown, content_fingerprint, visibility, published_at
                    ) VALUES (?, ?, '', '', ?, 'PUBLIC', NULL)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setObject(2, ownerId)
                    statement.setString(3, "b".repeat(64))
                    statement.executeUpdate()
                }
            }
        }
    }

    @Test
    fun tagsAreOwnerScopedAndNoteTagRelationshipsCannotCrossOwners() {
        connection().use { connection ->
            val firstOwner = insertUser(connection, "first-owner@example.com", "first-owner")
            val secondOwner = insertUser(connection, "second-owner@example.com", "second-owner")
            val noteId = insertNote(connection, firstOwner)
            val firstTagId = insertTag(connection, firstOwner, "Kotlin", "kotlin")
            val secondTagId = insertTag(connection, secondOwner, "Kotlin", "kotlin")

            assertFailsWith<PSQLException> {
                insertTag(connection, firstOwner, "KOTLIN", "kotlin")
            }
            connection.rollback()

            assertFailsWith<PSQLException> {
                insertNoteTag(connection, firstOwner, noteId, secondTagId)
            }.also { error ->
                assertEquals("23503", error.sqlState)
            }
            connection.rollback()

            insertNoteTag(connection, firstOwner, noteId, firstTagId)
            connection.commit()
        }
    }

    @Test
    fun noteTagsRejectTheTwentyFirstTag() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "twenty-tags@example.com", "twenty-tags")
            val noteId = insertNote(connection, ownerId)
            val tagIds = (1..21).map { index ->
                insertTag(connection, ownerId, "Tag $index", "tag $index")
            }

            tagIds.take(20).forEach { tagId ->
                insertNoteTag(connection, ownerId, noteId, tagId)
            }
            connection.commit()

            val error = assertFailsWith<PSQLException> {
                insertNoteTag(connection, ownerId, noteId, tagIds.last())
            }
            assertEquals("23514", error.sqlState)
            connection.rollback()

            assertEquals(20, countRows(connection, "note_tags", "note_id", noteId))
        }
    }

    @Test
    fun refreshSessionsEnforceRotationFamilyExpiryAndRevocation() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "sessions@example.com", "session-writer")
            val familyId = UUID.randomUUID()
            val replacementHash = "b".repeat(64)

            insertRefreshSession(connection, ownerId, familyId, replacementHash)
            insertRefreshSession(
                connection = connection,
                ownerId = ownerId,
                familyId = familyId,
                tokenHash = "a".repeat(64),
                replacementTokenHash = replacementHash,
                revoked = true,
            )
            connection.commit()

            assertFailsWith<PSQLException> {
                insertRefreshSession(
                    connection = connection,
                    ownerId = ownerId,
                    familyId = UUID.randomUUID(),
                    tokenHash = "c".repeat(64),
                    replacementTokenHash = replacementHash,
                    revoked = true,
                )
                connection.commit()
            }
            connection.rollback()

            assertFailsWith<PSQLException> {
                insertRefreshSession(
                    connection = connection,
                    ownerId = ownerId,
                    familyId = familyId,
                    tokenHash = "d".repeat(64),
                    replacementTokenHash = "d".repeat(64),
                    revoked = true,
                )
            }
            connection.rollback()

            assertFailsWith<PSQLException> {
                insertRefreshSession(
                    connection = connection,
                    ownerId = ownerId,
                    familyId = familyId,
                    tokenHash = "e".repeat(64),
                    expiresInFuture = false,
                )
            }
            connection.rollback()
        }
    }

    @Test
    fun oauthTransactionsEnforceVerifierCompletionAndLinkOwnerConstraints() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "oauth@example.com", "oauth-writer")

            insertOauthTransaction(connection, ownerId, "a".repeat(64), "v".repeat(43))
            connection.commit()

            assertFailsWith<PSQLException> {
                insertOauthTransaction(connection, ownerId, "b".repeat(64), "short")
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                insertOauthTransaction(connection, UUID.randomUUID(), "c".repeat(64), "v".repeat(43))
            }
            connection.rollback()
            assertFailsWith<PSQLException> {
                connection.prepareStatement(
                    """
                    INSERT INTO oauth_transactions (
                        id, state_hash, nonce, code_verifier, completion_challenge,
                        return_uri, completion_code_hash, expires_at
                    ) VALUES (?, ?, 'nonce', ?, 'challenge', 'figurenote://oauth', ?, now() + interval '10 minutes')
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setString(2, "d".repeat(64))
                    statement.setString(3, "v".repeat(43))
                    statement.setString(4, "e".repeat(64))
                    statement.executeUpdate()
                }
            }
        }
    }

    @Test
    fun activityCountersAreExactAndNonNegative() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "activity@example.com", "activity-writer")
            connection.prepareStatement(
                "INSERT INTO note_activity_daily (owner_id, activity_date) VALUES (?, CURRENT_DATE)",
            ).use { statement ->
                statement.setObject(1, ownerId)
                statement.executeUpdate()
            }
            connection.commit()

            val counterColumns = listOf(
                "private_edit_count",
                "public_edit_count",
                "created_count",
                "published_count",
            )
            counterColumns.forEach { column ->
                assertFailsWith<PSQLException> {
                    connection.prepareStatement(
                        "UPDATE note_activity_daily SET $column = -1 WHERE owner_id = ?",
                    ).use { statement ->
                        statement.setObject(1, ownerId)
                        statement.executeUpdate()
                    }
                }
                connection.rollback()
            }
        }
    }

    @Test
    fun publicIndexesOnlyContainVisibleNonDeletedNotes() {
        connection().use { connection ->
            val definitions = connection.createStatement().use { statement ->
                statement.executeQuery(
                    """
                    SELECT indexname, indexdef
                    FROM pg_indexes
                    WHERE schemaname = 'public'
                      AND tablename = 'notes'
                      AND indexname LIKE 'notes_public_%'
                    """.trimIndent(),
                ).use { result ->
                    buildMap {
                        while (result.next()) {
                            put(result.getString("indexname"), result.getString("indexdef").lowercase())
                        }
                    }
                }
            }

            assertEquals(
                setOf("notes_public_feed_idx", "notes_public_author_idx"),
                definitions.keys,
            )
            definitions.values.forEach { definition ->
                assertTrue(definition.contains("visibility"))
                assertTrue(definition.contains("'public'"))
                assertTrue(definition.contains("deleted_at is null"))
                assertFalse(definition.contains("'private'"))
            }
        }
    }

    @Test
    fun processedOperationIdsAreIdempotentPerOwner() {
        connection().use { connection ->
            val firstOwner = insertUser(connection, "first-operation@example.com", "first-operation")
            val secondOwner = insertUser(connection, "second-operation@example.com", "second-operation")
            val operationId = UUID.randomUUID()

            insertProcessedOperation(connection, firstOwner, operationId)
            insertProcessedOperation(connection, secondOwner, operationId)
            connection.commit()

            assertFailsWith<PSQLException> {
                insertProcessedOperation(connection, firstOwner, operationId)
            }
        }
    }

    private fun columns(connection: Connection, table: String): Set<String> =
        connection.prepareStatement(
            """
            SELECT column_name
            FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = ?
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, table)
            statement.executeQuery().use { result ->
                buildSet {
                    while (result.next()) add(result.getString("column_name"))
                }
            }
        }

    private fun insertUser(connection: Connection, email: String, handle: String): UUID {
        val id = UUID.randomUUID()
        connection.prepareStatement(
            "INSERT INTO users (id, email, handle, display_name) VALUES (?, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, id)
            statement.setString(2, email)
            statement.setString(3, handle)
            statement.setString(4, "Quiet Writer")
            statement.executeUpdate()
        }
        connection.commit()
        return id
    }

    private fun insertNote(
        connection: Connection,
        ownerId: UUID,
        title: String = "A note",
        markdown: String = "Text",
        contentFingerprint: String = "a".repeat(64),
    ): UUID {
        val id = UUID.randomUUID()
        connection.prepareStatement(
            """
            INSERT INTO notes (id, owner_id, title, markdown, content_fingerprint)
            VALUES (?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, id)
            statement.setObject(2, ownerId)
            statement.setString(3, title)
            statement.setString(4, markdown)
            statement.setString(5, contentFingerprint)
            statement.executeUpdate()
        }
        connection.commit()
        return id
    }

    private fun insertTag(
        connection: Connection,
        ownerId: UUID,
        name: String,
        normalizedName: String,
    ): UUID {
        val id = UUID.randomUUID()
        connection.prepareStatement(
            """
            INSERT INTO tags (id, owner_id, name, normalized_name)
            VALUES (?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, id)
            statement.setObject(2, ownerId)
            statement.setString(3, name)
            statement.setString(4, normalizedName)
            statement.executeUpdate()
        }
        connection.commit()
        return id
    }

    private fun insertNoteTag(connection: Connection, ownerId: UUID, noteId: UUID, tagId: UUID) {
        connection.prepareStatement(
            "INSERT INTO note_tags (owner_id, note_id, tag_id) VALUES (?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, ownerId)
            statement.setObject(2, noteId)
            statement.setObject(3, tagId)
            statement.executeUpdate()
        }
    }

    private fun insertRefreshSession(
        connection: Connection,
        ownerId: UUID,
        familyId: UUID,
        tokenHash: String,
        replacementTokenHash: String? = null,
        revoked: Boolean = false,
        expiresInFuture: Boolean = true,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO refresh_sessions (
                id, user_id, family_id, token_hash, replacement_token_hash, expires_at, revoked_at
            ) VALUES (
                ?, ?, ?, ?, ?,
                now() + CASE WHEN ? THEN interval '1 day' ELSE interval '-1 day' END,
                CASE WHEN ? THEN now() ELSE NULL END
            )
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, ownerId)
            statement.setObject(3, familyId)
            statement.setString(4, tokenHash)
            statement.setString(5, replacementTokenHash)
            statement.setBoolean(6, expiresInFuture)
            statement.setBoolean(7, revoked)
            statement.executeUpdate()
        }
    }

    private fun insertOauthTransaction(
        connection: Connection,
        linkUserId: UUID,
        stateHash: String,
        codeVerifier: String,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO oauth_transactions (
                id, state_hash, nonce, code_verifier, completion_challenge,
                return_uri, link_user_id, expires_at
            ) VALUES (?, ?, 'nonce', ?, 'challenge', 'figurenote://oauth', ?, now() + interval '10 minutes')
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setString(2, stateHash)
            statement.setString(3, codeVerifier)
            statement.setObject(4, linkUserId)
            statement.executeUpdate()
        }
    }

    private fun insertProcessedOperation(connection: Connection, ownerId: UUID, operationId: UUID) {
        connection.prepareStatement(
            """
            INSERT INTO processed_operations (owner_id, operation_id, response_json)
            VALUES (?, ?, '{}'::jsonb)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, ownerId)
            statement.setObject(2, operationId)
            statement.executeUpdate()
        }
    }

    private fun countRows(connection: Connection, table: String, column: String, id: UUID): Int =
        connection.prepareStatement("SELECT count(*) FROM $table WHERE $column = ?").use { statement ->
            statement.setObject(1, id)
            statement.executeQuery().use { result ->
                check(result.next())
                result.getInt(1)
            }
        }

    private fun connection(): Connection = DriverManager.getConnection(
        postgres.jdbcUrl,
        postgres.username,
        postgres.password,
    ).apply {
        autoCommit = false
    }

    companion object {
        private val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")

        @JvmStatic
        @BeforeClass
        fun startDatabase() {
            postgres.start()
            val schema = checkNotNull(
                SchemaIntegrationTest::class.java.getResource("/schema.sql"),
            ) { "schema.sql is missing" }.readText()
            DriverManager.getConnection(
                postgres.jdbcUrl,
                postgres.username,
                postgres.password,
            ).use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute(schema)
                }
            }
        }

        @JvmStatic
        @AfterClass
        fun stopDatabase() {
            postgres.stop()
        }
    }
}
