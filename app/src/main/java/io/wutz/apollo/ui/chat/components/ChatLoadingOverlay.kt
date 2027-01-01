package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R

/** Full-screen semi-transparent overlay shown during initial session load. */
@Composable
fun ChatLoadingOverlay(isLoading: Boolean) {
    ChatStatusOverlay(visible = isLoading) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.chat_status_connecting),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
