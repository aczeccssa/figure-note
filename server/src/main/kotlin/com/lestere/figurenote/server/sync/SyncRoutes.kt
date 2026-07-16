package com.lestere.figurenote.server.sync

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.contract.sync.SyncPushResponse
import com.lestere.figurenote.server.http.ClientInputException
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import io.vertx.kotlin.coroutines.vertxFuture
import java.util.UUID
import kotlinx.serialization.SerializationException

fun interface AuthenticatedOwnerResolver {
    suspend fun resolve(context: RoutingContext): UUID
}

class SyncRoutes(
    private val service: SyncService,
    private val ownerResolver: AuthenticatedOwnerResolver,
) {
    fun install(router: Router) {
        router.post("/v1/sync/push").handler { context ->
            context.respondAsync {
                val ownerId = ownerResolver.resolve(context)
                val request = context.decodeBody(SyncPushRequest.serializer())
                ContractJson.encodeToString(
                    SyncPushResponse.serializer(),
                    service.push(ownerId, request),
                )
            }
        }
        router.get("/v1/sync/pull").handler { context ->
            context.respondAsync {
                val ownerId = ownerResolver.resolve(context)
                val cursor = context.singleQueryParameter("cursor")
                ContractJson.encodeToString(
                    SyncPullResponse.serializer(),
                    service.pull(ownerId, cursor),
                )
            }
        }
    }
}

private fun RoutingContext.respondAsync(block: suspend () -> String) {
    vertxFuture(vertx()) { block() }
        .onSuccess { body ->
            if (!response().ended() && !response().closed()) {
                response()
                    .setStatusCode(200)
                    .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
                    .end(body)
            }
        }
        .onFailure(::fail)
}

private fun <T> RoutingContext.decodeBody(serializer: kotlinx.serialization.KSerializer<T>): T {
    val body = body().asString()
    if (body.isNullOrBlank()) {
        throw ClientInputException(code = "INVALID_JSON", safeMessage = "Request body is invalid")
    }
    return try {
        ContractJson.decodeFromString(serializer, body)
    } catch (_: SerializationException) {
        throw ClientInputException(code = "INVALID_JSON", safeMessage = "Request body is invalid")
    }
}

private fun RoutingContext.singleQueryParameter(name: String): String? {
    val values = queryParam(name)
    if (values.size > 1) {
        throw ClientInputException(code = "INVALID_QUERY", safeMessage = "Query parameters are invalid")
    }
    return values.firstOrNull()
}
