package com.lestere.figurenote.server.activity

import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.server.http.ApiStatusException
import com.lestere.figurenote.server.sync.AuthenticatedOwnerResolver
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import io.vertx.kotlin.coroutines.vertxFuture

class ActivityRoutes(
    private val service: ActivityService,
    private val ownerResolver: AuthenticatedOwnerResolver,
) {
    fun install(router: Router) {
        router.get("/v1/me/activity").handler { context ->
            context.respondAsync {
                ContractJson.encodeToString(
                    PrivateActivityDto.serializer(),
                    service.privateActivity(ownerResolver.resolve(context)),
                )
            }
        }
        router.get("/v1/public/authors/:handle/activity").handler { context ->
            context.respondAsync {
                val activity = service.publicActivity(context.pathParam("handle").orEmpty())
                    ?: throw ApiStatusException(404, "NOT_FOUND", "Resource not found")
                ContractJson.encodeToString(PublicActivityDto.serializer(), activity)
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
