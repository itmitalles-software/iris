package io.wutz.apollo.ui.chat

import android.app.Application
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.AttachmentSource
import io.wutz.apollo.data.model.gatewayPathFromUrl
import io.wutz.apollo.data.model.mediaMimeForPath
import io.wutz.apollo.data.model.mediaNameFromPath
import io.wutz.apollo.data.remote.GatewayFile
import io.wutz.apollo.data.remote.GatewayFileClient
import io.wutz.apollo.data.remote.GatewayFileResult
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns gateway/host media handling for [ChatViewModel]: attaching MEDIA paths
 * extracted from message content, opening and saving attachments through the
 * gateway file client, and the FileProvider/ACTION_VIEW plumbing.
 *
 * Verbatim extraction of the inline implementation (corral 1 of the 2026-08
 * ChatViewModel delegate refactor) — same collaborators, same behavior: the
 * shared `_uiState` flow, an application context provider, and a scope for
 * background fetches are supplied by the ViewModel at construction.
 */
class ChatMediaDelegate(
    private val uiState: MutableStateFlow<ChatUiState>,
    private val getApplication: () -> Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val ioDispatcher: kotlin.coroutines.CoroutineContext,
) {
    fun attachHostMedia(
        sessionId: String,
        messageId: String,
    ) {
        val current = uiState.value.messages.find { it.id == messageId } ?: return
        val content = current.content
        val items = HostMediaExtractor.extract(content)
        if (items.isEmpty()) return

        val baseUrl = AuthManager.getBaseUrl()
        if (baseUrl.isBlank()) return
        // NOTE: no token gate here. Gated (basic-auth) dashboards download via
        // the session cookie, and even loopback hosts can serve files with an
        // empty query token — requiring a non-blank token dropped every MEDIA
        // attachment on gate-auth connections where getToken() returns null.

        val existingUrls =
            current.attachments
                .orEmpty()
                .mapNotNull { it.gatewayUrl }
                .toSet()
        val newAttachments =
            items.mapNotNull { item ->
                val token = AuthManager.getToken().orEmpty()
                val url = GatewayFileClient.buildMediaUrl(baseUrl, token, item.path) ?: return@mapNotNull null
                if (url in existingUrls) return@mapNotNull null
                Attachment(
                    uri = url,
                    name = mediaNameFromPath(item.path),
                    mimeType = mediaMimeForPath(item.path),
                    size = 0,
                    gatewayUrl = url,
                    source = AttachmentSource.GATEWAY,
                    contentOffset = item.offset,
                )
            }
        if (newAttachments.isEmpty()) return

        val stripped = HostMediaExtractor.strip(content)
        uiState.update { state ->
            state.copy(
                messages =
                    state.messages.map { msg ->
                        if (msg.id == messageId) {
                            msg.copy(
                                content = stripped,
                                attachments =
                                    (msg.attachments.orEmpty() + newAttachments)
                                        .distinctBy { it.gatewayUrl ?: it.uri },
                            )
                        } else {
                            msg
                        }
                    },
            )
        }
    }

    /**
     * Open an attachment when its chip/thumbnail is tapped.
     *
     * - LOCAL (user-picked) files: a picked `content://` URI opens directly via
     *   [android.content.Intent.ACTION_VIEW] — the resolver already grants
     *   read access for the picked document. Once sent, the attachment is a
     *   private snapshot file, which is shared through FileProvider.
     * - GATEWAY (agent `MEDIA:`) files: stream the file to cache via
     *   [GatewayFileClient] (chunked — never held in memory), then open with
     *   [android.content.Intent.ACTION_VIEW] through FileProvider — so a
     *   remote phone can view agent-delivered files in-place.
     *
     * Failures surface through [ChatUiState.openError] (non-blocking
     * snackbar); the tap is never swallowed.
     */
    fun openAttachment(attachment: Attachment) {
        val ctx = getApplication().applicationContext
        if (attachment.source == AttachmentSource.LOCAL) {
            runCatching { openWithView(ctx, localViewUri(ctx, attachment), attachment.mimeType) }
                .onFailure {
                    showOpenError(
                        UiText.res(R.string.chat_msg_file_open_failed, attachment.name, it.message.toString()),
                    )
                }
            return
        }
        val path = gatewayPathFor(attachment)
        // Show a loading indicator on the attachment card while the file
        // streams down (mirrors the save spinner; cleared in all outcomes).
        uiState.update { it.copy(openingAttachmentPath = path) }
        val cacheDir = java.io.File(ctx.cacheDir, "gateway_files")
        scope.launch(ioDispatcher) {
            try {
                when (val result = GatewayFileClient.fetch(path, cacheDir)) {
                    is GatewayFileResult.Success -> {
                        openBytes(ctx, result.file)
                    }

                    is GatewayFileResult.NotFound -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_not_found_gateway, attachment.name))
                    }

                    is GatewayFileResult.Forbidden -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_access_denied, attachment.name))
                    }

                    is GatewayFileResult.TooLarge -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_too_large_open, attachment.name))
                    }

                    is GatewayFileResult.Unauthorized -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_session_expired_open, attachment.name))
                    }

                    is GatewayFileResult.Failure -> {
                        showOpenError(
                            UiText.res(
                                R.string.chat_msg_file_open_failed,
                                attachment.name,
                                result.throwable.message.toString(),
                            ),
                        )
                    }
                }
            } finally {
                uiState.update {
                    if (it.openingAttachmentPath == path) it.copy(openingAttachmentPath = null) else it
                }
            }
        }
    }

    /** Save an agent-delivered file through Android's system document picker. */
    fun saveAttachment(
        attachment: Attachment,
        destination: android.net.Uri,
    ) {
        if (uiState.value.savingAttachmentPath != null) return
        val path = gatewayPathFor(attachment)
        val cacheDir =
            java.io.File(getApplication().applicationContext.cacheDir, "gateway_files")
        uiState.update { it.copy(savingAttachmentPath = path) }
        scope.launch(ioDispatcher) {
            try {
                when (val result = GatewayFileClient.fetch(path, cacheDir)) {
                    is GatewayFileResult.Success -> {
                        val resolver = getApplication().contentResolver
                        runCatching {
                            resolver
                                .openOutputStream(destination, "wt")
                                ?.use { output ->
                                    result.file.cacheFile.inputStream().use { input ->
                                        GatewayFileClient.copyChunked(input, output)
                                    }
                                }
                                ?: error("destination is unavailable")
                        }.onSuccess {
                            showOpenError(UiText.res(R.string.chat_msg_file_saved, result.file.name))
                        }.onFailure {
                            showOpenError(
                                UiText.res(R.string.chat_msg_file_save_failed, attachment.name, it.message.toString()),
                            )
                        }
                    }

                    is GatewayFileResult.NotFound -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_not_found_gateway, attachment.name))
                    }

                    is GatewayFileResult.Forbidden -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_access_denied, attachment.name))
                    }

                    is GatewayFileResult.TooLarge -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_too_large_save, attachment.name))
                    }

                    is GatewayFileResult.Unauthorized -> {
                        showOpenError(UiText.res(R.string.chat_msg_file_session_expired_save, attachment.name))
                    }

                    is GatewayFileResult.Failure -> {
                        showOpenError(
                            UiText.res(
                                R.string.chat_msg_file_save_failed,
                                attachment.name,
                                result.throwable.message.toString(),
                            ),
                        )
                    }
                }
            } finally {
                uiState.update {
                    if (it.savingAttachmentPath == path) {
                        it.copy(savingAttachmentPath = null)
                    } else {
                        it
                    }
                }
            }
        }
    }

    fun gatewayPathFor(attachment: Attachment): String =
        attachment.gatewayUrl?.let(::gatewayPathFromUrl)
            ?: attachment.uri.removePrefix("gateway:").takeIf { it != attachment.uri }
            ?: attachment.name

    /** A sent attachment lives in private storage, where other apps can only read it through FileProvider. */
    private fun localViewUri(
        ctx: android.content.Context,
        attachment: Attachment,
    ): android.net.Uri {
        val uri = android.net.Uri.parse(attachment.uri)
        if (uri.scheme != "file") return uri
        val file = java.io.File(requireNotNull(uri.path))
        if (!file.exists()) throw java.io.FileNotFoundException(file.name)
        // Snapshots are stored under their index; the display name keeps the original file name.
        return androidx.core.content.FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            file,
            attachment.name,
        )
    }

    /** Open a gateway file already streamed to cache via FileProvider + ACTION_VIEW. */
    private fun openBytes(
        ctx: android.content.Context,
        file: GatewayFile,
    ) {
        runCatching {
            val uri =
                androidx.core.content.FileProvider.getUriForFile(
                    ctx,
                    "${ctx.packageName}.fileprovider",
                    file.cacheFile,
                )
            openWithView(ctx, uri, file.mimeType)
        }.onFailure {
            showOpenError(UiText.res(R.string.chat_msg_file_open_failed, file.name, it.message.toString()))
        }
    }

    /** Fire an ACTION_VIEW intent; throws if no activity can handle the type. */
    private fun openWithView(
        ctx: android.content.Context,
        uri: android.net.Uri,
        mimeType: String,
    ) {
        val viewIntent =
            android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        try {
            ctx.startActivity(viewIntent)
        } catch (e: Throwable) {
            val fallbackIntent =
                android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "*/*")
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            val chooser =
                android.content.Intent
                    .createChooser(
                        fallbackIntent,
                        ctx.getString(R.string.chat_msg_open_file_chooser),
                    ).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
            ctx.startActivity(chooser)
        }
    }

    private fun showOpenError(message: UiText) {
        uiState.update { it.copy(openError = message) }
    }

    fun clearOpenError() {
        uiState.update { it.copy(openError = null) }
    }
}
