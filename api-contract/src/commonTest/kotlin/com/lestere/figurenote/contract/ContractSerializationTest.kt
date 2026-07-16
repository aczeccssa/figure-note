package com.lestere.figurenote.contract

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.GoogleAuthorizeRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteRequest
import com.lestere.figurenote.contract.auth.GoogleCompleteResponse
import com.lestere.figurenote.contract.auth.GoogleLinkRequest
import com.lestere.figurenote.contract.auth.GoogleLinkResponse
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.notes.TagDto
import com.lestere.figurenote.contract.notes.TagMutationDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncTombstoneDto
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ContractSerializationTest {
    private val json = ContractJson

    @Test
    fun noteSnapshotsArePrivateByDefaultAndValidateFingerprints() {
        val note = noteDto()

        assertEquals(NoteVisibility.PRIVATE, note.visibility)
        assertEquals("a".repeat(64), note.contentFingerprint)
        assertFalse(note.isDeleted)
        assertEquals(
            "private",
            json.parseToJsonElement(json.encodeToString(NoteVisibility.serializer(), note.visibility)).toString().trim('"'),
        )

        listOf("abc", "A".repeat(64), "g".repeat(64)).forEach { invalidFingerprint ->
            assertFailsWith<IllegalArgumentException> {
                noteDto(contentFingerprint = invalidFingerprint)
            }
        }
    }

    @Test
    fun everySyncOperationDiscriminatorHasALiteralFixture() {
        val noteMutation = NoteMutationDto("note-1", "Draft", "Text", listOf("tag-1"))
        val tagMutation = TagMutationDto("tag-1", "Kotlin")

        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"upsert_note","operationId":"op-1","baseRevision":1,"mutation":{"id":"note-1","title":"Draft","markdown":"Text","tagIds":["tag-1"]}}""",
            SyncOperationDto.UpsertNote("op-1", 1, noteMutation),
        )
        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"delete_note","operationId":"op-2","baseRevision":2,"noteId":"note-1"}""",
            SyncOperationDto.DeleteNote("op-2", 2, "note-1"),
        )
        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"upsert_tag","operationId":"op-3","baseRevision":0,"mutation":{"id":"tag-1","name":"Kotlin"}}""",
            SyncOperationDto.UpsertTag("op-3", 0, tagMutation),
        )
        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"delete_tag","operationId":"op-4","baseRevision":1,"tagId":"tag-1"}""",
            SyncOperationDto.DeleteTag("op-4", 1, "tag-1"),
        )
        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"publish_note","operationId":"op-5","baseRevision":3,"noteId":"note-1"}""",
            SyncOperationDto.PublishNote("op-5", 3, "note-1"),
        )
        assertFixture(
            SyncOperationDto.serializer(),
            """{"type":"unpublish_note","operationId":"op-6","baseRevision":4,"noteId":"note-1"}""",
            SyncOperationDto.UnpublishNote("op-6", 4, "note-1"),
        )
    }

    @Test
    fun everySyncResultDiscriminatorHasALiteralFixture() {
        assertFixture(
            SyncOperationResultDto.serializer(),
            """{"type":"acknowledged","operationId":"op-1","revision":2,"syncVersion":9}""",
            SyncOperationResultDto.Acknowledged("op-1", 2, 9),
        )
        assertFixture(
            SyncOperationResultDto.serializer(),
            """
            {
              "type":"note_conflict",
              "operationId":"op-2",
              "remoteNote":{
                "id":"note-1",
                "ownerId":"user-1",
                "title":"Remote",
                "markdown":"Remote text",
                "contentFingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "tagIds":["tag-1"],
                "visibility":"private",
                "revision":2,
                "syncVersion":9,
                "createdAt":"2026-07-16T10:00:00Z",
                "updatedAt":"2026-07-16T11:00:00Z"
              },
              "message":"Revision changed"
            }
            """.trimIndent(),
            SyncOperationResultDto.NoteConflict(
                "op-2",
                noteDto(title = "Remote", markdown = "Remote text", revision = 2, syncVersion = 9),
                "Revision changed",
            ),
        )
        assertFixture(
            SyncOperationResultDto.serializer(),
            """
            {
              "type":"tag_conflict",
              "operationId":"op-3",
              "remoteTag":{
                "id":"tag-1",
                "ownerId":"user-1",
                "name":"Kotlin",
                "normalizedName":"kotlin",
                "revision":2,
                "syncVersion":10,
                "createdAt":"2026-07-16T10:00:00Z",
                "updatedAt":"2026-07-16T11:00:00Z"
              },
              "message":"Revision changed"
            }
            """.trimIndent(),
            SyncOperationResultDto.TagConflict("op-3", tagDto(), "Revision changed"),
        )
        assertFixture(
            SyncOperationResultDto.serializer(),
            """{"type":"rejected","operationId":"op-4","code":"VALIDATION_FAILED","message":"Invalid title"}""",
            SyncOperationResultDto.Rejected("op-4", "VALIDATION_FAILED", "Invalid title"),
        )
    }

    @Test
    fun googleCompleteAndLinkVariantsHaveLiteralFixtures() {
        assertFixture(
            GoogleAuthorizeRequest.serializer(),
            """{"returnUri":"figurenote://google","completionChallenge":"challenge"}""",
            GoogleAuthorizeRequest("figurenote://google", "challenge"),
        )
        assertFixture(
            GoogleCompleteRequest.serializer(),
            """{"type":"callback","transactionId":"tx-1","completionCode":"code-1","completionVerifier":"verifier-1"}""",
            GoogleCompleteRequest.Callback("tx-1", "code-1", "verifier-1"),
        )
        assertFixture(
            GoogleCompleteRequest.serializer(),
            """{"type":"onboarding","onboardingToken":"onboarding-1","handle":"quiet-writer","displayName":"Quiet Writer"}""",
            GoogleCompleteRequest.Onboarding("onboarding-1", "quiet-writer", "Quiet Writer"),
        )
        assertFixture(
            GoogleLinkRequest.serializer(),
            """{"type":"authorize","returnUri":"figurenote://google/link","completionChallenge":"challenge"}""",
            GoogleLinkRequest.Authorize("figurenote://google/link", "challenge"),
        )
        assertFixture(
            GoogleLinkRequest.serializer(),
            """{"type":"complete","transactionId":"tx-2","completionCode":"code-2","completionVerifier":"verifier-2"}""",
            GoogleLinkRequest.Complete("tx-2", "code-2", "verifier-2"),
        )

        assertFixture(
            GoogleCompleteResponse.serializer(),
            authenticatedResponseFixture,
            GoogleCompleteResponse.Authenticated(session(refreshToken = null)),
        )
        assertFixture(
            GoogleCompleteResponse.serializer(),
            """{"type":"onboarding_required","onboardingToken":"onboarding-1","email":"writer@example.com","suggestedDisplayName":"Quiet Writer","avatarUrl":"https://images.example.com/avatar.png"}""",
            GoogleCompleteResponse.OnboardingRequired(
                "onboarding-1",
                "writer@example.com",
                "Quiet Writer",
                "https://images.example.com/avatar.png",
            ),
        )
        assertFixture(
            GoogleLinkResponse.serializer(),
            """{"type":"authorization_required","authorizationUrl":"https://accounts.google.com/auth","transactionId":"tx-2"}""",
            GoogleLinkResponse.AuthorizationRequired("https://accounts.google.com/auth", "tx-2"),
        )
        assertFixture(
            GoogleLinkResponse.serializer(),
            linkedResponseFixture,
            GoogleLinkResponse.Linked(user(googleConnected = true)),
        )
    }

    @Test
    fun visibilityLiteralsAreStableAndUnknownValuesFailClosed() {
        assertFixture(NoteVisibility.serializer(), "\"private\"", NoteVisibility.PRIVATE)
        assertFixture(NoteVisibility.serializer(), "\"public\"", NoteVisibility.PUBLIC)

        val decoded = json.decodeFromString(NoteVisibility.serializer(), "\"future_visibility\"")

        assertEquals(NoteVisibility.UNKNOWN, decoded)
        assertEquals("\"unknown\"", json.encodeToString(NoteVisibility.serializer(), decoded))
        assertFalse(decoded == NoteVisibility.PUBLIC)
    }

    @Test
    fun refreshMaterialSupportsNativeValueAndWasmOmittedOrNullFixtures() {
        val withoutRefresh = session(refreshToken = null)
        val omitted = authenticatedSessionLiteral(refreshJson = "")
        val explicitNull = authenticatedSessionLiteral(refreshJson = ",\"refreshToken\":null")
        val native = authenticatedSessionLiteral(refreshJson = ",\"refreshToken\":\"refresh-token\"")

        assertEquals(withoutRefresh, json.decodeFromString<AuthSessionDto>(omitted))
        assertEquals(withoutRefresh, json.decodeFromString<AuthSessionDto>(explicitNull))
        assertEquals(session("refresh-token"), json.decodeFromString<AuthSessionDto>(native))

        val encodedWasm = json.parseToJsonElement(json.encodeToString(withoutRefresh)).jsonObject
        val encodedNative = json.parseToJsonElement(json.encodeToString(session("refresh-token"))).jsonObject
        assertEquals(setOf("user", "accessToken", "expiresInSeconds"), encodedWasm.keys)
        assertEquals(setOf("user", "accessToken", "refreshToken", "expiresInSeconds"), encodedNative.keys)
        assertEquals(
            setOf("id", "email", "handle", "displayName", "googleConnected", "createdAt"),
            encodedWasm.getValue("user").jsonObject.keys,
        )
        assertEquals("refresh-token", encodedNative.getValue("refreshToken").toString().trim('"'))
    }

    @Test
    fun nonNullCursorFixturesRoundTripExactly() {
        assertFixture(
            PublicFeedPageDto.serializer(),
            """{"items":[],"nextCursor":"feed:v2/opaque?+/%"}""",
            PublicFeedPageDto(emptyList(), "feed:v2/opaque?+/%"),
        )
        assertFixture(
            SyncPullResponse.serializer(),
            """{"notes":[],"tags":[],"noteTombstones":[],"tagTombstones":[],"nextCursor":"sync:v3/opaque?+/%"}""",
            SyncPullResponse(emptyList(), emptyList(), emptyList(), emptyList(), "sync:v3/opaque?+/%"),
        )
    }

    @Test
    fun canonicalJsonIgnoresUnknownFieldsAtEveryLevel() {
        val literal = """
            {
              "type":"upsert_note",
              "operationId":"op-1",
              "baseRevision":1,
              "futureRoot":{"enabled":true},
              "mutation":{
                "id":"note-1",
                "title":"Draft",
                "markdown":"Text",
                "tagIds":[],
                "futureMutationField":"ignored"
              }
            }
        """.trimIndent()

        val decoded = json.decodeFromString(SyncOperationDto.serializer(), literal)

        assertEquals(
            SyncOperationDto.UpsertNote("op-1", 1, NoteMutationDto("note-1", "Draft", "Text")),
            decoded,
        )
    }

    @Test
    fun requestsAndErrorsRetainPredictableShapes() {
        val register = RegisterRequest(
            email = "writer@example.com",
            password = "a-long-password",
            handle = "quiet-writer",
            displayName = "Quiet Writer",
        )
        val error = ApiErrorDto(
            code = "VALIDATION_FAILED",
            message = "Please check the highlighted fields.",
            fieldErrors = mapOf("email" to "Invalid email"),
            requestId = "request-1",
        )

        assertEquals(register, json.decodeFromString(json.encodeToString(register)))
        assertEquals(error, json.decodeFromString(json.encodeToString(error)))
    }

    private fun <T> assertFixture(serializer: KSerializer<T>, literal: String, expected: T) {
        assertEquals(expected, json.decodeFromString(serializer, literal))
        assertEquals(
            json.parseToJsonElement(literal),
            json.encodeToJsonElement(serializer, expected),
        )
    }

    private fun authenticatedSessionLiteral(refreshJson: String): String =
        """
        {
          "user":{
            "id":"user-1",
            "email":"writer@example.com",
            "handle":"quiet-writer",
            "displayName":"Quiet Writer",
            "googleConnected":false,
            "createdAt":"2026-07-16T10:00:00Z"
          },
          "accessToken":"access-token"$refreshJson,
          "expiresInSeconds":900
        }
        """.trimIndent()

    private fun session(refreshToken: String?) = AuthSessionDto(
        user = user(),
        accessToken = "access-token",
        refreshToken = refreshToken,
        expiresInSeconds = 900,
    )

    private fun user(googleConnected: Boolean = false) = UserDto(
        id = "user-1",
        email = "writer@example.com",
        handle = "quiet-writer",
        displayName = "Quiet Writer",
        googleConnected = googleConnected,
        createdAt = "2026-07-16T10:00:00Z",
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

    private fun noteDto(
        title: String = "Offline edit",
        markdown: String = "Text",
        revision: Long = 2,
        syncVersion: Long = 8,
        contentFingerprint: String = "a".repeat(64),
    ) = NoteDto(
        id = "note-1",
        ownerId = "user-1",
        title = title,
        markdown = markdown,
        contentFingerprint = contentFingerprint,
        tagIds = listOf("tag-1"),
        visibility = NoteVisibility.PRIVATE,
        revision = revision,
        syncVersion = syncVersion,
        createdAt = "2026-07-16T10:00:00Z",
        updatedAt = "2026-07-16T11:00:00Z",
    )

    private companion object {
        val authenticatedResponseFixture = """
            {
              "type":"authenticated",
              "session":{
                "user":{
                  "id":"user-1",
                  "email":"writer@example.com",
                  "handle":"quiet-writer",
                  "displayName":"Quiet Writer",
                  "googleConnected":false,
                  "createdAt":"2026-07-16T10:00:00Z"
                },
                "accessToken":"access-token",
                "expiresInSeconds":900
              }
            }
        """.trimIndent()

        val linkedResponseFixture = """
            {
              "type":"linked",
              "user":{
                "id":"user-1",
                "email":"writer@example.com",
                "handle":"quiet-writer",
                "displayName":"Quiet Writer",
                "googleConnected":true,
                "createdAt":"2026-07-16T10:00:00Z"
              }
            }
        """.trimIndent()
    }
}
