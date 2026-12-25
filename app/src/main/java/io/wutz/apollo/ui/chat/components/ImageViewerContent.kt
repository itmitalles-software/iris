package io.wutz.apollo.ui.chat.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.wutz.apollo.R
import io.wutz.apollo.data.model.mediaNameFromPath
import io.wutz.apollo.data.remote.buildScopedImageRequest
import io.wutz.apollo.theme.onScrim

/**
 * Image surface of [MediaViewerDialog]: pinch-zoom + pan, downswipe-to-dismiss,
 * and the shared streaming Save/Share actions. No ExoPlayer is created here.
 */
@Composable
internal fun ImageViewerContent(
    mediaUri: String,
    onDismissRequest: () -> Unit,
    title: String?,
    mimeType: String?,
    allowLocalFiles: Boolean = true,
    cacheScope: String? = null,
) {
    val context = LocalContext.current
    val transform = remember { ImageViewerTransform() }
    val displayName =
        remember(mediaUri, title) {
            title?.takeIf { it.isNotBlank() } ?: mediaNameFromPath(mediaUri)
        }
    val export = rememberMediaExportActions(mediaUri, mimeType, displayName, allowLocalFiles)
    val imageModel = remember(context, mediaUri, cacheScope) { buildScopedImageRequest(context, mediaUri, cacheScope) }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().testTag("media_viewer_dialog"),
            color = MaterialTheme.colorScheme.scrim,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                    model = imageModel,
                    contentDescription =
                        title?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.image_viewer_content_desc),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("media_image")
                            .graphicsLayer(
                                scaleX = transform.scale,
                                scaleY = transform.scale,
                                translationX = transform.offsetX,
                                translationY = transform.offsetY,
                            ).pointerInput(Unit) {
                                detectTransformGestures(
                                    onGesture = { _, pan, zoom, _ ->
                                        if (transform.onGesture(pan, zoom)) onDismissRequest()
                                    },
                                )
                            }.pointerInput(Unit) {
                                // detectTransformGestures does not report the end of a gesture.
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                    } while (event.changes.any { it.pressed })
                                    transform.onGestureEnd()
                                }
                            },
                    contentScale = ContentScale.Fit,
                )

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onDismissRequest,
                        modifier = Modifier.testTag("media_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.image_viewer_close),
                            tint = MaterialTheme.colorScheme.onScrim,
                        )
                    }
                    Row {
                        if (export.isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp).padding(horizontal = 8.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onScrim,
                            )
                        } else {
                            IconButton(
                                onClick = export.onSave,
                                modifier = Modifier.testTag("media_save_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = stringResource(R.string.image_viewer_save),
                                    tint = MaterialTheme.colorScheme.onScrim,
                                )
                            }
                            IconButton(
                                onClick = export.onShare,
                                modifier = Modifier.testTag("media_share_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = stringResource(R.string.image_viewer_share),
                                    tint = MaterialTheme.colorScheme.onScrim,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
