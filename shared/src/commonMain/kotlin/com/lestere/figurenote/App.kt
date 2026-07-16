package com.lestere.figurenote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.lestere.figurenote.core.AppContainer
import com.lestere.figurenote.core.design.FigureTheme
import com.lestere.figurenote.core.platform.PlatformCapabilities
import com.lestere.figurenote.core.platform.createPlatformCapabilities
import com.lestere.figurenote.feature.auth.AuthScreen
import com.lestere.figurenote.feature.workspace.WorkspaceScreen

val LocalPlatformCapabilities = staticCompositionLocalOf<PlatformCapabilities> {
    error("Platform capabilities were not provided")
}

@Composable
@Preview
fun App(platformContext: Any? = null) {
    val capabilities = remember(platformContext) { createPlatformCapabilities(platformContext) }
    val container = remember(capabilities, platformContext) {
        AppContainer.create(capabilities, platformContext)
    }
    val session by container.sessions.session.collectAsState()
    var restoring by remember(container) { mutableStateOf(true) }

    DisposableEffect(container) {
        onDispose(container::close)
    }
    LaunchedEffect(container) {
        container.sessions.restore()
        restoring = false
    }

    FigureTheme(darkTheme = isSystemInDarkTheme()) {
        CompositionLocalProvider(LocalPlatformCapabilities provides capabilities) {
            if (restoring) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                key(session?.account?.id) {
                    val currentSession = session
                    if (currentSession == null) {
                        AuthScreen(container)
                    } else {
                        WorkspaceScreen(currentSession.account, container).Content()
                    }
                }
            }
        }
    }
}
