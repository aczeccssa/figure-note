package com.lestere.figurenote.server.publicfeed

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.publicfeed.PublicAuthorProfileDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedPageDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.server.http.ClientInputException
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import io.vertx.kotlin.coroutines.vertxFuture

class PublicRoutes(
    private val service: PublicService,
) {
    fun install(router: Router) {
        router.get("/v1/public/notes").handler { context ->
            context.respondAsync {
                val cursor = context.singleQueryParameter("cursor")
                val tag = context.singleQueryParameter("tag")
                ContractJson.encodeToString(
                    PublicFeedPageDto.serializer(),
                    service.feed(cursor = cursor, tag = tag, authorHandle = null),
                )
            }
        }
        router.get("/v1/public/notes/:noteId").handler { context ->
            context.respondAsync {
                ContractJson.encodeToString(
                    PublicNoteDto.serializer(),
                    service.note(context.pathParam("noteId").orEmpty()),
                )
            }
        }
        router.get("/v1/public/authors/:handle").handler { context ->
            context.respondAsync {
                ContractJson.encodeToString(
                    PublicAuthorProfileDto.serializer(),
                    service.authorProfile(context.pathParam("handle").orEmpty()),
                )
            }
        }
        router.get("/v1/public/authors/:handle/notes").handler { context ->
            context.respondAsync {
                val cursor = context.singleQueryParameter("cursor")
                val tag = context.singleQueryParameter("tag")
                ContractJson.encodeToString(
                    PublicFeedPageDto.serializer(),
                    service.feed(
                        cursor = cursor,
                        tag = tag,
                        authorHandle = context.pathParam("handle").orEmpty(),
                    ),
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

private fun RoutingContext.singleQueryParameter(name: String): String? {
    val values = queryParam(name)
    if (values.size > 1) {
        throw ClientInputException(code = "INVALID_QUERY", safeMessage = "Query parameters are invalid")
    }
    return values.firstOrNull()
}
