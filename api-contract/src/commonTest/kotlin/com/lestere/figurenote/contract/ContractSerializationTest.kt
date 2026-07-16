package com.lestere.figurenote.contract

import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.auth.UserDto
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncPushRequest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ContractSerializationTest {
    private val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun newNotesArePrivateByDefaultAndCarryAContentFingerprint() {
        val note = noteDto()

        assertEquals(NoteVisibility.PRIVATE, note.visibility)
        assertEquals("a".repeat(64), note.contentFingerprint)
        assertFalse(note.isDeleted)
        assertTrue(json.encodeToString(note).contains("\"visibility\":\"private\""))
    }

    @Test
    fun noteContentFingerprintMustBeLowercaseSha256Hex() {
        listOf("abc", "A".repeat(64), "g".repeat(64)).forEach { invalidFingerprint ->
            assertFailsWith<IllegalArgumentException> {
                noteDto(contentFingerprint = invalidFingerprint)
            }
        }
    }

    @Test
    fun syncOperationsRoundTripWithStableTypeNames() {
        val request = SyncPushRequest(
            operations = listOf(
                SyncOperationDto.UpsertNote(
                    operationId = "operation-1",
                    baseRevision = 2,
                    note = noteDto(),
                ),
            ),
        )

        val encoded = json.encodeToString(request)
        val decoded = json.decodeFromString<SyncPushRequest>(encoded)

        assertTrue(encoded.contains("\"type\":\"upsert_note\""))
        assertIs<SyncOperationDto.UpsertNote>(decoded.operations.single())
        assertEquals(request, decoded)
    }

    @Test
    fun authResponsesNeverContainPasswordFields() {
        val session = session(refreshToken = "refresh-token")

        val encoded = json.encodeToString(session)

        assertFalse(encoded.contains("password", ignoreCase = true))
        assertFalse(encoded.contains("hash", ignoreCase = true))
    }

    @Test
    fun wasmSessionCanOmitNullableRefreshMaterial() {
        val wasmJson = Json {
            encodeDefaults = false
            explicitNulls = false
        }
        val session = session(refreshToken = null)

        val encoded = wasmJson.encodeToString(session)

        assertFalse(encoded.contains("refreshToken"))
        assertEquals(session, wasmJson.decodeFromString(encoded))
    }

    @Test
    fun requestsAndErrorsHavePredictableWireShapes() {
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

    @Test
    fun publicFeedUsesAnOpaqueNullableCursor() {
        val page = PublicFeedPageDto(items = emptyList(), nextCursor = null)
        val encoded = json.encodeToString(page)

        assertTrue(encoded.contains("\"nextCursor\":null"))
        assertEquals(page, json.decodeFromString(encoded))
    }

    @Test
    fun publicFeedPreservesAnOpaqueNonNullCursorExactly() {
        val opaqueCursor = "feed:v2/eyJwdWJsaXNoZWRBdCI6IjIwMjYtMDctMTZUMTA6MDA6MDBaIn0=?+/%"
        val page = PublicFeedPageDto(items = emptyList(), nextCursor = opaqueCursor)

        val decoded = json.decodeFromString<PublicFeedPageDto>(json.encodeToString(page))

        assertEquals(opaqueCursor, decoded.nextCursor)
    }

    private fun session(refreshToken: String?) = AuthSessionDto(
        user = UserDto(
            id = "user-1",
            email = "writer@example.com",
            handle = "quiet-writer",
            displayName = "Quiet Writer",
            googleConnected = false,
            createdAt = "2026-07-16T10:00:00Z",
        ),
        accessToken = "access-token",
        refreshToken = refreshToken,
        expiresInSeconds = 900,
    )

    private fun noteDto(contentFingerprint: String = "a".repeat(64)) = NoteDto(
        id = "note-1",
        ownerId = "user-1",
        title = "Offline edit",
        markdown = "Text",
        contentFingerprint = contentFingerprint,
        revision = 2,
        syncVersion = 8,
        createdAt = "2026-07-16T10:00:00Z",
        updatedAt = "2026-07-16T10:05:00Z",
    )
}
