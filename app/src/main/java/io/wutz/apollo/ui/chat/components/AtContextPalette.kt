package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.ws.contract.CompletionItem

/**
 * Suggestions for the `@` token under the composer cursor, in the look of the slash-command palette. Rows
 * are [DropdownMenuItem]s, so each keeps the 48 dp minimum touch target and grows with the font scale.
 */
@Composable
internal fun AtContextPalette(
    items: List<CompletionItem>,
    onPick: (CompletionItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val paletteDescription = stringResource(R.string.chat_at_suggestions_description)
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("chat_at_palette")
                .semantics { contentDescription = paletteDescription },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
    ) {
        LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
            items(items, key = { it.text }) { item ->
                AtContextRow(item = item, onPick = { onPick(item) })
            }
        }
    }
}

@Composable
private fun AtContextRow(
    item: CompletionItem,
    onPick: () -> Unit,
) {
    val label = item.display.ifBlank { item.text }
    val meta = atMetaLabel(item)
    val insertDescription = stringResource(R.string.chat_at_suggestion_description, label)
    DropdownMenuItem(
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = atIcon(item),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta.isNotEmpty()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        onClick = onPick,
        modifier =
            Modifier
                .testTag("chat_at_item")
                .semantics { contentDescription = insertDescription },
    )
}

private fun isFolder(item: CompletionItem): Boolean =
    item.text.endsWith("/") || item.meta == "dir" || item.text == "@folder:"

private fun atIcon(item: CompletionItem) =
    when {
        isFolder(item) -> Icons.Filled.Folder

        item.text.startsWith("@file:") || item.text.removePrefix("@").contains('.') ||
            item.text.removePrefix("@").contains('/') -> Icons.AutoMirrored.Filled.InsertDriveFile

        else -> Icons.Filled.AlternateEmail
    }

/** The built-in directive hints and the `dir` marker come back in English: show them in the app language. */
@Composable
private fun atMetaLabel(item: CompletionItem): String =
    when (item.text) {
        "@diff" -> stringResource(R.string.chat_at_hint_diff)
        "@staged" -> stringResource(R.string.chat_at_hint_staged)
        "@file:" -> stringResource(R.string.chat_at_hint_file)
        "@folder:" -> stringResource(R.string.chat_at_hint_folder)
        "@url:" -> stringResource(R.string.chat_at_hint_url)
        "@git:" -> stringResource(R.string.chat_at_hint_git)
        else -> if (item.meta == "dir") stringResource(R.string.chat_at_meta_folder) else item.meta
    }
