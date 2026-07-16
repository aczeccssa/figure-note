package com.lestere.figurenote.server.notes

import io.smallrye.mutiny.Uni
import io.vertx.core.Future
import io.vertx.kotlin.coroutines.coAwait

internal suspend fun <T> Uni<T>.awaitResult(): T =
    Future.fromCompletionStage(subscribeAsCompletionStage()).coAwait()
