package com.lestere.figurenote.server.publicfeed

import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.server.activity.PublicActivityProvider
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.notes.NoteVisibilityEntity
import com.lestere.figurenote.server.sync.InMemorySyncRepository
import com.lestere.figurenote.server.sync.SyncCursorCodec
import com.lestere.figurenote.server.sync.SyncService
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PublicLeakTest {
    private val repository = FakePublicRepository()
    private val service = PublicService(
        repository = repository,
        activityProvider = PublicActivityProvider { PublicActivityDto(emptyList()) },
        cursorCodec = PublicCursorCodec("p".repeat(32).encodeToByteArray()),
        pageSize = 2,
    )

    @Test
    fun publicProjectionContainsOnlyItsExplicitAllowlist() {
        val note = publicNote()
        val encoded = ContractJson.parseToJsonElement(ContractJson.encodeToString(note)).jsonObject

        assertEquals(
            setOf("id", "author", "title", "markdown", "tags", "publishedAt", "updatedAt"),
            encoded.keys,
        )
        val forbidden = setOf(
            "ownerId", "email", "contentFingerprint", "revision", "syncVersion",
            "createdAt", "deletedAt", "privateEdits", "created",
        )
        assertTrue(encoded.keys.intersect(forbidden).isEmpty())
        assertFalse(ContractJson.encodeToString(note).contains("private", ignoreCase = true))
    }

    @Test
    fun unpublishAndDeleteAreIndistinguishableFromMissing() = runSuspend {
        repository.visibleNote = publicNote()
        assertEquals(NOTE_ID.toString(), service.note(NOTE_ID.toString()).id)

        repository.visibleNote = null
        val unpublished = assertFailsWith<ApiStatusException> { service.note(NOTE_ID.toString()) }
        val missing = assertFailsWith<ApiStatusException> { service.note(UUID.randomUUID().toString()) }

        assertEquals(404, unpublished.status)
        assertEquals("NOT_FOUND", unpublished.code)
        assertEquals(unpublished.safeMessage, missing.safeMessage)
    }

    @Test
    fun syncUnpublishImmediatelyMakesPublicDetailReturnNotFound() = runSuspend {
        val syncRepository = InMemorySyncRepository()
        val ownerId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val sync = SyncService(
            syncRepository,
            SyncCursorCodec("s".repeat(32).encodeToByteArray()),
            Clock.fixed(Instant.parse("2026-07-17T01:00:00Z"), ZoneOffset.UTC),
        )
        val public = PublicService(
            SyncBackedPublicRepository(syncRepository, ownerId),
            PublicActivityProvider { PublicActivityDto(emptyList()) },
            PublicCursorCodec("p".repeat(32).encodeToByteArray()),
        )
        sync.push(
            ownerId,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertNote(
                        operationId = UUID(0, 100).toString(),
                        baseRevision = 0,
                        mutation = NoteMutationDto(NOTE_ID.toString(), "Title", "Body"),
                    ),
                    SyncOperationDto.PublishNote(
                        operationId = UUID(0, 101).toString(),
                        baseRevision = 1,
                        noteId = NOTE_ID.toString(),
                    ),
                ),
            ),
        )
        assertEquals(NOTE_ID.toString(), public.note(NOTE_ID.toString()).id)

        sync.push(
            ownerId,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UnpublishNote(
                        operationId = UUID(0, 102).toString(),
                        baseRevision = 2,
                        noteId = NOTE_ID.toString(),
                    ),
                ),
            ),
        )

        assertEquals(404, assertFailsWith<ApiStatusException> { public.note(NOTE_ID.toString()) }.status)
    }

    @Test
    fun tagFilterIsNormalizedAndBoundIntoTheSignedCursorScope() = runSuspend {
        repository.feedItems = listOf(
            feedItem(1, "2026-07-17T03:00:00Z"),
            feedItem(2, "2026-07-17T02:00:00Z"),
            feedItem(3, "2026-07-17T01:00:00Z"),
        )
        val first = service.feed(cursor = null, tag = "  Kotlin ", authorHandle = null)
        val second = service.feed(cursor = first.nextCursor, tag = "kotlin", authorHandle = null)

        assertEquals("kotlin", repository.lastTag)
        assertEquals(listOf(UUID(0, 1).toString(), UUID(0, 2).toString()), first.items.map { it.noteId })
        assertEquals(listOf(UUID(0, 3).toString()), second.items.map { it.noteId })
        assertNull(second.nextCursor)
    }

    @Test
    fun everyPublicNoteSqlHardCodesVisibilityAndDeletionPolicy() {
        listOf(
            HibernatePublicRepository.PUBLIC_FEED_SQL,
            HibernatePublicRepository.PUBLIC_DETAIL_SQL,
        ).forEach { sql ->
            assertTrue(sql.contains("visibility = 'PUBLIC'"), sql)
            assertTrue(sql.contains("deleted_at is null"), sql)
        }
    }

    @Test
    fun publicAuthorProjectionRequiresAtLeastOnePublishedNote() {
        val sql = HibernatePublicRepository.PUBLIC_AUTHOR_SQL.lowercase()

        assertTrue(sql.contains("exists"), sql)
        assertTrue(sql.contains("visibility = 'public'"), sql)
        assertTrue(sql.contains("deleted_at is null"), sql)
    }

    private fun publicNote() = PublicNoteDto(
        id = NOTE_ID.toString(),
        author = PublicAuthorDto("quiet-writer", "Quiet Writer"),
        title = "Public title",
        markdown = "Public body",
        tags = listOf("kotlin"),
        publishedAt = "2026-07-17T01:00:00Z",
        updatedAt = "2026-07-17T02:00:00Z",
    )

    private fun feedItem(id: Int, publishedAt: String) = PublicFeedItemDto(
        noteId = UUID(0, id.toLong()).toString(),
        authorHandle = "quiet-writer",
        authorDisplayName = "Quiet Writer",
        title = "Note $id",
        excerpt = "Excerpt $id",
        tags = listOf("kotlin"),
        publishedAt = publishedAt,
    )

    private companion object {
        val NOTE_ID: UUID = UUID.fromString("30000000-0000-0000-0000-000000000003")
    }
}

