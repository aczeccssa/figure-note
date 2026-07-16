package com.lestere.figurenote.server.sync

import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.TagMutationDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.server.activity.ActivityDelta
import com.lestere.figurenote.server.http.ClientInputException
import com.lestere.figurenote.server.notes.NoteEntity
import com.lestere.figurenote.server.notes.NoteSnapshot
import com.lestere.figurenote.server.notes.NoteVisibilityEntity
import com.lestere.figurenote.server.notes.TagEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncServiceTest {
    private val ownerA = UUID.fromString("10000000-0000-0000-0000-000000000001")
    private val ownerB = UUID.fromString("20000000-0000-0000-0000-000000000002")
    private val clock = MutableClock(Instant.parse("2026-07-17T01:02:03Z"))
    private val repository = InMemorySyncRepository()
    private val service = SyncService(
        repository = repository,
        cursorCodec = SyncCursorCodec("s".repeat(32).encodeToByteArray()),
        clock = clock,
    )

    @Test
    fun newNoteIsPrivateAndOwnedByAuthenticatedUser() = runSuspend {
        val result = service.push(ownerA, SyncPushRequest(listOf(upsertNote())))
        val acknowledged = assertIs<SyncOperationResultDto.Acknowledged>(result.results.single())
        val note = repository.note(ownerA, NOTE_ID)

        assertEquals(1, acknowledged.revision)
        assertEquals(ownerA, note?.ownerId)
        assertEquals(NoteVisibilityEntity.PRIVATE, note?.visibility)
        assertNull(note?.publishedAt)
        assertEquals(ActivityDelta(privateEdits = 1, created = 1), repository.activity.single())
    }

    @Test
    fun ownersCannotReadOrMutateEachOthersNotes() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))

        val foreignMutation = service.push(
            ownerB,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertNote(
                        operationId = operationId(2),
                        baseRevision = 1,
                        mutation = noteMutation(title = "stolen"),
                    ),
                ),
            ),
        )
        val pull = service.pull(ownerB, null)

        assertIs<SyncOperationResultDto.Rejected>(foreignMutation.results.single())
        assertEquals("NOTE_NOT_FOUND", (foreignMutation.results.single() as SyncOperationResultDto.Rejected).code)
        assertTrue(pull.notes.isEmpty())
        assertEquals("First", repository.note(ownerA, NOTE_ID)?.title)
    }

    @Test
    fun duplicateOperationReplaysExactSerializedResultWithoutApplyingChangedPayload() = runSuspend {
        val original = upsertNote()
        val first = service.push(ownerA, SyncPushRequest(listOf(original))).results.single()
        val replay = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    original.copy(mutation = original.mutation.copy(title = "must not apply")),
                ),
            ),
        ).results.single()

        assertEquals(first, replay)
        assertEquals("First", repository.note(ownerA, NOTE_ID)?.title)
        assertEquals(1, repository.processedWriteCount)
    }

    @Test
    fun staleBaseRevisionReturnsCanonicalRemoteNoteConflict() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))

        val conflict = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertNote(
                        operationId = operationId(2),
                        baseRevision = 0,
                        mutation = noteMutation(title = "Stale local edit"),
                    ),
                ),
            ),
        ).results.single()

        val typed = assertIs<SyncOperationResultDto.NoteConflict>(conflict)
        assertEquals("First", typed.remoteNote.title)
        assertEquals(ownerA.toString(), typed.remoteNote.ownerId)
        assertEquals(1, typed.remoteNote.revision)
    }

    @Test
    fun staleRevisionWinsOverValidationSoClientAlwaysReceivesCanonicalEntity() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))
        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(70),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "Kotlin"),
                    ),
                ),
            ),
        )

        val staleNote = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertNote(
                        operationId = operationId(71),
                        baseRevision = 0,
                        mutation = noteMutation(tagIds = listOf(UUID(0, 999).toString())),
                    ),
                ),
            ),
        ).results.single()
        val staleTag = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(72),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "x".repeat(33)),
                    ),
                ),
            ),
        ).results.single()

        assertEquals("First", assertIs<SyncOperationResultDto.NoteConflict>(staleNote).remoteNote.title)
        assertEquals("Kotlin", assertIs<SyncOperationResultDto.TagConflict>(staleTag).remoteTag.name)
    }

    @Test
    fun pullCursorAdvancesMonotonicallyAndOnlyReturnsLaterOwnerChanges() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))
        val firstPull = service.pull(ownerA, null)
        val firstCursor = requireNotNull(firstPull.nextCursor)
        val firstVersion = firstPull.notes.single().syncVersion

        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertNote(
                        operationId = operationId(2),
                        baseRevision = 1,
                        mutation = noteMutation(title = "Second"),
                    ),
                ),
            ),
        )
        val secondPull = service.pull(ownerA, firstCursor)

        assertEquals(listOf("Second"), secondPull.notes.map { it.title })
        assertTrue(secondPull.notes.single().syncVersion > firstVersion)
        assertNotEquals(firstCursor, secondPull.nextCursor)
    }

    @Test
    fun deletedNotesPullAsTombstones() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))
        val cursor = requireNotNull(service.pull(ownerA, null).nextCursor)

        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.DeleteNote(
                        operationId = operationId(2),
                        baseRevision = 1,
                        noteId = NOTE_ID,
                    ),
                ),
            ),
        )
        val pulled = service.pull(ownerA, cursor)

        assertTrue(pulled.notes.isEmpty())
        assertEquals(NOTE_ID, pulled.noteTombstones.single().id)
        assertEquals("2026-07-17T01:02:03Z", pulled.noteTombstones.single().deletedAt)
    }

    @Test
    fun firstPublicationTimestampSurvivesUnpublishAndRepublish() = runSuspend {
        service.push(ownerA, SyncPushRequest(listOf(upsertNote())))
        service.push(ownerA, SyncPushRequest(listOf(publish(operationId(2), baseRevision = 1))))
        val firstPublishedAt = repository.note(ownerA, NOTE_ID)?.publishedAt

        clock.instant = Instant.parse("2026-07-18T04:05:06Z")
        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UnpublishNote(
                        operationId = operationId(3),
                        baseRevision = 2,
                        noteId = NOTE_ID,
                    ),
                ),
            ),
        )
        service.push(ownerA, SyncPushRequest(listOf(publish(operationId(4), baseRevision = 3))))

        assertEquals(firstPublishedAt, repository.note(ownerA, NOTE_ID)?.publishedAt)
        assertEquals(NoteVisibilityEntity.PUBLIC, repository.note(ownerA, NOTE_ID)?.visibility)
        assertEquals(2, repository.activity.count { it.published == 1 })
    }

    @Test
    fun noteMembershipRejectsForeignTagsAndMoreThanTwentyTags() = runSuspend {
        service.push(
            ownerB,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(30),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "foreign"),
                    ),
                ),
            ),
        )
        val foreignTag = service.push(
            ownerA,
            SyncPushRequest(listOf(upsertNote(tagIds = listOf(FOREIGN_TAG_ID)))),
        ).results.single()
        val tooMany = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    upsertNote(
                        operationId = operationId(31),
                        tagIds = (1..21).map { UUID(0, it.toLong()).toString() },
                    ),
                ),
            ),
        ).results.single()

        assertEquals("INVALID_TAGS", assertIs<SyncOperationResultDto.Rejected>(foreignTag).code)
        assertEquals("TOO_MANY_TAGS", assertIs<SyncOperationResultDto.Rejected>(tooMany).code)
    }

    @Test
    fun pushRejectsBatchesAboveTheBoundBeforeOpeningTransactions() {
        val request = SyncPushRequest(
            (1..101).map { index ->
                SyncOperationDto.DeleteNote(
                    operationId = operationId(1000 + index),
                    baseRevision = 0,
                    noteId = NOTE_ID,
                )
            },
        )

        val failure = assertFailsWith<ClientInputException> {
            runSuspend { service.push(ownerA, request) }
        }

        assertEquals("SYNC_BATCH_TOO_LARGE", failure.code)
        assertEquals(0, repository.processedWriteCount)
    }

    @Test
    fun staleTagMutationReturnsCanonicalRemoteTagConflict() = runSuspend {
        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(40),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "Kotlin"),
                    ),
                ),
            ),
        )

        val result = service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(41),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "Server"),
                    ),
                ),
            ),
        ).results.single()

        val conflict = assertIs<SyncOperationResultDto.TagConflict>(result)
        assertEquals("Kotlin", conflict.remoteTag.name)
        assertEquals(ownerA.toString(), conflict.remoteTag.ownerId)
        assertEquals(1, conflict.remoteTag.revision)
    }

    @Test
    fun deletedTagsPullAsTombstones() = runSuspend {
        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(50),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "Kotlin"),
                    ),
                ),
            ),
        )
        val cursor = requireNotNull(service.pull(ownerA, null).nextCursor)

        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.DeleteTag(
                        operationId = operationId(51),
                        baseRevision = 1,
                        tagId = FOREIGN_TAG_ID,
                    ),
                ),
            ),
        )
        val pulled = service.pull(ownerA, cursor)

        assertTrue(pulled.tags.isEmpty())
        assertEquals(FOREIGN_TAG_ID, pulled.tagTombstones.single().id)
    }

    @Test
    fun deletingTagPublishesUpdatedNoteMembershipAndFingerprint() = runSuspend {
        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.UpsertTag(
                        operationId = operationId(60),
                        baseRevision = 0,
                        mutation = TagMutationDto(FOREIGN_TAG_ID, "Kotlin"),
                    ),
                    upsertNote(
                        operationId = operationId(61),
                        tagIds = listOf(FOREIGN_TAG_ID),
                    ),
                ),
            ),
        )
        val before = service.pull(ownerA, null)
        val cursor = requireNotNull(before.nextCursor)
        val originalFingerprint = before.notes.single().contentFingerprint

        service.push(
            ownerA,
            SyncPushRequest(
                listOf(
                    SyncOperationDto.DeleteTag(
                        operationId = operationId(62),
                        baseRevision = 1,
                        tagId = FOREIGN_TAG_ID,
                    ),
                ),
            ),
        )
        val after = service.pull(ownerA, cursor)

        assertEquals(emptyList(), after.notes.single().tagIds)
        assertEquals(2, after.notes.single().revision)
        assertNotEquals(originalFingerprint, after.notes.single().contentFingerprint)
        assertEquals(FOREIGN_TAG_ID, after.tagTombstones.single().id)
    }

    private fun upsertNote(
        operationId: String = operationId(1),
        tagIds: List<String> = emptyList(),
    ) = SyncOperationDto.UpsertNote(
        operationId = operationId,
        baseRevision = 0,
        mutation = noteMutation(tagIds = tagIds),
    )

    private fun noteMutation(
        title: String = "First",
        tagIds: List<String> = emptyList(),
    ) = NoteMutationDto(
        id = NOTE_ID,
        title = title,
        markdown = "Body",
        tagIds = tagIds,
    )

    private fun publish(operationId: String, baseRevision: Long) = SyncOperationDto.PublishNote(
        operationId = operationId,
        baseRevision = baseRevision,
        noteId = NOTE_ID,
    )

    private fun operationId(value: Int): String = UUID(0, value.toLong()).toString()

    private companion object {
        const val NOTE_ID = "30000000-0000-0000-0000-000000000003"
        const val FOREIGN_TAG_ID = "40000000-0000-0000-0000-000000000004"
    }
}

