package io.wutz.apollo.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wutz.apollo.BuildConfig
import io.wutz.apollo.ExternalActivityLifecycleGuard
import io.wutz.apollo.HistoryScreen
import io.wutz.apollo.LogsScreen
import io.wutz.apollo.NavigationController
import io.wutz.apollo.R
import io.wutz.apollo.applock.LocalAppLocked
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.AttachmentSource
import io.wutz.apollo.data.model.TodoItem
import io.wutz.apollo.data.model.reasoningSupport
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.notification.NotificationHelper
import io.wutz.apollo.theme.LocalHermesStatusColors
import io.wutz.apollo.ui.chat.components.ChatAppUpdateSection
import io.wutz.apollo.ui.chat.components.ChatCheckpointsSheet
import io.wutz.apollo.ui.chat.components.ChatConnectionBanner
import io.wutz.apollo.ui.chat.components.ChatHistoryWindowBanner
import io.wutz.apollo.ui.chat.components.ChatInputBar
import io.wutz.apollo.ui.chat.components.ChatLifecycleEffects
import io.wutz.apollo.ui.chat.components.ChatLoadingOverlay
import io.wutz.apollo.ui.chat.components.ChatResumeErrorOverlay
import io.wutz.apollo.ui.chat.components.ChatScrollController
import io.wutz.apollo.ui.chat.components.ChatScrollToBottomFab
import io.wutz.apollo.ui.chat.components.ChatSuccessSnackbarVisuals
import io.wutz.apollo.ui.chat.components.ChatTimelineNoPrefetchStrategy
import io.wutz.apollo.ui.chat.components.ChatTimelineSheet
import io.wutz.apollo.ui.chat.components.CheckpointSheetActions
import io.wutz.apollo.ui.chat.components.CheckpointsMenuItem
import io.wutz.apollo.ui.chat.components.ConnectionSetupSheet
import io.wutz.apollo.ui.chat.components.ContextDetailSheet
import io.wutz.apollo.ui.chat.components.ContextUsageChip
import io.wutz.apollo.ui.chat.components.GatewayNoticeLine
import io.wutz.apollo.ui.chat.components.KeptVoiceNotes
import io.wutz.apollo.ui.chat.components.MediaViewerDialog
import io.wutz.apollo.ui.chat.components.PendingSendRecovery
import io.wutz.apollo.ui.chat.components.ProjectBadge
import io.wutz.apollo.ui.chat.components.ProjectPickerChip
import io.wutz.apollo.ui.chat.components.ReactionHeartsOverlay
import io.wutz.apollo.ui.chat.components.ReloginDialog
import io.wutz.apollo.ui.chat.components.ReplyErrorCard
import io.wutz.apollo.ui.chat.components.SearchBarRow
import io.wutz.apollo.ui.chat.components.SessionIntegrationsSheet
import io.wutz.apollo.ui.chat.components.SideQuestionSheet
import io.wutz.apollo.ui.chat.components.SpeechRequest
import io.wutz.apollo.ui.chat.components.SpeechText
import io.wutz.apollo.ui.chat.components.SubagentInspectionSheet
import io.wutz.apollo.ui.chat.components.TaskProgressChip
import io.wutz.apollo.ui.chat.components.TurnCompletionAnnouncer
import io.wutz.apollo.ui.chat.components.rememberChatImagePaste
import io.wutz.apollo.ui.chat.components.rememberChatMediaLaunchers
import io.wutz.apollo.ui.chat.components.rememberChatScrollController
import io.wutz.apollo.ui.chat.components.rememberChatSpeech
import io.wutz.apollo.ui.chat.components.rememberComposerDrafts
import io.wutz.apollo.ui.chat.components.replaceComposerDraft
import io.wutz.apollo.ui.chat.components.restoreRejectedComposerDraft
import io.wutz.apollo.ui.chat.components.shouldShowProgressChip
import io.wutz.apollo.ui.chat.components.tailContentKey
import io.wutz.apollo.ui.chat.fullbleed.FullBleedChatList
import io.wutz.apollo.ui.chat.fullbleed.TranscriptActions
import io.wutz.apollo.ui.chat.fullbleed.TranscriptUiState
import io.wutz.apollo.ui.chat.voice.VoiceConversationButton
import io.wutz.apollo.ui.chat.voice.VoiceConversationLifecycle
import io.wutz.apollo.ui.chat.voice.VoiceConversationPanel
import io.wutz.apollo.ui.chat.voice.rememberVoiceConversationStarter
import io.wutz.apollo.ui.common.ActionProgressDialog
import io.wutz.apollo.ui.common.AutoScrollingTitleText
import io.wutz.apollo.ui.common.Button
import io.wutz.apollo.ui.common.CredentialWarningBanner
import io.wutz.apollo.ui.common.HermesScaffold
import io.wutz.apollo.ui.common.LocalDrawerGestureController
import io.wutz.apollo.ui.common.NavIcon
import io.wutz.apollo.ui.common.TextButton
import io.wutz.apollo.ui.common.asString
import io.wutz.apollo.ui.model.components.ModelPickerDialog
import io.wutz.apollo.ui.settings.SettingsViewModel
import io.wutz.apollo.util.ConnectorUrlValidator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val SESSION_SYNC_INTERVAL_MS = 30_000L

internal fun acceptedSaveDestination(
    resultCode: Int,
    destination: Uri?,
): Uri? = destination.takeIf { resultCode == Activity.RESULT_OK }

internal fun canStartAttachmentSave(
    pendingSavePath: String?,
    savingAttachmentPath: String?,
): Boolean = pendingSavePath == null && savingAttachmentPath == null

/** Iris: maximum width of the chat column on large screens. */
private val CHAT_MAX_CONTENT_WIDTH = 840.dp

