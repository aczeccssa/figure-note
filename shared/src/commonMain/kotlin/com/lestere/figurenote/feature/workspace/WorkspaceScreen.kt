package com.lestere.figurenote.feature.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.LocalPlatformCapabilities
import com.lestere.figurenote.core.AppContainer
import com.lestere.figurenote.core.data.NoteRepository
import com.lestere.figurenote.core.design.AppIcon
import com.lestere.figurenote.core.design.GlassSurface
import com.lestere.figurenote.core.design.LiquidGlassHost
import com.lestere.figurenote.core.design.vector
import com.lestere.figurenote.core.model.Account
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.sync.SyncReason
import com.lestere.figurenote.core.sync.SyncStatus
import com.lestere.figurenote.feature.activity.ActivityScreen
import com.lestere.figurenote.feature.editor.EditorScreen
import com.lestere.figurenote.feature.explore.ExploreScreen
import com.lestere.figurenote.feature.notes.NotesScreen
import com.lestere.figurenote.feature.profile.ProfileScreen
import com.lestere.figurenote.navigation.AppDestination
import kotlinx.coroutines.launch

data class WorkspaceScreen(
    val account: Account,
    val container: AppContainer,
) : Screen {
    @Composable
    override fun Content() {
        val capabilities = LocalPlatformCapabilities.current
        val repository: NoteRepository = container.notes
        val syncEngine = remember(account.id) { container.syncEngine(account.id) }
        val notes by repository.notes.collectAsState()
        val tags by capabilities.database.tags.collectAsState()
        val pending by capabilities.database.outbox.collectAsState()
        val syncStatus by syncEngine.status.collectAsState()
        val scope = rememberCoroutineScope()
        var destination by remember { mutableStateOf(AppDestination.Notes) }
        var selectedNoteId by remember { mutableStateOf<String?>(null) }
        var publicItems by remember { mutableStateOf<List<PublicFeedItemDto>>(emptyList()) }
        var publicLoading by remember { mutableStateOf(true) }
        var publicRefreshing by remember { mutableStateOf(false) }
        var publicLoadingMore by remember { mutableStateOf(false) }
        var publicNextCursor by remember { mutableStateOf<String?>(null) }
        var publicError by remember { mutableStateOf<String?>(null) }
        var privateActivity by remember { mutableStateOf(PrivateActivityDto(emptyList())) }

        suspend fun refreshPublic(initial: Boolean = false) {
            if (initial) publicLoading = true else publicRefreshing = true
            publicError = null
            try {
                val page = container.public.feed()
                publicItems = page.items
                publicNextCursor = page.nextCursor
            } catch (_: Throwable) {
                publicError = "Unable to reach the public feed."
            } finally {
                publicLoading = false
                publicRefreshing = false
            }
        }

        suspend fun loadMorePublic() {
            val cursor = publicNextCursor ?: return
            publicLoadingMore = true
            publicError = null
            try {
                val page = container.public.feed(cursor = cursor)
                publicItems = (publicItems + page.items)
                    .associateBy(PublicFeedItemDto::noteId)
                    .values
                    .toList()
                publicNextCursor = page.nextCursor
            } catch (_: Throwable) {
                publicError = "Unable to load more public notes."
            } finally {
                publicLoadingMore = false
            }
        }

        suspend fun refreshActivity() {
            runCatching { container.privateActivity() }
                .onSuccess { privateActivity = it }
        }

        suspend fun synchronize(reason: SyncReason) {
            syncEngine.sync(reason)
            refreshActivity()
        }

        LaunchedEffect(account.id) {
            synchronize(SyncReason.Startup)
            refreshPublic(initial = true)
        }

        LiquidGlassHost(
            enabled = capabilities.glass.supportsLiveRefraction,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().safeContentPadding()) {
            val wide = maxWidth >= 860.dp
            val accountNotes = notes
                .filter { it.ownerId == account.id && it.deletedAt == null }
                .sortedByDescending(Note::updatedAt)
            val accountPending = pending.count { it.ownerId == account.id }
            val tagNamesById = tags
                .filter { it.ownerId == account.id && it.deletedAt == null }
                .associate { it.id to it.name }
            val selectedNote = accountNotes.firstOrNull { it.id == selectedNoteId }

            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    WideNavigation(
                        destination = destination,
                        pendingCount = accountPending,
                        onDestination = {
                            destination = it
                            if (it != AppDestination.Notes) selectedNoteId = null
                        },
                        onNewNote = {
                            destination = AppDestination.Notes
                            scope.launch {
                                selectedNoteId = repository.quickCreate(account.id).id
                                synchronize(SyncReason.LocalWrite)
                            }
                        },
                    )
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        WorkspaceBody(
                            destination = destination,
                            account = account,
                            notes = accountNotes,
                            selectedNote = selectedNote,
                            wide = true,
                            pendingCount = accountPending,
                            onSelectNote = { selectedNoteId = it },
                            onBackFromEditor = { selectedNoteId = null },
                            onSave = {
                                scope.launch {
                                    repository.saveWithTagNames(it, it.tagIds)
                                    synchronize(SyncReason.LocalWrite)
                                }
                            },
                            onPublish = {
                                scope.launch {
                                    val saved = repository.saveWithTagNames(it, it.tagIds)
                                    repository.publish(saved)
                                    synchronize(SyncReason.LocalWrite)
                                    refreshPublic()
                                }
                            },
                            onUnpublish = {
                                scope.launch {
                                    val saved = repository.saveWithTagNames(it, it.tagIds)
                                    repository.unpublish(saved)
                                    synchronize(SyncReason.LocalWrite)
                                    refreshPublic()
                                }
                            },
                            onNewNote = {
                                scope.launch {
                                    selectedNoteId = repository.quickCreate(account.id).id
                                    synchronize(SyncReason.LocalWrite)
                                }
                            },
                            publicItems = publicItems,
                            publicLoading = publicLoading,
                            publicRefreshing = publicRefreshing,
                            publicLoadingMore = publicLoadingMore,
                            publicHasMore = publicNextCursor != null,
                            publicError = publicError,
                            onRefreshPublic = { scope.launch { refreshPublic() } },
                            onLoadMorePublic = { scope.launch { loadMorePublic() } },
                            loadPublicDetail = container.public::detail,
                            privateActivity = privateActivity,
                            syncStatus = syncStatus,
                            onManualSync = {
                                scope.launch {
                                    synchronize(SyncReason.Manual)
                                    refreshPublic()
                                }
                            },
                            onExport = {
                                scope.launch {
                                    capabilities.files.exportMarkdown(
                                        suggestedName = "figure-note-export.md",
                                        markdown = accountNotes.joinToString("\n\n---\n\n") { note ->
                                            "# ${note.title}\n\n${note.markdown}"
                                        },
                                    )
                                }
                            },
                            onLogout = {
                                scope.launch {
                                    container.sessions.logout()
                                }
                            },
                            tagNamesById = tagNamesById,
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        WorkspaceBody(
                            destination = destination,
                            account = account,
                            notes = accountNotes,
                            selectedNote = selectedNote,
                            wide = false,
                            pendingCount = accountPending,
                            onSelectNote = { selectedNoteId = it },
                            onBackFromEditor = { selectedNoteId = null },
                            onSave = {
                                scope.launch {
                                    repository.saveWithTagNames(it, it.tagIds)
                                    synchronize(SyncReason.LocalWrite)
                                }
                            },
                            onPublish = {
                                scope.launch {
                                    val saved = repository.saveWithTagNames(it, it.tagIds)
                                    repository.publish(saved)
                                    synchronize(SyncReason.LocalWrite)
                                    refreshPublic()
                                }
                            },
                            onUnpublish = {
                                scope.launch {
                                    val saved = repository.saveWithTagNames(it, it.tagIds)
                                    repository.unpublish(saved)
                                    synchronize(SyncReason.LocalWrite)
                                    refreshPublic()
                                }
                            },
                            onNewNote = {
                                scope.launch {
                                    selectedNoteId = repository.quickCreate(account.id).id
                                    synchronize(SyncReason.LocalWrite)
                                }
                            },
                            publicItems = publicItems,
                            publicLoading = publicLoading,
                            publicRefreshing = publicRefreshing,
                            publicLoadingMore = publicLoadingMore,
                            publicHasMore = publicNextCursor != null,
                            publicError = publicError,
                            onRefreshPublic = { scope.launch { refreshPublic() } },
                            onLoadMorePublic = { scope.launch { loadMorePublic() } },
                            loadPublicDetail = container.public::detail,
                            privateActivity = privateActivity,
                            syncStatus = syncStatus,
                            onManualSync = {
                                scope.launch {
                                    synchronize(SyncReason.Manual)
                                    refreshPublic()
                                }
                            },
                            onExport = {
                                scope.launch {
                                    capabilities.files.exportMarkdown(
                                        suggestedName = "figure-note-export.md",
                                        markdown = accountNotes.joinToString("\n\n---\n\n") { note ->
                                            "# ${note.title}\n\n${note.markdown}"
                                        },
                                    )
                                }
                            },
                            onLogout = {
                                scope.launch {
                                    container.sessions.logout()
                                }
                            },
                            tagNamesById = tagNamesById,
                        )
                    }
                    if (selectedNote == null || destination != AppDestination.Notes) {
                        PhoneNavigation(
                            destination = destination,
                            onDestination = {
                                destination = it
                                selectedNoteId = null
                            },
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun WorkspaceBody(
    destination: AppDestination,
    account: Account,
    notes: List<Note>,
    selectedNote: Note?,
    wide: Boolean,
    pendingCount: Int,
    onSelectNote: (String) -> Unit,
    onBackFromEditor: () -> Unit,
    onSave: (Note) -> Unit,
    onPublish: (Note) -> Unit,
    onUnpublish: (Note) -> Unit,
    onNewNote: () -> Unit,
    publicItems: List<PublicFeedItemDto>,
    publicLoading: Boolean,
    publicRefreshing: Boolean,
    publicLoadingMore: Boolean,
    publicHasMore: Boolean,
    publicError: String?,
    onRefreshPublic: () -> Unit,
    onLoadMorePublic: () -> Unit,
    loadPublicDetail: suspend (String) -> com.lestere.figurenote.contract.publicfeed.PublicNoteDto,
    privateActivity: PrivateActivityDto,
    syncStatus: SyncStatus,
    onManualSync: () -> Unit,
    onExport: () -> Unit,
    onLogout: () -> Unit,
    tagNamesById: Map<String, String>,
) {
    when (destination) {
        AppDestination.Notes -> if (wide) {
            Row(Modifier.fillMaxSize().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                NotesScreen(
                    notes = notes,
                    selectedNoteId = selectedNote?.id,
                    onSelectNote = onSelectNote,
                    onNewNote = onNewNote,
                    tagNamesById = tagNamesById,
                    modifier = Modifier.width(346.dp).fillMaxHeight(),
                )
                if (selectedNote == null) {
                    EmptyEditor(modifier = Modifier.weight(1f).fillMaxHeight(), onNewNote = onNewNote)
                } else {
                    EditorScreen(
                        note = selectedNote,
                        wide = true,
                        pendingCount = pendingCount,
                        onBack = onBackFromEditor,
                        onSave = onSave,
                        onPublish = onPublish,
                        onUnpublish = onUnpublish,
                        tagNamesById = tagNamesById,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        } else if (selectedNote == null) {
            NotesScreen(
                notes = notes,
                selectedNoteId = null,
                onSelectNote = onSelectNote,
                onNewNote = onNewNote,
                tagNamesById = tagNamesById,
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
            )
        } else {
            EditorScreen(
                note = selectedNote,
                wide = false,
                pendingCount = pendingCount,
                onBack = onBackFromEditor,
                onSave = onSave,
                onPublish = onPublish,
                onUnpublish = onUnpublish,
                tagNamesById = tagNamesById,
                modifier = Modifier.fillMaxSize(),
            )
        }

        AppDestination.Explore -> ExploreScreen(
            feedItems = publicItems,
            isLoading = publicLoading,
            errorMessage = publicError,
            isRefreshing = publicRefreshing,
            hasMore = publicHasMore,
            isLoadingMore = publicLoadingMore,
            onRefresh = onRefreshPublic,
            onLoadMore = onLoadMorePublic,
            loadDetail = loadPublicDetail,
            modifier = Modifier.fillMaxSize().padding(18.dp),
        )
        AppDestination.Activity -> ActivityScreen(
            activity = privateActivity,
            modifier = Modifier.fillMaxSize().padding(18.dp),
        )
        AppDestination.Profile -> ProfileScreen(
            account = account,
            noteCount = notes.size,
            publicCount = notes.count { it.visibility == NoteVisibility.Public },
            pendingCount = pendingCount,
            syncErrorMessage = (syncStatus as? SyncStatus.Error)?.message,
            onLogout = onLogout,
            onManualSync = onManualSync,
            onExport = onExport,
            modifier = Modifier.fillMaxSize().padding(18.dp),
        )
    }
}

@Composable
private fun WideNavigation(
    destination: AppDestination,
    pendingCount: Int,
    onDestination: (AppDestination) -> Unit,
    onNewNote: () -> Unit,
) {
    NavigationRail(
        modifier = Modifier.width(92.dp).fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
        header = {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text("ƒ", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(22.dp))
            FloatingActionButton(
                onClick = onNewNote,
                modifier = Modifier.size(48.dp),
                containerColor = MaterialTheme.colorScheme.primary,
            ) {
                Icon(AppIcon.Add.vector(), contentDescription = "New note")
            }
            Spacer(Modifier.height(18.dp))
        },
    ) {
        AppDestination.entries.forEach { item ->
            NavigationRailItem(
                selected = destination == item,
                onClick = { onDestination(item) },
                icon = {
                    Box {
                        Icon(item.icon.vector(), contentDescription = item.label)
                        if (item == AppDestination.Notes && pendingCount > 0) {
                            Badge(Modifier.align(Alignment.TopEnd))
                        }
                    }
                },
                label = { Text(item.label) },
            )
        }
    }
}

@Composable
private fun PhoneNavigation(
    destination: AppDestination,
    onDestination: (AppDestination) -> Unit,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
        AppDestination.entries.forEach { item ->
            NavigationBarItem(
                selected = destination == item,
                onClick = { onDestination(item) },
                icon = { Icon(item.icon.vector(), contentDescription = item.label) },
                label = { Text(item.label) },
            )
        }
    }
}

@Composable
private fun EmptyEditor(modifier: Modifier, onNewNote: () -> Unit) {
    Box(modifier, contentAlignment = Alignment.Center) {
        GlassSurface(
            padding = PaddingValues(horizontal = 38.dp, vertical = 34.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    AppIcon.Notes.vector(),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(14.dp))
                Text("A quiet place to think", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Select a note or start with a blank private draft.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                IconButton(onClick = onNewNote) {
                    Icon(AppIcon.Add.vector(), contentDescription = "New note")
                }
            }
        }
    }
}
