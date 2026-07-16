package com.lestere.figurenote.core.sync

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.core.data.SyncRemoteDataSource
import com.lestere.figurenote.core.database.InMemoryLocalDatabase
import com.lestere.figurenote.core.network.ApiClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class NetworkSyncTransportTest {
    @Test
    fun syncPullsTheNextServerPageAfterAFullPageOfOneHundredChanges() = runTest {
        val requestedCursors = mutableListOf<String?>()
        val responses = ArrayDeque(
            listOf(
                response(notes = notes(0 until 100), nextCursor = "cursor-100"),
                response(notes = notes(100 until 120), nextCursor = "cursor-120"),
            ),
        )
        val engine = MockEngine { request ->
            requestedCursors += request.url.parameters["cursor"]
            jsonResponse(responses.removeFirst())
        }
        val database = InMemoryLocalDatabase()
        val transport = NetworkSyncTransport(
            SyncRemoteDataSource(
                ApiClient(
                    client = ApiClient.createClient(engine),
                    baseUrl = "https://api.figure.note/v1",
                    clientName = "sync-test",
                    accessToken = { "access-token" },
                ),
            ),
        )

        val result = SyncEngine(database, transport, ownerId = OWNER_ID)
            .sync(SyncReason.Startup)

        assertEquals(listOf(null, "cursor-100"), requestedCursors)
        assertEquals(120, database.notes.value.size)
        assertEquals("cursor-120", database.syncCursor(OWNER_ID))
        assertEquals(120, assertIs<SyncResult.Success>(result).pulled)
    }

    @Test
    fun fullPageDoesNotContinueWhenTheServerCursorDoesNotAdvance() = runTest {
        val engine = MockEngine {
            jsonResponse(response(notes = notes(0 until 100), nextCursor = "same-cursor"))
        }
        val transport = NetworkSyncTransport(
            SyncRemoteDataSource(
                ApiClient(
                    client = ApiClient.createClient(engine),
                    baseUrl = "https://api.figure.note/v1",
                    clientName = "sync-test",
                    accessToken = { "access-token" },
                ),
            ),
        )

        val page = transport.pull("same-cursor")

        assertFalse(page.hasMore)
    }

    private fun notes(indices: IntRange): List<NoteDto> = indices.map { index ->
        NoteDto(
            id = "note-$index",
            ownerId = OWNER_ID,
            title = "Note $index",
            markdown = "Body $index",
            contentFingerprint = "a".repeat(64),
            visibility = NoteVisibility.PRIVATE,
            revision = 1,
            syncVersion = index + 1L,
            createdAt = "2026-07-16T00:00:00Z",
            updatedAt = "2026-07-16T00:00:00Z",
        )
    }

    private fun response(notes: List<NoteDto>, nextCursor: String): String =
        ContractJson.encodeToString(
            SyncPullResponse(
                notes = notes,
                tags = emptyList(),
                noteTombstones = emptyList(),
                tagTombstones = emptyList(),
                nextCursor = nextCursor,
            ),
        )

    private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(content: String) =
        respond(content, HttpStatusCode.OK, JSON_HEADERS)

    private companion object {
        const val OWNER_ID = "22222222-2222-4222-8222-222222222222"
        val JSON_HEADERS = headersOf(HttpHeaders.ContentType, "application/json")
    }
}
