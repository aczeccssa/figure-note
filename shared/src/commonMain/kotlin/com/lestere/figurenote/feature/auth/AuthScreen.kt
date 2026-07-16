package com.lestere.figurenote.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lestere.figurenote.core.AppContainer
import com.lestere.figurenote.core.design.GlassSurface
import com.skydoves.cloudy.cloudy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AuthScreen(container: AppContainer) {
    var state by remember { mutableStateOf(AuthFormState()) }
    val scope = rememberCoroutineScope()

    AuthForm(
        state = state,
        onEvent = { event -> state = reduceAuthForm(state, event) },
        onSubmit = {
            val submitted = reduceAuthForm(state, AuthFormEvent.Submit)
            state = submitted
            if (submitted.isLoading) {
                scope.launch {
                    try {
                        when (submitted.mode) {
                            AuthMode.Login -> container.sessions.login(
                                email = submitted.email,
                                password = submitted.password,
                            )

                            AuthMode.Register -> container.sessions.register(
                                email = submitted.email,
                                password = submitted.password,
                                handle = submitted.handle,
                                displayName = submitted.displayName,
                            )
                        }
                        state = reduceAuthForm(state, AuthFormEvent.SubmitSucceeded)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        state = reduceAuthForm(state, authFailureEvent(failure))
                    }
                }
            }
        },
    )
}

@Composable
private fun AuthForm(
    state: AuthFormState,
    onEvent: (AuthFormEvent) -> Unit,
    onSubmit: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(260.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .cloudy(radius = 42),
        )
        Column(
            modifier = Modifier.widthIn(max = 440.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "ƒ",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(24.dp))
            Text("Figure Note", style = MaterialTheme.typography.headlineLarge)
            Text(
                "Markdown, without the ceremony.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(30.dp))

            GlassSurface(
                padding = PaddingValues(24.dp),
                radius = 28.dp,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    AuthTextField(
                        label = "Email",
                        value = state.email,
                        onValueChange = { onEvent(AuthFormEvent.EmailChanged(it)) },
                        placeholder = "you@example.com",
                        error = state.fieldErrors[AuthField.EMAIL],
                        enabled = !state.isLoading,
                    )
                    AuthTextField(
                        label = "Password",
                        value = state.password,
                        onValueChange = { onEvent(AuthFormEvent.PasswordChanged(it)) },
                        placeholder = "12 to 128 characters",
                        error = state.fieldErrors[AuthField.PASSWORD],
                        enabled = !state.isLoading,
                        password = true,
                    )
                    if (state.mode == AuthMode.Register) {
                        AuthTextField(
                            label = "Handle",
                            value = state.handle,
                            onValueChange = { onEvent(AuthFormEvent.HandleChanged(it)) },
                            placeholder = "writer",
                            error = state.fieldErrors[AuthField.HANDLE],
                            enabled = !state.isLoading,
                        )
                        AuthTextField(
                            label = "Display name",
                            value = state.displayName,
                            onValueChange = { onEvent(AuthFormEvent.DisplayNameChanged(it)) },
                            placeholder = "Writer",
                            error = state.fieldErrors[AuthField.DISPLAY_NAME],
                            enabled = !state.isLoading,
                        )
                    }

                    state.message?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Button(
                        onClick = onSubmit,
                        enabled = !state.isLoading,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        if (state.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(if (state.mode == AuthMode.Login) "Sign in" else "Create account")
                        }
                    }

                    TextButton(
                        onClick = { onEvent(AuthFormEvent.ToggleMode) },
                        enabled = !state.isLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (state.mode == AuthMode.Login) {
                                "New to Figure Note? Create an account"
                            } else {
                                "Already have an account? Sign in"
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "Notes stay private until you explicitly publish them.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AuthTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    error: String?,
    enabled: Boolean,
    password: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = true,
            placeholder = { Text(placeholder) },
            visualTransformation = if (password) {
                PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            isError = error != null,
            supportingText = error?.let { message -> ({ Text(message) }) },
        )
    }
}