private class MutableClock(
    var instant: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = instant
}

internal class InMemorySyncRepository : SyncRepository {
    private val notes = mutableMapOf<Pair<UUID, UUID>, NoteEntity>()
    private val tags = mutableMapOf<Pair<UUID, UUID>, TagEntity>()
    private val noteTags = mutableMapOf<Pair<UUID, UUID>, Set<UUID>>()
    private val processed = mutableMapOf<Pair<UUID, UUID>, String>()
    private var version = 0L

    val activity = mutableListOf<ActivityDelta>()
    var processedWriteCount = 0
        private set

    fun note(ownerId: UUID, noteId: String): NoteEntity? = notes[ownerId to UUID.fromString(noteId)]

    override suspend fun <T> withOperation(
        ownerId: UUID,
        operationId: UUID,
        block: suspend SyncOperationContext.() -> T,
    ): T = block(Context(ownerId, operationId))

    override suspend fun pull(ownerId: UUID, afterSyncVersion: Long, limit: Int): SyncChangeBatch {
        val changes = buildList<Any> {
            notes.filterKeys { it.first == ownerId }.values.forEach(::add)
            tags.filterKeys { it.first == ownerId }.values.forEach(::add)
        }.filter {
            when (it) {
                is NoteEntity -> it.syncVersion > afterSyncVersion
                is TagEntity -> it.syncVersion > afterSyncVersion
                else -> false
            }
        }.sortedBy {
            when (it) {
                is NoteEntity -> it.syncVersion
                is TagEntity -> it.syncVersion
                else -> Long.MAX_VALUE
            }
        }.take(limit)

        return SyncChangeBatch(
            notes = changes.filterIsInstance<NoteEntity>().map { note ->
                NoteSnapshot(note, noteTags[ownerId to note.id].orEmpty().toList())
            },
            tags = changes.filterIsInstance<TagEntity>(),
        )
    }

