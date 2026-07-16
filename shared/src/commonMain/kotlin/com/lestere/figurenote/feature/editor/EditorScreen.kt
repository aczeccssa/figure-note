package com.lestere.figurenote.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lestere.figurenote.core.design.AppIcon
import com.lestere.figurenote.core.design.GlassSurface
import com.lestere.figurenote.core.design.vector
import com.lestere.figurenote.core.model.Note
import com.lestere.figurenote.core.model.NoteVisibility
import com.lestere.figurenote.core.platform.EditorMode
import kotlinx.coroutines.delay

@Composable
fun EditorScreen(
    note: Note,
    wide: Boolean,
    pendingCount: Int,
    onBack: () -> Unit,
    onSave: (Note) -> Unit,
    onPublish: (Note) -> Unit,
    onUnpublish: (Note) -> Unit,
    tagNamesById: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    var title by remember(note.id) { mutableStateOf(note.title) }
    var markdown by remember(note.id) { mutableStateOf(note.markdown) }
    var tags by remember(note.id) {
        mutableStateOf(
            note.tagIds
                .map { tagId -> tagNamesById[tagId] ?: tagId }
                .sorted()
                .joinToString(", "),
        )
    }
    var mode by remember(note.id, wide) {
        mutableStateOf(if (wide) EditorMode.Split else EditorMode.Source)
    }
    var showPublishConfirmation by remember { mutableStateOf(false) }
    var lastSavedSignature by remember(note.id) {
        mutableStateOf(signature(note.title, note.markdown, note.tagIds))
    }
    val parsedTags = tags.split(',', ' ', '\n')
        .map { it.trim().removePrefix("#").lowercase().take(32) }
        .filter(String::isNotBlank)
        .distinct()
        .take(Note.MAX_TAGS)
        .toSet()
    val draft = note.copy(title = title.take(160), markdown = markdown, tagIds = parsedTags)
    val draftSignature = signature(title, markdown, parsedTags)

    LaunchedEffect(draftSignature) {
        if (draftSignature != lastSavedSignature) {
            delay(650)
            onSave(draft)
            lastSavedSignature = draftSignature
        }
    }

    if (showPublishConfirmation) {
        AlertDialog(
            onDismissRequest = { showPublishConfirmation = false },
            title = { Text("Publish this note?") },
            text = {
                Text("Anyone with the public link can read its title, Markdown, tags, and author profile.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPublishConfirmation = false
                        onPublish(draft)
                    },
                ) { Text("Publish") }
            },
            dismissButton = {
                TextButton(onClick = { showPublishConfirmation = false }) { Text("Keep private") }
            },
        )
    }

    Column(modifier.padding(if (wide) 0.dp else 14.dp)) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            radius = 18.dp,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!wide) {
                    TextButton(onClick = onBack) { Text("Back") }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (note.visibility == NoteVisibility.Public) "PUBLIC NOTE" else "PRIVATE DRAFT",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (note.visibility == NoteVisibility.Public) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Text(
                        if (pendingCount == 0) "Saved locally · synced" else "Saved locally · $pendingCount pending",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ModeButton(AppIcon.Source, mode == EditorMode.Source) { mode = EditorMode.Source }
                if (wide) ModeButton(AppIcon.Notes, mode == EditorMode.Split) { mode = EditorMode.Split }
                ModeButton(AppIcon.Preview, mode == EditorMode.Preview) { mode = EditorMode.Preview }
                if (note.visibility == NoteVisibility.Public) {
                    TextButton(onClick = { onUnpublish(draft) }) { Text("Unpublish") }
                } else {
                    Button(onClick = { showPublishConfirmation = true }) { Text("Publish") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        GlassSurface(
            modifier = Modifier.fillMaxSize(),
            padding = PaddingValues(16.dp),
            radius = 22.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 160) title = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Untitled note") },
                    textStyle = MaterialTheme.typography.headlineMedium,
                    singleLine = true,
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    placeholder = { Text("#tags, separated by commas") },
                    singleLine = true,
                    supportingText = { Text("Explicit grouping · ${parsedTags.size}/${Note.MAX_TAGS}") },
                )
                Spacer(Modifier.height(4.dp))

                when (mode) {
                    EditorMode.Source -> MarkdownSourceEditor(
                        value = markdown,
                        onValueChange = { value ->
                            if (value.encodeToByteArray().size <= Note.MAX_MARKDOWN_BYTES) markdown = value
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    EditorMode.Preview -> MarkdownPreview(markdown, Modifier.fillMaxSize())
                    EditorMode.Split -> Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MarkdownSourceEditor(
                            value = markdown,
                            onValueChange = { value ->
                                if (value.encodeToByteArray().size <= Note.MAX_MARKDOWN_BYTES) {
                                    markdown = value
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        MarkdownPreview(
                            markdown = markdown,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeButton(icon: AppIcon, selected: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            icon.vector(),
            contentDescription = icon.name,
            tint = if (selected) MaterialTheme.colorScheme.primary else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

private fun signature(title: String, markdown: String, tags: Collection<String>): String =
    title + "\u0000" + markdown + "\u0000" + tags.sorted().joinToString("\u0000")
