package com.lestere.figurenote.feature.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lestere.figurenote.core.design.AppIcon
import com.lestere.figurenote.core.design.GlassSurface
import com.lestere.figurenote.core.design.UiStateSurface
import com.lestere.figurenote.core.design.vector
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility

@Composable
fun NotesScreen(
    notes: List<Note>,
    selectedNoteId: String?,
    onSelectNote: (String) -> Unit,
    onNewNote: () -> Unit,
    tagNamesById: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var tagFilter by remember { mutableStateOf<String?>(null) }
    val tags = notes
        .flatMap { note -> note.tagIds.map { tagId -> tagNamesById[tagId] ?: tagId } }
        .distinct()
        .sorted()
    val visibleNotes = notes.filter { note ->
        (query.isBlank() || note.title.contains(query, ignoreCase = true) ||
            note.markdown.contains(query, ignoreCase = true)) &&
            (tagFilter == null || note.tagIds.any { tagId ->
                (tagNamesById[tagId] ?: tagId) == tagFilter
            })
    }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Notes", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "${notes.size} local · private by default",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FloatingActionButton(
                onClick = onNewNote,
                modifier = Modifier.size(48.dp),
                containerColor = MaterialTheme.colorScheme.primary,
            ) {
                Icon(AppIcon.Add.vector(), contentDescription = "New note")
            }
        }
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search title or Markdown") },
            leadingIcon = { Icon(AppIcon.Search.vector(), contentDescription = null) },
        )
        if (tags.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = { tagFilter = null },
                    label = { Text("All") },
                )
                tags.forEach { tag ->
                    AssistChip(
                        onClick = { tagFilter = if (tagFilter == tag) null else tag },
                        label = { Text("#$tag") },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (visibleNotes.isEmpty()) {
            UiStateSurface(
                title = if (notes.isEmpty()) "Your first note starts here" else "No matching notes",
                message = if (notes.isEmpty()) {
                    "Create a private Markdown draft in one tap."
                } else {
                    "Try another search or clear the tag filter."
                },
                modifier = Modifier.padding(top = 24.dp),
                actionLabel = if (notes.isEmpty()) "New note" else null,
                onAction = if (notes.isEmpty()) onNewNote else null,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = rememberLazyListState(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(visibleNotes, key = Note::id) { note ->
                    NoteRow(
                        note = note,
                        tagNamesById = tagNamesById,
                        selected = note.id == selectedNoteId,
                        onClick = { onSelectNote(note.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NoteRow(
    note: Note,
    tagNamesById: Map<String, String>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        padding = PaddingValues(15.dp),
        selected = selected,
        onClick = onClick,
        radius = 17.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    note.title.ifBlank { "Untitled note" },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (note.visibility == NoteVisibility.Public) "PUBLIC" else "PRIVATE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (note.visibility == NoteVisibility.Public) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                note.markdown.lineSequence().firstOrNull { it.isNotBlank() }
                    ?.removePrefix("#")?.trim().orEmpty().ifBlank { "Empty Markdown draft" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (note.tagIds.isNotEmpty()) {
                Text(
                    note.tagIds
                        .map { tagId -> tagNamesById[tagId] ?: tagId }
                        .sorted()
                        .joinToString("  ") { "#$it" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
