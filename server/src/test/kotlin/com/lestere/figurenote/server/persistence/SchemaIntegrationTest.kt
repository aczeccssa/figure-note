package com.lestere.figurenote.server.persistence

import org.junit.AfterClass
import org.junit.BeforeClass
import org.postgresql.util.PSQLException
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
    fun userHandleAndDisplayNameBoundariesAreEnforced() {
        connection().use { connection ->
            insertUser(connection, "three-handle@example.com", "abc", displayName = "x")
            insertUser(
                connection,
                "thirty-handle@example.com",
                "a" + "b".repeat(28) + "z",
                displayName = "x".repeat(80),
            )

            listOf(
                Triple("short-handle@example.com", "ab", "Valid Name") to "users_handle_format",
                Triple("leading-hyphen@example.com", "-invalid", "Valid Name") to "users_handle_format",
                Triple("trailing-hyphen@example.com", "invalid-", "Valid Name") to "users_handle_format",
                Triple("underscore-handle@example.com", "invalid_name", "Valid Name") to "users_handle_format",
                Triple("uppercase-handle@example.com", "Invalid", "Valid Name") to "users_handle_format",
                Triple("empty-display@example.com", "empty-display", "") to "users_display_name_length",
            ).forEach { (values, constraint) ->
                val (email, handle, displayName) = values
                assertSqlViolation("23514", constraint) {
                    insertUser(connection, email, handle, displayName)
                }
                connection.rollback()
            }

            assertSqlViolation("22001", null) {
                insertUser(connection, "long-handle@example.com", "a".repeat(31))
            }
            connection.rollback()
            assertSqlViolation("22001", null) {
                insertUser(
                    connection,
                    "long-display@example.com",
                    "long-display",
                    displayName = "x".repeat(81),
                )
            }
            connection.rollback()
        }
    }

    @Test
    fun emailsAreStoredCanonicallyAndUniquely() {
        connection().use { connection ->
            insertUser(connection, "canonical@example.com", "canonical-email")

            listOf(
                "UPPERCASE@example.net",
                "padded@example.net ",
                " padded@example.net",
                "",
                "   ",
            ).forEachIndexed { index, invalidEmail ->
                assertSqlViolation("23514", "users_email_canonical") {
                    insertUser(connection, invalidEmail, "invalid-email-$index")
                }
                connection.rollback()
            }

            assertSqlViolation("23505", "users_email_unique") {
                insertUser(connection, "canonical@example.com", "duplicate-email")
            }
            connection.rollback()
        }
    }

    @Test
    fun passwordCredentialsAcceptOnlyArgon2idVersion19Encodings() {
        connection().use { connection ->
            val unpaddedOwner = insertUser(connection, "argon-unpadded@example.com", "argon-unpadded")
            insertPasswordCredential(
                connection,
                unpaddedOwner,
                "\$argon2id\$v=19\$m=65536,t=3,p=1\$c2FsdC1ieXRlcw\$YWJjZGVmZ2hpamtsbW5vcA",
            )
            connection.commit()

            val paddedOwner = insertUser(connection, "argon-padded@example.com", "argon-padded")
            insertPasswordCredential(
                connection,
                paddedOwner,
                "\$argon2id\$v=19\$m=65536,t=3,p=1\$c2FsdA==\$aGFzaA==",
            )
            connection.commit()

            val invalidHashes = listOf(
                "",
                "plaintext-password",
                "\$2b\$12\$abcdefghijklmnopqrstuv012345678901234567890123456789",
                "\$argon2id\$v=16\$m=65536,t=3,p=1\$c2FsdA\$aGFzaA",
                "\$argon2id\$v=19\$m=not-a-number,t=3,p=1\$c2FsdA\$aGFzaA",
                "\$argon2id\$v=19\$m=65536,t=3,p=1\$c2FsdA",
                "\$argon2id\$v=19\$m=0,t=3,p=1\$c2FsdA\$aGFzaA",
                "\$argon2id\$v=19\$m=65536,t=0,p=1\$c2FsdA\$aGFzaA",
                "\$argon2id\$v=19\$m=65536,t=3,p=0\$c2FsdA\$aGFzaA",
            )
            invalidHashes.forEachIndexed { index, invalidHash ->
                val ownerId = insertUser(
                    connection,
                    "invalid-argon-$index@example.com",
                    "invalid-argon-$index",
                )
                assertSqlViolation("23514", "password_credentials_argon2id_format") {
                    insertPasswordCredential(connection, ownerId, invalidHash)
                }
                connection.rollback()
            }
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
                SELECT id, visibility, content_fingerprint, revision, sync_version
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
                    assertEquals(0L, result.getLong("revision"))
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
    fun noteRevisionSyncVersionAndFingerprintConstraintsAreEnforced() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "note-versions@example.com", "note-versions")
            insertVersionedNote(
                connection,
                ownerId,
                revision = 0,
                syncVersion = 1,
                contentFingerprint = "0".repeat(64),
            )
            connection.commit()

            listOf(
                Triple(-1L, 1L, "a".repeat(64)) to "notes_revision_non_negative",
                Triple(0L, 0L, "a".repeat(64)) to "notes_sync_version_positive",
                Triple(0L, 1L, "a".repeat(63)) to "notes_content_fingerprint_format",
                Triple(0L, 1L, "A".repeat(64)) to "notes_content_fingerprint_format",
                Triple(0L, 1L, "g".repeat(64)) to "notes_content_fingerprint_format",
            ).forEach { (values, constraint) ->
                val (revision, syncVersion, fingerprint) = values
                assertSqlViolation("23514", constraint) {
                    insertVersionedNote(connection, ownerId, revision, syncVersion, fingerprint)
                }
                connection.rollback()
            }

            assertSqlViolation("22001", null) {
                insertVersionedNote(connection, ownerId, 0, 1, "a".repeat(65))
            }
            connection.rollback()
        }
    }

    @Test
    fun schemaEnforcesUserAndNoteContentLimits() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "limits@example.com", "limits-writer")

            assertSqlViolation("23514", "users_email_canonical") {
                insertUser(connection, "LIMITS@example.com", "another-writer")
            }
            connection.rollback()
            assertSqlViolation("23514", "users_handle_format") {
                insertUser(connection, "other@example.com", "LIMITS-WRITER")
            }
            connection.rollback()
            assertSqlViolation("23514", "users_handle_format") {
                insertUser(connection, "short@example.com", "ab")
            }
            connection.rollback()
            assertSqlViolation("22001", null) {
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
            assertSqlViolation("22001", null) {
                insertNote(connection, ownerId, title = "x".repeat(161))
            }
            connection.rollback()
            assertSqlViolation("23514", "notes_markdown_size") {
                insertNote(connection, ownerId, markdown = "x".repeat(524_289))
            }
            connection.rollback()
            assertSqlViolation("23514", "notes_content_fingerprint_format") {
                insertNote(connection, ownerId, contentFingerprint = "A".repeat(64))
            }
            connection.rollback()
            assertSqlViolation("23514", "notes_publication_time") {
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
    fun markdownLimitCountsUtf8Bytes() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "utf8-limit@example.com", "utf8-limit")
            val twoByteUnit = "\u00e9"
            val atLimit = twoByteUnit.repeat(262_144)
            val overLimit = twoByteUnit.repeat(262_145)

            assertEquals(524_288, atLimit.toByteArray(Charsets.UTF_8).size)
            assertEquals(524_290, overLimit.toByteArray(Charsets.UTF_8).size)
            insertNote(connection, ownerId, markdown = atLimit)

            assertSqlViolation("23514", "notes_markdown_size") {
                insertNote(connection, ownerId, markdown = overLimit)
            }
            connection.rollback()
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

            assertSqlViolation("23505", "tags_owner_normalized_name_unique") {
                insertTag(connection, firstOwner, "KOTLIN", "kotlin")
            }
            connection.rollback()

            assertSqlViolation("23503", "note_tags_tag_id_owner_id_fkey") {
                insertNoteTag(connection, firstOwner, noteId, secondTagId)
            }
            connection.rollback()

            assertSqlViolation("23503", "note_tags_note_id_owner_id_fkey") {
                insertNoteTag(connection, secondOwner, noteId, secondTagId)
            }
            connection.rollback()

            insertNoteTag(connection, firstOwner, noteId, firstTagId)
            connection.commit()
        }
    }

    @Test
    fun tombstonedTagReleasesTheOwnerNormalizedName() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "tag-reuse@example.com", "tag-reuse")
            val tombstonedTagId = insertTag(connection, ownerId, "Kotlin", "kotlin")
            connection.prepareStatement(
                "UPDATE tags SET deleted_at = now() WHERE id = ? AND owner_id = ?",
            ).use { statement ->
                statement.setObject(1, tombstonedTagId)
                statement.setObject(2, ownerId)
                assertEquals(1, statement.executeUpdate())
            }
            connection.commit()

            insertTag(connection, ownerId, "Kotlin", "kotlin")

            connection.prepareStatement(
                "SELECT count(*) FROM tags WHERE owner_id = ? AND normalized_name = 'kotlin'",
            ).use { statement ->
                statement.setObject(1, ownerId)
                statement.executeQuery().use { result ->
                    assertTrue(result.next())
                    assertEquals(2, result.getInt(1))
                }
            }
        }
    }

    @Test
    fun tagNormalizedNameIsDerivedFromTheTrimmedCasePreservingName() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "tag-canonical@example.com", "tag-canonical")
            insertTag(connection, ownerId, "Kotlin", "kotlin")
            insertTag(connection, ownerId, "X", "x")
            insertTag(connection, ownerId, "N".repeat(32), "n".repeat(32))

            listOf("", "   ", " Kotlin ").forEachIndexed { index, invalidName ->
                assertSqlViolation("23514", "tags_name_canonical") {
                    insertVersionedTag(
                        connection,
                        ownerId,
                        TagValues(
                            name = invalidName,
                            normalizedName = invalidName.trim().lowercase(),
                            revision = 0,
                            syncVersion = 1,
                        ),
                    )
                }
                connection.rollback()
            }

            assertSqlViolation("23514", "tags_normalized_name_matches_name") {
                insertVersionedTag(
                    connection,
                    ownerId,
                    TagValues(
                        name = "Compose",
                        normalizedName = "kotlin",
                        revision = 0,
                        syncVersion = 1,
                    ),
                )
            }
            connection.rollback()
        }
    }

    @Test
    fun tagNameNormalizationRevisionAndSyncBoundariesAreEnforced() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "tag-limits@example.com", "tag-limits")
            insertTag(connection, ownerId, "x", "x")
            insertTag(connection, ownerId, "n".repeat(32), "n".repeat(32))

            listOf(
                TagValues(name = "", normalizedName = "", revision = 0, syncVersion = 1) to
                    "tags_name_canonical",
                TagValues(name = "Valid", normalizedName = "", revision = 0, syncVersion = 1) to
                    "tags_normalized_name_matches_name",
                TagValues(name = "Valid", normalizedName = "Not-Normalized", revision = 0, syncVersion = 1) to
                    "tags_normalized_name_matches_name",
                TagValues(name = "Valid", normalizedName = " padded ", revision = 0, syncVersion = 1) to
                    "tags_normalized_name_matches_name",
                TagValues(name = "Valid", normalizedName = "valid", revision = -1, syncVersion = 1) to
                    "tags_revision_non_negative",
                TagValues(name = "Valid", normalizedName = "valid", revision = 0, syncVersion = 0) to
                    "tags_sync_version_positive",
            ).forEach { (values, constraint) ->
                assertSqlViolation("23514", constraint) {
                    insertVersionedTag(connection, ownerId, values)
                }
                connection.rollback()
            }

            listOf(
                TagValues(name = "n".repeat(33), normalizedName = "name-too-long", revision = 0, syncVersion = 1),
                TagValues(name = "Valid", normalizedName = "n".repeat(33), revision = 0, syncVersion = 1),
            ).forEach { values ->
                assertSqlViolation("22001", null) {
                    insertVersionedTag(connection, ownerId, values)
                }
                connection.rollback()
            }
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

            assertSqlViolation("23514", "note_tags_max_20") {
                insertNoteTag(connection, ownerId, noteId, tagIds.last())
            }
            connection.rollback()

            assertEquals(20, countRows(connection, "note_tags", "note_id", noteId))
        }
    }

    @Test
    fun concurrentTwentiethTagInsertAllowsExactlyOneWinner() {
        val (ownerId, noteId, racingTagIds) = connection().use { setup ->
            val seededOwnerId = insertUser(setup, "tag-race@example.com", "tag-race")
            val seededNoteId = insertNote(setup, seededOwnerId)
            val tagIds = (1..21).map { index ->
                insertTag(setup, seededOwnerId, "Race Tag $index", "race tag $index")
            }
            tagIds.take(19).forEach { tagId ->
                insertNoteTag(setup, seededOwnerId, seededNoteId, tagId)
            }
            setup.commit()
            Triple(seededOwnerId, seededNoteId, tagIds.takeLast(2))
        }

        val outcomes = runBlockedNoteTagRace(noteId, "insert") { racingConnection, racer ->
            insertNoteTag(racingConnection, ownerId, noteId, racingTagIds[racer])
        }

        assertSingleTagLimitWinner(outcomes)
        connection().use { verification ->
            assertEquals(20, countRows(verification, "note_tags", "note_id", noteId))
        }
    }

    @Test
    fun movingATagToAFullNoteFailsWithoutChangingEitherNote() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "tag-move-full@example.com", "tag-move-full")
            val targetNoteId = insertNote(connection, ownerId, title = "Target")
            val sourceNoteId = insertNote(connection, ownerId, title = "Source")
            val tagIds = (1..21).map { index ->
                insertTag(connection, ownerId, "Move Tag $index", "move tag $index")
            }
            tagIds.take(20).forEach { tagId ->
                insertNoteTag(connection, ownerId, targetNoteId, tagId)
            }
            insertNoteTag(connection, ownerId, sourceNoteId, tagIds.last())
            connection.commit()

            assertSqlViolation("23514", "note_tags_max_20") {
                moveNoteTag(connection, ownerId, sourceNoteId, targetNoteId, tagIds.last())
            }
            connection.rollback()

            assertEquals(20, countRows(connection, "note_tags", "note_id", targetNoteId))
            assertEquals(1, countRows(connection, "note_tags", "note_id", sourceNoteId))
        }
    }

    @Test
    fun concurrentTagMovesToTwentiethSlotAllowExactlyOneWinner() {
        val setup = connection().use { setup ->
            val ownerId = insertUser(setup, "tag-move-race@example.com", "tag-move-race")
            val targetNoteId = insertNote(setup, ownerId, title = "Target")
            val sourceNoteIds = listOf(
                insertNote(setup, ownerId, title = "Source 1"),
                insertNote(setup, ownerId, title = "Source 2"),
            )
            val tagIds = (1..21).map { index ->
                insertTag(setup, ownerId, "Moving Race Tag $index", "moving race tag $index")
            }
            tagIds.take(19).forEach { tagId ->
                insertNoteTag(setup, ownerId, targetNoteId, tagId)
            }
            sourceNoteIds.indices.forEach { index ->
                insertNoteTag(setup, ownerId, sourceNoteIds[index], tagIds[19 + index])
            }
            setup.commit()
            TagMoveRaceSetup(ownerId, targetNoteId, sourceNoteIds, tagIds.takeLast(2))
        }

        val outcomes = runBlockedNoteTagRace(setup.targetNoteId, "update") { racingConnection, racer ->
            moveNoteTag(
                racingConnection,
                setup.ownerId,
                setup.sourceNoteIds[racer],
                setup.targetNoteId,
                setup.tagIds[racer],
            )
        }

        assertSingleTagLimitWinner(outcomes)
        connection().use { verification ->
            assertEquals(20, countRows(verification, "note_tags", "note_id", setup.targetNoteId))
            assertEquals(
                1,
                setup.sourceNoteIds.sumOf { noteId ->
                    countRows(verification, "note_tags", "note_id", noteId)
                },
            )
        }
    }

    @Test
    fun refreshSessionsEnforceRotationFamilyExpiryAndRevocation() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "sessions@example.com", "session-writer")
            val familyId = UUID.randomUUID()
            val replacementHash = "b".repeat(64)

            insertRefreshSession(
                connection,
                ownerId,
                familyId,
                replacementHash,
                createdAt = "2026-07-16T10:01:00Z",
            )
            insertRefreshSession(
                connection = connection,
                ownerId = ownerId,
                familyId = familyId,
                tokenHash = "a".repeat(64),
                replacementTokenHash = replacementHash,
                revoked = true,
                createdAt = "2026-07-16T10:00:00Z",
            )
            connection.commit()

            assertSqlViolation("23505", "refresh_sessions_token_hash_key") {
                insertRefreshSession(
                    connection = connection,
                    ownerId = ownerId,
                    familyId = UUID.randomUUID(),
                    tokenHash = replacementHash,
                )
            }
            connection.rollback()

            assertSqlViolation("23503", "refresh_sessions_replacement_family_fk") {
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

            assertSqlViolation("23514", "refresh_sessions_replacement_differs") {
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

            assertSqlViolation("23514", "refresh_sessions_expiry") {
                insertRefreshSession(
                    connection = connection,
                    ownerId = ownerId,
                    familyId = familyId,
                    tokenHash = "e".repeat(64),
                    expiresInFuture = false,
                )
            }
            connection.rollback()

            listOf("c".repeat(63), "C".repeat(64), "g".repeat(64)).forEach { hash ->
                assertSqlViolation("23514", "refresh_sessions_hash_format") {
                    insertRefreshSession(
                        connection,
                        ownerId,
                        familyId,
                        tokenHash = hash,
                    )
                }
                connection.rollback()
            }

            assertSqlViolation("23514", "refresh_sessions_replacement_is_revoked") {
                insertRefreshSession(
                    connection,
                    ownerId,
                    familyId,
                    tokenHash = "1".repeat(64),
                    replacementTokenHash = replacementHash,
                    revoked = false,
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "refresh_sessions_hash_format") {
                insertRefreshSession(
                    connection,
                    ownerId,
                    familyId,
                    tokenHash = "2".repeat(64),
                    replacementTokenHash = "G".repeat(64),
                    revoked = true,
                )
            }
            connection.rollback()
            assertSqlViolation("23503", "refresh_sessions_replacement_family_fk") {
                insertRefreshSession(
                    connection,
                    ownerId,
                    familyId,
                    tokenHash = "3".repeat(64),
                    replacementTokenHash = "9".repeat(64),
                    revoked = true,
                )
                connection.commit()
            }
            connection.rollback()

            listOf(
                "last_used_at" to "refresh_sessions_usage_time",
                "revoked_at" to "refresh_sessions_revocation_time",
            ).forEachIndexed { index, (timestampColumn, constraint) ->
                assertSqlViolation("23514", constraint) {
                    insertRefreshSessionWithPastTimestamp(
                        connection,
                        ownerId,
                        familyId,
                        tokenHash = (index + 4).toString().repeat(64),
                        timestampColumn = timestampColumn,
                    )
                }
                connection.rollback()
            }
        }
    }

    @Test
    fun refreshRotationFormsASingleStrictlyForwardAcyclicChain() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "refresh-chain@example.com", "refresh-chain")

            val validFamily = UUID.randomUUID()
            val validPredecessor = refreshHash(101)
            val validReplacement = refreshHash(102)
            insertRefreshSession(
                connection,
                ownerId,
                validFamily,
                validPredecessor,
                createdAt = "2026-07-16T10:00:00Z",
            )
            connection.commit()

            insertRefreshSession(
                connection,
                ownerId,
                validFamily,
                validReplacement,
                createdAt = "2026-07-16T10:01:00Z",
            )
            connection.prepareStatement(
                """
                UPDATE refresh_sessions
                SET replacement_token_hash = ?, revoked_at = CAST(? AS TIMESTAMPTZ)
                WHERE user_id = ? AND family_id = ? AND token_hash = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, validReplacement)
                statement.setString(2, "2026-07-16T10:00:30Z")
                statement.setObject(3, ownerId)
                statement.setObject(4, validFamily)
                statement.setString(5, validPredecessor)
                assertEquals(1, statement.executeUpdate())
            }
            connection.commit()

            val fanInFamily = UUID.randomUUID()
            val fanInReplacement = refreshHash(103)
            insertRefreshSession(
                connection,
                ownerId,
                fanInFamily,
                fanInReplacement,
                createdAt = "2026-07-16T11:02:00Z",
            )
            insertRefreshSession(
                connection,
                ownerId,
                fanInFamily,
                refreshHash(104),
                replacementTokenHash = fanInReplacement,
                revoked = true,
                createdAt = "2026-07-16T11:00:00Z",
            )
            connection.commit()
            assertSqlViolation("23505", "refresh_sessions_replacement_predecessor_unique") {
                insertRefreshSession(
                    connection,
                    ownerId,
                    fanInFamily,
                    refreshHash(105),
                    replacementTokenHash = fanInReplacement,
                    revoked = true,
                    createdAt = "2026-07-16T11:01:00Z",
                )
            }
            connection.rollback()

            val reverseFamily = UUID.randomUUID()
            val olderReplacement = refreshHash(106)
            insertRefreshSession(
                connection,
                ownerId,
                reverseFamily,
                olderReplacement,
                createdAt = "2026-07-16T12:00:00Z",
            )
            insertRefreshSession(
                connection,
                ownerId,
                reverseFamily,
                refreshHash(107),
                replacementTokenHash = olderReplacement,
                revoked = true,
                createdAt = "2026-07-16T12:01:00Z",
            )
            assertSqlViolation("23514", "refresh_sessions_replacement_newer") {
                connection.commit()
            }
            connection.rollback()

            val cycleFamily = UUID.randomUUID()
            val cycleA = refreshHash(108)
            val cycleB = refreshHash(109)
            insertRefreshSession(
                connection,
                ownerId,
                cycleFamily,
                cycleA,
                replacementTokenHash = cycleB,
                revoked = true,
                createdAt = "2026-07-16T13:00:00Z",
            )
            insertRefreshSession(
                connection,
                ownerId,
                cycleFamily,
                cycleB,
                replacementTokenHash = cycleA,
                revoked = true,
                createdAt = "2026-07-16T13:01:00Z",
            )
            assertSqlViolation("23514", "refresh_sessions_replacement_cycle") {
                connection.commit()
            }
            connection.rollback()
        }
    }

    @Test
    fun refreshSessionFamilyRejectsDisconnectedTerminalRowsAtCommit() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "refresh-disconnected@example.com", "refresh-disconnected")
            val familyId = UUID.randomUUID()

            insertRefreshSession(connection, ownerId, familyId, refreshHash(110))
            insertRefreshSession(connection, ownerId, familyId, refreshHash(111))

            assertSqlViolation("23514", "refresh_sessions_family_single_chain") {
                connection.commit()
            }
            connection.rollback()
        }
    }

    @Test
    fun oauthTransactionsEnforceHashNonceVerifierExpiryCompletionAndLinkConstraints() {
        connection().use { connection ->
            val ownerId = insertUser(connection, "oauth@example.com", "oauth-writer")

            insertOauthTransaction(connection, ownerId, "a".repeat(64), "v".repeat(43))
            insertOauthTransaction(connection, ownerId, "b".repeat(64), "v".repeat(128))
            insertOauthTransactionWithLifecycle(
                connection = connection,
                linkUserId = ownerId,
                stateHash = "c".repeat(64),
                codeVerifier = "v".repeat(43),
                completionCodeHash = "d".repeat(64),
                completed = true,
            )
            connection.commit()

            assertSqlViolation("23505", "oauth_transactions_state_hash_key") {
                insertOauthTransaction(connection, ownerId, "a".repeat(64), "v".repeat(43))
            }
            connection.rollback()
            assertSqlViolation("23505", "oauth_transactions_completion_code_hash_key") {
                insertOauthTransactionWithLifecycle(
                    connection = connection,
                    linkUserId = ownerId,
                    stateHash = "4".repeat(64),
                    codeVerifier = "v".repeat(43),
                    completionCodeHash = "d".repeat(64),
                    completed = true,
                )
            }
            connection.rollback()

            listOf("e".repeat(63), "E".repeat(64), "g".repeat(64)).forEach { stateHash ->
                assertSqlViolation("23514", "oauth_transactions_hash_format") {
                    insertOauthTransaction(connection, ownerId, stateHash, "v".repeat(43))
                }
                connection.rollback()
            }
            assertSqlViolation("23514", "oauth_transactions_nonce_not_blank") {
                insertOauthTransactionWithLifecycle(
                    connection,
                    ownerId,
                    "e".repeat(64),
                    codeVerifier = "v".repeat(43),
                    nonce = "",
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "oauth_transactions_challenge_not_blank") {
                insertOauthTransactionWithLifecycle(
                    connection = connection,
                    linkUserId = ownerId,
                    stateHash = "5".repeat(64),
                    codeVerifier = "v".repeat(43),
                    completionChallenge = "",
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "oauth_transactions_return_uri_not_blank") {
                insertOauthTransactionWithLifecycle(
                    connection = connection,
                    linkUserId = ownerId,
                    stateHash = "5".repeat(64),
                    codeVerifier = "v".repeat(43),
                    returnUri = "",
                )
            }
            connection.rollback()
            listOf("", "short", "!".repeat(43)).forEachIndexed { index, verifier ->
                assertSqlViolation("23514", "oauth_transactions_verifier_format") {
                    insertOauthTransaction(
                        connection,
                        ownerId,
                        (index + 6).toString().repeat(64),
                        verifier,
                    )
                }
                connection.rollback()
            }
            assertSqlViolation("23503", "oauth_transactions_link_user_id_fkey") {
                insertOauthTransaction(connection, UUID.randomUUID(), "8".repeat(64), "v".repeat(43))
            }
            connection.rollback()

            listOf("f".repeat(63), "F".repeat(64), "g".repeat(64)).forEach { hash ->
                assertSqlViolation("23514", "oauth_transactions_hash_format") {
                    insertOauthTransactionWithLifecycle(
                        connection,
                        ownerId,
                        "9".repeat(64),
                        codeVerifier = "v".repeat(43),
                        completionCodeHash = hash,
                        completed = true,
                    )
                }
                connection.rollback()
            }
            assertSqlViolation("23514", "oauth_transactions_completion_state") {
                insertOauthTransactionWithLifecycle(
                    connection,
                    ownerId,
                    "c".repeat(63) + "d",
                    codeVerifier = "v".repeat(43),
                    completionCodeHash = "e".repeat(64),
                    completed = false,
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "oauth_transactions_completion_state") {
                insertOauthTransactionWithLifecycle(
                    connection,
                    ownerId,
                    "d".repeat(63) + "e",
                    codeVerifier = "v".repeat(43),
                    completionCodeHash = null,
                    completed = true,
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "oauth_transactions_expiry") {
                insertOauthTransactionWithLifecycle(
                    connection,
                    ownerId,
                    "e".repeat(63) + "f",
                    codeVerifier = "v".repeat(43),
                    expiresInFuture = false,
                )
            }
            connection.rollback()
            assertSqlViolation("23514", "oauth_transactions_completion_time") {
                insertOauthTransactionWithLifecycle(
                    connection,
                    ownerId,
                    "f".repeat(63) + "0",
                    codeVerifier = "v".repeat(43),
                    completionCodeHash = "0".repeat(64),
                    completed = true,
                    completedBeforeCreation = true,
                )
            }
            connection.rollback()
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
                assertSqlViolation("23514", "note_activity_daily_counts_non_negative") {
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
            val predicates = connection.createStatement().use { statement ->
                statement.executeQuery(
                    """
                    SELECT index_class.relname AS index_name,
                           pg_get_expr(index_metadata.indpred, index_metadata.indrelid) AS predicate
                    FROM pg_index AS index_metadata
                    JOIN pg_class AS index_class ON index_class.oid = index_metadata.indexrelid
                    JOIN pg_class AS table_class ON table_class.oid = index_metadata.indrelid
                    JOIN pg_namespace AS namespace ON namespace.oid = table_class.relnamespace
                    WHERE namespace.nspname = 'public'
                      AND table_class.relname = 'notes'
                      AND index_class.relname LIKE 'notes_public_%'
                    """.trimIndent(),
                ).use { result ->
                    buildMap {
                        while (result.next()) {
                            put(result.getString("index_name"), result.getString("predicate"))
                        }
                    }
                }
            }

            assertEquals(
                setOf("notes_public_feed_idx", "notes_public_author_idx"),
                predicates.keys,
            )
            predicates.values.forEach { predicate ->
                val normalized = normalizePublicPredicate(predicate)
                assertFalse(Regex("\\bor\\b").containsMatchIn(normalized))
                assertEquals("visibility = 'public' and deleted_at is null", normalized)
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

            assertSqlViolation("23505", "processed_operations_pkey") {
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

    private fun insertUser(
        connection: Connection,
        email: String,
        handle: String,
        displayName: String = "Quiet Writer",
    ): UUID {
        val id = UUID.randomUUID()
        connection.prepareStatement(
            "INSERT INTO users (id, email, handle, display_name) VALUES (?, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, id)
            statement.setString(2, email)
            statement.setString(3, handle)
            statement.setString(4, displayName)
            statement.executeUpdate()
        }
        connection.commit()
        return id
    }

    private fun insertPasswordCredential(connection: Connection, ownerId: UUID, passwordHash: String) {
        connection.prepareStatement(
            "INSERT INTO password_credentials (user_id, password_hash) VALUES (?, ?)",
        ).use { statement ->
            statement.setObject(1, ownerId)
            statement.setString(2, passwordHash)
            statement.executeUpdate()
        }
    }

    private fun insertVersionedNote(
        connection: Connection,
        ownerId: UUID,
        revision: Long,
        syncVersion: Long,
        contentFingerprint: String,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO notes (
                id, owner_id, title, markdown, content_fingerprint, revision, sync_version
            ) VALUES (?, ?, '', '', ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, ownerId)
            statement.setString(3, contentFingerprint)
            statement.setLong(4, revision)
            statement.setLong(5, syncVersion)
            statement.executeUpdate()
        }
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

    private data class TagValues(
        val name: String,
        val normalizedName: String,
        val revision: Long,
        val syncVersion: Long,
    )

    private fun insertVersionedTag(connection: Connection, ownerId: UUID, values: TagValues) {
        connection.prepareStatement(
            """
            INSERT INTO tags (
                id, owner_id, name, normalized_name, revision, sync_version
            ) VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, ownerId)
            statement.setString(3, values.name)
            statement.setString(4, values.normalizedName)
            statement.setLong(5, values.revision)
            statement.setLong(6, values.syncVersion)
            statement.executeUpdate()
        }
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

    private fun moveNoteTag(
        connection: Connection,
        ownerId: UUID,
        sourceNoteId: UUID,
        targetNoteId: UUID,
        tagId: UUID,
    ) {
        connection.prepareStatement(
            """
            UPDATE note_tags
            SET note_id = ?
            WHERE owner_id = ? AND note_id = ? AND tag_id = ?
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, targetNoteId)
            statement.setObject(2, ownerId)
            statement.setObject(3, sourceNoteId)
            statement.setObject(4, tagId)
            assertEquals(1, statement.executeUpdate())
        }
    }

    private data class TagMoveRaceSetup(
        val ownerId: UUID,
        val targetNoteId: UUID,
        val sourceNoteIds: List<UUID>,
        val tagIds: List<UUID>,
    )

    private data class TagLimitRaceOutcome(
        val sqlState: String?,
        val constraint: String?,
    )

    private fun runBlockedNoteTagRace(
        targetNoteId: UUID,
        scenario: String,
        operation: (Connection, Int) -> Unit,
    ): List<TagLimitRaceOutcome> {
        val executor = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val raceId = UUID.randomUUID().toString().take(8)
        val applicationNames = (1..2).map { racer ->
            "figure-note-$scenario-$raceId-$racer"
        }
        val futures = mutableListOf<java.util.concurrent.Future<TagLimitRaceOutcome>>()

        return connection().use { coordinator ->
            try {
                coordinator.prepareStatement(
                    "SELECT id FROM notes WHERE id = ? FOR UPDATE",
                ).use { statement ->
                    statement.setObject(1, targetNoteId)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next(), "Target note must exist before the race")
                    }
                }

                applicationNames.forEachIndexed { racer, applicationName ->
                    futures += executor.submit<TagLimitRaceOutcome> {
                        connection().use { racingConnection ->
                            racingConnection.prepareStatement(
                                "SELECT set_config('application_name', ?, false)",
                            ).use { statement ->
                                statement.setString(1, applicationName)
                                statement.executeQuery().use { result ->
                                    check(result.next())
                                }
                            }
                            racingConnection.createStatement().use { statement ->
                                statement.execute("SET lock_timeout = '8s'")
                                statement.execute("SET statement_timeout = '10s'")
                            }
                            ready.countDown()
                            check(start.await(5, TimeUnit.SECONDS)) {
                                "Timed out waiting to start $scenario note-tag race"
                            }

                            try {
                                operation(racingConnection, racer)
                                racingConnection.commit()
                                TagLimitRaceOutcome(null, null)
                            } catch (error: PSQLException) {
                                racingConnection.rollback()
                                TagLimitRaceOutcome(
                                    error.sqlState,
                                    error.serverErrorMessage?.constraint,
                                )
                            }
                        }
                    }
                }

                assertTrue(
                    ready.await(5, TimeUnit.SECONDS),
                    "$scenario note-tag racers did not become ready",
                )
                start.countDown()
                assertRacersAreBlockedOnPostgres(applicationNames)
                coordinator.commit()
                futures.map { future -> future.get(12, TimeUnit.SECONDS) }
            } finally {
                start.countDown()
                runCatching { coordinator.rollback() }
                futures.forEach { future -> future.cancel(true) }
                executor.shutdownNow()
                assertTrue(
                    executor.awaitTermination(15, TimeUnit.SECONDS),
                    "$scenario note-tag race executor did not stop",
                )
            }
        }
    }

    private fun assertRacersAreBlockedOnPostgres(applicationNames: List<String>) {
        val expected = applicationNames.toSet()
        var observed = emptySet<String>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        connection().use { observer ->
            while (System.nanoTime() < deadline && observed != expected) {
                observed = observer.prepareStatement(
                    """
                    SELECT DISTINCT activity.application_name
                    FROM pg_stat_activity AS activity
                    JOIN pg_locks AS waiting_lock
                      ON waiting_lock.pid = activity.pid AND NOT waiting_lock.granted
                    WHERE activity.application_name IN (?, ?)
                      AND activity.state = 'active'
                      AND activity.wait_event_type = 'Lock'
                      AND cardinality(pg_blocking_pids(activity.pid)) > 0
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, applicationNames[0])
                    statement.setString(2, applicationNames[1])
                    statement.executeQuery().use { result ->
                        buildSet {
                            while (result.next()) add(result.getString("application_name"))
                        }
                    }
                }

                if (observed != expected) Thread.sleep(25)
            }
        }

        assertEquals(
            expected,
            observed,
            "Both racers must reach PostgreSQL and wait on locks before coordinator release",
        )
    }

    private fun assertSingleTagLimitWinner(outcomes: List<TagLimitRaceOutcome>) {
        assertEquals(2, outcomes.size)
        assertEquals(1, outcomes.count { it == TagLimitRaceOutcome(null, null) })
        assertEquals(
            1,
            outcomes.count { it == TagLimitRaceOutcome("23514", "note_tags_max_20") },
        )
    }

    private fun insertRefreshSession(
        connection: Connection,
        ownerId: UUID,
        familyId: UUID,
        tokenHash: String,
        replacementTokenHash: String? = null,
        revoked: Boolean = false,
        expiresInFuture: Boolean = true,
        createdAt: String = "2026-07-16T10:00:00Z",
    ) {
        connection.prepareStatement(
            """
            INSERT INTO refresh_sessions (
                id, user_id, family_id, token_hash, replacement_token_hash,
                created_at, expires_at, revoked_at
            ) VALUES (
                ?, ?, ?, ?, ?,
                CAST(? AS TIMESTAMPTZ),
                CAST(? AS TIMESTAMPTZ) + CASE WHEN ? THEN interval '1 day' ELSE interval '-1 day' END,
                CASE WHEN ? THEN CAST(? AS TIMESTAMPTZ) ELSE NULL END
            )
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, ownerId)
            statement.setObject(3, familyId)
            statement.setString(4, tokenHash)
            statement.setString(5, replacementTokenHash)
            statement.setString(6, createdAt)
            statement.setString(7, createdAt)
            statement.setBoolean(8, expiresInFuture)
            statement.setBoolean(9, revoked)
            statement.setString(10, createdAt)
            statement.executeUpdate()
        }
    }

    private fun insertRefreshSessionWithPastTimestamp(
        connection: Connection,
        ownerId: UUID,
        familyId: UUID,
        tokenHash: String,
        timestampColumn: String,
    ) {
        require(timestampColumn == "last_used_at" || timestampColumn == "revoked_at")
        connection.prepareStatement(
            """
            INSERT INTO refresh_sessions (
                id, user_id, family_id, token_hash, expires_at, $timestampColumn
            ) VALUES (?, ?, ?, ?, now() + interval '1 day', now() - interval '1 day')
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, ownerId)
            statement.setObject(3, familyId)
            statement.setString(4, tokenHash)
            statement.executeUpdate()
        }
    }

    private fun insertOauthTransaction(
        connection: Connection,
        linkUserId: UUID,
        stateHash: String,
        codeVerifier: String,
    ) = insertOauthTransactionWithLifecycle(
        connection = connection,
        linkUserId = linkUserId,
        stateHash = stateHash,
        codeVerifier = codeVerifier,
    )

    private fun insertOauthTransactionWithLifecycle(
        connection: Connection,
        linkUserId: UUID?,
        stateHash: String,
        codeVerifier: String,
        nonce: String = "nonce",
        completionChallenge: String = "challenge",
        returnUri: String = "figurenote://oauth",
        completionCodeHash: String? = null,
        completed: Boolean = false,
        expiresInFuture: Boolean = true,
        completedBeforeCreation: Boolean = false,
    ) {
        connection.prepareStatement(
            """
            INSERT INTO oauth_transactions (
                id, state_hash, nonce, code_verifier, completion_challenge,
                return_uri, link_user_id, completion_code_hash, created_at, expires_at, completed_at
            ) VALUES (
                ?, ?, ?, ?, ?, ?, ?, ?, now(),
                now() + CASE WHEN ? THEN interval '10 minutes' ELSE interval '-1 minute' END,
                CASE
                    WHEN ? THEN now() + CASE WHEN ? THEN interval '-1 minute' ELSE interval '0 seconds' END
                    ELSE NULL
                END
            )
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setString(2, stateHash)
            statement.setString(3, nonce)
            statement.setString(4, codeVerifier)
            statement.setString(5, completionChallenge)
            statement.setString(6, returnUri)
            statement.setObject(7, linkUserId)
            statement.setString(8, completionCodeHash)
            statement.setBoolean(9, expiresInFuture)
            statement.setBoolean(10, completed)
            statement.setBoolean(11, completedBeforeCreation)
            statement.executeUpdate()
        }
    }

    private fun assertSqlViolation(
        expectedState: String,
        expectedConstraint: String?,
        block: () -> Unit,
    ): PSQLException = assertFailsWith<PSQLException>(block = block).also { error ->
        assertEquals(expectedState, error.sqlState)
        assertEquals(expectedConstraint, error.serverErrorMessage?.constraint)
    }

    private fun normalizePublicPredicate(predicate: String): String = predicate
        .lowercase()
        .replace(Regex("::(?:text|character varying)"), "")
        .replace(Regex("[()]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun refreshHash(seed: Int): String = seed.toString(16).padStart(64, '0')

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
