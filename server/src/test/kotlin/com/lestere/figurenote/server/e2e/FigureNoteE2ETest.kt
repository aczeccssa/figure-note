package com.lestere.figurenote.server.e2e

import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.notes.NoteMutationDto
import com.lestere.figurenote.contract.notes.NoteVisibility
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.contract.sync.SyncOperationDto
import com.lestere.figurenote.contract.sync.SyncOperationResultDto
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.contract.sync.SyncPushResponse
import com.lestere.figurenote.server.FigureNoteServer
import com.lestere.figurenote.server.config.AppConfig
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPairGenerator
import java.sql.DriverManager
import java.time.Duration
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.testcontainers.containers.PostgreSQLContainer

class FigureNoteE2ETest {
    @Test
    fun productionServerSupportsAuthenticatedSyncPublishingAndVisibilitySafeActivity() {
        val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        var server: FigureNoteServer? = null
        try {
            postgres.start()
            applySchema(postgres)
            val keys = KeyPairGenerator.getInstance("RSA")
                .apply { initialize(2_048) }
                .generateKeyPair()
            val config = config(
                postgres = postgres,
                privateKeyPem = pem("PRIVATE KEY", keys.private.encoded),
                publicKeyPem = pem("PUBLIC KEY", keys.public.encoded),
            )
            server = FigureNoteServer.start(config)
            val api = ApiClient("http://127.0.0.1:${server.actualPort}")

            val registration = api.post(
                path = "/v1/auth/register",
                body = ContractJson.encodeToString(
                    RegisterRequest.serializer(),
                    RegisterRequest(
                        email = "  Writer@Example.COM ",
                        password = "correct horse battery staple",
                        handle = "quiet-writer",
                        displayName = "Quiet Writer",
                    ),
                ),
            )
            assertEquals(201, registration.statusCode())
            val registeredSession = ContractJson.decodeFromString(
                AuthSessionDto.serializer(),
                registration.body(),
            )
            assertEquals("writer@example.com", registeredSession.user.email)
            assertNotNull(registeredSession.refreshToken)

            val login = api.post(
                path = "/v1/auth/login",
                body = ContractJson.encodeToString(
                    LoginRequest.serializer(),
                    LoginRequest(
                        email = "WRITER@example.com",
                        password = "correct horse battery staple",
                    ),
                ),
            )
            assertEquals(200, login.statusCode())
            val session = ContractJson.decodeFromString(AuthSessionDto.serializer(), login.body())
            assertEquals(registeredSession.user.id, session.user.id)
            val accessToken = session.accessToken

            val noteId = UUID.randomUUID().toString()
            val createOperationId = UUID.randomUUID().toString()
            val create = api.syncPush(
                accessToken,
                SyncOperationDto.UpsertNote(
                    operationId = createOperationId,
                    baseRevision = 0,
                    mutation = NoteMutationDto(
                        id = noteId,
                        title = "E2E note",
                        markdown = "Private first, deliberately public later.",
                    ),
                ),
            )
            val createAck = assertIs<SyncOperationResultDto.Acknowledged>(create.results.single())
            assertEquals(createOperationId, createAck.operationId)
            assertEquals(1, createAck.revision)

            val pullResponse = api.get("/v1/sync/pull", accessToken)
            assertEquals(200, pullResponse.statusCode())
            val pull = ContractJson.decodeFromString(SyncPullResponse.serializer(), pullResponse.body())
            val privateNote = pull.notes.single { it.id == noteId }
            assertEquals(NoteVisibility.PRIVATE, privateNote.visibility)
            assertEquals(1, privateNote.revision)
            assertNotNull(pull.nextCursor)

            val privateFeed = api.get("/v1/public/notes")
            assertEquals(200, privateFeed.statusCode())
            assertTrue(
                ContractJson.decodeFromString(PublicFeedPageDto.serializer(), privateFeed.body())
                    .items.isEmpty(),
            )

            val conflictOperationId = UUID.randomUUID().toString()
            val conflict = api.syncPush(
                accessToken,
                SyncOperationDto.UpsertNote(
                    operationId = conflictOperationId,
                    baseRevision = 0,
                    mutation = NoteMutationDto(
                        id = noteId,
                        title = "Stale edit",
                        markdown = "This edit must conflict.",
                    ),
                ),
            )
            val conflictResult = assertIs<SyncOperationResultDto.NoteConflict>(
                conflict.results.single(),
            )
            assertEquals(conflictOperationId, conflictResult.operationId)
            assertEquals("E2E note", conflictResult.remoteNote.title)
            assertEquals(1, conflictResult.remoteNote.revision)

            val publish = api.syncPush(
                accessToken,
                SyncOperationDto.PublishNote(
                    operationId = UUID.randomUUID().toString(),
                    baseRevision = createAck.revision,
                    noteId = noteId,
                ),
            )
            val publishAck = assertIs<SyncOperationResultDto.Acknowledged>(publish.results.single())
            assertEquals(2, publishAck.revision)

            val publicFeedResponse = api.get("/v1/public/notes")
            assertEquals(200, publicFeedResponse.statusCode())
            val publicFeed = ContractJson.decodeFromString(
                PublicFeedPageDto.serializer(),
                publicFeedResponse.body(),
            )
            assertEquals(listOf(noteId), publicFeed.items.map { it.noteId })
            assertFalse(publicFeedResponse.body().contains("writer@example.com"))

            val publicDetailResponse = api.get("/v1/public/notes/$noteId")
            assertEquals(200, publicDetailResponse.statusCode())
            val publicDetail = ContractJson.decodeFromString(
                PublicNoteDto.serializer(),
                publicDetailResponse.body(),
            )
            assertEquals("quiet-writer", publicDetail.author.handle)
            assertEquals("Private first, deliberately public later.", publicDetail.markdown)
            listOf("ownerId", "revision", "syncVersion", "contentFingerprint", "email").forEach {
                forbiddenField -> assertFalse(publicDetailResponse.body().contains(forbiddenField))
            }

            val anonymousPrivateActivity = api.get("/v1/me/activity")
            assertEquals(401, anonymousPrivateActivity.statusCode())

            val privateActivityResponse = api.get("/v1/me/activity", accessToken)
            assertEquals(200, privateActivityResponse.statusCode())
            val privateActivity = ContractJson.decodeFromString(
                PrivateActivityDto.serializer(),
                privateActivityResponse.body(),
            )
            assertTrue(privateActivity.days.sumOf { it.privateEdits } >= 1)
            assertTrue(privateActivity.days.sumOf { it.created } >= 1)
            assertTrue(privateActivity.days.sumOf { it.published } >= 1)

            val publicActivityResponse = api.get("/v1/public/authors/quiet-writer/activity")
            assertEquals(200, publicActivityResponse.statusCode())
            val publicActivity = ContractJson.decodeFromString(
                PublicActivityDto.serializer(),
                publicActivityResponse.body(),
            )
            assertTrue(publicActivity.days.sumOf { it.published } >= 1)
            assertFalse(publicActivityResponse.body().contains("privateEdits"))
            assertFalse(publicActivityResponse.body().contains("created"))
            assertFalse(publicActivityResponse.body().contains("writer@example.com"))

            val unpublish = api.syncPush(
                accessToken,
                SyncOperationDto.UnpublishNote(
                    operationId = UUID.randomUUID().toString(),
                    baseRevision = publishAck.revision,
                    noteId = noteId,
                ),
            )
            val unpublishAck = assertIs<SyncOperationResultDto.Acknowledged>(
                unpublish.results.single(),
            )
            assertEquals(3, unpublishAck.revision)

            val hiddenDetail = api.get("/v1/public/notes/$noteId")
            assertEquals(404, hiddenDetail.statusCode())
            val hiddenError = ContractJson.decodeFromString(
                ApiErrorDto.serializer(),
                hiddenDetail.body(),
            )
            assertEquals("NOT_FOUND", hiddenError.code)
            val feedAfterUnpublish = ContractJson.decodeFromString(
                PublicFeedPageDto.serializer(),
                api.get("/v1/public/notes").body(),
            )
            assertTrue(feedAfterUnpublish.items.isEmpty())
        } finally {
            runCatching { server?.close() }
            if (postgres.isRunning) postgres.stop()
        }
    }

