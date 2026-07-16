package com.lestere.figurenote.server.http

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import io.vertx.core.Handler
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.RoutingContext
import io.vertx.ext.web.handler.HttpException
import jakarta.validation.ConstraintViolationException
import kotlinx.serialization.SerializationException

object ApiFailure {
    fun handler(): Handler<RoutingContext> = Handler(::writeFailure)

    private fun writeFailure(context: RoutingContext) {
        if (context.response().ended() || context.response().closed()) return

        val status = failureStatus(context)
        val response = errorResponse(status)
        val requestId = RequestIdHandler.requestId(context)
        val body = ContractJson.encodeToString(
            ApiErrorDto.serializer(),
            ApiErrorDto(
                code = response.code,
                message = response.message,
                requestId = requestId,
            ),
        )
        context.response()
            .setStatusCode(response.status)
            .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .end(body)
    }

    private fun failureStatus(context: RoutingContext): Int {
        val explicitStatus = context.statusCode()
        val failure = context.failure()
        if (
            explicitStatus == 500 &&
            (
                failure is ConstraintViolationException ||
                    failure is SerializationException ||
                    failure is IllegalArgumentException
                )
        ) {
            return 400
        }
        if (explicitStatus in 400..599) return explicitStatus

        return when {
            failure is HttpException -> failure.statusCode
            failure is ConstraintViolationException ||
                failure is SerializationException ||
                failure is IllegalArgumentException -> 400
            else -> 500
        }
    }

    private fun errorResponse(status: Int): ErrorResponse = when (status) {
        400 -> ErrorResponse(400, "BAD_REQUEST", "Request is invalid")
        401 -> ErrorResponse(401, "UNAUTHORIZED", "Authentication required")
        403 -> ErrorResponse(403, "FORBIDDEN", "Access denied")
        404 -> ErrorResponse(404, "NOT_FOUND", "Resource not found")
        405 -> ErrorResponse(405, "METHOD_NOT_ALLOWED", "Method not allowed")
        413 -> ErrorResponse(413, "PAYLOAD_TOO_LARGE", "Payload too large")
        503 -> ErrorResponse(503, "SERVICE_UNAVAILABLE", "Service unavailable")
        else -> ErrorResponse(500, "INTERNAL_ERROR", "Internal server error")
    }

    private data class ErrorResponse(
        val status: Int,
        val code: String,
        val message: String,
    )
}