/**
 * Chat screen — the primary conversation surface of Hermes Control.
 *
 * This file is a thin compositor that delegates all UI rendering to focused
 * composable components under `ui/chat/components/`. See issue #621 for the
 * rationale behind the split and the full file→content mapping.
 *
 * The original 2,267-line god file was split into 11 single-purpose files;
 * this entry point handles only state hoisting, scaffold wiring, and the
 * remembered launchers that need to be activity-scoped.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    sessionId: String? = null,
    viewModel: ChatViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val timelineState by viewModel.timelineState.collectAsStateWithLifecycle()
    val atContext by viewModel.atContextState.collectAsStateWithLifecycle()
    // Streaming flushes (~30 per second) only change the transcript. Its State is read inside
    // ObservedTranscript and TranscriptTailFollower, so a flush recomposes the list and the tail
    // follower instead of this whole screen; the message list itself is derived below.
    val transcriptStateHolder = viewModel.transcriptState.collectAsStateWithLifecycle()
    // Only whether a reply is streaming, so flushes do not recompose the screen body.
    val isStreamingReply by remember(viewModel) {
        viewModel.streamingState.map { it.streamingMessage != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val credentialWarning by HermesWsClient.credentialWarning.collectAsStateWithLifecycle()
    val connectorsViewModel: ChatConnectorsViewModel = viewModel()
    val connectorsState by connectorsViewModel.uiState.collectAsStateWithLifecycle()
    val checkpointsViewModel: ChatCheckpointsViewModel = viewModel()
    val checkpointsState by checkpointsViewModel.uiState.collectAsStateWithLifecycle()
    val actionProgressState by viewModel.actionProgress.state.collectAsStateWithLifecycle()
    val connectionOperationState by viewModel.connectionOperationState.collectAsStateWithLifecycle()
    val gatewayNotice by viewModel.gatewayNotice.collectAsStateWithLifecycle()
    val settingsViewModel: SettingsViewModel = viewModel()
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    // Snapshot-backed search state — read directly so only the scopes that
    // read its fields recompose on search changes (bar, matched bubbles).
    val searchState = viewModel.searchState
    val displayedMessages by remember(transcriptStateHolder) {
        derivedStateOf(structuralEqualityPolicy()) { transcriptStateHolder.value.messages }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                        connectorsViewModel.browserPaused()
                        viewModel.connectionBrowserPaused()
                        connectorsViewModel.onPause()
                    }

                    Lifecycle.Event.ON_RESUME -> {
                        viewModel.refreshSettings()
                        viewModel.onForegroundResume()
                        connectorsViewModel.onResume()
                        val legacyBrowserReturned = connectorsViewModel.browserReturned()
                        val operationId = viewModel.connectionBrowserReturned()
                        if (legacyBrowserReturned || operationId != null) {
                            ExternalActivityLifecycleGuard.externalActivityReturned()
                        }
                        operationId?.let(viewModel::wakeConnectionOperation)
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            val activity =
                generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                    .filterIsInstance<Activity>()
                    .firstOrNull()
            val isChangingConfigs = activity?.isChangingConfigurations == true
            if (!isChangingConfigs) {
                val legacyOutstanding = connectorsViewModel.abandonBrowser()
                val connectionOutstanding = viewModel.abandonConnectionBrowser()
                if (legacyOutstanding || connectionOutstanding) {
                    ExternalActivityLifecycleGuard.externalActivityReturned()
                }
                connectorsViewModel.onPause()
                connectorsViewModel.hide()
            }
        }
    }

    val browserEvent = connectorsState.browserLaunchEvent
    val speechController = rememberChatSpeech()
    val speakingMessageId by speechController.speakingId.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceConversationState.collectAsStateWithLifecycle()
    VoiceConversationLifecycle(sessionId = state.currentSessionId, onStop = viewModel::stopVoiceConversation)
    val dataScope by AuthManager.dataScopeFlow.collectAsStateWithLifecycle()
    val activeSessionId by ActiveSessionHolder.activeSessionId.collectAsStateWithLifecycle()
    val listState = rememberLazyListState(prefetchStrategy = ChatTimelineNoPrefetchStrategy)
    val scrollScope = rememberCoroutineScope()
    val scrollController = rememberChatScrollController(listState, scrollScope)
    var showContextSheet by rememberSaveable { mutableStateOf(false) }
    var pendingSavePath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveMimeType by rememberSaveable { mutableStateOf<String?>(null) }
    val saveAttachmentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            try {
                ExternalActivityLifecycleGuard.externalActivityReturned()
                val path = pendingSavePath
                val destination = acceptedSaveDestination(result.resultCode, result.data?.data)
                if (destination != null && path != null) {
                    viewModel.saveAttachment(
                        Attachment(
                            uri = "gateway:$path",
                            name = pendingSaveName ?: "download",
                            mimeType = pendingSaveMimeType ?: "application/octet-stream",
                            size = 0,
                            source = AttachmentSource.GATEWAY,
                        ),
                        destination,
                    )
                }
            } finally {
                pendingSavePath = null
                pendingSaveName = null
                pendingSaveMimeType = null
            }
        }

    // Periodic session sync while connected.
    LaunchedEffect(lifecycleOwner, state.currentSessionId, state.connectionStatus) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (state.currentSessionId != null && state.connectionStatus == ConnectionStatus.CONNECTED) {
                viewModel.syncCurrentSession()
                viewModel.fetchContextUsage()
            }
            while (state.currentSessionId != null && state.connectionStatus == ConnectionStatus.CONNECTED) {
                delay(SESSION_SYNC_INTERVAL_MS)
                viewModel.syncCurrentSession()
                viewModel.fetchContextUsage()
            }
        }
    }

    // /resume · /history (issue #864): open the session history tab so the
    // user picks a past session — client-side, no gateway round-trip.
    LaunchedEffect(state.openHistoryRequested) {
        if (state.openHistoryRequested) {
            NavigationController.navigateTo(HistoryScreen)
            viewModel.consumeOpenHistoryRequest()
        }
    }

    // FullBleedChatList preserves the live lazy row key and pixel offset on prepend.
    // Never restore a message index captured before an asynchronous fetch: it is not
    // a lazy row index and the reader may have moved in the meantime.

    // Continuous bottom-follow tracking from LazyListState (issue #682).
    LaunchedEffect(Unit) {
        scrollController.observeUserScrollPosition()
        scrollController.observeViewportHeight()
    }

    // Drive follow + unseen tracking from a stable tail-content key covering
    // messages, streaming, thinking, subagent cards, and clarify prompts
    // (issue #682). Replaces the old item-count heuristic that ignored the
    // streaming tail.
    TranscriptTailFollower(
        streamingStateFlow = viewModel.streamingState,
        scrollController = scrollController,
        isHistorical = timelineState.isHistorical,
        displayedMessages = displayedMessages,
        subagentIndicators = state.subagentIndicators,
        todos = state.todos,
        clarifyRequest = state.clarifyRequest,
        vaultPrompts = listOf(state.vaultUnlockPrompt, state.vaultSaveLoginPrompt, state.vaultCodePrompt),
    )
    LaunchedEffect(timelineState.historyAnchorRowId) {
        if (timelineState.isHistorical && displayedMessages.isNotEmpty()) {
            scrollController.jumpToHistoryStart()
        }
    }
    val showScrollToBottom by remember(timelineState.isHistorical, displayedMessages) {
        derivedStateOf {
            !timelineState.isHistorical && scrollController.showFab(displayedMessages.isNotEmpty())
        }
    }
    val inputState = rememberTextFieldState()
    val composerDrafts =
        rememberComposerDrafts(
            inputState = inputState,
            chatGeneration = state.chatGeneration,
            sessionId = state.currentSessionId.takeUnless { state.isUnsentNewChat },
            scopeKey = dataScope?.persistentKey("composer-draft"),
        )

    LaunchedEffect(state.pendingPrefillText) {
        val prefill = state.pendingPrefillText
        if (prefill != null) {
            val current = inputState.text.toString()
            // Shared content joins a draft that is already there instead of replacing it.
            if (state.pendingPrefillAppends && current.isNotBlank() && !current.endsWith(prefill)) {
                inputState.replaceComposerDraft("$current\n\n$prefill")
            } else {
                inputState.replaceComposerDraft(prefill)
            }
            viewModel.consumePendingPrefill()
        }
    }
    LaunchedEffect(state.composerTextToRestore) {
        state.composerTextToRestore?.let { text ->
            inputState.restoreRejectedComposerDraft(text)
            viewModel.consumeComposerTextRestore()
        }
    }
    var showReloginDialog by rememberSaveable { mutableStateOf(false) }
    var showSubagentInspectionSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showSubagentInspectionSheet) {
        if (showSubagentInspectionSheet) {
            viewModel.hydrateSubagents()
        }
    }
    // Issue #1503: the gateway has no push event for background process start/exit,
    // so poll process.list while the chat is on screen (5 s while busy, 30 s when idle).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.pollBackgroundProcesses()
        }
    }
    // Plain remember: ImageViewerModel is not Parcelable and data: models can exceed the
    // Binder limit, so saving it would crash onSaveInstanceState. The open viewer is
    // simply dropped on activity recreation.
    var viewingImage by remember { mutableStateOf<ImageViewerModel?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val imagePaste =
        rememberChatImagePaste(viewModel) { message ->
            scrollScope.launch { snackbarHostState.showSnackbar(message) }
        }
    val launchExternalActivity: (() -> Unit) -> Unit = { launch ->
        ExternalActivityLifecycleGuard.launchExternalActivity(
            acquireConnectionLease = HermesWsClient::acquireExternalActivityConnectionLease,
            releaseConnectionLease = HermesWsClient::releaseExternalActivityConnectionLease,
            prepareForBackground = { NotificationHelper.start(context) },
            cleanupAfterLaunchFailure = { NotificationHelper.stop(context) },
            launch = launch,
        )
    }

    val voicePermissionDeniedMsg = stringResource(R.string.voice_conversation_permission_denied)
    val startVoiceConversation =
        rememberVoiceConversationStarter(
            onStart = {
                // One audio owner at a time: stop a running read-aloud first.
                speechController.stop()
                viewModel.startVoiceConversation()
            },
            onPermissionDenied = { scrollScope.launch { snackbarHostState.showSnackbar(voicePermissionDeniedMsg) } },
            launchExternalActivity = launchExternalActivity,
        )
    // Voice launcher shortcut: start the conversation once unlocked, its new chat exists and the socket is up.
    val appLocked = LocalAppLocked.current
    val pendingVoiceStart = NavigationController.pendingVoiceStart
    val pendingNewChat = NavigationController.pendingNewChatNavigation
    LaunchedEffect(appLocked, pendingVoiceStart, pendingNewChat, state.connectionStatus) {
        val connected = state.connectionStatus == ConnectionStatus.CONNECTED
        if (!appLocked && pendingVoiceStart != null && pendingNewChat == null && connected) {
            NavigationController.consumePendingVoiceStart()
            startVoiceConversation()
        }
    }

    // A full checkpoint restore rewound the server transcript: reload the history so the chat matches (issue #36).
    LaunchedEffect(checkpointsState.historyRewound) {
        if (checkpointsState.historyRewound) {
            viewModel.reloadAfterCheckpointRewind(checkpointsState.historyRemoved)
            checkpointsViewModel.historyReloadHandled()
        }
    }

    val invalidResponseError = stringResource(R.string.session_integrations_err_invalid_response)
    val browserLaunchError = stringResource(R.string.session_integrations_err_browser_launch)

    LaunchedEffect(browserEvent) {
        if (browserEvent != null) {
            val eventId = browserEvent.eventId
            val taken = connectorsViewModel.takeBrowserEvent(eventId)
            if (taken != null) {
                if (!ConnectorUrlValidator.isValidHttpsUrl(taken.url)) {
                    connectorsViewModel.launchError(invalidResponseError)
                    return@LaunchedEffect
                }
                try {
                    val intent =
                        Intent(Intent.ACTION_VIEW, Uri.parse(taken.url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    launchExternalActivity {
                        connectorsViewModel.browserLaunched()
                        context.startActivity(intent)
                    }
                } catch (_: ActivityNotFoundException) {
                    connectorsViewModel.browserLaunchFailed()
                    connectorsViewModel.launchError(browserLaunchError)
                } catch (_: SecurityException) {
                    connectorsViewModel.browserLaunchFailed()
                    connectorsViewModel.launchError(browserLaunchError)
                } catch (_: Exception) {
                    connectorsViewModel.browserLaunchFailed()
                    connectorsViewModel.launchError(browserLaunchError)
                }
            }
        }
    }

    val mediaLaunchers =
        rememberChatMediaLaunchers(
            inputState = inputState,
            onAddAttachment = { uri, name, mimeType, size ->
                viewModel.addAttachment(uri, name, mimeType, size)
            },
            onAddAttachments = { attachments ->
                viewModel.addAttachments(attachments)
            },
            onVoiceNoteRecorded = { file ->
                viewModel.sendVoiceNote(file)
            },
            onShowMessage = { msg ->
                scrollScope.launch {
                    snackbarHostState.showSnackbar(msg)
                }
            },
            launchExternalActivity = launchExternalActivity,
            isTranscribingVoiceNote = state.isTranscribingVoiceNote,
            context = context,
        )

    val isChatContentReadable =
        !showReloginDialog &&
            !state.updateConfirmOpen &&
            !actionProgressState.visible &&
            !state.showModelPicker &&
            state.modelSwitchConfirmMessage == null &&
            state.sudoPrompt == null &&
            state.secretPrompt == null &&
            !(showContextSheet && state.contextBreakdown != null) &&
            !showSubagentInspectionSheet &&
            state.btwState == null &&
            viewingImage == null &&
            !connectorsState.isVisible &&
            !timelineState.isOpen &&
            connectionOperationState.operation == null

    // Lifecycle effects, permissions, session switching, auto-scroll, errors
    ChatLifecycleEffects(
        sessionId = sessionId,
        connectionStatus = state.connectionStatus,
        currentSessionId = state.currentSessionId,
        messages = state.messages,
        errorMessage = state.errorMessage,
        backgroundCompleteMessage = state.backgroundCompleteMessage,
        openError = state.openError,
        clarifyRequest = state.clarifyRequest,
        sudoPrompt = state.sudoPrompt,
        secretPrompt = state.secretPrompt,
        listState = listState,
        scrollController = scrollController,
        snackbarHostState = snackbarHostState,
        viewModel = viewModel,
        isOverlayActive = !isChatContentReadable,
    )

    HermesScaffold(
        modifier = modifier,
        pinTopBar = true,
        // The chat centers and caps its own column below.
        maxContentWidth = Dp.Unspecified,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AutoScrollingTitleText(
                    text = state.chatTitle,
                    modifier = Modifier.weight(1f),
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                )
                // Connection status dot — red when offline, hidden when connected
                if (!state.isConnected) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier =
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(LocalHermesStatusColors.current.error),
                    )
                }
                // Terminal backend chip (issue #860) — ssh/docker/... next to the
                // title; hidden when local (default) or absent.
                val terminalBackend = state.terminalBackend
                if (!terminalBackend.isNullOrBlank() && terminalBackend != "local") {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = terminalBackend,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        navigationIcon = onOpenDrawer?.let { NavIcon.Menu(it) },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                val statusColors = LocalHermesStatusColors.current
                val isDownloadComplete = data.visuals is ChatSuccessSnackbarVisuals
                val contentColor =
                    if (isDownloadComplete) statusColors.onSuccess else MaterialTheme.colorScheme.onErrorContainer
                Snackbar(
                    snackbarData = data,
                    containerColor =
                        if (isDownloadComplete) statusColors.success else MaterialTheme.colorScheme.errorContainer,
                    contentColor = contentColor,
                    actionColor = contentColor,
                    dismissActionContentColor = contentColor,
                )
            }
        },
        actions = {
            VoiceConversationButton(
                active = voiceState.isActive,
                enabled = state.isConnected && state.isSessionReady && !timelineState.isHistorical,
                onStart = startVoiceConversation,
                onEnd = viewModel::stopVoiceConversation,
            )

            IconButton(onClick = { viewModel.createNewSession() }) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.content_desc_new_chat),
                )
            }

            // Session actions overflow menu (issue #1091)
            var showSessionMenu by remember { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = {
                        settingsViewModel.refreshKeepConnectedInBackground()
                        showSessionMenu = true
                    },
                    modifier = Modifier.testTag("chat_session_menu_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.session_integrations_menu_item),
                    )
                }
                DropdownMenu(
                    expanded = showSessionMenu,
                    onDismissRequest = { showSessionMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_action_timeline)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                            )
                        },
                        enabled = state.currentSessionId != null,
                        onClick = {
                            showSessionMenu = false
                            viewModel.openTimeline()
                        },
                        modifier = Modifier.testTag("chat_menu_timeline"),
                    )
                    CheckpointsMenuItem(
                        unsupported = checkpointsState.unsupported,
                        enabled = state.currentSessionId != null,
                        onClick = {
                            showSessionMenu = false
                            checkpointsViewModel.show()
                        },
                    )

                    // Chat search lives in this overflow menu (moved from the top bar)
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (searchState.isActive) {
                                        R.string.chat_action_close_search
                                    } else {
                                        R.string.chat_action_search
                                    },
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector =
                                    if (searchState.isActive) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            showSessionMenu = false
                            viewModel.toggleSearch()
                        },
                        enabled = !timelineState.isHistorical,
                        modifier = Modifier.testTag("chat_menu_search"),
                    )

                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.session_integrations_menu_item)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Extension,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            showSessionMenu = false
                            connectorsViewModel.show()
                        },
                        modifier = Modifier.testTag("chat_menu_session_integrations"),
                    )
                    io.wutz.apollo.ui.git.GitReviewMenuItem(
                        sessionId = state.currentSessionId,
                        onDismissMenu = { showSessionMenu = false },
                    )
                    ChatBackgroundConnectionMenuItem(
                        checked = settingsState.keepConnectedInBackground,
                        onToggle = settingsViewModel::onKeepConnectedInBackgroundChange,
                    )
                }
            }
        },
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .imePadding()
                    // Iris: keep a readable line length on tablets and unfolded foldables.
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .widthIn(max = CHAT_MAX_CONTENT_WIDTH),
        ) {
            ChatConnectionBanner(
                connectionStatus = state.connectionStatus,
                onReconnect = viewModel::reconnect,
                onReloginClick = { showReloginDialog = true },
            )

            // Issue #942: compact glanceable progress strip while work is active.
            // Bound to the same hydrated todos / subagentIndicators state.
            // Auto-hides when all todos complete/cancel and no subagent is running.
            val workActive = shouldShowProgressChip(state.todos, state.subagentIndicators, state.backgroundProcesses)
            TaskProgressChip(
                visible = workActive,
                todos = state.todos,
                indicators = state.subagentIndicators,
                processes = state.backgroundProcesses,
                onClick = {
                    showSubagentInspectionSheet = true
                    scrollController.resumeFollowing()
                },
            )

            GatewayNoticeLine(
                notice = gatewayNotice,
                onDismiss = viewModel::dismissGatewayNotice,
            )
            val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
            TurnCompletionAnnouncer(
                busy = state.isAgentTyping || isStreamingReply,
                tail = state.messages.lastOrNull(),
                replyFailed = state.replyFailure != null,
                enabled = lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && !timelineState.isHistorical,
                chatGeneration = state.chatGeneration,
            )

            credentialWarning?.let { warning ->
                CredentialWarningBanner(
                    warning = warning,
                    onFix = { NavigationController.navigateTo(io.wutz.apollo.ProvidersScreen) },
                    onDismiss = { HermesWsClient.clearCredentialWarning() },
                )
            }

            // Issue #890: launch update check — non-blocking banner when a
            // newer release exists. Tapping "Update" opens the in-place dialog.
            ChatAppUpdateSection()

            val drawer = LocalDrawerGestureController.current
            BackHandler(enabled = searchState.isActive && drawer?.isDrawerOpen != true) { viewModel.clearSearch() }
            AnimatedVisibility(
                visible = searchState.isActive,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 2.dp,
                    border =
                        BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
                        ),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        SearchBarRow(
                            searchQuery = searchState.query,
                            onQueryChange = { viewModel.setSearchQuery(it) },
                            searchMatchCount = searchState.matchTotal,
                            searchMatchCapped = searchState.matchCapped,
                            currentMatchIndex = searchState.currentIndex,
                            onNavigateUp = { viewModel.navigateSearchMatch(-1) },
                            onNavigateDown = { viewModel.navigateSearchMatch(1) },
                            onClose = { viewModel.clearSearch() },
                            hasOlderMessages = state.hasOlderMessages && !timelineState.isHistorical,
                            isSearchingOlder = searchState.isSearchingOlder,
                            onSearchOlder = viewModel::searchOlderMessages,
                        )
                    }
                }
            }

            if (timelineState.isHistorical) {
                ChatHistoryWindowBanner(
                    hasOlder = timelineState.historyHasOlder,
                    hasNewer = timelineState.historyHasNewer,
                    onReturnToLatest = {
                        viewModel.returnToLatestMessages()
                        scrollController.jumpToBottom()
                    },
                )
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                val onSaveAttachment: (io.wutz.apollo.data.model.Attachment) -> Unit = { attachment ->
                    if (canStartAttachmentSave(pendingSavePath, state.savingAttachmentPath)) {
                        pendingSavePath = viewModel.gatewayPathFor(attachment)
                        pendingSaveName = attachment.name
                        pendingSaveMimeType = attachment.mimeType
                        launchExternalActivity {
                            saveAttachmentLauncher.launch(
                                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type =
                                        attachment.mimeType
                                            .substringBefore(';')
                                            .trim()
                                            .takeIf { it.isNotBlank() } ?: "application/octet-stream"
                                    putExtra(
                                        Intent.EXTRA_TITLE,
                                        attachment.name
                                            .substringAfterLast('/')
                                            .substringAfterLast('\\')
                                            .ifBlank { "download" },
                                    )
                                },
                            )
                        }
                    }
                }

                // Full-bleed chat renderer (issue #866) — the single chat
                // surface since the bubble renderer was removed.
                ObservedTranscript(transcriptStateHolder) { transcriptState ->
                    FullBleedChatList(
                        transcript =
                            transcriptState.copy(
                                savingAttachmentPath = pendingSavePath ?: transcriptState.savingAttachmentPath,
                                speakingMessageId = speakingMessageId,
                            ),
                        actions =
                            TranscriptActions(
                                onLoadOlder = viewModel::loadOlderMessages,
                                onOpenAttachment = viewModel::openAttachment,
                                onSaveAttachment = onSaveAttachment,
                                onImageClick = { viewingImage = it },
                                onRespondApproval = {
                                    messageId,
                                    action,
                                    ->
                                    viewModel.respondToApproval(action, messageId)
                                },
                                onRespondClarify = viewModel::respondToClarify,
                                onRespondClarifyBatch = viewModel::respondToClarifyBatch,
                                onDismissClarify = viewModel::dismissClarify,
                                onRespondVaultUnlock = viewModel::respondToVaultUnlock,
                                onDismissVaultUnlock = viewModel::dismissVaultUnlock,
                                onRespondVaultSaveLogin = viewModel::respondToVaultSaveLogin,
                                onDismissVaultSaveLogin = viewModel::dismissVaultSaveLogin,
                                onRespondVaultCode = viewModel::respondToVaultCode,
                                onDismissVaultCode = viewModel::dismissVaultCode,
                                onReactToMessage = viewModel::reactToMessage,
                                onToggleSpeak = { message ->
                                    val scopeKey = "${dataScope?.inMemoryKey(localKey = activeSessionId ?: "none")}"
                                    speechController.toggle(
                                        SpeechRequest(
                                            scopeKey = scopeKey,
                                            messageId = message.id,
                                            text = SpeechText.stripMarkdownForSpeech(message.content),
                                        ),
                                    )
                                },
                            ),
                        searchState = searchState,
                        listState = listState,
                        scrollController = scrollController,
                        replyErrorContent =
                            state.replyFailure?.takeUnless { timelineState.isHistorical }?.let { failure ->
                                {
                                    val clipboard = LocalClipboard.current
                                    val copiedMessage = stringResource(R.string.chat_reply_failed_copied)
                                    val shareTitle = stringResource(R.string.chat_reply_failed_share)
                                    val shareUnavailable = stringResource(R.string.chat_reply_failed_share_unavailable)
                                    ReplyErrorCard(
                                        failure = failure,
                                        onDismiss = { viewModel.dismissReplyFailure(failure.id) },
                                        onOpenLogs = { NavigationController.navigateTo(LogsScreen) },
                                        onCopy = { details ->
                                            scrollScope.launch {
                                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, details)))
                                                snackbarHostState.showSnackbar(copiedMessage)
                                            }
                                        },
                                        onShare = { details ->
                                            val report = "Iris ${BuildConfig.VERSION_NAME}\n\n$details"
                                            val intent =
                                                Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_TEXT, report)
                                                }
                                            try {
                                                launchExternalActivity {
                                                    context.startActivity(Intent.createChooser(intent, shareTitle))
                                                }
                                            } catch (_: ActivityNotFoundException) {
                                                scrollScope.launch { snackbarHostState.showSnackbar(shareUnavailable) }
                                            }
                                        },
                                    )
                                }
                            },
                    )
                }

                // Loading overlay
                ChatLoadingOverlay(
                    isLoading = state.isLoading && state.resumeError == null && !timelineState.isHistorical,
                )

                // Resume-exhausted overlay — explicit error + Retry instead
                // of an infinite spinner (desktop parity).
                if (!timelineState.isHistorical) {
                    ChatResumeErrorOverlay(
                        errorMessage = state.resumeError?.asString(),
                        onRetry = viewModel::retryResumeSession,
                    )
                }

                // Scroll-to-bottom FAB (issue #682): shows while follow is
                // paused and renders the unseen-message badge.
                ChatScrollToBottomFab(
                    show = showScrollToBottom,
                    pendingCount = scrollController.pendingCount,
                    onScrollToBottom = scrollController::resumeFollowing,
                )

                // Reaction heartsanimation (purely cosmetic — fades out
                // automatically after the ViewModel clears the state)
                if (!timelineState.isHistorical) {
                    key(state.reactionTriggerId) {
                        ReactionHeartsOverlay(
                            reactionKind = state.reactionKind,
                        )
                    }
                }
            }

            // Workspace: pickable until the first message, then a read-only badge (#1527).
            LaunchedEffect(state.isConnected, state.hasConversation) {
                if (state.isConnected && !state.hasConversation) viewModel.loadStartableProjects()
            }
            if (!state.hasConversation && !timelineState.isHistorical) {
                ProjectPickerChip(
                    projects = state.startableProjects,
                    selected = state.stagedProject,
                    onSelect = viewModel::selectStagedProject,
                )
            } else {
                state.stagedProject?.let { ProjectBadge(it) }
            }

            // Context-window meter (used / full) — sits above the composer so it
            // stays visible while the session is active, grouped with the model
            // it belongs to without crowding the title or the control row.
            ContextUsageChip(
                usedTokens = state.usedContextTokens,
                fullTokens = state.fullContextTokens,
                compressionCount = state.compressionCount,
                onClick =
                    if (state.contextBreakdown != null) {
                        { showContextSheet = true }
                    } else {
                        null
                    },
            )

            if (!timelineState.isHistorical) {
                PendingSendRecovery(
                    sends = state.pendingSends,
                    canSend = state.isConnected && state.isSessionReady,
                    mainTurnBusy = state.isMainTurnBusy,
                    onSendAgain = viewModel::sendQueuedNow,
                    onDiscard = viewModel::discardPendingSend,
                    onAcknowledge = viewModel::acknowledgePendingSend,
                    onRemoveAcknowledged = viewModel::removeAcknowledgedPendingSend,
                    onOpenAttachment = viewModel::openAttachment,
                    onImageClick = { viewingImage = it },
                )
            }

            if (!state.isTranscribingVoiceNote && !voiceState.isActive) {
                KeptVoiceNotes(
                    count = state.keptVoiceNotes,
                    canRetry = state.isConnected,
                    onRetry = viewModel::retryVoiceNote,
                    onDiscard = viewModel::discardVoiceNotes,
                )
            }

            if (voiceState.isActive) {
                VoiceConversationPanel(
                    state = voiceState,
                    onTap = viewModel::voiceConversationAction,
                    onEnd = viewModel::stopVoiceConversation,
                )
            } else {
                ChatInputBar(
                    inputState = inputState,
                    receiveContentListener = imagePaste,
                    isReceivingContent = imagePaste.isReceiving,
                    onSend = {
                        if (!imagePaste.isReceiving && viewModel.sendMessage(inputState.text.toString())) {
                            inputState.clearText()
                            composerDrafts.onSendAccepted()
                            // Jump only after an accepted send. A readiness race keeps the draft intact.
                            scrollController.jumpToBottom(animated = true)
                        }
                    },
                    onMicTap = mediaLaunchers.onMicTap,
                    onMicHoldStart = mediaLaunchers.onMicHoldStart,
                    onMicHoldEnd = mediaLaunchers.onMicHoldEnd,
                    onMicHoldCancel = mediaLaunchers.onMicHoldCancel,
                    onMicLock = mediaLaunchers.onMicLock,
                    isListening = mediaLaunchers.isListening || state.isTranscribingVoiceNote,
                    isRecordingVoice = mediaLaunchers.isRecordingVoice,
                    isVoiceNoteLocked = mediaLaunchers.isVoiceNoteLocked,
                    amplitudeProvider = mediaLaunchers.amplitudeProvider,
                    onStopGeneration = { viewModel.interruptSession() },
                    isAgentTyping = state.isAgentTyping,
                    canInterrupt = state.canInterrupt,
                    isConnected = state.isConnected,
                    isSessionReady = state.isSessionReady && !timelineState.isHistorical,
                    sessionPreparationFailed = state.resumeError != null,
                    commandCatalog = state.commandCatalog,
                    slashUsageCounts = state.slashUsageCounts,
                    pendingAttachments = state.pendingAttachments,
                    onCameraTap = mediaLaunchers.onCameraTap,
                    onImageTap = mediaLaunchers.onImageTap,
                    onFileTap = mediaLaunchers.onFileTap,
                    onRemoveAttachment = viewModel::removeAttachment,
                    onSetAttachmentSendOriginal = viewModel::setAttachmentSendOriginal,
                    onPreviewAttachment = { attachment ->
                        if (attachment.isImage) {
                            viewingImage =
                                ImageViewerModel(
                                    model = attachment.uri,
                                    name = attachment.name,
                                    mimeType = attachment.mimeType,
                                )
                        }
                    },
                    // Composer toolbar wiring (PR 1)
                    currentSessionModel = state.currentSessionModel,
                    showModelProvider = state.showModelProvider,
                    reasoningLevel = state.reasoningLevel,
                    reasoningWireLevel = state.reasoningWireLevel,
                    pendingReasoningLevel = state.pendingReasoningLevel,
                    onModelTap = { viewModel.openModelPicker() },
                    onReasoningTap = { level -> viewModel.setReasoningLevel(level) },
                    canDisableReasoning = state.currentModelCapabilities?.can_disable_reasoning,
                    supportsReasoning = state.currentModelCapabilities?.reasoningSupport,
                    fastMode = state.fastMode,
                    fastSupported = state.currentModelCapabilities?.fast == true,
                    isFastModeChanging = state.isFastModeChanging,
                    onToggleFastMode = { viewModel.toggleFastMode() },
                    atSuggestions = atContext.items,
                    onAtWordChange = viewModel::onAtWordChanged,
                )
            }
        }

        if (!appLocked) {
            ChatTimelineSheet(
                state = timelineState,
                onDismiss = viewModel::closeTimeline,
                onJump = viewModel::jumpToTimelineEntry,
                onLoadMore = viewModel::loadMoreTimeline,
                onRetry = viewModel::retryTimeline,
            )

            if (showReloginDialog) {
                ReloginDialog(
                    onDismiss = { showReloginDialog = false },
                    onRelogin = { username, password, onResult ->
                        viewModel.relogin(username, password, onResult)
                    },
                )
            }

            // /update from chat (issue #862): confirm, then the shared progress
            // popup tracks the background update (live log tail + final state).
            if (state.updateConfirmOpen) {
                AlertDialog(
                    onDismissRequest = viewModel::closeUpdateConfirm,
                    title = { Text(stringResource(R.string.system_update_confirm_title)) },
                    text = { Text(stringResource(R.string.system_update_confirm_desc)) },
                    confirmButton = {
                        TextButton(onClick = {
                            viewModel.closeUpdateConfirm()
                            viewModel.applyUpdate()
                        }) {
                            Text(stringResource(R.string.system_confirm_update_now))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::closeUpdateConfirm) {
                            Text(stringResource(R.string.system_confirm_cancel))
                        }
                    },
                )
            }
            ActionProgressDialog(
                controller = viewModel.actionProgress,
                title = stringResource(R.string.system_update_progress_title),
            )

            // In-session model picker (issue #589) — opens on "/model".
            if (state.showModelPicker) {
                ModelPickerDialog(
                    providers = state.modelPickerProviders,
                    title = stringResource(R.string.chat_switch_model_title),
                    isLoading = state.modelPickerLoading && state.modelPickerProviders.isEmpty(),
                    pinnedModels = state.modelPickerPinned,
                    onPinToggle = { provider, model -> viewModel.togglePinModel(provider, model) },
                    onSelect = { provider, model ->
                        viewModel.sendSlashModel(provider, model)
                    },
                    onDismiss = { viewModel.closeModelPicker() },
                )
            }

            // Expensive / Data-policy model confirmation dialog (issue #589 follow-up)
            if (state.modelSwitchConfirmMessage != null) {
                AlertDialog(
                    onDismissRequest = { viewModel.dismissModelSwitchConfirm() },
                    title = { Text(stringResource(R.string.model_expensive_title)) },
                    text = { Text(state.modelSwitchConfirmMessage!!.asString()) },
                    confirmButton = {
                        Button(onClick = { viewModel.confirmModelSwitchExpensive() }) {
                            Text(stringResource(R.string.model_confirm_continue))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.dismissModelSwitchConfirm() }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    },
                )
            }

            if (showContextSheet && state.contextBreakdown != null) {
                ContextDetailSheet(
                    breakdown = state.contextBreakdown!!,
                    usedTokens = state.usedContextTokens,
                    fullTokens = state.fullContextTokens,
                    onDismiss = { showContextSheet = false },
                )
            }

            if (showSubagentInspectionSheet) {
                SubagentInspectionSheet(
                    indicators = state.subagentIndicators,
                    todos = state.todos,
                    processes = state.backgroundProcesses,
                    killingProcessId = state.killingProcessId,
                    onKillProcess = { id -> viewModel.killBackgroundProcess(id) },
                    inspectingSubagentId = state.inspectingSubagentId,
                    subagentTranscript = state.subagentTranscript,
                    onToggleTranscript = { subagentId -> viewModel.toggleSubagentTranscript(subagentId) },
                    onRetryTranscript = { viewModel.retrySubagentTranscript() },
                    onSteerSubagent = { indicator, msg -> viewModel.steerSubagent(indicator, msg) },
                    onStopSubagent = { indicator -> viewModel.stopSubagent(indicator) },
                    onDismiss = {
                        showSubagentInspectionSheet = false
                        viewModel.closeSubagentTranscript()
                    },
                )
            }

            state.btwState?.let { btw ->
                SideQuestionSheet(
                    state = btw,
                    onDismiss = { viewModel.dismissBtw() },
                )
            }

            viewingImage?.let { image ->
                MediaViewerDialog(
                    mediaUri = image.model,
                    onDismissRequest = { viewingImage = null },
                    title = image.name.ifBlank { null },
                    mimeType = image.mimeType,
                    allowLocalFiles = image.allowLocalFiles,
                    cacheScope = image.cacheScope,
                )
            }

            // A display card (Hermes v0.22.0) steps aside while Session Integrations is open, then returns for Continue.
            val connectionDisplayCovered =
                connectionOperationState.operation?.display != null && connectorsState.isVisible
            if (connectionOperationState.operation != null && !connectionDisplayCovered) {
                ConnectionSetupSheet(
                    state = connectionOperationState,
                    onRespond = viewModel::respondToConnection,
                    onContinue = viewModel::continueConnectionOperation,
                    onOpenBrowser = { operationId, url ->
                        if (ConnectorUrlValidator.isValidHttpsUrl(url)) {
                            try {
                                launchExternalActivity {
                                    viewModel.connectionBrowserLaunched(operationId)
                                    val intent =
                                        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    context.startActivity(intent)
                                }
                            } catch (_: Exception) {
                                viewModel.connectionBrowserLaunchFailed()
                                scrollScope.launch { snackbarHostState.showSnackbar(browserLaunchError) }
                            }
                        }
                    },
                    onDismiss = viewModel::continueConnectionOperation,
                    onOpenConnectors = connectorsViewModel::show,
                )
            }

            ChatCheckpointsSheet(
                state = checkpointsState,
                agentBusy = state.isAgentTyping || isStreamingReply,
                actions =
                    CheckpointSheetActions(
                        onDismiss = checkpointsViewModel::hide,
                        onRefresh = checkpointsViewModel::refresh,
                        onSelect = checkpointsViewModel::select,
                        onBack = checkpointsViewModel::back,
                        onRefreshDetail = checkpointsViewModel::refreshDetail,
                        onRestoreFile = { checkpointsViewModel.requestRestore(it) },
                        onRestoreAll = { checkpointsViewModel.requestRestore() },
                        onCancelRestore = checkpointsViewModel::cancelRestore,
                        onConfirmRestore = checkpointsViewModel::confirmRestore,
                        onDismissOutcome = checkpointsViewModel::dismissOutcome,
                    ),
            )

            SessionIntegrationsSheet(
                uiState = connectorsState,
                sessionId = connectorsState.sessionId,
                onDismiss = connectorsViewModel::hide,
                onRefresh = { connectorsViewModel.refresh(force = true) },
                onConnect = { slug, reconnect -> connectorsViewModel.connect(slug, reconnect) },
                onClearError = connectorsViewModel::clearError,
            )
        }
    }
}

@Composable
internal fun ChatBackgroundConnectionMenuItem(
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.settings_keep_connected_in_background_title)) },
        trailingIcon = {
            Checkbox(
                checked = checked,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("chat_menu_keep_connected_checkbox"),
            )
        },
        onClick = { onToggle(!checked) },
        modifier =
            Modifier.testTag("chat_menu_keep_connected").semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(checked)
            },
    )
}

/** Reads [transcript] in its own recompose scope, so streaming updates do not recompose the caller. */
@Composable
private fun ObservedTranscript(
    transcript: State<TranscriptUiState>,
    content: @Composable (TranscriptUiState) -> Unit,
) {
    content(transcript.value)
}

