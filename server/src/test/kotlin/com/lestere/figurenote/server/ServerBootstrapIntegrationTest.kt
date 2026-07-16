package com.lestere.figurenote.server

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.persistence.HibernateFactory
import com.lestere.figurenote.server.persistence.SchemaMismatchException
import io.vertx.core.Vertx
import kotlinx.coroutines.runBlocking
import org.testcontainers.containers.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerBootstrapIntegrationTest {
    @Test
    fun packagedSchemaValidationBootstrapReadinessAndOwnedShutdown() {
        val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        var vertx: Vertx? = null
        var hibernateFactory: HibernateFactory? = null
        var server: FigureNoteServer? = null

        try {
            postgres.start()
            applyPackagedSchema(postgres)
            val config = AppConfig.fromEnvironment(validEnvironment(postgres))
            vertx = Vertx.vertx()
            hibernateFactory = HibernateFactory.create(vertx, config)

            assertTrue(runBlocking { hibernateFactory.isReady() })

            server = FigureNoteServer.start(
                config = config.copy(httpPort = 0),
                vertx = vertx,
                hibernateFactory = hibernateFactory,
            )
            assertTrue(server.actualPort > 0)
            assertTrue(runBlocking { server.isReady() })

            val response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:${server.actualPort}/health/ready"),
                ).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, response.statusCode())
            assertEquals("{\"status\":\"ready\"}", response.body())

            val sessionFactory = hibernateFactory.sessionFactory
            val ownedVertx = vertx
            server.close()
            server.close()

            assertFalse(sessionFactory.isOpen)
            ownedVertx.close().toCompletionStage().toCompletableFuture().get()
        } finally {
            runCatching { server?.close() }
            if (server == null) {
                runCatching { hibernateFactory?.close() }
                runCatching {
                    vertx?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
                }
            }
            if (postgres.isRunning) postgres.stop()
        }
    }

    @Test
    fun freshDatabaseFailsValidationWithOnlyMissingTableIdentifiers() {
        withHibernateFactory { postgres, hibernateFactory ->
            val mismatch = assertFailsWith<SchemaMismatchException> {
                hibernateFactory.validateRequiredSchema().await().indefinitely()
            }

            assertEquals(
                sortedSetOf(
                    "table.external_identities",
                    "table.note_activity_daily",
                    "table.note_tags",
                    "table.notes",
                    "table.oauth_transactions",
                    "table.password_credentials",
                    "table.processed_operations",
                    "table.refresh_sessions",
                    "table.tags",
                    "table.users",
                ),
                mismatch.missingIdentifiers,
            )
            assertFalse(mismatch.message.orEmpty().contains(postgres.jdbcUrl))
            assertFalse(mismatch.message.orEmpty().contains(postgres.password))
        }
    }

    @Test
    fun missingCriticalColumnFailsValidationWithOnlyItsSchemaIdentifier() {
        withHibernateFactory(
            setupDatabase = { postgres ->
                applyPackagedSchema(postgres)
                executeSql(postgres, "ALTER TABLE users DROP COLUMN avatar_url")
            },
        ) { _, hibernateFactory ->
            val mismatch = assertFailsWith<SchemaMismatchException> {
                hibernateFactory.validateRequiredSchema().await().indefinitely()
            }

            assertEquals(
                setOf("column.users.avatar_url"),
                mismatch.missingIdentifiers,
            )
        }
    }

    private fun withHibernateFactory(
        setupDatabase: (PostgreSQLContainer<Nothing>) -> Unit = {},
        block: (PostgreSQLContainer<Nothing>, HibernateFactory) -> Unit,
    ) {
        val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        var vertx: Vertx? = null
        var hibernateFactory: HibernateFactory? = null

        try {
            postgres.start()
            setupDatabase(postgres)
            val config = AppConfig.fromEnvironment(validEnvironment(postgres))
            val startedVertx = Vertx.vertx()
            vertx = startedVertx
            val createdFactory = HibernateFactory.create(startedVertx, config)
            hibernateFactory = createdFactory
            block(postgres, createdFactory)
        } finally {
            runCatching { hibernateFactory?.close() }
            runCatching {
                vertx?.close()?.toCompletionStage()?.toCompletableFuture()?.get()
            }
            if (postgres.isRunning) postgres.stop()
        }
    }

    private fun applyPackagedSchema(postgres: PostgreSQLContainer<Nothing>) {
        val schema = checkNotNull(
            ServerBootstrapIntegrationTest::class.java.getResource("/schema.sql"),
        ) { "schema.sql is missing" }.readText()
        executeSql(postgres, schema)
    }

    private fun executeSql(postgres: PostgreSQLContainer<Nothing>, sql: String) {
        DriverManager.getConnection(
            postgres.jdbcUrl,
            postgres.username,
            postgres.password,
        ).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(sql)
            }
        }
    }

    private fun validEnvironment(postgres: PostgreSQLContainer<Nothing>) = mapOf(
        "FIGURE_NOTE_DATABASE_URL" to postgres.jdbcUrl,
        "FIGURE_NOTE_DATABASE_USER" to postgres.username,
        "FIGURE_NOTE_DATABASE_PASSWORD" to postgres.password,
        "FIGURE_NOTE_JWT_PRIVATE_KEY" to testPrivateKey,
        "FIGURE_NOTE_JWT_PUBLIC_KEY" to testPublicKey,
        "FIGURE_NOTE_ALLOWED_ORIGINS" to "https://notes.example.com",
        "FIGURE_NOTE_PUBLIC_WEB_URL" to "https://notes.example.com",
        "FIGURE_NOTE_GOOGLE_CLIENT_ID" to "google-client-id",
        "FIGURE_NOTE_GOOGLE_CLIENT_SECRET" to "google-client-secret",
        "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
            "https://api.example.com/v1/auth/google/callback",
        "FIGURE_NOTE_CURSOR_HMAC_SECRET" to "0123456789abcdef0123456789abcdef",
    )

    private companion object {
        val keyPair = KeyPairGenerator.getInstance("RSA")
            .apply { initialize(2048) }
            .generateKeyPair()
        val testPrivateKey = pem("PRIVATE KEY", keyPair.private.encoded)
        val testPublicKey = pem("PUBLIC KEY", keyPair.public.encoded)

        fun pem(label: String, bytes: ByteArray): String {
            val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)
            return "-----BEGIN $label-----\n$body\n-----END $label-----"
        }
    }
}
