package com.lestere.figurenote.server.sync

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDayDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.server.activity.ActivityRepository
import com.lestere.figurenote.server.activity.ActivityRoutes
import com.lestere.figurenote.server.activity.ActivityService
import com.lestere.figurenote.server.http.RouterFactory
import com.lestere.figurenote.server.publicfeed.PublicCursorCodec
import com.lestere.figurenote.server.publicfeed.PublicFeedCursor
import com.lestere.figurenote.server.publicfeed.PublicRepository
import com.lestere.figurenote.server.publicfeed.PublicRoutes
import com.lestere.figurenote.server.publicfeed.PublicService
import io.vertx.core.Vertx
import io.vertx.core.http.HttpHeaders
import io.vertx.core.http.HttpServer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class FeatureRoutesTest {
    private val ownerId = UUID.fromString("10000000-0000-0000-0000-000000000001")
    private val noteId = UUID.fromString("30000000-0000-0000-0000-000000000003")
    private val client = HttpClient.newHttpClient()
    private var vertx: Vertx? = null
    private var server: HttpServer? = null
    private lateinit var baseUrl: String

    @Before
    fun start() {
        val vertx = Vertx.vertx().also { this.vertx = it }
        val activity = ActivityService(
            RouteActivityRepository(),
            Clock.fixed(Instant.parse("2026-07-17T10:00:00Z"), ZoneOffset.UTC),
        )
        val public = PublicService(
            RoutePublicRepository(noteId),
            activity,
            PublicCursorCodec("p".repeat(32).encodeToByteArray()),
        )
        val sync = SyncService(
            RouteSyncRepository(),
            SyncCursorCodec("s".repeat(32).encodeToByteArray()),
        )
        val ownerResolver = AuthenticatedOwnerResolver { ownerId }
        val router = RouterFactory(
            vertx = vertx,
            allowedOrigins = setOf("https://notes.example.com"),
            readinessProbe = { true },
            installers = listOf(
                SyncRoutes(sync, ownerResolver)::install,
                PublicRoutes(public)::install,
                ActivityRoutes(activity, ownerResolver)::install,
            ),
        ).create()
        server = vertx.createHttpServer().requestHandler(router).listen(0)
            .toCompletionStage().toCompletableFuture().get()
        baseUrl = "http://127.0.0.1:${server!!.actualPort()}"
    }

    @After
    fun stop() {
        server?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
        vertx?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
    }

    @Test
    fun syncPushParsesAndEncodesContractJson() {
        val response = post("/v1/sync/push", """{"operations":[]}""")

        assertEquals(200, response.statusCode())
        assertEquals("{\"results\":[]}", response.body())
    }

    @Test
    fun malformedSyncJsonUsesTypedClientInputFailure() {
        val response = post("/v1/sync/push", "{")
        val error = ContractJson.decodeFromString(ApiErrorDto.serializer(), response.body())

        assertEquals(400, response.statusCode())
        assertEquals("INVALID_JSON", error.code)
    }

    @Test
    fun publicDetailAndActivityNeverExposePrivateFields() {
        val note = get("/v1/public/notes/$noteId")
        val activity = get("/v1/public/authors/quiet-writer/activity")

        assertEquals(200, note.statusCode())
        assertEquals(200, activity.statusCode())
        assertFalse(note.body().contains("ownerId"))
        assertFalse(note.body().contains("revision"))
        assertFalse(activity.body().contains("private", ignoreCase = true))
        assertFalse(activity.body().contains("created", ignoreCase = true))
    }

    private fun get(path: String): HttpResponse<String> = client.send(
        HttpRequest.newBuilder(URI.create(baseUrl + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun post(path: String, body: String): HttpResponse<String> = client.send(
        HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header(HttpHeaders.CONTENT_TYPE.toString(), "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    )
}

private class RouteSyncRepository : SyncRepository {
    override suspend fun <T> withOperation(
        ownerId: UUID,
        operationId: UUID,
        block: suspend SyncOperationContext.() -> T,
    ): T = error("Empty route test batches do not open a transaction")

    override suspend fun pull(ownerId: UUID, afterSyncVersion: Long, limit: Int): SyncChangeBatch =
        SyncChangeBatch(emptyList(), emptyList())
}

private class RoutePublicRepository(
    private val noteId: UUID,
) : PublicRepository {
    override suspend fun feed(
        after: PublicFeedCursor?,
        limit: Int,
        normalizedTag: String?,
        authorHandle: String?,
    ): List<PublicFeedItemDto> = emptyList()

    override suspend fun note(noteId: UUID): PublicNoteDto? =
        if (noteId == this.noteId) {
            PublicNoteDto(
                id = noteId.toString(),
                author = PublicAuthorDto("quiet-writer", "Quiet Writer"),
                title = "Public title",
                markdown = "Public body",
                tags = listOf("kotlin"),
                publishedAt = "2026-07-17T01:00:00Z",
                updatedAt = "2026-07-17T02:00:00Z",
            )
        } else {
            null
        }

    override suspend fun author(handle: String): PublicAuthorDto? =
        PublicAuthorDto(handle, "Quiet Writer")
}

private class RouteActivityRepository : ActivityRepository {
    override suspend fun privateActivity(
        ownerId: UUID,
        from: LocalDate,
        through: LocalDate,
    ): PrivateActivityDto = PrivateActivityDto(
        listOf(PrivateActivityDayDto("2026-07-17", 4, 3, 2, 1)),
    )

    override suspend fun publicActivity(
        handle: String,
        from: LocalDate,
        through: LocalDate,
    ): PublicActivityDto? = PublicActivityDto(
        listOf(PublicActivityDayDto("2026-07-17", 3, 1)),
    )
}