/**
 * Keeps the transcript following its tail (issue #682). Collects the streaming state itself so the
 * ~30 flushes per second restart only this effect, not the whole chat screen.
 */
@Composable
private fun TranscriptTailFollower(
    streamingStateFlow: StateFlow<StreamingState>,
    scrollController: ChatScrollController,
    isHistorical: Boolean,
    displayedMessages: List<ChatMessage>,
    subagentIndicators: List<SubagentIndicator>,
    todos: List<TodoItem>,
    clarifyRequest: ClarifyUi?,
    vaultPrompts: List<Any?>,
) {
    val streamingState by streamingStateFlow.collectAsStateWithLifecycle()
    LaunchedEffect(
        isHistorical,
        displayedMessages,
        streamingState.streamingMessage,
        streamingState.isThinking,
        subagentIndicators,
        todos,
        clarifyRequest,
        vaultPrompts,
    ) {
        if (isHistorical) {
            scrollController.pauseFollowing()
            return@LaunchedEffect
        }
        scrollController.onTailChanged(
            tailKey =
                tailContentKey(
                    messages = displayedMessages,
                    streamingMessage = streamingState.streamingMessage,
                    isThinking = streamingState.isThinking,
                    subagentIndicators = subagentIndicators,
                    clarifyRequest = clarifyRequest,
                    vaultPrompts = vaultPrompts,
                ),
            messageCount = displayedMessages.size,
        )
    }
}
