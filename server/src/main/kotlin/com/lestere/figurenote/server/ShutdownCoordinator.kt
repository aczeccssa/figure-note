package com.lestere.figurenote.server

import io.vertx.core.Future
import io.vertx.core.Promise

internal class ShutdownCoordinator(
    private val closeSteps: List<() -> Future<Void>>,
) {
    private val lock = Any()
    private val completed = BooleanArray(closeSteps.size)
    private var inFlight: Future<Void>? = null

    fun closeAsync(): Future<Void> = synchronized(lock) {
        inFlight?.takeUnless(Future<Void>::isComplete)?.let { return@synchronized it }
        if (completed.all { it }) return@synchronized Future.succeededFuture()

        val promise = Promise.promise<Void>()
        val future = promise.future()
        inFlight = future
        closeNext(index = 0, failures = mutableListOf(), promise = promise)
        future
    }

    private fun closeNext(
        index: Int,
        failures: MutableList<Throwable>,
        promise: Promise<Void>,
    ) {
        val nextIndex = synchronized(lock) {
            (index until closeSteps.size).firstOrNull { !completed[it] }
        }
        if (nextIndex == null) {
            val failure = failures.firstOrNull()
            if (failure != null) {
                failures.drop(1).forEach(failure::addSuppressed)
            }
            if (failure == null) promise.complete() else promise.fail(failure)
            synchronized(lock) {
                if (inFlight === promise.future()) inFlight = null
            }
            return
        }

        val closeFuture = try {
            closeSteps[nextIndex]()
        } catch (failure: Throwable) {
            Future.failedFuture(failure)
        }
        closeFuture.onComplete { result ->
            if (result.succeeded()) {
                synchronized(lock) { completed[nextIndex] = true }
            } else {
                failures += result.cause()
            }
            closeNext(nextIndex + 1, failures, promise)
        }
    }
}
