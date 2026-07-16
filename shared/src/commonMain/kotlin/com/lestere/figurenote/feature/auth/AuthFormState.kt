package com.lestere.figurenote.feature.auth

import com.lestere.figurenote.core.network.ApiRequestException

enum class AuthMode { Login, Register }

object AuthField {
    const val EMAIL = "email"
    const val PASSWORD = "password"
    const val HANDLE = "handle"
    const val DISPLAY_NAME = "displayName"
}

data class AuthFormState(
    val mode: AuthMode = AuthMode.Login,
    val email: String = "",
    val password: String = "",
    val handle: String = "",
    val displayName: String = "",
    val isLoading: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val message: String? = null,
)

sealed interface AuthFormEvent {
    data class EmailChanged(val value: String) : AuthFormEvent
    data class PasswordChanged(val value: String) : AuthFormEvent
    data class HandleChanged(val value: String) : AuthFormEvent
    data class DisplayNameChanged(val value: String) : AuthFormEvent
    data object ToggleMode : AuthFormEvent
    data object Submit : AuthFormEvent
    data object SubmitSucceeded : AuthFormEvent
    data class SubmitFailed(
        val fieldErrors: Map<String, String>,
        val message: String,
    ) : AuthFormEvent
}

const val SAFE_AUTH_ERROR_MESSAGE = "Unable to sign in. Check your connection and try again."

fun reduceAuthForm(state: AuthFormState, event: AuthFormEvent): AuthFormState = when (event) {
    is AuthFormEvent.EmailChanged -> state.edit(
        field = AuthField.EMAIL,
        value = event.value,
        update = { copy(email = it) },
    )

    is AuthFormEvent.PasswordChanged -> state.edit(
        field = AuthField.PASSWORD,
        value = event.value,
        update = { copy(password = it) },
    )

    is AuthFormEvent.HandleChanged -> state.edit(
        field = AuthField.HANDLE,
        value = event.value,
        update = { copy(handle = it) },
    )

    is AuthFormEvent.DisplayNameChanged -> state.edit(
        field = AuthField.DISPLAY_NAME,
        value = event.value,
        update = { copy(displayName = it) },
    )

    AuthFormEvent.ToggleMode -> state.copy(
        mode = if (state.mode == AuthMode.Login) AuthMode.Register else AuthMode.Login,
        password = "",
        handle = "",
        displayName = "",
        isLoading = false,
        fieldErrors = emptyMap(),
        message = null,
    )

    AuthFormEvent.Submit -> {
        val errors = state.validationErrors()
        state.copy(
            isLoading = errors.isEmpty(),
            fieldErrors = errors,
            message = null,
        )
    }

    AuthFormEvent.SubmitSucceeded -> state.copy(
        isLoading = false,
        fieldErrors = emptyMap(),
        message = null,
    )

    is AuthFormEvent.SubmitFailed -> state.copy(
        isLoading = false,
        fieldErrors = event.fieldErrors,
        message = event.message,
    )
}

fun authFailureEvent(failure: Throwable): AuthFormEvent.SubmitFailed {
    val apiError = (failure as? ApiRequestException)?.apiError
    return AuthFormEvent.SubmitFailed(
        fieldErrors = apiError?.fieldErrors.orEmpty(),
        message = apiError?.message?.takeIf(String::isNotBlank) ?: SAFE_AUTH_ERROR_MESSAGE,
    )
}

private fun AuthFormState.edit(
    field: String,
    value: String,
    update: AuthFormState.(String) -> AuthFormState,
): AuthFormState = update(value).copy(
    fieldErrors = fieldErrors - field,
    message = null,
)

private fun AuthFormState.validationErrors(): Map<String, String> = buildMap {
    val normalizedEmail = email.trim()
    if (!EMAIL_PATTERN.matches(normalizedEmail)) {
        put(AuthField.EMAIL, "Enter a valid email address")
    }
    if (password.length !in 12..128) {
        put(AuthField.PASSWORD, "Password must contain 12 to 128 characters")
    }
    if (mode == AuthMode.Register) {
        if (!HANDLE_PATTERN.matches(handle.trim().lowercase())) {
            put(AuthField.HANDLE, "Use 3–30 letters, numbers, or hyphens")
        }
        if (displayName.isBlank()) {
            put(AuthField.DISPLAY_NAME, "Display name is required")
        }
    }
}

private val EMAIL_PATTERN = Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")
private val HANDLE_PATTERN = Regex("[a-z0-9](?:[a-z0-9-]{1,28}[a-z0-9])")
