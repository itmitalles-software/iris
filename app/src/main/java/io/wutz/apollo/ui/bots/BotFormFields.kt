package io.wutz.apollo.ui.bots

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import io.wutz.apollo.data.model.BotAvatarMeta
import io.wutz.apollo.theme.parseHexColor
import io.wutz.apollo.ui.common.BotAvatar

internal object BotFormDefaults {
    val AVAILABLE_SHAPES = listOf("circle", "square", "rounded", "hexagon")
    val PALETTE_COLORS =
        listOf(
            "#4F46E5", // Indigo
            "#2563EB", // Blue
            "#0D9488", // Teal
            "#16A34A", // Green
            "#D97706", // Amber
            "#EA580C", // Orange
            "#DC2626", // Red
            "#DB2777", // Pink
            "#9333EA", // Purple
            "#4B5563", // Gray
        )
    private val NAME_REGEX = Regex("^[a-zA-Z0-9_-]+$")

    fun sanitizeBotName(input: String): String = input.filter { it.isLetterOrDigit() || it == '_' || it == '-' }

    fun isValidBotName(name: String): Boolean = name.isNotBlank() && name.trim().matches(NAME_REGEX)
}

@Composable
internal fun BotFormAvatarPreview(
    name: String,
    shape: String,
    color: String,
    verticalPadding: Dp,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        BotAvatar(
            name = name,
            avatar = BotAvatarMeta(shape = shape, color = color),
            size = 64.dp,
            showPresence = false,
        )
    }
}

@Composable
internal fun BotFormAvatarPickers(
    selectedShape: String,
    onShapeSelected: (String) -> Unit,
    selectedColor: String,
    onColorSelected: (String) -> Unit,
) {
    Text(
        text = stringResource(R.string.bots_create_avatar_shape),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(modifier = Modifier.height(6.dp))

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BotFormDefaults.AVAILABLE_SHAPES.forEach { shape ->
            FilterChip(
                selected = selectedShape == shape,
                onClick = { onShapeSelected(shape) },
                label = { Text(shape.replaceFirstChar { it.uppercase() }) },
            )
        }
    }

    Spacer(modifier = Modifier.height(12.dp))

    Text(
        text = stringResource(R.string.bots_create_avatar_color),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(modifier = Modifier.height(6.dp))

    BotColorRow(
        colors = BotFormDefaults.PALETTE_COLORS.take(5),
        selectedColor = selectedColor,
        onColorSelected = onColorSelected,
    )

    Spacer(modifier = Modifier.height(6.dp))

    BotColorRow(
        colors = BotFormDefaults.PALETTE_COLORS.drop(5),
        selectedColor = selectedColor,
        onColorSelected = onColorSelected,
    )
}

@Composable
private fun BotColorRow(
    colors: List<String>,
    selectedColor: String,
    onColorSelected: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        colors.forEach { hex ->
            val color = parseHexColor(hex, Color.Unspecified)
            val colorName = botColorName(hex)?.let { stringResource(it) } ?: hex
            Box(
                modifier =
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(color)
                        .semantics { contentDescription = colorName }
                        .selectable(selected = selectedColor == hex, role = Role.RadioButton) {
                            onColorSelected(hex)
                        }.then(
                            if (selectedColor == hex) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            } else {
                                Modifier
                            },
                        ),
            )
        }
    }
}
