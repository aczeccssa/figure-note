package com.lestere.figurenote.server

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.http.RouterFactory
import com.lestere.figurenote.server.persistence.HibernateFactory
import io.vertx.core.Vertx
import io.vertx.core.http.HttpServer
import java.util.concurrent.atomic.AtomicBoolean

fun main() {
    val server = FigureNoteServer.start(AppConfig.fromEnvironment())
    Runtime.getRuntime().addShutdownHook(
        Thread(server::close, "figure-note-shutdown"),
    )
}

class FigureNoteServer private constructor(
    private val vertx: Vertx,
    private val httpServer: HttpServer,
    private val hibernateFactory: HibernateFactory,
) {
    private val closed = AtomicBoolean()

    val actualPort: Int
        get() = httpServer.actualPort()

    suspend fun isReady(): Boolean = hibernateFactory.isReady()

    fun close() {
        if (!closed.compareAndSet(false, true)) return

        var firstFailure: Throwable? = null
        fun closeResource(block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                if (firstFailure == null) {
                    firstFailure = failure
                } else {
                    firstFailure.addSuppressed(failure)
                }
            }
        }

        closeResource {
            httpServer.close().toCompletionStage().toCompletableFuture().get()
        }
        closeResource(hibernateFactory::close)
        closeResource {
            vertx.close().toCompletionStage().toCompletableFuture().get()
        }
        firstFailure?.let { throw it }
    }

    companion object {
        fun start(config: AppConfig): FigureNoteServer {
            val vertx = Vertx.vertx()
            val hibernateFactory = try {
                HibernateFactory.create(vertx, config)
            } catch (failure: Throwable) {
                runCatching {
                    vertx.close().toCompletionStage().toCompletableFuture().get()
                }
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
                val router = RouterFactory(
                    vertx = vertx,
                    allowedOrigins = config.allowedOrigins,
                    readinessProbe = hibernateFactory::isReady,
                ).create()
                val httpServer = vertx.createHttpServer()
                    .requestHandler(router)
                    .listen(config.httpPort, config.httpHost)
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get()
                return FigureNoteServer(vertx, httpServer, hibernateFactory)
            } catch (failure: Throwable) {
                runCatching { hibernateFactory.close() }
                runCatching {
                    vertx.close().toCompletionStage().toCompletableFuture().get()
                }
                throw failure
            }
        }
    }
}
