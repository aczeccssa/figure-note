package com.lestere.figurenote.server

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.persistence.HibernateFactory
import io.vertx.core.Vertx
import kotlinx.coroutines.runBlocking
import org.testcontainers.containers.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerBootstrapIntegrationTest {
    @Test
    fun realPostgresBootstrapReadinessAndOwnedShutdown() {
        val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        var vertx: Vertx? = null
        var hibernateFactory: HibernateFactory? = null
        var server: FigureNoteServer? = null

        try {
            postgres.start()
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

    private fun validEnvironment(postgres: PostgreSQLContainer<Nothing>) = mapOf(
        "FIGURE_NOTE_DATABASE_URL" to postgres.jdbcUrl,
        "FIGURE_NOTE_DATABASE_USER" to postgres.username,
        "FIGURE_NOTE_DATABASE_PASSWORD" to postgres.password,
        "FIGURE_NOTE_JWT_PRIVATE_KEY" to "private-key",
        "FIGURE_NOTE_JWT_PUBLIC_KEY" to "public-key",
        "FIGURE_NOTE_ALLOWED_ORIGINS" to "https://notes.example.com",
        "FIGURE_NOTE_PUBLIC_WEB_URL" to "https://notes.example.com",
        "FIGURE_NOTE_GOOGLE_CLIENT_ID" to "google-client-id",
        "FIGURE_NOTE_GOOGLE_CLIENT_SECRET" to "google-client-secret",
        "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
            "https://api.example.com/v1/auth/google/callback",
    )
}
