package com.lestere.figurenote.server

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.http.RouterFactory
import com.lestere.figurenote.server.persistence.HibernateFactory
import io.vertx.core.Vertx
import java.util.concurrent.atomic.AtomicBoolean

fun main() {
    val config = AppConfig.fromEnvironment()
    val vertx = Vertx.vertx()
    var hibernateFactory: HibernateFactory? = null

    try {
        hibernateFactory = HibernateFactory.create(vertx, config)
        val router = RouterFactory(
            vertx = vertx,
            allowedOrigins = config.allowedOrigins,
            readinessProbe = hibernateFactory::isReady,
        ).create()
        val server = vertx.createHttpServer()
            .requestHandler(router)
            .listen(config.httpPort, config.httpHost)
            .toCompletionStage()
            .toCompletableFuture()
            .get()
        val closing = AtomicBoolean()

        Runtime.getRuntime().addShutdownHook(
            Thread(
                {
                    if (closing.compareAndSet(false, true)) {
                        runCatching {
                            server.close().toCompletionStage().toCompletableFuture().get()
                        }
                        runCatching { hibernateFactory.close() }
                        runCatching {
                            vertx.close().toCompletionStage().toCompletableFuture().get()
                        }
                    }
                },
                "figure-note-shutdown",
            ),
        )
    } catch (failure: Throwable) {
        runCatching { hibernateFactory?.close() }
        runCatching { vertx.close().toCompletionStage().toCompletableFuture().get() }
        throw failure
    }
}
