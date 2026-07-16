package com.lestere.figurenote.feature.editor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

@Composable
fun MarkdownSourceEditor(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    val code = MaterialTheme.colorScheme.tertiary
    val transformation = remember(accent, subtle, code) {
        MarkdownHighlightTransformation(accent, subtle, code)
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        placeholder = { androidx.compose.material3.Text("Write Markdown…") },
        visualTransformation = transformation,
        minLines = 14,
    )
}

private class MarkdownHighlightTransformation(
    private val accent: Color,
    private val subtle: Color,
    private val code: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val styled = AnnotatedString.Builder(text.text)
        HEADING.findAll(text.text).forEach { match ->
            styled.addStyle(
                SpanStyle(color = accent, fontWeight = FontWeight.Bold),
                match.range.first,
                match.range.last + 1,
            )
        }
        FENCE.findAll(text.text).forEach { match ->
            styled.addStyle(
                SpanStyle(color = code, fontWeight = FontWeight.Medium),
                match.range.first,
                match.range.last + 1,
            )
        }
        EMPHASIS.findAll(text.text).forEach { match ->
            styled.addStyle(
                SpanStyle(fontWeight = FontWeight.SemiBold),
                match.range.first,
                match.range.last + 1,
            )
        }
        LINK.findAll(text.text).forEach { match ->
            styled.addStyle(
                SpanStyle(color = accent),
                match.range.first,
                match.range.last + 1,
            )
        }
        QUOTE.findAll(text.text).forEach { match ->
            styled.addStyle(
                SpanStyle(color = subtle),
                match.range.first,
                match.range.last + 1,
            )
        }
        return TransformedText(styled.toAnnotatedString(), OffsetMapping.Identity)
    }

    private companion object {
        val HEADING = Regex("(?m)^#{1,6}\\s.*$")
        val FENCE = Regex("(?m)^```.*$|`[^`]+`")
        val EMPHASIS = Regex("\\*\\*[^*]+\\*\\*|__[^_]+__")
        val LINK = Regex("\\[[^]]+]\\([^)]+\\)")
        val QUOTE = Regex("(?m)^>.*$")
    }
}
