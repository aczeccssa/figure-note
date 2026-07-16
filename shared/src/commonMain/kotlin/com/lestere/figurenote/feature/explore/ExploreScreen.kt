package com.lestere.figurenote.feature.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.core.design.GlassSurface
import com.lestere.figurenote.core.design.UiStateSurface
import com.lestere.figurenote.feature.editor.MarkdownPreview
import kotlinx.coroutines.CancellationException

internal sealed interface ExploreFeedPresentation {
    data object Loading : ExploreFeedPresentation
    data class Error(val message: String) : ExploreFeedPresentation
    data object Empty : ExploreFeedPresentation
    data class Content(val items: List<PublicFeedItemDto>) : ExploreFeedPresentation
}

internal sealed interface PublicNoteDetailPresentation {
    data object Loading : PublicNoteDetailPresentation
    data class Content(val note: PublicNoteDto) : PublicNoteDetailPresentation
    data class Error(val message: String) : PublicNoteDetailPresentation
}

internal fun exploreFeedPresentation(
    items: List<PublicFeedItemDto>,
    isLoading: Boolean,
    errorMessage: String?,
    isRefreshing: Boolean = false,
): ExploreFeedPresentation = when {
    items.isNotEmpty() -> ExploreFeedPresentation.Content(items)
    isLoading || isRefreshing -> ExploreFeedPresentation.Loading
    !errorMessage.isNullOrBlank() -> ExploreFeedPresentation.Error(errorMessage)
    else -> ExploreFeedPresentation.Empty
}

internal suspend fun loadPublicNoteDetail(
    noteId: String,
    loadDetail: suspend (noteId: String) -> PublicNoteDto,
): PublicNoteDetailPresentation = try {
    PublicNoteDetailPresentation.Content(loadDetail(noteId))
} catch (failure: CancellationException) {
    throw failure
} catch (_: Throwable) {
    PublicNoteDetailPresentation.Error("Unable to load this public note.")
}

@Composable
fun ExploreScreen(
    feedItems: List<PublicFeedItemDto>,
    isLoading: Boolean,
    errorMessage: String?,
    isRefreshing: Boolean,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    loadDetail: suspend (noteId: String) -> PublicNoteDto,
    modifier: Modifier = Modifier,
) {
    var selectedItem by remember { mutableStateOf<PublicFeedItemDto?>(null) }
    var detailPresentation by remember {
        mutableStateOf<PublicNoteDetailPresentation>(PublicNoteDetailPresentation.Loading)
    }
    var detailAttempt by remember { mutableIntStateOf(0) }
    val feedListState = rememberLazyListState()
    val currentDetailLoader by rememberUpdatedState(loadDetail)

    LaunchedEffect(selectedItem?.noteId, detailAttempt) {
        val item = selectedItem ?: return@LaunchedEffect
        detailPresentation = PublicNoteDetailPresentation.Loading
        detailPresentation = loadPublicNoteDetail(item.noteId, currentDetailLoader)
    }

    selectedItem?.let { item ->
        PublicNoteScreen(
            feedItem = item,
            presentation = detailPresentation,
            onRetry = { detailAttempt += 1 },
            onBack = {
                selectedItem = null
                detailPresentation = PublicNoteDetailPresentation.Loading
            },
            modifier = modifier,
        )
        return
    }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Explore", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Public notes, deliberately shared.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRefresh, enabled = !isRefreshing) {
                Text(if (isRefreshing) "Refreshing…" else "Refresh")
            }
        }

        when (
            val presentation = exploreFeedPresentation(
                items = feedItems,
                isLoading = isLoading,
                isRefreshing = isRefreshing,
                errorMessage = errorMessage,
            )
        ) {
            ExploreFeedPresentation.Loading -> UiStateSurface(
                title = "Loading public notes",
                message = "Fetching notes that authors chose to publish.",
                modifier = Modifier.padding(top = 28.dp),
            )
            is ExploreFeedPresentation.Error -> {
                UiStateSurface(
                    title = "Public notes are unavailable",
                    message = presentation.message,
                    modifier = Modifier.padding(top = 28.dp),
                )
                TextButton(onClick = onRefresh, enabled = !isRefreshing) {
                    Text(if (isRefreshing) "Refreshing…" else "Try again")
                }
            }
            ExploreFeedPresentation.Empty -> UiStateSurface(
                title = "The public shelf is quiet",
                message = "Published notes will appear here.",
                modifier = Modifier.padding(top = 28.dp),
            )
            is ExploreFeedPresentation.Content -> {
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        errorMessage,
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                PublicFeedList(
                    items = presentation.items,
                    state = feedListState,
                    hasMore = hasMore,
                    isLoadingMore = isLoadingMore,
                    onLoadMore = onLoadMore,
                    onSelect = { item ->
                        detailPresentation = PublicNoteDetailPresentation.Loading
                        selectedItem = item
                    },
                )
            }
        }
    }
}

@Composable
private fun PublicFeedList(
    items: List<PublicFeedItemDto>,
    state: LazyListState,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    onSelect: (PublicFeedItemDto) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(top = 18.dp),
        state = state,
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items, key = PublicFeedItemDto::noteId) { item ->
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(20.dp),
                radius = 22.dp,
                onClick = { onSelect(item) },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.title, style = MaterialTheme.typography.headlineMedium)
                    Text(
                        item.excerpt,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item.tags.take(4).forEach { tag ->
                            AssistChip(onClick = {}, label = { Text("#$tag") })
                        }
                    }
                    Text(
                        "${item.authorDisplayName} · @${item.authorHandle} · ${item.publishedAt}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        if (hasMore) {
            item(key = "load-more") {
                TextButton(
                    onClick = onLoadMore,
                    enabled = !isLoadingMore,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isLoadingMore) "Loading…" else "Load more")
                }
            }
        }
    }
}

@Composable
private fun PublicNoteScreen(
    feedItem: PublicFeedItemDto,
    presentation: PublicNoteDetailPresentation,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("Back") }
        }
        GlassSurface(
            modifier = Modifier.fillMaxSize(),
            padding = PaddingValues(22.dp),
            radius = 24.dp,
        ) {
            when (presentation) {
                is PublicNoteDetailPresentation.Content -> Column(Modifier.fillMaxSize()) {
                    val note = presentation.note
                    Text(note.title, style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "${note.author.displayName} · @${note.author.handle}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        note.tags.forEach { tag ->
                            AssistChip(onClick = {}, label = { Text("#$tag") })
                        }
                    }
                    MarkdownPreview(note.markdown, Modifier.fillMaxSize().padding(top = 12.dp))
                }
                is PublicNoteDetailPresentation.Error -> Column {
                    UiStateSurface(
                        title = "Public note unavailable",
                        message = presentation.message,
                    )
                    TextButton(onClick = onRetry) { Text("Try again") }
                }
                PublicNoteDetailPresentation.Loading -> UiStateSurface(
                    title = feedItem.title,
                    message = "Loading the published note…",
                )
            }
        }
    }
}
