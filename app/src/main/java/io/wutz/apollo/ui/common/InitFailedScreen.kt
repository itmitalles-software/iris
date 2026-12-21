package io.wutz.apollo.ui.common

import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataEraser
import io.wutz.apollo.data.local.InitializationFailure
import io.wutz.apollo.theme.LocalSpacing

/**
 * The screen shown when the stored settings and credentials could not be loaded.
 *
 * Retry stays the first action. When the failure says the saved data cannot be decrypted on this install
 * (see [InitializationFailure.offersReset]) a destructive "Reset Iris data" action is offered as well;
 * it asks for a confirmation and never runs on its own.
 */
@Composable
fun InitFailedScreen(
    failure: InitializationFailure?,
    onRetry: () -> Unit,
    dataEraser: DataEraser,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSpacing.current
    val context = LocalContext.current
    var confirming by rememberSaveable { mutableStateOf(false) }
    val resetFailedMessage = stringResource(R.string.auth_init_reset_failed)

    ErrorState(
        message = stringResource(R.string.auth_init_failed),
        onRetry = onRetry,
        modifier = modifier,
        extraContent =
            if (failure?.offersReset == true) {
                {
                    Spacer(modifier = Modifier.height(spacing.md))
                    Text(
                        text = stringResource(R.string.auth_init_reset_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(
                        onClick = { confirming = true },
                        modifier = Modifier.testTag("init_reset_button"),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text(stringResource(R.string.auth_init_reset_action))
                    }
                }
            } else {
                null
            },
    )

    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.auth_init_reset_title),
            message = stringResource(R.string.auth_init_reset_message),
            confirmText = stringResource(R.string.auth_init_reset_confirm),
            isDestructive = true,
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                if (!dataEraser.eraseAll()) {
                    Toast.makeText(context, resetFailedMessage, Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}
