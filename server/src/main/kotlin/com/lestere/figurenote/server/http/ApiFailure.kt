package com.lestere.figurenote.server.http

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.contract.common.ContractJson
import io.vertx.core.Handler
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.RoutingContext
import io.vertx.ext.web.handler.HttpException
import jakarta.validation.ConstraintViolation
import jakarta.validation.ConstraintViolationException

open class ApiStatusException(
    val status: Int,
    val code: String,
    val safeMessage: String,
    val fieldErrors: Map<String, String> = emptyMap(),
) : RuntimeException() {
    init {
        require(status in 400..599) { "status must be an HTTP error status" }
        require(code.isNotBlank()) { "code must not be blank" }
        require(safeMessage.isNotBlank()) { "safeMessage must not be blank" }
    }
}

class ClientInputException(
    code: String = "BAD_REQUEST",
    safeMessage: String = "Request is invalid",
    fieldErrors: Map<String, String> = emptyMap(),
) : ApiStatusException(
    status = 400,
    code = code,
    safeMessage = safeMessage,
    fieldErrors = fieldErrors,
)

object ApiFailure {
    fun handler(): Handler<RoutingContext> = Handler(::writeFailure)

    private fun writeFailure(context: RoutingContext) {
        if (context.response().ended() || context.response().closed()) return

        val response = errorResponse(context)
        val requestId = RequestIdHandler.requestId(context)
        val body = ContractJson.encodeToString(
            ApiErrorDto.serializer(),
            ApiErrorDto(
                code = response.code,
                message = response.message,
                fieldErrors = response.fieldErrors,
                requestId = requestId,
            ),
        )
        context.response()
            .setStatusCode(response.status)
            .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .end(body)
    }

    private fun errorResponse(context: RoutingContext): ErrorResponse {
        val failure = context.failure()
        if (failure is ApiStatusException) {
            return ErrorResponse(
                status = failure.status,
                code = failure.code,
                message = failure.safeMessage,
                fieldErrors = failure.fieldErrors,
            )
        }
        if (failure is ConstraintViolationException) {
            return canonicalResponse(400).copy(
                fieldErrors = fieldErrors(failure),
            )
        }

        val explicitStatus = context.statusCode()
        val status = when {
            explicitStatus in CANONICAL_STATUSES -> explicitStatus
            failure is HttpException && failure.statusCode in CANONICAL_STATUSES -> failure.statusCode
            else -> 500
        }
        return canonicalResponse(status)
    }

    private fun canonicalResponse(status: Int): ErrorResponse = when (status) {
        400 -> ErrorResponse(400, "BAD_REQUEST", "Request is invalid")
        401 -> ErrorResponse(401, "UNAUTHORIZED", "Authentication required")
        403 -> ErrorResponse(403, "FORBIDDEN", "Access denied")
        404 -> ErrorResponse(404, "NOT_FOUND", "Resource not found")
        405 -> ErrorResponse(405, "METHOD_NOT_ALLOWED", "Method not allowed")
        409 -> ErrorResponse(409, "CONFLICT", "Resource conflict")
        413 -> ErrorResponse(413, "PAYLOAD_TOO_LARGE", "Payload too large")
        415 -> ErrorResponse(415, "UNSUPPORTED_MEDIA_TYPE", "Unsupported media type")
        417 -> ErrorResponse(417, "EXPECTATION_FAILED", "Request expectation could not be met")
        422 -> ErrorResponse(422, "UNPROCESSABLE_ENTITY", "Request could not be processed")
        429 -> ErrorResponse(429, "TOO_MANY_REQUESTS", "Too many requests")
        503 -> ErrorResponse(503, "SERVICE_UNAVAILABLE", "Service unavailable")
        else -> ErrorResponse(500, "INTERNAL_ERROR", "Internal server error")
    }

    private fun fieldErrors(failure: ConstraintViolationException): Map<String, String> =
        failure.constraintViolations
            .sortedWith(
                compareBy<ConstraintViolation<*>>(
                    { violation -> violation.propertyPath.toString() },
                    { violation -> violation.message },
                ),
            )
            .associate { violation ->
                violation.propertyPath.toString() to safeValidationMessage(violation)
            }

    private fun safeValidationMessage(violation: ConstraintViolation<*>): String {
        val message = violation.message.takeIf(String::isNotBlank) ?: "Invalid value"
        val invalidValue = runCatching { violation.invalidValue?.toString() }.getOrNull()
        return if (!invalidValue.isNullOrEmpty() && message.contains(invalidValue)) {
            "Invalid value"
        } else {
            message
        }
    }

    private data class ErrorResponse(
        val status: Int,
        val code: String,
        val message: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    )

    private val CANONICAL_STATUSES = setOf(
        400,
        401,
        403,
        404,
        405,
        409,
        413,
        415,
        417,
        422,
        429,
        500,
        503,
    )
}
