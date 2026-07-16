package com.lestere.figurenote.core.data

import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RefreshRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.core.network.ApiClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RemoteDataSourcesTest {
    @Test
    fun authSourceUsesAnonymousSessionEndpointsAndAuthenticatedLogout() = runTest {
        var call = 0
        val engine = MockEngine { request ->
            call += 1
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("shared-test", request.headers[ApiClient.CLIENT_HEADER])
            when (call) {
                1 -> {
                    assertEquals("/v1/auth/register", request.url.encodedPath)
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals(
                        RegisterRequest(
                            email = "writer@example.com",
                            password = "password",
                            handle = "writer",
                            displayName = "Writer",
                        ),
                        ContractJson.decodeFromString(request.bodyText()),
                    )
                    jsonResponse(AUTH_SESSION_JSON)
                }

                2 -> {
                    assertEquals("/v1/auth/login", request.url.encodedPath)
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals(
                        LoginRequest("writer@example.com", "password"),
                        ContractJson.decodeFromString(request.bodyText()),
                    )
                    jsonResponse(AUTH_SESSION_JSON)
                }

                3 -> {
                    assertEquals("/v1/auth/refresh", request.url.encodedPath)
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals(
                        RefreshRequest("refresh-old"),
                        ContractJson.decodeFromString(request.bodyText()),
                    )
                    jsonResponse(AUTH_SESSION_JSON)
                }

                else -> {
                    assertEquals("/v1/auth/logout", request.url.encodedPath)
                    assertEquals("Bearer access-token", request.headers[HttpHeaders.Authorization])
                    assertEquals(
                        RefreshRequest("refresh-new"),
                        ContractJson.decodeFromString(request.bodyText()),
                    )
                    respond("", HttpStatusCode.NoContent)
                }
            }
        }
        val source = AuthRemoteDataSource(api(engine))

        val registered = source.register(
            RegisterRequest(
                email = "writer@example.com",
                password = "password",
                handle = "writer",
                displayName = "Writer",
            ),
        )
        val loggedIn = source.login(LoginRequest("writer@example.com", "password"))
        val refreshed = source.refresh(RefreshRequest("refresh-old"))
        source.logout(RefreshRequest("refresh-new"))

        assertEquals("writer", registered.user.handle)
        assertEquals("access-new", loggedIn.accessToken)
        assertEquals("refresh-new", refreshed.refreshToken)
        assertEquals(4, call)
    }

    @Test
    fun syncSourcePushesContractsAndPullsAnOpaqueCursorWithBearer() = runTest {
        var call = 0
        val operation = SyncOperationDto.DeleteNote(
            operationId = "operation-1",
            baseRevision = 7,
            noteId = "note-1",
        )
        val engine = MockEngine { request ->
            call += 1
            assertEquals("Bearer access-token", request.headers[HttpHeaders.Authorization])
            when (call) {
                1 -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals("/v1/sync/push", request.url.encodedPath)
                    assertEquals(
                        SyncPushRequest(listOf(operation)),
                        ContractJson.decodeFromString(request.bodyText()),
                    )
                    jsonResponse(SYNC_PUSH_JSON)
                }

                else -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("/v1/sync/pull", request.url.encodedPath)
                    assertEquals("opaque cursor/next", request.url.parameters["cursor"])
                    jsonResponse(SYNC_PULL_JSON)
                }
            }
        }
        val source = SyncRemoteDataSource(api(engine))

        val pushed = source.push(SyncPushRequest(listOf(operation)))
        val pulled = source.pull("opaque cursor/next")

        assertEquals(1, pushed.results.size)
        assertEquals("operation-1", pushed.results.single().operationId)
        assertEquals("next-cursor", pulled.nextCursor)
        assertEquals(2, call)
    }

    @Test
    fun publicSourceMapsFeedDetailProfileAndActivityWithoutBearer() = runTest {
        var call = 0
        val engine = MockEngine { request ->
            call += 1
            assertEquals(HttpMethod.Get, request.method)
            assertNull(request.headers[HttpHeaders.Authorization])
            when (call) {
                1 -> {
                    assertEquals("/v1/public/notes", request.url.encodedPath)
                    assertEquals("feed cursor", request.url.parameters["cursor"])
                    assertEquals("kotlin/kmp", request.url.parameters["tag"])
                    jsonResponse(PUBLIC_FEED_JSON)
                }

                2 -> {
                    assertEquals("/v1/public/notes/note-1", request.url.encodedPath)
                    jsonResponse(PUBLIC_NOTE_JSON)
                }

                3 -> {
                    assertEquals("/v1/public/authors/writer", request.url.encodedPath)
                    jsonResponse(PUBLIC_PROFILE_JSON)
                }

                else -> {
                    assertEquals("/v1/public/authors/writer/activity", request.url.encodedPath)
                    jsonResponse(PUBLIC_ACTIVITY_JSON)
                }
            }
        }
        val source = PublicRemoteDataSource(api(engine))

        val feed = source.feed(cursor = "feed cursor", tag = "kotlin/kmp")
        val note = source.detail("note-1")
        val profile = source.profile("writer")
        val activity = source.activity("writer")

        assertEquals("note-1", feed.items.single().noteId)
        assertEquals("Full public Markdown", note.markdown)
        assertEquals("Writer", profile.author.displayName)
        assertEquals(3, activity.days.single().publicEdits)
        assertEquals(4, call)
    }

    private fun api(engine: MockEngine) = ApiClient(
        client = ApiClient.createClient(engine),
        baseUrl = "https://api.figure.note/v1",
        clientName = "shared-test",
        accessToken = { "access-token" },
    )

    private suspend fun HttpRequestData.bodyText(): String = body.toByteArray().decodeToString()

    private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(content: String) =
        respond(content, HttpStatusCode.OK, JSON_HEADERS)

    private companion object {
        val JSON_HEADERS = headersOf(HttpHeaders.ContentType, "application/json")
        const val AUTH_SESSION_JSON =
            """{"user":{"id":"user-1","email":"writer@example.com","handle":"writer","displayName":"Writer","googleConnected":false,"createdAt":"2026-07-16T00:00:00Z"},"accessToken":"access-new","refreshToken":"refresh-new","expiresInSeconds":900}"""
        const val SYNC_PUSH_JSON =
            """{"results":[{"type":"acknowledged","operationId":"operation-1","revision":8,"syncVersion":12}]}"""
        const val SYNC_PULL_JSON =
            """{"notes":[],"tags":[],"noteTombstones":[],"tagTombstones":[],"nextCursor":"next-cursor"}"""
        const val PUBLIC_FEED_JSON =
            """{"items":[{"noteId":"note-1","authorHandle":"writer","authorDisplayName":"Writer","title":"Public note","excerpt":"Excerpt","tags":["kmp"],"publishedAt":"2026-07-16T00:00:00Z"}],"nextCursor":"feed-next"}"""
        const val PUBLIC_NOTE_JSON =
            """{"id":"note-1","author":{"handle":"writer","displayName":"Writer"},"title":"Public note","markdown":"Full public Markdown","tags":["kmp"],"publishedAt":"2026-07-16T00:00:00Z","updatedAt":"2026-07-16T01:00:00Z"}"""
        const val PUBLIC_PROFILE_JSON =
            """{"author":{"handle":"writer","displayName":"Writer"},"activity":{"days":[{"date":"2026-07-16","publicEdits":3,"published":1}]}}"""
        const val PUBLIC_ACTIVITY_JSON =
            """{"days":[{"date":"2026-07-16","publicEdits":3,"published":1}]}"""
    }
}