    private inner class Context(
        override val ownerId: UUID,
        private val operationId: UUID,
    ) : SyncOperationContext {
        override suspend fun replayResultJson(): String? = processed[ownerId to operationId]

        override suspend fun storeResultJson(responseJson: String) {
            processed[ownerId to operationId] = responseJson
            processedWriteCount++
        }

        override suspend fun findNote(noteId: UUID): NoteEntity? = notes[ownerId to noteId]

        override suspend fun findTag(tagId: UUID): TagEntity? = tags[ownerId to tagId]

        override suspend fun findActiveTagByNormalizedName(normalizedName: String): TagEntity? =
            tags.filterKeys { it.first == ownerId }
                .values
                .firstOrNull { it.deletedAt == null && it.normalizedName == normalizedName }

        override suspend fun findActiveTags(tagIds: Set<UUID>): List<TagEntity> = tagIds.mapNotNull { id ->
            tags[ownerId to id]?.takeIf { it.deletedAt == null }
        }

        override suspend fun saveNote(note: NoteEntity, isNew: Boolean) {
            notes[ownerId to note.id] = note
        }

        override suspend fun saveTag(tag: TagEntity, isNew: Boolean) {
            tags[ownerId to tag.id] = tag
        }

        override suspend fun noteTagIds(noteId: UUID): List<UUID> =
            noteTags[ownerId to noteId].orEmpty().toList()

        override suspend fun noteIdsForTag(tagId: UUID): List<UUID> = noteTags
            .filter { (key, values) -> key.first == ownerId && tagId in values }
            .keys
            .map { it.second }

        override suspend fun replaceNoteTags(noteId: UUID, tagIds: Set<UUID>) {
            noteTags[ownerId to noteId] = tagIds
        }

        override suspend fun removeTagLinks(tagId: UUID) {
            noteTags.replaceAll { key, values ->
                if (key.first == ownerId) values - tagId else values
            }
        }

        override suspend fun nextSyncVersion(): Long = ++version

        override suspend fun recordActivity(delta: ActivityDelta, at: Instant) {
            activity += delta
        }
    }
}

private fun <T> runSuspend(block: suspend () -> T): T =
    kotlinx.coroutines.runBlocking { block() }