private class FakePublicRepository : PublicRepository {
    var visibleNote: PublicNoteDto? = null
    var feedItems: List<PublicFeedItemDto> = emptyList()
    var lastTag: String? = null

    override suspend fun feed(
        after: PublicFeedCursor?,
        limit: Int,
        normalizedTag: String?,
        authorHandle: String?,
    ): List<PublicFeedItemDto> {
        lastTag = normalizedTag
        val start = after?.let { cursor ->
            feedItems.indexOfFirst {
                it.noteId == cursor.noteId.toString() && Instant.parse(it.publishedAt) == cursor.publishedAt
            } + 1
        } ?: 0
        return feedItems.drop(start).take(limit)
    }

    override suspend fun note(noteId: UUID): PublicNoteDto? =
        visibleNote?.takeIf { it.id == noteId.toString() }

    override suspend fun author(handle: String): PublicAuthorDto? =
        PublicAuthorDto(handle, "Quiet Writer")
}

private class SyncBackedPublicRepository(
    private val syncRepository: InMemorySyncRepository,
    private val ownerId: UUID,
) : PublicRepository {
    override suspend fun feed(
        after: PublicFeedCursor?,
        limit: Int,
        normalizedTag: String?,
        authorHandle: String?,
    ): List<PublicFeedItemDto> = emptyList()

    override suspend fun note(noteId: UUID): PublicNoteDto? = syncRepository
        .note(ownerId, noteId.toString())
        ?.takeIf { it.visibility == NoteVisibilityEntity.PUBLIC && it.deletedAt == null }
        ?.let { note ->
            PublicNoteDto(
                id = note.id.toString(),
                author = PublicAuthorDto("quiet-writer", "Quiet Writer"),
                title = note.title,
                markdown = note.markdown,
                tags = emptyList(),
                publishedAt = requireNotNull(note.publishedAt).toString(),
                updatedAt = note.updatedAt.toString(),
            )
        }

    override suspend fun author(handle: String): PublicAuthorDto? =
        PublicAuthorDto(handle, "Quiet Writer")
}

private fun <T> runSuspend(block: suspend () -> T): T =
    kotlinx.coroutines.runBlocking { block() }
