package com.lestere.figurenote.server.http

import io.vertx.core.Vertx
import io.vertx.core.http.HttpHeaders
import io.vertx.core.http.HttpMethod
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import io.vertx.ext.web.handler.BodyHandler
import io.vertx.ext.web.handler.CorsHandler
import io.vertx.kotlin.coroutines.vertxFuture

class RouterFactory(
    private val vertx: Vertx,
    private val allowedOrigins: Set<String>,
    private val readinessProbe: suspend () -> Boolean,
    private val installers: List<(Router) -> Unit> = emptyList(),
) {
    fun create(): Router {
        require(allowedOrigins.isNotEmpty()) { "allowedOrigins must not be empty" }

        val router = Router.router(vertx)
        router.route().handler(RequestIdHandler())
        router.route().handler(corsHandler())
        router.route().handler { context ->
            val mediaType = context.request()
                .getHeader(HttpHeaders.CONTENT_TYPE)
                ?.substringBefore(';')
                ?.trim()
            if (mediaType.equals("multipart/form-data", ignoreCase = true)) {
                context.fail(415)
            } else {
                context.next()
            }
        }
        router.route().handler(
            BodyHandler.create()
                .setHandleFileUploads(false)
                .setMergeFormAttributes(false)
                .setBodyLimit(BODY_LIMIT_BYTES),
        )

        router.get("/health/live").handler { context ->
            context.respondJson(200, "{\"status\":\"up\"}")
        }
        router.get("/health/ready").handler { context ->
            vertxFuture(vertx) { readinessProbe() }
                .onSuccess { ready ->
                    if (ready) {
                        context.respondJson(200, "{\"status\":\"ready\"}")
                    } else {
                        context.fail(503)
                    }
                }
                .onFailure {
                    context.fail(503)
                }
        }

        installers.forEach { install -> install(router) }

        router.errorHandler(404) { context -> context.fail(404) }
        router.errorHandler(405) { context ->
            val allowedMethods = router.routes
                .asSequence()
                .filter { route ->
                    route.isExactPath &&
                        !route.isRegexPath &&
                        route.path == context.normalizedPath()
                }
                .flatMap { route -> route.methods().asSequence() }
                .map(HttpMethod::name)
                .distinct()
                .sorted()
                .joinToString(", ")
            if (allowedMethods.isNotEmpty()) {
                context.response().putHeader(HttpHeaders.ALLOW, allowedMethods)
            }
            context.fail(405)
        }
        router.route().failureHandler(ApiFailure.handler())
        return router
    }

    private fun corsHandler(): CorsHandler = CorsHandler.create()
        .addOrigins(allowedOrigins.toList())
        .allowedMethods(
            setOf(
                HttpMethod.GET,
                HttpMethod.POST,
                HttpMethod.PUT,
                HttpMethod.PATCH,
                HttpMethod.DELETE,
                HttpMethod.OPTIONS,
            ),
        )
        .allowedHeaders(
            setOf(
                HttpHeaders.AUTHORIZATION.toString(),
                HttpHeaders.CONTENT_TYPE.toString(),
                RequestIdHandler.HEADER,
            ),
        )
        .exposedHeader(RequestIdHandler.HEADER)
        .allowCredentials(true)

    private fun RoutingContext.respondJson(status: Int, body: String) {
        if (response().ended() || response().closed()) return
        response()
            .setStatusCode(status)
            .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .end(body)
    }

    companion object {
        const val BODY_LIMIT_BYTES = 540_672L
    }
}
