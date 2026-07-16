package com.lestere.figurenote.server.http

import io.vertx.core.Handler
import io.vertx.ext.web.RoutingContext
import java.util.UUID

class RequestIdHandler : Handler<RoutingContext> {
    override fun handle(context: RoutingContext) {
        val requestId = context.request().getHeader(HEADER)
            ?.takeIf(::isSafeRequestId)
            ?: UUID.randomUUID().toString()
        context.put(REQUEST_ID_KEY, requestId)
        context.response().putHeader(HEADER, requestId)
        context.next()
    }

    companion object {
        const val HEADER = "X-Request-Id"
        const val REQUEST_ID_KEY = "requestId"
        private const val MAX_LENGTH = 128
        private val SAFE_VALUE = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,${MAX_LENGTH - 1}}")

        fun requestId(context: RoutingContext): String =
            context.get<String>(REQUEST_ID_KEY) ?: UUID.randomUUID().toString().also { requestId ->
                context.put(REQUEST_ID_KEY, requestId)
                context.response().putHeader(HEADER, requestId)
            }

        private fun isSafeRequestId(value: String): Boolean = SAFE_VALUE.matches(value)
    }
}
