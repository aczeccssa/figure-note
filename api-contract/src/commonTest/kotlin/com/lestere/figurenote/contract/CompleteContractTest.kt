package com.lestere.figurenote.contract

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDayDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkRequest
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ApiErrorCode
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.notes.TagMutationDto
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompleteContractTest {
    private val json = ContractJson

    @Test
    fun googleAuthRequestsHaveOnlyEndpointValidStates() {
        val authorize = GoogleAuthorizeRequest(
            returnUri = "figurenote://auth/google",
            completionChallenge = "challenge",
        )
        val completeRequests: List<GoogleCompleteRequest> = listOf(
            GoogleCompleteRequest.Callback(
                transactionId = "transaction-1",
                completionCode = "completion-code",
                completionVerifier = "completion-verifier",
            ),
            GoogleCompleteRequest.Onboarding(
                onboardingToken = "onboarding-token",
                handle = "quiet-writer",
                displayName = "Quiet Writer",
            ),
        )
        val linkRequests: List<GoogleLinkRequest> = listOf(
            GoogleLinkRequest.Authorize(
                returnUri = "figurenote://auth/google/link",
                completionChallenge = "link-challenge",
            ),
            GoogleLinkRequest.Complete(
                transactionId = "transaction-2",
                completionCode = "link-code",
                completionVerifier = "link-verifier",
            ),
        )

        assertEquals(
            setOf("returnUri", "completionChallenge"),
            json.parseToJsonElement(json.encodeToString(authorize)).jsonObject.keys,
        )
        assertEquals(
            completeRequests,
            completeRequests.map {
                json.decodeFromString(
                    GoogleCompleteRequest.serializer(),
                    json.encodeToString(GoogleCompleteRequest.serializer(), it),
                )
            },
        )
        assertEquals(
            linkRequests,
            linkRequests.map {
                json.decodeFromString(
                    GoogleLinkRequest.serializer(),
                    json.encodeToString(GoogleLinkRequest.serializer(), it),
                )
            },
        )
    }

    @Test
    fun googleCompletionAndLinkResponsesHaveExplicitOutcomes() {
        val completeResponses: List<GoogleCompleteResponse> = listOf(
            GoogleCompleteResponse.Authenticated(session()),
            GoogleCompleteResponse.OnboardingRequired(
                onboardingToken = "onboarding-token",
                email = "writer@example.com",
                suggestedDisplayName = "Quiet Writer",
                avatarUrl = "https://images.example.com/avatar.png",
            ),
        )
        val linkResponses: List<GoogleLinkResponse> = listOf(
            GoogleLinkResponse.AuthorizationRequired(
                authorizationUrl = "https://accounts.google.com/o/oauth2/v2/auth",
                transactionId = "transaction-2",
            ),
            GoogleLinkResponse.Linked(user(googleConnected = true)),
        )

        assertEquals(
            listOf("authenticated", "onboarding_required"),
            completeResponses.map { response ->
                json.parseToJsonElement(
                    json.encodeToString(GoogleCompleteResponse.serializer(), response),
                ).jsonObject.getValue("type").jsonPrimitive.content
            },
        )
        assertEquals(
            listOf("authorization_required", "linked"),
            linkResponses.map { response ->
                json.parseToJsonElement(
                    json.encodeToString(GoogleLinkResponse.serializer(), response),
                ).jsonObject.getValue("type").jsonPrimitive.content
            },
        )
    }

    @Test
    fun existingEmailCollisionUsesAccountLinkRequiredErrorBoundary() {
        val error = ApiErrorDto(
            code = ApiErrorCode.ACCOUNT_LINK_REQUIRED,
            message = "Sign in to link this Google identity.",
            requestId = "request-1",
        )
        val encoded = json.parseToJsonElement(json.encodeToString(error)).jsonObject

        assertEquals("ACCOUNT_LINK_REQUIRED", error.code)
        assertEquals(setOf("code", "message", "fieldErrors", "requestId"), encoded.keys)
        assertFalse(encoded.keys.any { it.contains("session", ignoreCase = true) })
        assertFalse(encoded.keys.any { it.contains("merged", ignoreCase = true) })
    }

    @Test
    fun syncMutationsCannotCarrySnapshotOrPublicationFields() {
        val noteMutation = NoteMutationDto(
            id = "note-1",
            title = "Local edit",
            markdown = "Draft text",
            tagIds = listOf("tag-1"),
        )
        val tagMutation = TagMutationDto(id = "tag-1", name = "Kotlin")
        val operations: List<SyncOperationDto> = listOf(
            SyncOperationDto.UpsertNote("operation-1", 1, noteMutation),
            SyncOperationDto.DeleteNote("operation-2", 2, noteMutation.id),
            SyncOperationDto.UpsertTag("operation-3", 0, tagMutation),
            SyncOperationDto.DeleteTag("operation-4", 1, tagMutation.id),
            SyncOperationDto.PublishNote("operation-5", 3, noteMutation.id),
            SyncOperationDto.UnpublishNote("operation-6", 4, noteMutation.id),
        )
        val encoded = operations.map {
            json.parseToJsonElement(
                json.encodeToString(SyncOperationDto.serializer(), it),
            ).jsonObject
        }

        assertEquals(
            listOf("upsert_note", "delete_note", "upsert_tag", "delete_tag", "publish_note", "unpublish_note"),
            encoded.map { it.getValue("type").jsonPrimitive.content },
        )
        assertEquals(
            setOf("type", "operationId", "baseRevision", "mutation"),
            encoded[0].keys,
        )
        assertEquals(
            setOf("id", "title", "markdown", "tagIds"),
            encoded[0].getValue("mutation").jsonObject.keys,
        )
        assertEquals(
            setOf("id", "name"),
            encoded[2].getValue("mutation").jsonObject.keys,
        )
        val forbiddenMutationKeys = setOf(
            "ownerId",
            "normalizedName",
            "contentFingerprint",
            "visibility",
            "revision",
            "syncVersion",
            "createdAt",
            "updatedAt",
            "publishedAt",
            "deletedAt",
        )
        assertTrue(encoded[0].getValue("mutation").jsonObject.keys.intersect(forbiddenMutationKeys).isEmpty())
        assertTrue(encoded[2].getValue("mutation").jsonObject.keys.intersect(forbiddenMutationKeys).isEmpty())
        assertEquals(
            operations,
            encoded.map { json.decodeFromJsonElement(SyncOperationDto.serializer(), it) },
        )
    }

    @Test
    fun syncResultsUseDistinctConflictShapesWithNoClientContentSlot() {
        val results: List<SyncOperationResultDto> = listOf(
            SyncOperationResultDto.Acknowledged("operation-1", revision = 2, syncVersion = 9),
            SyncOperationResultDto.NoteConflict(
                operationId = "operation-2",
                remoteNote = noteDto(markdown = "Remote note text"),
                message = "Revision changed",
            ),
            SyncOperationResultDto.TagConflict(
                operationId = "operation-3",
                remoteTag = tagDto(),
                message = "Revision changed",
            ),
            SyncOperationResultDto.Rejected("operation-4", "VALIDATION_FAILED", "Title is too long"),
        )
        val response = SyncPushResponse(results)
        val encoded = results.map {
            json.parseToJsonElement(
                json.encodeToString(SyncOperationResultDto.serializer(), it),
            ).jsonObject
        }

        assertEquals(
            listOf("acknowledged", "note_conflict", "tag_conflict", "rejected"),
            encoded.map { it.getValue("type").jsonPrimitive.content },
        )
        assertEquals(setOf("type", "operationId", "remoteNote", "message"), encoded[1].keys)
        assertEquals(setOf("type", "operationId", "remoteTag", "message"), encoded[2].keys)
        encoded.drop(1).take(2).forEach { conflict ->
            assertTrue(conflict.keys.none { it.contains("client", ignoreCase = true) })
            assertTrue(conflict.keys.none { it == "markdown" || it == "contentFingerprint" })
            assertTrue(conflict.keys.none { it == "mutation" })
        }
        assertEquals(
            "Remote note text",
            encoded[1].getValue("remoteNote").jsonObject.getValue("markdown").jsonPrimitive.content,
        )
        assertEquals(response, json.decodeFromString(json.encodeToString(response)))
    }

    @Test
    fun syncPullHasOneTombstoneTruthAndNullableOpaqueCursor() {
        val response = SyncPullResponse(
            notes = listOf(noteDto()),
            tags = listOf(tagDto()),
            noteTombstones = listOf(SyncTombstoneDto("note-2", "2026-07-16T11:00:00Z", 10)),
            tagTombstones = listOf(SyncTombstoneDto("tag-2", "2026-07-16T11:01:00Z", 11)),
            nextCursor = "sync:v3/opaque?+/%",
        )
        val encoded = json.parseToJsonElement(json.encodeToString(response)).jsonObject
        val decoded = json.decodeFromJsonElement(SyncPullResponse.serializer(), encoded)

        assertEquals(
            setOf("notes", "tags", "noteTombstones", "tagTombstones", "nextCursor"),
            encoded.keys,
        )
        assertEquals(response, decoded)
        assertEquals("sync:v3/opaque?+/%", decoded.nextCursor)
        assertNull(
            json.decodeFromString<SyncPullResponse>(
                """{"notes":[],"tags":[],"noteTombstones":[],"tagTombstones":[]}""",
            ).nextCursor,
        )
    }

    @Test
    fun activityDtosExposeExactRecursiveCounterKeys() {
        val privateActivity = PrivateActivityDto(
            listOf(PrivateActivityDayDto("2026-07-16", 2, 3, 1, 1)),
        )
        val publicActivity = PublicActivityDto(
            listOf(PublicActivityDayDto("2026-07-16", publicEdits = 3, published = 1)),
        )
        val privateJson = json.parseToJsonElement(json.encodeToString(privateActivity)).jsonObject
        val publicJson = json.parseToJsonElement(json.encodeToString(publicActivity)).jsonObject

        assertEquals(setOf("days"), privateJson.keys)
        assertEquals(
            setOf("date", "privateEdits", "publicEdits", "created", "published"),
            privateJson.getValue("days").jsonArray.single().jsonObject.keys,
        )
        assertEquals(setOf("days"), publicJson.keys)
        assertEquals(
            setOf("date", "publicEdits", "published"),
            publicJson.getValue("days").jsonArray.single().jsonObject.keys,
        )
    }

    @Test
    fun publicDtosExposeExactRecursivePublicKeys() {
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
        val item = PublicFeedItemDto(
            noteId = note.id,
            authorHandle = author.handle,
            authorDisplayName = author.displayName,
            title = note.title,
            excerpt = "Visible text",
            tags = note.tags,
            publishedAt = note.publishedAt,
        )
        val page = PublicFeedPageDto(listOf(item), nextCursor = "feed:v2/opaque")
        val profile = PublicAuthorProfileDto(
            author,
            PublicActivityDto(listOf(PublicActivityDayDto("2026-07-16", 3, 1))),
        )
        val noteJson = json.parseToJsonElement(json.encodeToString(note)).jsonObject
        val pageJson = json.parseToJsonElement(json.encodeToString(page)).jsonObject
        val profileJson = json.parseToJsonElement(json.encodeToString(profile)).jsonObject

        assertEquals(
            setOf("id", "author", "title", "markdown", "tags", "publishedAt", "updatedAt"),
            noteJson.keys,
        )
        assertEquals(setOf("handle", "displayName", "avatarUrl"), noteJson.getValue("author").jsonObject.keys)
        assertEquals(setOf("items", "nextCursor"), pageJson.keys)
        assertEquals(
            setOf("noteId", "authorHandle", "authorDisplayName", "title", "excerpt", "tags", "publishedAt"),
            pageJson.getValue("items").jsonArray.single().jsonObject.keys,
        )
        assertEquals(setOf("author", "activity"), profileJson.keys)
        assertEquals(setOf("handle", "displayName", "avatarUrl"), profileJson.getValue("author").jsonObject.keys)
        val profileActivity = profileJson.getValue("activity").jsonObject
        assertEquals(setOf("days"), profileActivity.keys)
        assertEquals(
            setOf("date", "publicEdits", "published"),
            profileActivity.getValue("days").jsonArray.single().jsonObject.keys,
        )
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

    private fun tagDto() = TagDto(
        id = "tag-1",
        ownerId = "user-1",
        name = "Kotlin",
        normalizedName = "kotlin",
        revision = 2,
        syncVersion = 10,
        createdAt = "2026-07-16T10:00:00Z",
        updatedAt = "2026-07-16T11:00:00Z",
    )

    private fun noteDto(markdown: String = "Text") = NoteDto(
        id = "note-1",
        ownerId = "user-1",
        title = "A note",
        markdown = markdown,
        contentFingerprint = "a".repeat(64),
        tagIds = listOf("tag-1"),
        visibility = NoteVisibility.PRIVATE,
        revision = 1,
        syncVersion = 8,
        createdAt = "2026-07-16T10:00:00Z",
        updatedAt = "2026-07-16T10:00:00Z",
    )
}
