package com.lestere.figurenote.contract

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDayDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleAuthorizeResponse
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkRequest
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.GoogleOnboardingRequest
import com.lestere.figurenote.contract.auth.GoogleOnboardingResponse
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RefreshRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ApiErrorCode
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicAuthorProfileDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncPushResponse
import com.lestere.figurenote.contract.sync.SyncTombstoneDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompleteContractTest {
    private val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
    }

    @Test
    fun authRequestsRoundTrip() {
        val requests = listOf(
            json.encodeToString(LoginRequest("writer@example.com", "password")),
            json.encodeToString(RefreshRequest("refresh-token")),
            json.encodeToString(
                GoogleAuthorizeRequest(
                    returnUri = "figurenote://auth/google",
                    completionChallenge = "challenge",
                    linkAccount = true,
                ),
            ),
            json.encodeToString(GoogleCompleteRequest("transaction-1", "completion-code")),
        )

        assertEquals(LoginRequest("writer@example.com", "password"), json.decodeFromString(requests[0]))
        assertEquals(RefreshRequest("refresh-token"), json.decodeFromString(requests[1]))
        assertTrue(requests[2].contains("completionChallenge"))
        assertEquals(
            GoogleCompleteRequest("transaction-1", "completion-code"),
            json.decodeFromString(requests[3]),
        )
        assertEquals(
            GoogleAuthorizeResponse("https://accounts.google.com/o/oauth2/v2/auth", "transaction-1"),
            json.decodeFromString(
                json.encodeToString(
                    GoogleAuthorizeResponse("https://accounts.google.com/o/oauth2/v2/auth", "transaction-1"),
                ),
            ),
        )
    }

    @Test
    fun googleCompletionOnboardingAndLinkingHaveExplicitOutcomes() {
        val onboardingRequired: GoogleCompleteResponse = GoogleCompleteResponse.OnboardingRequired(
            onboardingToken = "onboarding-token",
            email = "writer@example.com",
            suggestedDisplayName = "Quiet Writer",
            avatarUrl = "https://images.example.com/avatar.png",
        )
        val authenticated: GoogleCompleteResponse = GoogleCompleteResponse.Authenticated(session())
        val onboardingRequest = GoogleOnboardingRequest(
            onboardingToken = "onboarding-token",
            handle = "quiet-writer",
            displayName = "Quiet Writer",
        )
        val onboardingResponse = GoogleOnboardingResponse(session())
        val linkRequest = GoogleLinkRequest("transaction-2", "completion-code")
        val linkResponse = GoogleLinkResponse(user(googleConnected = true))

        val onboardingEncoded = json.encodeToString(GoogleCompleteResponse.serializer(), onboardingRequired)
        val authenticatedEncoded = json.encodeToString(GoogleCompleteResponse.serializer(), authenticated)

        assertTrue(onboardingEncoded.contains("\"type\":\"onboarding_required\""))
        assertTrue(authenticatedEncoded.contains("\"type\":\"authenticated\""))
        assertEquals(
            onboardingRequired,
            json.decodeFromString(GoogleCompleteResponse.serializer(), onboardingEncoded),
        )
        assertEquals(onboardingRequest, json.decodeFromString(json.encodeToString(onboardingRequest)))
        assertEquals(onboardingResponse, json.decodeFromString(json.encodeToString(onboardingResponse)))
        assertEquals(linkRequest, json.decodeFromString(json.encodeToString(linkRequest)))
        assertEquals(linkResponse, json.decodeFromString(json.encodeToString(linkResponse)))
    }

    @Test
    fun existingEmailCollisionUsesAccountLinkRequiredErrorBoundary() {
        val error = ApiErrorDto(
            code = ApiErrorCode.ACCOUNT_LINK_REQUIRED,
            message = "Sign in to link this Google identity.",
            requestId = "request-1",
        )
        val encoded = json.encodeToString(error)

        assertEquals("ACCOUNT_LINK_REQUIRED", error.code)
        assertFalse(encoded.contains("accessToken"))
        assertFalse(encoded.contains("session", ignoreCase = true))
        assertFalse(encoded.contains("merged", ignoreCase = true))
    }

    @Test
    fun allSyncOperationsUseStableWireNames() {
        val tag = TagDto(
            id = "tag-1",
            ownerId = "user-1",
            name = "Kotlin",
            normalizedName = "kotlin",
            revision = 1,
            syncVersion = 5,
            createdAt = "2026-07-16T10:00:00Z",
            updatedAt = "2026-07-16T10:00:00Z",
        )
        val note = noteDto(tagIds = listOf(tag.id))
        val operations: List<SyncOperationDto> = listOf(
            SyncOperationDto.UpsertNote("operation-1", 1, note),
            SyncOperationDto.DeleteNote("operation-2", 2, note.id),
            SyncOperationDto.UpsertTag("operation-3", 0, tag),
            SyncOperationDto.DeleteTag("operation-4", 1, tag.id),
        )

        val encoded = operations.map { json.encodeToString(SyncOperationDto.serializer(), it) }

        assertTrue(encoded[0].contains("\"type\":\"upsert_note\""))
        assertTrue(encoded[1].contains("\"type\":\"delete_note\""))
        assertTrue(encoded[2].contains("\"type\":\"upsert_tag\""))
        assertTrue(encoded[3].contains("\"type\":\"delete_tag\""))
        assertEquals(operations, encoded.map { json.decodeFromString(SyncOperationDto.serializer(), it) })
    }

    @Test
    fun pushResultsUseStableNamesAndConflictsExposeOnlyTheRemoteEntity() {
        val remoteTag = TagDto(
            id = "tag-1",
            ownerId = "user-1",
            name = "Remote tag",
            normalizedName = "remote tag",
            revision = 2,
            syncVersion = 10,
            createdAt = "2026-07-16T10:00:00Z",
            updatedAt = "2026-07-16T11:00:00Z",
        )
        val response = SyncPushResponse(
            results = listOf(
                SyncOperationResultDto.Acknowledged("operation-1", 2, 9),
                SyncOperationResultDto.Conflict("operation-2", noteDto(markdown = "Remote text"), "Revision changed"),
                SyncOperationResultDto.Conflict(
                    operationId = "operation-3",
                    remoteTag = remoteTag,
                    message = "Revision changed",
                ),
                SyncOperationResultDto.Rejected("operation-4", "VALIDATION_FAILED", "Title is too long"),
            ),
        )

        val encoded = json.encodeToString(response)
        val decoded = json.decodeFromString<SyncPushResponse>(encoded)

        assertIs<SyncOperationResultDto.Acknowledged>(decoded.results[0])
        assertIs<SyncOperationResultDto.Conflict>(decoded.results[1])
        assertIs<SyncOperationResultDto.Conflict>(decoded.results[2])
        assertIs<SyncOperationResultDto.Rejected>(decoded.results[3])
        assertTrue(encoded.contains("\"type\":\"acknowledged\""))
        assertTrue(encoded.contains("\"type\":\"conflict\""))
        assertTrue(encoded.contains("\"type\":\"rejected\""))

        val conflict = json.parseToJsonElement(
            json.encodeToString(SyncOperationResultDto.serializer(), response.results[1]),
        ).jsonObject
        assertEquals(
            setOf("type", "operationId", "remoteNote", "message", "remoteTag"),
            conflict.keys,
        )
        assertTrue(conflict.keys.none { it.contains("client", ignoreCase = true) })
        assertTrue(conflict.keys.none { it.contains("markdown", ignoreCase = true) })
        assertTrue(conflict.keys.none { it.contains("content", ignoreCase = true) })
        assertEquals("Remote text", conflict.getValue("remoteNote").jsonObject.getValue("markdown").jsonPrimitive.content)
        assertTrue(
            conflict.filterKeys { it != "remoteNote" }
                .values
                .none { it.toString().contains("Remote text") },
        )
    }

    @Test
    fun pullResponseCarriesEntitiesTombstonesAndNullableCursor() {
        val response = SyncPullResponse(
            notes = listOf(noteDto()),
            tags = emptyList(),
            deletedNoteIds = listOf("note-2"),
            deletedTagIds = listOf("tag-2"),
            noteTombstones = listOf(
                SyncTombstoneDto("note-2", "2026-07-16T11:00:00Z", 10),
            ),
            tagTombstones = listOf(
                SyncTombstoneDto("tag-2", "2026-07-16T11:01:00Z", 11),
            ),
            nextCursor = null,
            hasMore = false,
        )

        val decoded = json.decodeFromString<SyncPullResponse>(json.encodeToString(response))

        assertEquals(response, decoded)
        assertNull(decoded.nextCursor)
    }

    @Test
    fun syncPullPreservesAnOpaqueNonNullCursorExactly() {
        val opaqueCursor = "sync:v3/eyJ2ZXJzaW9uIjo5MjIzMzcyMDM2ODU0Nzc1ODA3fQ==?+/%"
        val response = SyncPullResponse(
            notes = emptyList(),
            tags = emptyList(),
            deletedNoteIds = emptyList(),
            deletedTagIds = emptyList(),
            nextCursor = opaqueCursor,
            hasMore = true,
        )

        val decoded = json.decodeFromString<SyncPullResponse>(json.encodeToString(response))

        assertEquals(opaqueCursor, decoded.nextCursor)
    }

    @Test
    fun privateActivityCarriesAllSignedInCounters() {
        val activity = PrivateActivityDto(
            days = listOf(
                PrivateActivityDayDto(
                    date = "2026-07-16",
                    privateEdits = 2,
                    publicEdits = 3,
                    created = 1,
                    published = 1,
                ),
            ),
        )

        assertEquals(activity, json.decodeFromString(json.encodeToString(activity)))
    }

    @Test
    fun publicActivityContainsNoPrivateCounters() {
        val encoded = json.encodeToString(
            PublicActivityDto(listOf(PublicActivityDayDto("2026-07-16", publicEdits = 3, published = 1))),
        )

        assertFalse(encoded.contains("private", ignoreCase = true))
        assertFalse(encoded.contains("created", ignoreCase = true))
    }

    @Test
    fun publicFeedDetailAndAuthorProfileExposeOnlyPublicData() {
        val author = PublicAuthorDto("quiet-writer", "Quiet Writer", "https://images.example.com/avatar.png")
        val note = PublicNoteDto(
            id = "note-1",
            author = author,
            title = "Public note",
            markdown = "Visible text",
            tags = listOf("Kotlin"),
            publishedAt = "2026-07-16T10:00:00Z",
            updatedAt = "2026-07-16T10:00:00Z",
        )
        val feed = PublicFeedPageDto(
            items = listOf(
                PublicFeedItemDto(
                    noteId = "note-1",
                    authorHandle = author.handle,
                    authorDisplayName = author.displayName,
                    title = note.title,
                    excerpt = "Visible text",
                    tags = note.tags,
                    publishedAt = note.publishedAt,
                ),
            ),
            nextCursor = null,
        )
        val profile = PublicAuthorProfileDto(
            author = author,
            activity = PublicActivityDto(
                listOf(PublicActivityDayDto("2026-07-16", publicEdits = 3, published = 1)),
            ),
        )
        val encoded = listOf(
            json.encodeToString(note),
            json.encodeToString(feed),
            json.encodeToString(profile),
        ).joinToString()

        listOf("owner", "email", "sync", "private", "created").forEach { forbidden ->
            assertFalse(encoded.contains(forbidden, ignoreCase = true), "Public DTO exposed $forbidden")
        }
        assertEquals(note, json.decodeFromString(json.encodeToString(note)))
        assertNull(feed.nextCursor)
    }

    private fun session() = AuthSessionDto(
        user = user(),
        accessToken = "access-token",
        refreshToken = null,
        expiresInSeconds = 900,
    )

    private fun user(googleConnected: Boolean = false) = UserDto(
        id = "user-1",
        email = "writer@example.com",
        handle = "quiet-writer",
        displayName = "Quiet Writer",
        googleConnected = googleConnected,
        createdAt = "2026-07-16T10:00:00Z",
        avatarUrl = "https://images.example.com/avatar.png",
    )

    private fun noteDto(
        tagIds: List<String> = emptyList(),
        markdown: String = "Text",
    ) = NoteDto(
        id = "note-1",
        ownerId = "user-1",
        title = "A note",
        markdown = markdown,
        contentFingerprint = "a".repeat(64),
        tagIds = tagIds,
        visibility = NoteVisibility.PRIVATE,
        revision = 1,
        syncVersion = 8,
        createdAt = "2026-07-16T10:00:00Z",
        updatedAt = "2026-07-16T10:00:00Z",
    )
}
