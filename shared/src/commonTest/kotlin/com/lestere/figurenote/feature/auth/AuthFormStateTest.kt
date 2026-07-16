package com.lestere.figurenote.feature.auth

import com.lestere.figurenote.contract.common.ApiErrorDto
import com.lestere.figurenote.core.network.ApiRequestException
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthFormStateTest {
    @Test
    fun validLoginSubmitEntersLoadingState() {
        val state = AuthFormState(
            email = "writer@example.com",
            password = "password-1234",
        )

        val submitted = reduceAuthForm(state, AuthFormEvent.Submit)

        assertTrue(submitted.isLoading)
        assertEquals(emptyMap(), submitted.fieldErrors)
        assertNull(submitted.message)
    }

    @Test
    fun registrationRequiresHandleAndDisplayName() {
        val state = AuthFormState(
            mode = AuthMode.Register,
            email = "writer@example.com",
            password = "password-1234",
        )

        val submitted = reduceAuthForm(state, AuthFormEvent.Submit)

        assertFalse(submitted.isLoading)
        assertTrue(AuthField.HANDLE in submitted.fieldErrors)
        assertTrue(AuthField.DISPLAY_NAME in submitted.fieldErrors)
    }

    @Test
    fun switchingModeClearsSecretAndErrors() {
        val state = AuthFormState(
            password = "password-1234",
            isLoading = true,
            fieldErrors = mapOf(AuthField.EMAIL to "Invalid email"),
            message = "Request is invalid",
        )

        val switched = reduceAuthForm(state, AuthFormEvent.ToggleMode)

        assertEquals(AuthMode.Register, switched.mode)
        assertEquals("", switched.password)
        assertFalse(switched.isLoading)
        assertEquals(emptyMap(), switched.fieldErrors)
        assertNull(switched.message)
    }

    @Test
    fun editingAFieldClearsOnlyThatFieldsError() {
        val state = AuthFormState(
            fieldErrors = mapOf(
                AuthField.EMAIL to "Invalid email",
                AuthField.PASSWORD to "Invalid password",
            ),
            message = "Request is invalid",
        )

        val edited = reduceAuthForm(
            state,
            AuthFormEvent.EmailChanged("writer@example.com"),
        )

        assertEquals("writer@example.com", edited.email)
        assertFalse(AuthField.EMAIL in edited.fieldErrors)
        assertEquals("Invalid password", edited.fieldErrors[AuthField.PASSWORD])
        assertNull(edited.message)
    }

    @Test
    fun apiFailurePreservesSafeMessageAndFieldErrors() {
        val failure = ApiRequestException(
            status = HttpStatusCode.BadRequest,
            apiError = ApiErrorDto(
                code = "VALIDATION_FAILED",
                message = "Request is invalid",
                fieldErrors = mapOf(AuthField.EMAIL to "Email is already registered"),
                requestId = "request-400",
            ),
            requestId = "request-400",
        )

        val failed = reduceAuthForm(
            AuthFormState(isLoading = true),
            authFailureEvent(failure),
        )

        assertFalse(failed.isLoading)
        assertEquals("Request is invalid", failed.message)
        assertEquals(
            "Email is already registered",
            failed.fieldErrors[AuthField.EMAIL],
        )
    }

    @Test
    fun unexpectedFailureNeverExposesThrowableMessage() {
        val failed = reduceAuthForm(
            AuthFormState(isLoading = true),
            authFailureEvent(IllegalStateException("refresh-token=secret")),
        )

        assertEquals(SAFE_AUTH_ERROR_MESSAGE, failed.message)
        assertFalse(failed.message.orEmpty().contains("secret"))
        assertEquals(emptyMap(), failed.fieldErrors)
        assertFalse(failed.isLoading)
    }
}
