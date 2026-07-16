package com.lestere.figurenote.server

import io.vertx.core.Future
import io.vertx.core.Promise
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ShutdownCoordinatorTest {
    @Test
    fun concurrentCallersShareOneOrderedShutdown() {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val httpGate = Promise.promise<Void>()
        val coordinator = ShutdownCoordinator(
            listOf(
                {
                    calls += "http"
                    httpGate.future()
                },
                {
                    calls += "hibernate"
                    Future.succeededFuture()
                },
                {
                    calls += "vertx"
                    Future.succeededFuture()
                },
            ),
        )

        val first = coordinator.closeAsync()
        val concurrent = coordinator.closeAsync()

        assertSame(first, concurrent)
        assertEquals(listOf("http"), calls)

        httpGate.complete()
        first.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
        coordinator.closeAsync().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS)

        assertEquals(listOf("http", "hibernate", "vertx"), calls)
    }

    @Test
    fun failedShutdownClosesLaterResourcesAndRetriesOnlyIncompleteSteps() {
        val calls = mutableListOf<String>()
        var httpAttempts = 0
        val coordinator = ShutdownCoordinator(
            listOf(
                {
                    calls += "http"
                    httpAttempts += 1
                    if (httpAttempts == 1) {
                        Future.failedFuture(IllegalStateException("http close failed"))
                    } else {
                        Future.succeededFuture()
                    }
                },
                {
                    calls += "hibernate"
                    Future.succeededFuture()
                },
                {
                    calls += "vertx"
                    Future.succeededFuture()
                },
            ),
        )

        assertFailsWith<Exception> {
            coordinator.closeAsync().toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS)
        }
        assertEquals(listOf("http", "hibernate", "vertx"), calls)

        coordinator.closeAsync().toCompletionStage().toCompletableFuture()
            .get(5, TimeUnit.SECONDS)

        assertEquals(listOf("http", "hibernate", "vertx", "http"), calls)
    }

    @Test
    fun shutdownAggregatesFailuresWithoutSkippingResources() {
        val firstFailure = IllegalStateException("http close failed")
        val secondFailure = IllegalStateException("hibernate close failed")
        val calls = mutableListOf<String>()
        val coordinator = ShutdownCoordinator(
            listOf(
                {
                    calls += "http"
                    Future.failedFuture(firstFailure)
                },
                {
                    calls += "hibernate"
                    Future.failedFuture(secondFailure)
                },
                {
                    calls += "vertx"
                    Future.succeededFuture()
                },
            ),
        )

        val thrown = assertFailsWith<Exception> {
            coordinator.closeAsync().toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS)
        }

        val cause = thrown.cause ?: thrown
        assertSame(firstFailure, cause)
        assertEquals(listOf(secondFailure), cause.suppressed.toList())
        assertEquals(listOf("http", "hibernate", "vertx"), calls)
    }
}
