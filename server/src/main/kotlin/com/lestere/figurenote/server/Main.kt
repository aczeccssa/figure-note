package com.lestere.figurenote.server

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.http.RouterFactory
import com.lestere.figurenote.server.persistence.HibernateFactory
import io.vertx.core.Context
import io.vertx.core.Future
import io.vertx.core.Vertx
import io.vertx.core.http.HttpServer
import java.util.concurrent.ExecutionException

fun main() {
    val server = FigureNoteServer.start(AppConfig.fromEnvironment())
    try {
        Runtime.getRuntime().addShutdownHook(
            Thread(server::close, "figure-note-shutdown"),
        )
    } catch (failure: Throwable) {
        try {
            server.close()
        } catch (cleanupFailure: Throwable) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}

class FigureNoteServer private constructor(
    private val vertx: Vertx,
    private val httpServer: HttpServer,
    private val hibernateFactory: HibernateFactory,
) : AutoCloseable {
    private val shutdown = ShutdownCoordinator(
        listOf(
            httpServer::close,
            {
                try {
                    hibernateFactory.close()
                    Future.succeededFuture()
                } catch (failure: Throwable) {
                    Future.failedFuture(failure)
                }
            },
            vertx::close,
        ),
    )

    val actualPort: Int
        get() = httpServer.actualPort()

    suspend fun isReady(): Boolean = hibernateFactory.isReady()

    fun closeAsync(): Future<Void> = shutdown.closeAsync()

    override fun close() {
        check(!Context.isOnEventLoopThread()) {
            "FigureNoteServer.close() cannot block an event-loop thread; use closeAsync()"
        }
        await(closeAsync())
    }

    companion object {
        fun start(config: AppConfig): FigureNoteServer {
            check(!Context.isOnEventLoopThread()) {
                "FigureNoteServer.start() cannot block an event-loop thread"
            }
            val vertx = Vertx.vertx()
            val hibernateFactory = try {
                HibernateFactory.create(vertx, config)
            } catch (failure: Throwable) {
                attachCleanupFailure(failure) { await(vertx.close()) }
                throw failure
            }
            return start(config, vertx, hibernateFactory)
        }

        internal fun start(
            config: AppConfig,
            vertx: Vertx,
            hibernateFactory: HibernateFactory,
        ): FigureNoteServer {
            try {
                hibernateFactory.validateRequiredSchema().await().indefinitely()
                val router = RouterFactory(
                    vertx = vertx,
                    allowedOrigins = config.allowedOrigins,
                    readinessProbe = hibernateFactory::isReady,
                ).create()
                val httpServer = vertx.createHttpServer()
                    .requestHandler(router)
                    .listen(config.httpPort, config.httpHost)
                    .let(::await)
                return FigureNoteServer(vertx, httpServer, hibernateFactory)
            } catch (failure: Throwable) {
                attachCleanupFailure(failure, hibernateFactory::close)
                attachCleanupFailure(failure) { await(vertx.close()) }
                throw failure
            }
        }

        private fun attachCleanupFailure(
            original: Throwable,
            cleanup: () -> Unit,
        ) {
            try {
                cleanup()
            } catch (cleanupFailure: Throwable) {
                original.addSuppressed(cleanupFailure)
            }
        }

        private fun <T> await(future: Future<T>): T = try {
            future.toCompletionStage().toCompletableFuture().get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }
}