    private fun ApiClient.syncPush(
        accessToken: String,
        operation: SyncOperationDto,
    ): SyncPushResponse {
        val response = post(
            path = "/v1/sync/push",
            body = ContractJson.encodeToString(
                SyncPushRequest.serializer(),
                SyncPushRequest(listOf(operation)),
            ),
            accessToken = accessToken,
        )
        assertEquals(200, response.statusCode(), response.body())
        return ContractJson.decodeFromString(SyncPushResponse.serializer(), response.body())
    }

    private fun applySchema(postgres: PostgreSQLContainer<Nothing>) {
        val schema = checkNotNull(FigureNoteE2ETest::class.java.getResource("/schema.sql")) {
            "schema.sql is missing"
        }.readText()
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use {
            connection ->
            connection.createStatement().use { statement -> statement.execute(schema) }
        }
    }

    private fun config(
        postgres: PostgreSQLContainer<Nothing>,
        privateKeyPem: String,
        publicKeyPem: String,
    ) = AppConfig(
        httpHost = "127.0.0.1",
        httpPort = 0,
        databaseUrl = postgres.jdbcUrl,
        databaseUser = postgres.username,
        databasePassword = postgres.password,
        jwtPrivateKey = privateKeyPem,
        jwtPublicKey = publicKeyPem,
        allowedOrigins = setOf("https://notes.example.com"),
        publicWebUrl = "https://notes.example.com",
        googleClientId = "google-client-id",
        googleClientSecret = "google-client-secret",
        googleRedirectUri = "https://api.example.com/v1/auth/google/callback",
        cursorHmacSecret = "0123456789abcdef0123456789abcdef",
        oauthReturnUris = setOf("https://notes.example.com", "figurenote://auth/google"),
        accessTokenMinutes = 15,
        refreshTokenDays = 30,
    )

    private fun pem(label: String, encoded: ByteArray): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(encoded)
        return "-----BEGIN $label-----\n$body\n-----END $label-----"
    }

    private class ApiClient(private val baseUrl: String) {
        private val client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build()

        fun get(path: String, accessToken: String? = null): HttpResponse<String> = send(
            HttpRequest.newBuilder(URI.create(baseUrl + path)).GET(),
            accessToken,
        )

        fun post(
            path: String,
            body: String,
            accessToken: String? = null,
        ): HttpResponse<String> = send(
            HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)),
            accessToken,
        )

        private fun send(
            request: HttpRequest.Builder,
            accessToken: String?,
        ): HttpResponse<String> {
            request.header("Accept", "application/json")
                .timeout(Duration.ofSeconds(20))
            accessToken?.let { request.header("Authorization", "Bearer $it") }
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }
    }
}
