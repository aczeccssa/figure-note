package com.lestere.figurenote.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.lestere.figurenote.LocalPlatformCapabilities
import com.lestere.figurenote.core.design.GlassSurface
import com.lestere.figurenote.core.model.Account

internal data class ProfileSyncStatus(
    val message: String,
    val isError: Boolean,
)

internal fun profileSyncStatus(
    pendingCount: Int,
    syncErrorMessage: String?,
): ProfileSyncStatus {
    val error = syncErrorMessage?.trim()?.takeIf(String::isNotEmpty)
    if (error != null) return ProfileSyncStatus(error, isError = true)
    val pending = pendingCount.coerceAtLeast(0)
    val message = when (pending) {
        0 -> "Everything is synchronized."
        1 -> "1 local operation is waiting for the server."
        else -> "$pending local operations are waiting for the server."
    }
    return ProfileSyncStatus(message, isError = false)
}

@Composable
fun ProfileScreen(
    account: Account,
    noteCount: Int,
    publicCount: Int,
    pendingCount: Int,
    syncErrorMessage: String? = null,
    onLogout: () -> Unit,
    onManualSync: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preferences = LocalPlatformCapabilities.current.preferences
    var reducedMotion by remember { mutableStateOf(preferences.reducedMotion) }
    val visiblePendingCount = pendingCount.coerceAtLeast(0)
    val syncStatus = profileSyncStatus(visiblePendingCount, syncErrorMessage)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Profile", style = MaterialTheme.typography.headlineLarge)
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(22.dp),
            radius = 24.dp,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (account.avatarUrl == null) {
                    Box(
                        modifier = Modifier.size(58.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            account.displayName.take(1).uppercase(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    AsyncImage(
                        model = account.avatarUrl,
                        contentDescription = null,
                        modifier = Modifier.size(58.dp).clip(CircleShape),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(account.displayName, style = MaterialTheme.typography.headlineMedium)
                    Text("@${account.handle}", color = MaterialTheme.colorScheme.primary)
                    Text(account.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfileMetric("Notes", noteCount.toString(), Modifier.weight(1f))
            ProfileMetric("Public", publicCount.toString(), Modifier.weight(1f))
            ProfileMetric("Pending", visiblePendingCount.toString(), Modifier.weight(1f))
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(20.dp),
            radius = 22.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("Preferences", style = MaterialTheme.typography.titleLarge)
                SettingRow(
                    title = "Reduced motion",
                    subtitle = "Use the calm glass fallback and avoid animated transitions.",
                    checked = reducedMotion,
                    onChecked = { reducedMotion = it; preferences.reducedMotion = it },
                )
                SettingRow(
                    title = "Google identity",
                    subtitle = if (account.googleConnected) "Connected" else "Not connected",
                    checked = account.googleConnected,
                    onChecked = {},
                    enabled = false,
                )
            }
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(20.dp),
            radius = 22.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sync & recovery", style = MaterialTheme.typography.titleLarge)
                Text(
                    syncStatus.message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (syncStatus.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    "Conflicts are preserved as new private copies. Local Markdown can always be exported.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(onClick = onManualSync) { Text("Sync now") }
                    TextButton(onClick = onExport) { Text("Export Markdown") }
                    TextButton(onClick = onLogout) {
                        Text("Log out", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileMetric(label: String, value: String, modifier: Modifier) {
    GlassSurface(modifier, padding = PaddingValues(18.dp), radius = 18.dp) {
        Column {
            Text(value, style = MaterialTheme.typography.headlineMedium)
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChecked, enabled = enabled)
    }
}
