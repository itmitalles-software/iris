package io.wutz.apollo.ui.chat

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.HermesDatabase
import io.wutz.apollo.data.local.SlashUsageStore
import io.wutz.apollo.data.local.VoiceNoteStore
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.model.ModelCapabilities
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.PinnedModel
import io.wutz.apollo.data.model.ProcessInfo
import io.wutz.apollo.data.model.ProjectInfo
import io.wutz.apollo.data.model.SessionCompressResponse
import io.wutz.apollo.data.model.SessionTimelineEntry
import io.wutz.apollo.data.model.TodoItem
import io.wutz.apollo.data.model.UsageSnapshotResponse
import io.wutz.apollo.data.model.launchCwd
import io.wutz.apollo.data.model.parseContextBreakdown
import io.wutz.apollo.data.model.parseUsageSnapshot
import io.wutz.apollo.data.model.reasoningSupport
import io.wutz.apollo.data.model.startable
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.GatewayFileClient
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.safeApiCall
import io.wutz.apollo.data.repository.VoiceNoteRepository
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.data.ws.CommandBlocklist
import io.wutz.apollo.data.ws.CommandCatalog
import io.wutz.apollo.data.ws.ConnectionOperationParser
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.EventParser
import io.wutz.apollo.data.ws.HermesProjectsSource
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.JsonRpcError
import io.wutz.apollo.data.ws.ModelCatalogStore
import io.wutz.apollo.data.ws.ModelOptionsRepository
import io.wutz.apollo.data.ws.ProjectsSource
import io.wutz.apollo.data.ws.RPC_METHOD_NOT_FOUND
import io.wutz.apollo.data.ws.SessionMutations
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.data.ws.contract.CommandDispatchParams
import io.wutz.apollo.data.ws.contract.CommandsCatalogParams
import io.wutz.apollo.data.ws.contract.ConfigGetParams
import io.wutz.apollo.data.ws.contract.ConfigSetParams
import io.wutz.apollo.data.ws.contract.ConnectionRpcCaller
import io.wutz.apollo.data.ws.contract.ConnectionRpcSender
import io.wutz.apollo.data.ws.contract.DESKTOP_SESSION_SOURCE
import io.wutz.apollo.data.ws.contract.FileAttachParams
import io.wutz.apollo.data.ws.contract.ImageAttachBytesParams
import io.wutz.apollo.data.ws.contract.ProcessStopParams
import io.wutz.apollo.data.ws.contract.PromptBtwParams
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.SessionBranchParams
import io.wutz.apollo.data.ws.contract.SessionBranchWholeParams
import io.wutz.apollo.data.ws.contract.SessionCompressParams
import io.wutz.apollo.data.ws.contract.SessionCorrectionParams
import io.wutz.apollo.data.ws.contract.SessionCreateParams
import io.wutz.apollo.data.ws.contract.SessionIdParams
import io.wutz.apollo.data.ws.contract.SessionInterruptParams
import io.wutz.apollo.data.ws.contract.SessionListParams
import io.wutz.apollo.data.ws.contract.SessionResumeParams
import io.wutz.apollo.data.ws.contract.SlashExecParams
import io.wutz.apollo.data.ws.contract.SubagentSteerParams
import io.wutz.apollo.data.ws.contract.SubagentTailParams
import io.wutz.apollo.data.ws.contract.TimeoutHermesRpcCaller
import io.wutz.apollo.data.ws.contract.TypedRpcSender
import io.wutz.apollo.data.ws.toAny
import io.wutz.apollo.data.ws.toJsonElement
import io.wutz.apollo.notification.NotificationApprovalAnswers
import io.wutz.apollo.notification.ReplyNotificationTracker
import io.wutz.apollo.notification.captureTurnBoundary
import io.wutz.apollo.notification.correlationScopeId
import io.wutz.apollo.share.SharedContent
import io.wutz.apollo.ui.chat.ChatRequestTracker.PendingBranchRequest
import io.wutz.apollo.ui.chat.ChatRequestTracker.SessionRequest
import io.wutz.apollo.ui.chat.ChatSessionContext.SendOwner
import io.wutz.apollo.ui.chat.fullbleed.TranscriptUiState
import io.wutz.apollo.ui.chat.tool.ToolText
import io.wutz.apollo.ui.chat.tool.ToolViewCache
import io.wutz.apollo.ui.chat.voice.AndroidVoiceEngine
import io.wutz.apollo.ui.chat.voice.VoiceConversationController
import io.wutz.apollo.ui.chat.voice.VoiceConversationHost
import io.wutz.apollo.ui.chat.voice.VoiceConversationUiState
import io.wutz.apollo.ui.chat.voice.VoiceNotice
import io.wutz.apollo.ui.chat.voice.toUiText
import io.wutz.apollo.ui.common.ActionProgressController
import io.wutz.apollo.ui.common.toUiText
import io.wutz.apollo.util.UiText
import io.wutz.apollo.util.resolve
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ChatViewModel"

/** Title of a chat that has no session title (yet). */
internal const val DEFAULT_CHAT_TITLE = "Hermes"

internal fun rpcResultMap(result: Any?): Map<*, *>? =
    when (result) {
        is JsonElement -> result.toAny() as? Map<*, *>
        is Map<*, *> -> result
        else -> null
    }

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val currentSessionId: String? = null,
    /** Changes whenever the chat switches to another (or a new) conversation. */
    val chatGeneration: Long = 0L,
    /** The current [chatGeneration] was opened as a new chat, not as an existing conversation. */
    val startedAsNewChat: Boolean = true,
    val sessions: List<SessionUi> = emptyList(),
    val chatTitle: String = DEFAULT_CHAT_TITLE,
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val isAgentTyping: Boolean = false,
    val isMainTurnBusy: Boolean = false,
    val isSending: Boolean = false,
    val busySendMode: BusySendMode = BusySendMode.CORRECT,
    val pendingSends: List<PendingSend> = emptyList(),
    val isThinking: Boolean = false,
    val thinkingText: String = "",
    /** True while a recorded voice note uploads for server-side transcription. */
    val isTranscribingVoiceNote: Boolean = false,
    /** Voice notes of this server and profile that still have to be transcribed. */
    val keptVoiceNotes: Int = 0,
    val isLoading: Boolean = false,
    val isLoadingOlder: Boolean = false,
    val hasOlderMessages: Boolean = false,
    /**
     * Real per-turn tool-call budget (agent.max_turns) from GET /api/config.
     * Null when it could not be fetched — the tool-call dividers then degrade
     * to a bare count instead of a hardcoded default.
     */
    val maxToolCallsPerTurn: Int? = null,
    /** Standalone streaming message — rendered after the main list. */
    val streamingMessage: ChatMessage? = null,
    val errorMessage: UiText? = null,
    /** Persistent until dismissed/new turn; distinct from one-shot RPC/network snackbars. */
    val replyFailure: ReplyFailure? = null,
    /** Identity of the single non-durable failed assistant projection for this session lifecycle. */
    val replyFailureProjection: ReplyFailureProjection? = null,
    // Background job completion toast (issue #527) — non-blocking snackbar
    val backgroundCompleteMessage: UiText? = null,
    // Attachment feedback — surfaced as a non-blocking snackbar (issue #724)
    val openError: UiText? = null,
    val savingAttachmentPath: String? = null,
    // Gateway file currently being downloaded for open — drives the inline
    // loading indicator on the attachment card (issue #913 follow-up).
    val openingAttachmentPath: String? = null,
    val clarifyRequest: ClarifyUi? = null,
    // Sudo / secret prompts — surfaced as dialogs (issue #524)
    val sudoPrompt: SudoPromptUi? = null,
    val secretPrompt: SecretPromptUi? = null,
    // Credential vault prompts — interactive prompt cards (issue #1090)
    val vaultUnlockPrompt: VaultUnlockPromptUi? = null,
    val vaultSaveLoginPrompt: VaultSaveLoginPromptUi? = null,
    val vaultCodePrompt: VaultCodePromptUi? = null,
    val showSessionPicker: Boolean = false,
    // /update confirm dialog (issue #862) — the command is handled client-side
    val updateConfirmOpen: Boolean = false,
    // Search state lives in ChatSearchState (searchDelegate.searchState) — a
    // snapshot-backed holder, so search updates don't recompose the whole UI.
    // Cached settings
    val typingEffectEnabled: Boolean = true,
    val typingEffectDelayMs: Int = 30,
    val messageStatsEnabled: Boolean = false,
    val showUserMessageTokens: Boolean = true,
    val showAssistantMessageTokens: Boolean = true,
    val showTokensPerSecond: Boolean = true,
    val showModelProvider: Boolean = false,
    // Commands catalog
    val commandCatalog: CommandCatalog = CommandCatalog(),
    // Per-command usage counts for the slash-autocomplete ranking (issue
    // #865). Empty until the local store loads; commands without recorded
    // usage keep their catalog order.
    val slashUsageCounts: Map<String, Int> = emptyMap(),
    // Transient nav request from /resume and /history (issue #864): the
    // screen consumes it by navigating to the history tab, then clears it.
    val openHistoryRequested: Boolean = false,
    // In-session model picker (issue #589) — surfaced when the user types /model
    // (or taps the top-bar model chip). Mirror of the global model screen's
    // picker, but the selection hot-swaps the CURRENT session via the slash path.
    val showModelPicker: Boolean = false,
    val modelPickerProviders: List<ModelProvider> = emptyList(),
    val modelPickerPinned: List<PinnedModel> = emptyList(),
    val modelPickerLoading: Boolean = false,
    val modelSwitchConfirmMessage: UiText? = null,
    // Current session's active model label (provider/model), shown in the chip
    val currentSessionModel: String? = null,
    // Per-model reasoning capabilities for the current session's model
    // (issue #946). Null when unknown — UI offers full scale.
    val currentModelCapabilities: ModelCapabilities? = null,
    // Reasoning effort level for the current session
    val reasoningLevel: String? = null,
    // Gateway-reported effective effort on the active route (clamped level, e.g. "max" when requested was "ultra")
    val reasoningWireLevel: String? = null,
    // In-flight reasoning effort currently applying via config.set
    val pendingReasoningLevel: String? = null,
    // Fast mode / Priority processing state for the current session
    val fastMode: Boolean = false,
    val isFastModeChanging: Boolean = false,
    val terminalBackend: String? = null,
    // Context-window meter (issue #756): tokens currently used by the session
    // prompt (numerator) and the active model's full context window (denominator).
    // Both null until the first successful fetch.
    val usedContextTokens: Long? = null,
    val fullContextTokens: Long? = null,
    // Detailed token breakdown for the context meter's detail sheet (null until
    // the first successful session-detail fetch).
    val contextBreakdown: ContextBreakdown? = null,
    // How many times the current session has been context-compressed (null
    // until the first successful session.usage fetch) — drives the
    // "compressed ×N" badge on the context chip.
    val compressionCount: Int? = null,
    val isCompressing: Boolean = false,
    val compressionStatus: String? = null,
    /** Rolling output tokens/sec over the last ~10 calls. */
    val latestTps: Double? = null,
    /** Latest cumulative backend usage snapshot for the current session. */
    val sessionUsage: UsageSnapshotResponse? = null,
    // Attachment state
    val pendingAttachments: List<Attachment> = emptyList(),
    /** One-shot composer recovery after an attachment is rejected before send. */
    val composerTextToRestore: String? = null,
    // Reaction animation — set when a reaction WS event arrives, auto-clears
    val reactionKind: String? = null,
    /** Monotonic trigger ID so consecutive same-kind reactions re-animate. */
    val reactionTriggerId: Long = 0L,
    /** Side-question state for /btw (issue #1015). */
    val btwState: BtwUiState? = null,
    /** Subagent delegation indicators (issue #538) — transient UI state. */
    val subagentIndicators: List<SubagentIndicator> = emptyList(),
    /** Currently inspected subagent ID for live transcript tail (issue #1089). */
    val inspectingSubagentId: String? = null,
    /** Transient live transcript tail state for the inspected subagent (issue #1089). */
    val subagentTranscript: SubagentTranscriptUiState? = null,
    /** Agent todo / plan items (issue #736). */
    val todos: List<TodoItem> = emptyList(),
    /**
     * True once [todos] reflect this session: hydrated from the loaded transcript or set by a
     * live todo event. The reducer then stops re-scanning the transcript on every event, and an
     * explicit clear is not undone by re-hydrating an older todo list.
     */
    val todosHydrated: Boolean = false,
    /** Running background processes of the active session, from `process.list` (issue #1503). */
    val backgroundProcesses: List<ProcessInfo> = emptyList(),
    /** Process id currently being killed (drives the in-row spinner). */
    val killingProcessId: String? = null,
    // Session resume recovery (desktop parity: bounded auto-retry + error UI)
    val isSessionReady: Boolean = false,
    /** Project the not-yet-prompted chat will run in (#1527); null = default workspace. */
    val stagedProject: ProjectInfo? = null,
    /** Projects a new chat can start in, from `projects.list`; empty hides the picker. */
    val startableProjects: List<ProjectInfo> = emptyList(),
    val resumeError: UiText? = null,
    val isResumeRetrying: Boolean = false,
    /** Text staged to prefill the composer (e.g. from /undo). */
    val pendingPrefillText: String? = null,
    /** True when [pendingPrefillText] is shared content that goes after text already in the composer. */
    val pendingPrefillAppends: Boolean = false,
) {
    /** Convenience — derived from [connectionStatus]. */
    val isConnected: Boolean get() = connectionStatus == ConnectionStatus.CONNECTED

    /** False until the user (or agent) says something; the "Session created" marker does not count (#1527). */
    val hasConversation: Boolean get() = messages.any { !it.isSessionStartMarker() }

    /**
     * A new chat the user has not written in yet. It may already have a session id: the app creates
     * the session by itself. Local notices do not count as writing.
     */
    val isUnsentNewChat: Boolean get() = startedAsNewChat && messages.all { it.role == MessageRole.SYSTEM }

    /**
     * True only while a generation can actually be interrupted: typing can
     * start during session preparation, before any runtime session exists,
     * and `session.interrupt` has nothing to stop then. The composer derives
     * its Stop affordance from this instead of [isAgentTyping] alone
     * (review, PR #1250).
     */
    val canInterrupt: Boolean get() = isAgentTyping && isSessionReady
}

data class ChatTimelineState(
    val isOpen: Boolean = false,
    val entries: List<SessionTimelineEntry> = emptyList(),
    val isLoading: Boolean = false,
    val hasMore: Boolean = false,
    val nextCursor: Int? = null,
    val errorMessage: UiText? = null,
    val jumpingRowId: Int? = null,
    val windowErrorMessage: UiText? = null,
    val historyMessages: List<ChatMessage>? = null,
    val historyAnchorRowId: Int? = null,
    val historyHasOlder: Boolean = false,
    val historyHasNewer: Boolean = false,
) {
    val isHistorical: Boolean get() = historyMessages != null
}

data class SessionUi(
    val id: String,
    val title: String,
    /** Null when the server did not report a count. */
    val messageCount: Int? = null,
    val depth: Int = 0,
)

data class ClarifyQuestionUi(
    val qid: String = "q0",
    val question: String = "",
    val choices: List<String> = emptyList(),
    val multiSelect: Boolean = false,
)

data class ClarifyUi(
    val text: String,
    val options: List<String> = emptyList(),
    val clarifyId: String? = null,
    val questionId: String? = null,
    val multiSelect: Boolean = false,
    val questions: List<ClarifyQuestionUi> = emptyList(),
    val serverRequestId: String? = null,
    val lockedAnswers: Map<String, String> = emptyMap(),
) {
    /**
     * Normalized list of questions to display. Guarantees at least one question
     * entry even for legacy single-question clarify events.
     */
    val resolvedQuestions: List<ClarifyQuestionUi>
        get() =
            if (questions.isNotEmpty()) {
                questions
            } else {
                listOf(
                    ClarifyQuestionUi(
                        qid = questionId ?: "q0",
                        question = text,
                        choices = options,
                        multiSelect = multiSelect,
                    ),
                )
            }
}

/**
 * State for the context-aware side-question bottom sheet (issue #1015, `/btw`).
 */
data class BtwUiState(
    val taskId: String? = null,
    val question: String = "",
    val answer: String? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
)

/**
 * String sent to the agent when a clarify prompt is dismissed (the Dismiss
 * button). This is a *reject* — "I'm not answering this question" — NOT an
 * instruction to proceed. Deliberately NOT the CLI's interrupt sentinel
 * ("...Use your best judgement to proceed."): a mobile Dismiss is a
 * skip-the-question gesture, not an interrupt of the whole turn. The agent is
 * unblocked but told no answer was given, so it re-asks or backs off rather
 * than charging ahead.
 */
private const val CLARIFY_DISMISS_RESPONSE = "The user cancelled — no answer provided."

/** Transient — not persisted. Holds a pending sudo.password request. */
data class SudoPromptUi(
    val requestId: String?,
    val sessionId: String?,
    val serverRequestId: String? = null,
)

/** Transient — not persisted. Holds a pending secret (token/password) request. */
data class SecretPromptUi(
    val requestId: String?,
    val sessionId: String?,
    val envVar: String? = null,
    val prompt: String? = null,
    val serverRequestId: String? = null,
)

/** Transient — not persisted. Holds a pending vault unlock request (issue #1090). */
data class VaultUnlockPromptUi(
    val requestId: String?,
    val sessionId: String?,
    val backend: String? = null,
    val displayName: String? = null,
    val serverRequestId: String? = null,
)

/** Transient — not persisted. Holds a pending vault save login request (issue #1090). */
data class VaultSaveLoginPromptUi(
    val requestId: String?,
    val sessionId: String?,
    val origin: String? = null,
    val site: String? = null,
    val serverRequestId: String? = null,
)

/** Transient — not persisted. Holds a pending vault 2FA/MFA code request (issue #1090). */
data class VaultCodePromptUi(
    val requestId: String?,
    val sessionId: String?,
    val site: String? = null,
    val hint: String? = null,
    val serverRequestId: String? = null,
)

/**
 * Token breakdown backing the context meter's detail sheet. All values are
 * cumulative lifetime token counts sourced from `GET /api/sessions/{id}`
 * (`input_tokens`, `output_tokens`, `cache_read_tokens`, `cache_write_tokens`,
 * `reasoning_tokens`, `message_count`) — verified present on the live
 * gateway's `sessions` table. Informational accounting only; the meter's
 * live used/full values come from the `session.context_breakdown` RPC
 * (issue #756).
 */
data class ContextBreakdown(
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val reasoningTokens: Long,
    val messageCount: Int,
)

class ChatViewModel(
    application: Application,
    private val startCleanup: Boolean,
    repo: ChatPersistenceRepository =
        ChatPersistenceRepository {
            HermesDatabase.get(application).chatMessageDao()
        },
    slashUsageStore: SlashUsageStore = SlashUsageStore(application.applicationContext),
    searchDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    private val historyDispatcher: kotlinx.coroutines.CoroutineDispatcher = searchDispatcher,
    private val sendStore: ChatSendStore = ChatSendStore(application),
    private val voiceNoteRepository: VoiceNoteRepository = VoiceNoteRepository(),
    internal val onCompressionHistoryReplacedForTest: (() -> Unit)? = null,
    private val timing: ChatTimingConfig = ChatTimingConfig.DEFAULT,
    private val wsClient: HermesWsConnection = HermesWsClient,
    private val projectsSource: ProjectsSource =
        HermesProjectsSource(
            isConnected = { wsClient.connectionStatus.value == ConnectionStatus.CONNECTED },
            caller = ConnectionRpcCaller(wsClient),
        ),
    private val isAppInForeground: () -> Boolean = { wsClient.isAppInForeground },
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, startCleanup = true)

    private val connectionOperationDelegate =
        ChatConnectionOperationDelegate { action ->
            when (action) {
                is ConnectionOperationRequest.Respond -> {
                    wsClient.call(RpcMethods.CONNECTION_RESPOND, action.params)
                }

                is ConnectionOperationRequest.Wake -> {
                    wsClient.call(RpcMethods.CONNECTORS_OPERATION_WAKE, action.params)
                }
            }
        }

    // ── Hands-free voice conversation (issue #9) ─────────────────────────
    private val voiceConversation =
        VoiceConversationController(
            scope = viewModelScope,
            engineFactory = { listener -> AndroidVoiceEngine(getApplication(), listener, voiceNoteRepository) },
            host =
                object : VoiceConversationHost {
                    override fun isTurnRunning(): Boolean = mainTurnBusy

                    // A spoken transcript is plain text: no staged attachments, no slash commands, and
                    // never steered or redirected into a running turn, so its reply starts a turn of
                    // its own (the conversation waits for that turn's message.start).
                    override fun submitTranscript(
                        text: String,
                        interruptRunningTurn: Boolean,
                    ): Boolean =
                        sendMessage(
                            text,
                            if (interruptRunningTurn) BusySendMode.INTERRUPT else BusySendMode.QUEUE,
                            plainText = true,
                        )

                    override fun restoreTranscript(text: String) {
                        _uiState.update { it.copy(composerTextToRestore = text) }
                    }

                    override fun showNotice(notice: VoiceNotice) {
                        _uiState.update { it.copy(errorMessage = notice.toUiText()) }
                    }
                },
        )

    /** Phase, mic level and live transcript of the voice conversation. */
    val voiceConversationState: StateFlow<VoiceConversationUiState> = voiceConversation.state

    // ── Internal state ───────────────────────────────────────────────────
    private val _uiState = MutableStateFlow(ChatUiState())
    private val sessionContext = ChatSessionContext({ _uiState.value.currentSessionId }, ::sendScope)
    private val transcriptWriter: ChatLocalTranscriptWriter =
        ChatLocalTranscriptWriter(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            repo = repo,
            isCurrent = { sessionId, generation -> isCurrentSessionRequest(sessionId, generation) },
            onHistoryReplacedForTest = onCompressionHistoryReplacedForTest,
        )
    val connectionOperationState: StateFlow<ConnectionOperationUiState> = connectionOperationDelegate.state
    private val connectionBrowserReturnTracker = BrowserReturnTracker()

    fun connectionBrowserLaunched(operationId: String) = connectionBrowserReturnTracker.start(operationId)

    fun connectionBrowserLaunchFailed() = connectionBrowserReturnTracker.cancel()

    fun connectionBrowserPaused() = connectionBrowserReturnTracker.onPause()

    fun connectionBrowserReturned(): String? = connectionBrowserReturnTracker.onResume()?.operationId

    fun abandonConnectionBrowser(): Boolean = connectionBrowserReturnTracker.abandon()

    private val _streamingState = MutableStateFlow(StreamingState())

    /** Maps an in-flight RPC id to its method for UI error labeling. */
    private val requestTracker =
        ChatRequestTracker(
            sessionContext = sessionContext,
            activeResumeSequence = { activeResumeRequestSequence },
        )

    private var mainTurnBusy = false
        set(busy) {
            field = busy
            _uiState.update { state ->
                if (state.isMainTurnBusy == busy) state else state.copy(isMainTurnBusy = busy)
            }
        }

    private var lastMainCompletionAt = 0L
    private val sessionGeneration: Long
        get() = sessionContext.generation
    private var mainTurnEpoch = 0L

    private var resumeRequestSequence = 0L
    private var activeResumeRequestSequence = 0L
    private var resumedGeneration = -1L
    private var hydratedGeneration: Long
        get() = historyCoordinator.hydratedGeneration
        set(value) {
            historyCoordinator.hydratedGeneration = value
        }

    private var runtimeSessionId: String?
        get() = sessionContext.runtimeSessionId
        set(value) {
            sessionContext.runtimeSessionId = value
        }

    private var searchOlderJob: Job? = null

    /** Distinguishes scroll positions saved with this transcript from those of an earlier process. */
    val instanceId: String = UUID.randomUUID().toString()

    /**
     * Whether the gateway has confirmed a persisted DB row for the current
     * session. `session.create` does NOT persist a row until the first prompt
     * (the gateway creates it lazily), so a freshly created session that has
     * never been prompted CANNOT be resumed — `session.resume` on its storage
     * key returns 4007 "session not found" and the REST transcript 404s.
     * The flag is cleared on create/switch and set once the row is confirmed
     * (REST 200, resume success, or a MessageStart = the server accepted a
     * prompt). Reconnects skip the doomed resume while it is false (issue:
     * 4007 "failed to load session" popup after tab switches).
     */
    private var sessionHasServerPresence = false

    /** Chats left before the gateway stored them: nothing can be opened or resumed under these ids. */
    private val unstoredSessionIds = mutableSetOf<String>()

    /** Dedupe guard for [recoverGoneSession] (WS reject + REST 404 land together). */
    private var sessionGoneRecoveryInFlight = false

    /** Show the "session gone" notice once the recovery create lands (create wipes messages). */
    private var pendingGoneSessionNotice = false
    private val historyCoordinator: ChatHistoryCoordinator =
        ChatHistoryCoordinator(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            historyDispatcher = historyDispatcher,
            uiState = _uiState,
            streamingState = _streamingState,
            repo = repo,
            sendStore = sendStore,
            sessionContext = sessionContext,
            sendScope = ::sendScope,
            activeProfile = { AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID },
            api = { ApiClient.hermesApi },
            activeReplyTarget = { ReplyNotificationTracker.getActiveTarget(getApplication()) },
            gatewayMediaUrl = ::gatewayMediaUrl,
            isCurrentSessionRequest = { sid, gen -> sid != null && isCurrentSessionRequest(sid, gen) },
            sessionHasServerPresence = { sessionHasServerPresence },
            onServerPresenceConfirmed = { sessionHasServerPresence = true },
            mainTurnBusy = { mainTurnBusy },
            mainTurnEpoch = { mainTurnEpoch },
            lastMainCompletionAt = { lastMainCompletionAt },
            hasAcceptedTurnAtOrBefore = { id, epoch -> sendPipeline.hasAcceptedTurnAtOrBefore(id, epoch) },
            removePendingSend = ::removePendingSend,
            markPendingSend = ::markPendingSend,
            publishPendingSends = ::publishPendingSends,
            drainPendingQueue = ::drainPendingQueue,
            releaseUnreferencedSnapshots = ::releaseUnreferencedSnapshots,
            finishResumeWhenHydrated = ::finishResumeWhenHydrated,
            handleResumeFailure = ::handleResumeFailure,
        )

    // ── Session resume recovery (desktop parity) ────────────────────────
    // Bounded auto-retry with exponential backoff, mirroring the desktop's
    // use-route-resume: a failed session.resume retries 1s→2s→4s→8s up to
    // MAX_RESUME_RETRIES, then surfaces an explicit error + manual Retry
    // instead of latching the spinner forever.
    private var resumeRetrySessionId: String? = null
    private var resumeRetryAttempt = 0
    private var resumeRetryJob: Job? = null
    val streamingState: StateFlow<StreamingState> = _streamingState.asStateFlow()
    private val timelineDelegate: ChatTimelineDelegate =
        ChatTimelineDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            historyDispatcher = historyDispatcher,
            currentSessionId = { _uiState.value.currentSessionId },
            sessionGeneration = { sessionGeneration },
            liveMessages = { _uiState.value.messages },
            activeReplyTarget = { ReplyNotificationTracker.getActiveTarget(getApplication()) },
            mediaUrl = ::gatewayMediaUrl,
            onOpen = { searchDelegate.clearSearch() },
        )
    val timelineState: StateFlow<ChatTimelineState> = timelineDelegate.state

    /** Tracks the auto-clear coroutine for reaction animations. */
    private var reactionClearJob: Job? = null

    private val compressionDelegate: ChatCompressionDelegate =
        ChatCompressionDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            historyDispatcher = historyDispatcher,
            uiState = _uiState,
            transcriptWriter = transcriptWriter,
            runtimeSessionId = { runtimeSessionId },
            sessionGeneration = { sessionGeneration },
            latestPaging = { historyCoordinator.latestPaging },
            isCurrent = { sessionId, generation -> isCurrentSessionRequest(sessionId, generation) },
            activeReplyTarget = { ReplyNotificationTracker.getActiveTarget(getApplication()) },
            mediaUrl = ::gatewayMediaUrl,
            localized = ::localized,
            addAssistantMessage = ::addAssistantMessage,
            reloadHistory = { sessionId, generation ->
                hydratedGeneration = -1L
                loadSessionMessages(sessionId, generation).join()
                hydratedGeneration == generation
            },
            fetchContextUsage = { fetchContextUsage() },
            loadSessions = ::loadSessions,
            handleSessionInfo = ::handleSessionInfo,
            onServerPresenceConfirmed = { sessionHasServerPresence = true },
            rpc = TimeoutHermesRpcCaller(COMPRESS_TIMEOUT_MS, quiet = true, wsClient = wsClient),
        )

    private val contextUsageDelegate: ChatContextUsageDelegate =
        ChatContextUsageDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            sessionGeneration = { sessionGeneration },
            runtimeSessionId = { runtimeSessionId },
            isModelSwitchPending = { modelSwitchDelegate.isSwitchPending() },
            applyModelInfo = { info -> modelSwitchDelegate.applyModelInfo(info, AuthManager.currentDataScope()) },
            rpc = ConnectionRpcCaller(wsClient, suppressErrorEvent = true),
        )

    /** `@` context completion for the composer (`complete.path`), see [ChatAtContextDelegate]. */
    private val atContextDelegate: ChatAtContextDelegate =
        ChatAtContextDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            sessionGeneration = { sessionGeneration },
            runtimeSessionId = { runtimeSessionId },
            rpc = ConnectionRpcCaller(wsClient, suppressErrorEvent = true),
        )
    internal val atContextState: StateFlow<AtContextState> = atContextDelegate.state

    /** The composer's cursor entered, left or moved inside an `@` token ([word] is the whole token). */
    fun onAtWordChanged(word: String?) = atContextDelegate.onWordChanged(word)

    /** True when UI-only refreshes arrived while the app was backgrounded and should run on resume. */
    private var deferredForegroundRefresh: Boolean = false

    // ── Session persistence ──────────────────────────────────────────────
    private val repo: ChatPersistenceRepository = repo
    private val slashUsageStore: SlashUsageStore = slashUsageStore

    /**
     * Reducer persistence runs strictly in event order: the same row is upserted repeatedly
     * (tool RUNNING then COMPLETED), so one coroutine per effect on the IO pool could let a
     * stale version land last in the cache.
     */
    private val reducerPersistQueue =
        Channel<ReducerEffect.PersistMessage>(Channel.UNLIMITED).also { queue ->
            viewModelScope.launch(ioDispatcher) {
                for (effect in queue) {
                    try {
                        repo.persistMessage(effect.message, effect.sessionId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w(TAG, "Persisting message ${effect.message.id} failed", e)
                    }
                }
            }
        }

    /**
     * Progress popup for `/update` from chat (issue #862). The backend `/update`
     * handler is interactive + session-exiting and can never answer the slash
     * worker (45s timeout), so the command is intercepted client-side and
     * routed through the same REST action + shared popup as the System screen.
     */
    val actionProgress = ActionProgressController(scope = viewModelScope)
    private val slashCommandsDelegate: ChatSlashCommandsDelegate =
        ChatSlashCommandsDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            slashUsageStore = slashUsageStore,
            actionProgress = actionProgress,
            runtimeSessionId = { runtimeSessionId },
            sessionGeneration = { sessionGeneration },
            appendLocalTranscriptEvent = { message, persist -> appendLocalTranscriptEvent(message, persist) },
            addAssistantMessage = { text -> addAssistantMessage(text) },
            localized = ::localized,
            interruptSession = ::interruptSession,
            stopSessionAndProcesses = ::stopSessionAndProcesses,
            createNewSession = { createNewSession() },
            handleModelSwitch = { command -> modelSwitchDelegate.handleModelSwitch(command) },
            setReasoningLevel = { level, scopeName, enforceCapabilities ->
                modelSwitchDelegate.setReasoningLevel(level, scopeName, enforceCapabilities)
            },
            compressSession = { focusTopic -> compressionDelegate.compressSession(focusTopic) },
            handleQueueCommand = ::handleQueueCommand,
            handleDispatchResult = ::handleDispatchResult,
            trackBranchWhole = { id, generation, params ->
                requestTracker.trackBranchWhole(id, PendingBranchRequest(generation, params))
                trackSessionRequest(id, WsMethods.SESSION_BRANCH_WHOLE, generation)
            },
            rpc = ConnectionRpcCaller(wsClient),
            quietRpc = ConnectionRpcCaller(wsClient, suppressErrorEvent = true),
            rpcSender = ConnectionRpcSender(wsClient),
        )
    private val searchDelegate =
        ChatSearchDelegate(
            scope = viewModelScope,
            uiState = _uiState,
            toolText = ::toolText,
            dispatcher = searchDispatcher,
        )

    /** Snapshot-backed in-chat search state (see [ChatSearchDelegate]). */
    val searchState: ChatSearchState
        get() = searchDelegate.searchState
    private val attachmentsDelegate = ChatAttachmentsDelegate(uiState = _uiState)

    private val sendPipeline: ChatSendPipeline =
        ChatSendPipeline(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            streamingState = _streamingState,
            repo = repo,
            sendStore = sendStore,
            wsClient = wsClient,
            sessionContext = sessionContext,
            requestTracker = requestTracker,
            timing = timing,
            filesDir = { getApplication<Application>().filesDir },
            cacheDir = { getApplication<Application>().cacheDir },
            openInputStream = { uri -> getApplication<Application>().contentResolver.openInputStream(uri) },
            prepareImage = { attachment -> ImageUploadPreparer.prepare(getApplication(), attachment) },
            sendScope = ::sendScope,
            correlationScopeId = ::correlationScopeId,
            mainTurnBusy = { mainTurnBusy },
            mainTurnEpoch = { mainTurnEpoch },
            lastMainCompletionAt = { lastMainCompletionAt },
            sessionHasServerPresence = { sessionHasServerPresence },
            unstoredSessionIds = unstoredSessionIds,
            isCurrentSessionRequest = { sid, gen -> sid != null && isCurrentSessionRequest(sid, gen) },
            isStaleSessionRequest = ::isStaleSessionRequest,
            trackSessionRequest = { id, method, generation, sessionId, receiptScope, receiptAttempt ->
                trackSessionRequest(
                    id = id,
                    method = method,
                    generation = generation,
                    sessionId = sessionId,
                    receiptScope = receiptScope,
                    receiptAttempt = receiptAttempt,
                )
            },
            onLastOpenedSessionId = { sessionId -> AuthManager.setLastOpenedSessionId(sessionId) },
            syncCurrentSession = ::syncCurrentSession,
            loadSessionMessages = { sessionId, generation -> loadSessionMessages(sessionId, generation) },
            isModelPickerCommand = { trimmed -> modelSwitchDelegate.isModelPickerCommand(trimmed) },
            openModelPicker = ::openModelPicker,
            handleSlashCommand = { trimmed -> slashCommandsDelegate.handleSlashCommand(trimmed) },
            clearAttachments = ::clearAttachments,
            addAssistantMessage = ::addAssistantMessage,
        )

    private val mediaDelegate =
        ChatMediaDelegate(
            uiState = _uiState,
            getApplication = { getApplication() },
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
        )

    private val reloginAuthenticator = ChatReloginAuthenticator(ioDispatcher = ioDispatcher)

    private val modelCatalogStore: ModelCatalogStore =
        if (wsClient === HermesWsClient) {
            ModelCatalogStore.shared
        } else {
            ModelCatalogStore(
                repository = ModelOptionsRepository(wsClient = wsClient),
                scope = viewModelScope,
            )
        }

    private val modelSwitchDelegate =
        ChatModelSwitchDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            runtimeSessionId = { runtimeSessionId },
            wsSend = { params, onSent -> wsClient.send(RpcMethods.CONFIG_SET, params, onSent) },
            trackRequest = { id, method -> trackRequest(id, method) },
            addAssistantMessage = { text -> addAssistantMessage(text) },
            handleSlashCommand = { cmd -> slashCommandsDelegate.handleSlashCommand(cmd) },
            fetchContextUsage = { fetchContextUsage() },
            onModelSwitchInitiated = { onModelSwitchInitiated() },
            getModelOptionsCall = { refresh -> modelCatalogStore.ensureLoaded(forceRefresh = refresh) },
            wsRequest = { params -> wsClient.call(RpcMethods.CONFIG_SET, params) },
        ).apply {
            attachScopeObserver(viewModelScope)
        }

    private val credentialPromptsDelegate =
        ChatCredentialPromptsDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            wsSend = { method, params, onSent -> wsClient.send(method, params, onSent) },
            trackRequest = { id, method -> trackRequest(id, method) },
            respondToServerRequest = { id, result -> wsClient.respondToServerRequest(id, result) },
        )

    private val approvalsDelegate =
        ChatApprovalsDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            runtimeSessionId = { runtimeSessionId },
            rpc = ConnectionRpcSender(wsClient),
            trackRequest = { id, method -> trackRequest(id, method) },
            addSystemMessage = { text -> addSystemMessage(text) },
            respondToServerRequest = { id, result -> wsClient.respondToServerRequest(id, result) },
            answeredElsewhere = NotificationApprovalAnswers.answered,
        )

    private val reactionsDelegate =
        ChatReactionsDelegate(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            runtimeSessionId = { runtimeSessionId },
            rpc = ConnectionRpcCaller(wsClient),
        )

    private val noticesDelegate = ChatGatewayNoticesDelegate(viewModelScope, { isCurrentSession(it) })

    /** The gateway's newest out-of-band notice for this chat, or null. */
    val gatewayNotice: StateFlow<GatewayNoticeUi?> get() = noticesDelegate.notice

    private val clarifyDelegate =
        ChatClarifyDelegate(
            uiState = _uiState,
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            persistMessage = { msg, sid -> repo.persistMessage(msg, sid) },
            wsClient = wsClient,
            trackRequest = { id, method -> trackRequest(id, method) },
            respondToServerRequest = { id, result -> wsClient.respondToServerRequest(id, result) },
            runtimeSessionId = { runtimeSessionId },
        )

    private val subagentsDelegate =
        ChatSubagentsDelegate(
            uiState = _uiState,
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            runtimeSessionId = { sessionContext.effectiveSessionId },
            wsClient = wsClient,
        )

    private val processesDelegate =
        ChatProcessesDelegate(
            uiState = _uiState,
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            runtimeSessionId = { sessionContext.effectiveSessionId },
            rpc = ConnectionRpcCaller(wsClient, suppressErrorEvent = true),
        )

    private val streamingController =
        ChatStreamingController(
            scope = viewModelScope,
            uiState = _uiState,
            streamingState = _streamingState,
            isCurrentSession = { sessionId -> isCurrentSession(sessionId) },
            throttle = timing.throttleStreaming,
        )

    // ── Public state ─────────────────────────────────────────────────────

    /**
     * Combined UI state: merges internal state with the WS connection status
     * flow so there is a single source of truth for connection state.
     */
    val uiState: StateFlow<ChatUiState> =
        combine(
            _uiState,
            wsClient.connectionStatus,
        ) { state, connStatus ->
            state.copy(connectionStatus = connStatus)
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            _uiState.value,
        )

    val transcriptState: StateFlow<TranscriptUiState> =
        combine(uiState, timelineState, streamingState) { chat, timeline, streaming ->
            TranscriptUiState.resolve(chat, timeline, streaming, savingAttachmentPath = null, speakingMessageId = null)
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            TranscriptUiState.resolve(_uiState.value, timelineDelegate.state.value, _streamingState.value, null, null),
        )

    // Declared before the init blocks: one of them reads the kept clips on another thread.
    @Volatile
    private var voiceNoteInFlight: File? = null

    private val voiceNoteStore by lazy { VoiceNoteStore(getApplication<Application>().filesDir) }

    init {
        // Parse tool payloads off the main thread before the transcript
        // composes them (issue #1327); ToolBubble then reads a cache hit.
        viewModelScope.launch(searchDispatcher) {
            _uiState
                .map { it.messages }
                .distinctUntilChanged()
                .conflate()
                .collect { messages ->
                    for (message in messages) {
                        if (message.role == MessageRole.TOOL) {
                            ToolViewCache.prewarm(message.content, message.toolName, message.isToolRunning, toolText())
                        }
                    }
                }
        }
    }

    /**
     * Session ID to resume when the WebSocket connects. Set synchronously by
     * [ChatScreen] via `SideEffect` during composition — before any WS event
     * can be processed. This prevents the race where [GatewayReady] fires
     * before ChatScreen's `LaunchedEffect` can call [switchSession], causing
     * [createNewSession] to create an empty chat that overwrites the
     * notification session (issue #240).
     */
    var initialSessionId: String? = null

    init {
        refreshSettings()
        refreshMaxToolCallsPerTurn()

        connectWebSocket(setLoading = false)
        viewModelScope.launch {
            wsClient.events.collect { event ->
                try {
                    handleWsEvent(event)
                } catch (e: Exception) {
                    android.util.Log.e("ChatVM", "Uncaught in event loop", e)
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
        // B7 (Jun 30 2026, kanban t_connection_loading): clear loading state on connection failure or status change
        viewModelScope.launch {
            wsClient.connectionStatus.collect { status ->
                if (status == ConnectionStatus.DISCONNECTED ||
                    status == ConnectionStatus.RECONNECTING ||
                    status == ConnectionStatus.NO_NETWORK ||
                    status == ConnectionStatus.AUTH_EXPIRED
                ) {
                    mainTurnBusy = false
                    sendPipeline.onDisconnect()
                    _uiState.update { it.copy(isLoading = false) }
                    subagentsDelegate.closeSubagentTranscript()
                    voiceConversation.abort(VoiceNotice.ConnectionLost)
                    // The runtime session id is only valid while the socket
                    // owns it — a dropped connection may mean the gateway
                    // closed/pruned the session (or restarted, wiping the
                    // runtime registry). Clear it so session-scoped RPCs can't
                    // fire with a stale id and 4001 "session not found";
                    // handleGatewayReady rebinds it on the re-resume.
                    runtimeSessionId = null
                    resumedGeneration = -1L
                    activeResumeRequestSequence = ++resumeRequestSequence
                    // Preserve metadata so late results and errors are rejected as stale.
                    sessionContext.invalidate()
                    sendPipeline.cancelQueueDrain()
                    // #129: invalidate and cancel paged work together, including its busy flags.
                    historyCoordinator.cancelForDisconnect()
                    resetTimelineState()
                    cancelResumeRetry()
                    _uiState.update {
                        it.copy(isSessionReady = false, isLoadingOlder = false, isResumeRetrying = false)
                    }
                    _uiState.value.currentSessionId?.let { sessionId ->
                        historyCoordinator.loadCachedIfNeeded(sessionId)
                    }
                    // Fail any in-flight awaited RPCs so callers don't hang
                    // across the disconnect (delegated to HermesWsClient, issue #526).
                    wsClient.rejectAllPending()
                }
            }
        }
        // Desktop parity (requestFreshSession): when the profile switch
        // coordinator fires, wipe the open conversation. The re-dialed socket
        // then delivers gateway.ready → handleGatewayReady loads the new
        // profile's session list and auto-creates a FRESH session, so the
        // previous profile's context never leaks into the new profile's chat.
        viewModelScope.launch {
            ProfileSwitchCoordinator.switched
                .collect { _ ->
                    pendingGoneSessionNotice = false
                    sessionHasServerPresence = false
                    resetSessionState(sessionId = null, title = DEFAULT_CHAT_TITLE, isLoading = true)
                }
        }
        // Same wipe when the CONNECTION profile changes (different server):
        // without it, gateway.ready on the re-dialed socket tries to resume
        // the OLD server's session on the NEW server and fails (split-brain
        // after connection-profile switch, reproduced live 2026-08-12).
        viewModelScope.launch {
            ProfileSwitchCoordinator.connectionSwitched
                .collect { _ ->
                    pendingGoneSessionNotice = false
                    sessionHasServerPresence = false
                    resetSessionState(sessionId = null, title = DEFAULT_CHAT_TITLE, isLoading = true)
                }
        }
        viewModelScope.launch(ioDispatcher) {
            AuthManager.dataScopeFlow.collect { publishKeptVoiceNotes() }
        }
        // Slash-command usage ranking (issue #865): mirror the local usage
        // counts into state so the autocomplete can surface most-used
        // commands first. Best-effort — the store never throws.
        viewModelScope.launch {
            slashUsageStore.counts().collect { counts ->
                _uiState.update { it.copy(slashUsageCounts = counts) }
            }
        }
        if (wsClient.connectionStatus.value == ConnectionStatus.CONNECTED) {
            handleGatewayReady()
        }
    }

    // ── Connection ───────────────────────────────────────────────────────

    private fun connectWebSocket(setLoading: Boolean = false) {
        // In loopback (token) mode the session token is the WS credential and
        // must be present before connecting. In gated (ticket) mode the ticket
        // is minted fresh by HermesWsClient.refreshWsTicketIfNeeded() from the
        // persisted session cookie, so getToken() is expected to be empty here
        // and must NOT block the connect (issue #640: chat showed "reconnect"
        // immediately after basic-auth login because this guard returned early).
        val isGated =
            runCatching { AuthManager.serverStore.getLatestState().wsAuthParam == "ticket" }
                .getOrNull() ?: false
        if (!isGated) {
            val token = AuthManager.getToken() ?: return
            if (token.isBlank()) return
        }

        // Don't disturb an already-working (or already-recovering) connection.
        // HermesWsClient is a global singleton shared by every tab; the chat tab
        // is recreated on every open, so calling connect() here must be a no-op
        // unless the singleton is in a terminal state. Re-entering connect() while
        // it is CONNECTING/RECONNECTING races the in-flight socket and can leave
        // the status stuck on RECONNECTING (see HermesWsClient.connect).
        val status = wsClient.connectionStatus.value
        if (status == ConnectionStatus.CONNECTING ||
            status == ConnectionStatus.RECONNECTING ||
            status == ConnectionStatus.AUTH_EXPIRED
        ) {
            return
        }

        if (setLoading) {
            _uiState.update { it.copy(isLoading = true) }
        }

        viewModelScope.launch(ioDispatcher) {
            wsClient.connect()
        }

        // B7 (Jun 30 2026, kanban t_connection_loading): safety timeout to clear spinner if connection hangs
        timing.connectSpinnerTimeoutMs?.let { timeoutMs ->
            viewModelScope.launch {
                delay(timeoutMs)
                if (_uiState.value.isLoading) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    // ── WS Event Handling ────────────────────────────────────────────────

    private fun handleGatewayReady() {
        // A (re)connect is a fresh start: clear any stale resume error and
        // cancel a pending retry — the re-resume below rebinds the session
        // on the new socket (desktop parity: gatewayBecameOpen re-resumes
        // even when the route looks already active).
        _uiState.update { it.copy(isLoading = false, resumeError = null, isResumeRetrying = false) }
        cancelResumeRetry()
        if (!isAppInForeground()) {
            deferredForegroundRefresh = true
            val currentId = _uiState.value.currentSessionId
            if (wsClient.pendingReply && currentId != null &&
                (sessionHasServerPresence || sendPipeline.mayHaveReachedGateway(currentId))
            ) {
                resumeSession(currentId, sessionGeneration)
            }
            return
        }
        loadSessions()
        fetchCommandCatalog()
        modelSwitchDelegate.preloadModelOptions()
        val currentId = _uiState.value.currentSessionId
        if (currentId != null) {
            if (sessionHasServerPresence || sendPipeline.mayHaveReachedGateway(currentId)) {
                // Also when the first prompt went out right before the drop: only the gateway knows
                // whether it arrived. If it did not, [recoverGoneSession] offers it again.
                resumeSession(currentId, sessionGeneration)
            } else {
                // Issue #969: No server-side row yet — the gateway dropped the
                // ephemeral unpersisted session when the old socket closed.
                // Re-create the session on the new socket so runtimeSessionId is
                // refreshed and ready for prompts.
                remintUnpromptedSession(_uiState.value.stagedProject)
            }
        } else if (sendPipeline.hasPendingInitialPrompt) {
            // The socket dropped while the chat for this first prompt was being created.
            remintUnpromptedSession(_uiState.value.stagedProject)
        } else {
            val initial = initialSessionId
            if (!initial.isNullOrBlank()) {
                initialSessionId = null
                switchSession(initial)
            } else if (AuthManager.isRestoreLastSession()) {
                val restoredId = AuthManager.getLastOpenedSessionId()
                if (!restoredId.isNullOrBlank()) {
                    switchSession(restoredId)
                } else {
                    createNewSession(setLoading = false)
                }
            } else {
                createNewSession(setLoading = false)
            }
        }
    }

    private fun handleWsEvent(event: WsEvent) {
        // Filter explicitly scoped terminal/start events before buffer resets and reduction.
        // Legacy unscoped failures are ambiguous across sessions, so fail closed: gateways
        // must include session_id for failed replies to be surfaced by this client.
        val turnSessionId =
            when (event) {
                is WsEvent.MessageStart -> event.sessionId
                is WsEvent.MessageComplete -> event.sessionId
                is WsEvent.MessageDone -> event.sessionId
                else -> null
            }
        if (turnSessionId != null && !isCurrentSession(turnSessionId)) return
        if (event is WsEvent.MessageComplete &&
            event.rawPayload?.get("status") == "error" &&
            event.sessionId == null
        ) {
            return
        }

        // Guard both response types before reduction or any receipt/stream effects.
        val responseId =
            when (event) {
                is WsEvent.RpcResult -> event.id
                is WsEvent.RpcError -> event.id
                else -> null
            }
        if (responseId != null &&
            (!ownsTrackedResponseReceipt(responseId) || hasAcceptedTrackedResponseReceipt(responseId))
        ) {
            sendPipeline.forgetTrackedRequest(responseId)
            forgetRequest(responseId)
            return
        }
        // RpcError is reduced before ViewModel request handling. A stale
        // session error may settle its own receipt but must not touch this UI,
        // and a branch request that another method can still serve has not failed.
        if (event is WsEvent.RpcError && (isStaleSessionRequest(event.id) || isUnknownBranchWhole(event))) {
            handleRpcError(event.id, event.error)
            return
        }

        if (event is WsEvent.ConnectionRequest) {
            if (!isCurrentSession(event.snapshot.sessionId)) return
            connectionOperationDelegate.acceptRequest(event.snapshot)
        } else if (event is WsEvent.ConnectionUpdate) {
            if (!isCurrentSession(event.snapshot.sessionId)) return
            connectionOperationDelegate.acceptUpdate(event.snapshot)
        }

        // Flush any throttled reasoning before a state transition so the
        // finalized/orphan message carries the latest reasoning text.
        when (event) {
            is WsEvent.MessageStart,
            is WsEvent.MessageInterim,
            is WsEvent.MessageComplete,
            is WsEvent.MessageDone,
            is WsEvent.ToolStart,
            -> {
                streamingController.flushPendingTransition()
            }

            else -> {}
        }

        // Reduce inside update{} so a concurrent off-main write (e.g. attachHostMedia on IO)
        // is retried against instead of being overwritten by a result computed from a stale
        // snapshot. The reducer is pure; only the result of the winning attempt is used.
        val reducerSessionId = sessionContext.effectiveSessionId
        val streamingSnapshot = _streamingState.value
        var reduced: ReducerResult? = null
        _uiState.update { current ->
            ChatWsEventReducer
                .reduce(current, streamingSnapshot, event, reducerSessionId)
                .also { reduced = it }
                .state
        }
        val result = checkNotNull(reduced)
        _streamingState.update { result.streamingState }
        // message.interim sealed the live bubble: like tool.start, drop the drained token buffers so
        // later deltas start a fresh bubble instead of re-flushing the sealed text. A live bubble the
        // reducer kept (never-streamed commentary inserted before it) keeps its buffers.
        if (event is WsEvent.MessageInterim &&
            isCurrentSession(event.sessionId) &&
            streamingSnapshot.streamingMessage != null &&
            result.streamingState.streamingMessage == null
        ) {
            streamingController.clearStreamingBuffers()
        }

        // Process side-effects from the reducer
        dispatchReducerEffects(result.effects)

        if (voiceConversation.isActive) forwardToVoiceConversation(event)

        // Handle complex events that need ViewModel-specific context
        when (event) {
            is WsEvent.GatewayReady -> {
                handleGatewayReady()
            }

            is WsEvent.SessionInfo -> {
                val current = sessionContext.effectiveSessionId
                // Ignore session.info events clearly tagged for a different session
                if (event.sessionId == null || current == null || event.sessionId == current) {
                    handleSessionInfo(event.data)
                }
            }

            is WsEvent.StatusUpdate -> {
                val current = sessionContext.effectiveSessionId
                if (event.sessionId == null || current == null || event.sessionId == current) {
                    compressionDelegate.onGatewayStatusUpdate(
                        kind = event.data?.get("kind") as? String,
                        sessionId = _uiState.value.currentSessionId,
                        generation = sessionGeneration,
                        isAgentTyping = _uiState.value.isAgentTyping,
                    )
                }
            }

            is WsEvent.MessageToken -> {
                // The interrupted partial is already sealed. Wait for its authoritative
                // completion instead of letting trailing deltas create a second stream.
                if (_streamingState.value.interruptedMessage != null && isCurrentSession(event.sessionId)) return
                if (isCurrentSession(event.sessionId)) mainTurnBusy = true
                streamingController.handleMessageToken(event)
            }

            is WsEvent.ThinkingDelta -> {
                if (isCurrentSession(event.sessionId)) mainTurnBusy = true
                streamingController.handleThinkingDelta(event)
            }

            is WsEvent.ReasoningDelta -> {
                if (isCurrentSession(event.sessionId)) mainTurnBusy = true
                streamingController.handleReasoningDelta(event)
            }

            is WsEvent.MessageStart -> {
                if (isCurrentSession(event.sessionId)) {
                    mainTurnEpoch++
                    mainTurnBusy = true
                }
                // The server accepted a prompt for this session — its DB row
                // now exists (created lazily at prompt.submit), so a reconnect
                // resume will succeed.
                sessionHasServerPresence = true
                streamingController.beginStreamingMessage()
            }

            is WsEvent.MessageComplete -> {
                if (isCurrentSession(event.sessionId)) {
                    mainTurnBusy = false
                    lastMainCompletionAt = System.currentTimeMillis()
                    retireReceiptForPersistedTurn(parsePersistedTurn(event.rawPayload))
                    refreshSendReceipts()
                }
                // Buffers cleared before reduce; ViewModel resets them after
                streamingController.resetStreaming()
            }

            is WsEvent.MessageDone -> {
                if (isCurrentSession(event.sessionId)) {
                    mainTurnBusy = false
                    lastMainCompletionAt = System.currentTimeMillis()
                    refreshSendReceipts()
                }
                streamingController.resetStreaming()
            }

            is WsEvent.ToolStart -> {
                // Issue #771: the reducer keeps the streaming message (and its
                // reasoning) alive across the tool call so the finalized answer
                // retains the thinking card. Only the token buffers are cleared
                // here — resetStreaming() would wipe streamingMessage +
                // reasoningText and re-introduce the mid-turn reasoning vanish.
                // Another session's tool.start is ignored by the reducer; clearing
                // the buffers then would truncate this session's streaming reply.
                if (isCurrentSession(event.sessionId)) {
                    mainTurnBusy = true
                    streamingController.clearStreamingBuffers()
                }
            }

            is WsEvent.RpcResult -> {
                handleRpcResult(event.id, event.result)
            }

            is WsEvent.RpcError -> {
                handleRpcError(event.id, event.error)
            }

            is WsEvent.SessionUpdated -> {
                if (isAppInForeground()) {
                    loadSessions()
                } else {
                    deferredForegroundRefresh = true
                }
            }

            is WsEvent.SessionReclaimed -> {
                handleSessionReclaimed(event)
            }

            is WsEvent.TranscriptResyncRequired -> {
                val current = sessionContext.effectiveSessionId
                if (current != null && (current == event.sessionId || event.sessionId.isEmpty())) {
                    val storageId = ActiveSessionHolder.resolveStoredSessionId(current) ?: current
                    loadSessionMessages(storageId, sessionGeneration)
                }
            }

            is WsEvent.ClarifyRequest -> {
                // The reducer already showed the prompt and cleared isAgentTyping for this
                // session only. The turn resumes after the answer, so keep its bookkeeping
                // (sealed orphans, usage baseline, the #771 kept-alive message) and only stop
                // the live thinking/reasoning indicators.
                if (isCurrentSession(event.sessionId)) {
                    streamingController.flushPendingTransition()
                    _streamingState.update { it.copy(isThinking = false, thinkingText = "", isReasoning = false) }
                }
            }

            is WsEvent.ServerRequest -> {
                handleServerRequest(event)
            }

            is WsEvent.ServerRequestCancelled -> {
                handleServerRequestCancelled(event)
            }

            // Prompts of a background session must not appear in (or be answered from) the
            // open one; its pending approval/clarify is replayed when that session resumes.
            is WsEvent.ApprovalRequest -> {
                if (isCurrentSession(event.sessionId)) approvalsDelegate.handleApprovalRequest(event)
            }

            is WsEvent.SudoRequest -> {
                if (isCurrentSession(event.sessionId)) credentialPromptsDelegate.handleSudoRequest(event)
            }

            is WsEvent.SudoExpire -> {
                credentialPromptsDelegate.handleSudoExpire(event)
            }

            is WsEvent.SecretRequest -> {
                if (isCurrentSession(event.sessionId)) credentialPromptsDelegate.handleSecretRequest(event)
            }

            is WsEvent.SecretExpire -> {
                credentialPromptsDelegate.handleSecretExpire(event)
            }

            is WsEvent.VaultUnlockRequest -> {
                if (isCurrentSession(event.sessionId)) credentialPromptsDelegate.handleVaultUnlockRequest(event)
            }

            is WsEvent.VaultUnlockExpire -> {
                credentialPromptsDelegate.handleVaultUnlockExpire(event)
            }

            is WsEvent.VaultSaveLoginRequest -> {
                if (isCurrentSession(event.sessionId)) credentialPromptsDelegate.handleVaultSaveLoginRequest(event)
            }

            is WsEvent.VaultSaveLoginExpire -> {
                credentialPromptsDelegate.handleVaultSaveLoginExpire(event)
            }

            is WsEvent.VaultCodeRequest -> {
                if (isCurrentSession(event.sessionId)) credentialPromptsDelegate.handleVaultCodeRequest(event)
            }

            is WsEvent.VaultCodeExpire -> {
                credentialPromptsDelegate.handleVaultCodeExpire(event)
            }

            is WsEvent.GatewayError -> {
                val current = sessionContext.effectiveSessionId
                if (event.sessionId == null || current == null || event.sessionId == current) {
                    compressionDelegate.onGatewayError(sessionGeneration)
                }
            }

            is WsEvent.NotificationShow -> {
                noticesDelegate.onShow(event)
            }

            is WsEvent.NotificationClear -> {
                noticesDelegate.onClear(event)
            }

            is WsEvent.BackgroundComplete -> {
                // Reducer already set backgroundCompleteMessage; the UI observes
                // it via a LaunchedEffect and triggers the snackbar.
            }

            is WsEvent.ReactionEvent -> {
                // Cancel any previous auto-clear to avoid race (agy finding #1)
                reactionClearJob?.cancel()
                _uiState.update {
                    it.copy(
                        reactionKind = event.kind,
                        reactionTriggerId = it.reactionTriggerId + 1L,
                    )
                }
                // Auto-clear after the animation duration
                reactionClearJob =
                    viewModelScope.launch {
                        delay(2_000L)
                        _uiState.update { it.copy(reactionKind = null) }
                    }
            }

            else -> { /* reducer handles these */ }
        }
    }

    /** Route the generic transport event into the existing prompt delegates. */
    private fun handleServerRequest(request: WsEvent.ServerRequest) {
        val params = request.params
        val sessionId = params["session_id"] as? String
        when (request.method) {
            "clarify" -> {
                @Suppress("UNCHECKED_CAST")
                val rawQuestions = params["questions"] as? List<*>

                @Suppress("UNCHECKED_CAST")
                val lockedAnswers =
                    (params["answers"] as? Map<*, *>)
                        ?.entries
                        ?.mapNotNull { (key, value) ->
                            if (key is String && value is String) key to value else null
                        }?.toMap()
                        .orEmpty()
                val questions =
                    rawQuestions.orEmpty().mapIndexedNotNull { index, item ->
                        val map = item as? Map<*, *> ?: return@mapIndexedNotNull null
                        val question = map["question"] as? String ?: return@mapIndexedNotNull null

                        @Suppress("UNCHECKED_CAST")
                        val choices = (map["choices"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                        WsEvent.ClarifyQuestion(
                            qid = map["qid"] as? String ?: "q$index",
                            question = question,
                            choices = choices,
                            multiSelect = map["multi_select"] as? Boolean ?: false,
                        )
                    }
                val first = questions.firstOrNull()
                handleWsEvent(
                    WsEvent.ClarifyRequest(
                        text = first?.question ?: params["question"] as? String,
                        options = first?.choices ?: (params["choices"] as? List<*>)?.filterIsInstance<String>(),
                        clarifyId = params["clarify_id"] as? String ?: params["request_id"] as? String,
                        sessionId = sessionId,
                        questionId = first?.qid,
                        multiSelect = first?.multiSelect ?: (params["multi_select"] as? Boolean ?: false),
                        questions = questions,
                        serverRequestId = request.id,
                        lockedAnswers = lockedAnswers,
                    ),
                )
            }

            "approval" -> {
                @Suppress("UNCHECKED_CAST")
                val choices = (params["choices"] as? List<*>)?.filterIsInstance<String>()
                handleWsEvent(
                    WsEvent.ApprovalRequest(
                        command = params["command"] as? String,
                        description = params["description"] as? String,
                        patternKeys = (params["pattern_keys"] as? List<*>)?.filterIsInstance<String>(),
                        sessionId = sessionId,
                        requestId = params["request_id"] as? String,
                        serverRequestId = request.id,
                        choices = choices,
                        allowPermanent = params["allow_permanent"] as? Boolean,
                        smartDenied = params["smart_denied"] as? Boolean,
                    ),
                )
            }

            "sudo" -> {
                handleWsEvent(
                    WsEvent.SudoRequest(
                        requestId = params["request_id"] as? String,
                        sessionId = sessionId,
                        serverRequestId = request.id,
                    ),
                )
            }

            "secret" -> {
                handleWsEvent(
                    WsEvent.SecretRequest(
                        requestId = params["request_id"] as? String,
                        sessionId = sessionId,
                        envVar = params["env_var"] as? String,
                        prompt = params["prompt"] as? String,
                        serverRequestId = request.id,
                    ),
                )
            }

            "vault.code" -> {
                handleWsEvent(
                    WsEvent.VaultCodeRequest(
                        requestId = params["request_id"] as? String,
                        sessionId = sessionId,
                        site = params["site"] as? String,
                        hint = params["hint"] as? String,
                        serverRequestId = request.id,
                    ),
                )
            }

            "vault.save_login" -> {
                handleWsEvent(
                    WsEvent.VaultSaveLoginRequest(
                        requestId = params["request_id"] as? String,
                        sessionId = sessionId,
                        origin = params["origin"] as? String,
                        site = params["site"] as? String,
                        serverRequestId = request.id,
                    ),
                )
            }

            "vault.unlock_prompt" -> {
                handleWsEvent(
                    WsEvent.VaultUnlockRequest(
                        requestId = params["request_id"] as? String,
                        sessionId = sessionId,
                        backend = params["backend"] as? String,
                        displayName = params["display_name"] as? String,
                        serverRequestId = request.id,
                    ),
                )
            }

            else -> {
                wsClient.respondToServerRequestError(
                    request.id,
                    -32601,
                    "no handler for server request: ${request.method}",
                )
            }
        }
    }

    private fun handleServerRequestCancelled(event: WsEvent.ServerRequestCancelled) {
        when (event.method) {
            "clarify" -> {
                if (_uiState.value.clarifyRequest?.serverRequestId == event.id) {
                    _uiState.update { it.copy(clarifyRequest = null) }
                    streamingController.resetStreaming()
                }
            }

            "approval" -> {
                approvalsDelegate.cancelServerRequest(event.id)
            }

            "sudo" -> {
                credentialPromptsDelegate.handleSudoExpire(
                    WsEvent.SudoExpire(null, event.sessionId, serverRequestId = event.id),
                )
            }

            "secret" -> {
                credentialPromptsDelegate.handleSecretExpire(
                    WsEvent.SecretExpire(null, event.sessionId, serverRequestId = event.id),
                )
            }

            "vault.code" -> {
                credentialPromptsDelegate.handleVaultCodeExpire(
                    WsEvent.VaultCodeExpire(null, event.sessionId, serverRequestId = event.id),
                )
            }

            "vault.save_login" -> {
                credentialPromptsDelegate.handleVaultSaveLoginExpire(
                    WsEvent.VaultSaveLoginExpire(null, event.sessionId, serverRequestId = event.id),
                )
            }

            "vault.unlock_prompt" -> {
                credentialPromptsDelegate.handleVaultUnlockExpire(
                    WsEvent.VaultUnlockExpire(null, event.sessionId, serverRequestId = event.id),
                )
            }
        }
    }

    // ── Message streaming ────────────────────────────────────────────────

    fun dismissReplyFailure(id: String) {
        _uiState.update { state ->
            if (state.replyFailure?.id == id) state.copy(replyFailure = null) else state
        }
    }

    /** Checks if an incoming WS event belongs to the currently active session. */
    private fun isCurrentSession(eventSessionId: String?): Boolean = sessionContext.isCurrentEvent(eventSessionId)

    private fun dispatchReducerEffects(effects: List<ReducerEffect>) {
        for (effect in effects) {
            when (effect) {
                is ReducerEffect.PersistMessage -> {
                    reducerPersistQueue.trySend(effect)
                }

                is ReducerEffect.CreateNewSession -> {
                    createNewSession()
                }

                is ReducerEffect.LoadSessions -> {
                    if (isAppInForeground()) {
                        loadSessions()
                    } else {
                        deferredForegroundRefresh = true
                    }
                }

                is ReducerEffect.RefreshSessions -> {
                    if (isAppInForeground()) {
                        loadSessions()
                    } else {
                        deferredForegroundRefresh = true
                    }
                }

                is ReducerEffect.RefreshContextUsage -> {
                    if (isAppInForeground()) {
                        // Streaming finished — refresh the context meter now rather
                        // than waiting up to 5s for the next session-sync poll.
                        viewModelScope.launch { fetchContextUsage() }
                    } else {
                        deferredForegroundRefresh = true
                    }
                }

                is ReducerEffect.DeleteLocalMessage -> {
                    viewModelScope.launch(ioDispatcher) { repo.deleteMessage(effect.messageId) }
                }

                is ReducerEffect.AttachHostMedia -> {
                    // Issue #724: turn host-path MEDIA: directives into real
                    // attachments (images inline, every other file tappable)
                    // via the gateway /api/files/download endpoint. Works on a
                    // remote phone too.
                    viewModelScope.launch(ioDispatcher) {
                        mediaDelegate.attachHostMedia(effect.sessionId, effect.messageId)
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSessionInfo(info: Map<String, Any?>?) {
        // session.resume/session.info carries the open operation so a mobile client
        // that missed connection.request can reconstruct the backend-authoritative card.
        val pendingConnection = info?.get("pending_connection") as? Map<String, Any?>
        if (pendingConnection != null) {
            ConnectionOperationParser
                .parse(
                    pendingConnection,
                    sessionContext.effectiveSessionId,
                )?.let(connectionOperationDelegate::acceptRequest)
        }
        // Session info pushed by backend when config changes
        // (model switch, reasoning level, etc.)
        if (info != null) {
            (info["running"] as? Boolean)?.let { mainTurnBusy = it }
            val model = info["model"] as? String
            val provider = info["provider"] as? String
            val reasoningEffort = info["reasoning_effort"] as? String
            val reasoningEffortWire = info["reasoning_effort_wire"] as? String
            val terminalBackend = info["terminal_backend"] as? String
            val serviceTier = (info["service_tier"] as? String)?.trim()?.lowercase()
            val fastFlag =
                (info["fast"] as? Boolean)
                    ?: (if (serviceTier != null) serviceTier == "priority" else null)
            val newModelLabel =
                if (model != null && provider != null) {
                    "$provider/$model"
                } else {
                    model
                }
            // Issue #817 & #1103: on a REAL model swap the meter's denominator
            // still belongs to the old model until the next fetch.
            // Check against both lastConfirmedSessionModel and optimisticPreviousModel
            // so optimistic model updates in sendSlashModel don't defeat swap detection.
            val optimisticPrevious = modelSwitchDelegate.consumeOptimisticPreviousModel()
            val previousModel =
                contextUsageDelegate.lastConfirmedSessionModel
                    ?: optimisticPrevious
                    ?: _uiState.value.currentSessionModel
            val modelSwapped =
                previousModel != null &&
                    newModelLabel != null &&
                    !newModelLabel.equals(previousModel, ignoreCase = true)
            val initialHydration = previousModel == null && newModelLabel != null
            val meterEmpty = _uiState.value.fullContextTokens == null
            newModelLabel?.let { contextUsageDelegate.lastConfirmedSessionModel = it }
            if (newModelLabel != null) {
                modelSwitchDelegate.onModelConfirmed(newModelLabel)
            }
            _uiState.update { state ->
                val newEffort =
                    if (reasoningEffort != null) {
                        if (reasoningEffort.isEmpty()) null else reasoningEffort
                    } else {
                        state.reasoningLevel
                    }
                val newWire =
                    if (reasoningEffortWire != null) {
                        if (reasoningEffortWire.isEmpty()) null else reasoningEffortWire
                    } else if (newEffort != state.reasoningLevel || modelSwapped) {
                        null
                    } else {
                        state.reasoningWireLevel
                    }
                state.copy(
                    currentSessionModel = newModelLabel ?: state.currentSessionModel,
                    reasoningLevel = newEffort,
                    reasoningWireLevel = newWire,
                    fastMode = fastFlag ?: state.fastMode,
                    isFastModeChanging = if (fastFlag != null) false else state.isFastModeChanging,
                    terminalBackend = terminalBackend ?: state.terminalBackend,
                    fullContextTokens = if (modelSwapped) null else state.fullContextTokens,
                )
            }
            modelSwitchDelegate.syncCurrentModelCapabilities()
            if (modelSwapped) {
                contextUsageDelegate.invalidate()
                // Issue #817 & #1103: after a swap the REST model/info window is
                // PROFILE-scoped and may describe the old model (e.g. a
                // session-scoped swap) — the meter must not fall back to
                // it. Wait for the RPC's live context_max instead; the
                // chip stays hidden until the real window lands.
                viewModelScope.launch { fetchContextUsage(skipRestFallback = true) }
            } else if ((initialHydration || meterEmpty) &&
                newModelLabel != null &&
                !contextUsageDelegate.isFetchActive
            ) {
                viewModelScope.launch { fetchContextUsage() }
            }
            // Session.info can carry `pending_approval` (reconnect
            // reconciliation) — surface it unless already on screen.
            val pendingApproval = info["pending_approval"] as? Map<*, *>
            if (pendingApproval != null) {
                approvalsDelegate.maybeSurfacePendingApproval(
                    pendingApproval,
                    sessionContext.effectiveSessionId,
                )
            }
            // Session.info can carry "pending_clarify" the same way — restore
            // the clarify bubble so a question asked while detached stays
            // answerable after leaving and re-entering the chat.
            val pendingClarify = info["pending_clarify"] as? Map<*, *>
            if (pendingClarify != null) {
                surfacePendingClarify(
                    pendingClarify,
                    sessionContext.effectiveSessionId,
                )
            }
        }
    }

    /**
     * Restore a pending clarify from the "pending_clarify" replay payload that
     * "session.resume" / "session.info" carry while a clarify blocks the turn
     * server-side (gateway _live_session_payload). Without this, leaving and
     * re-entering a chat shows the "waiting for input" status with no way to
     * answer: the live "clarify.request" event only reached whatever client
     * was attached when the agent asked.
     *
     * The payload has the same shape as a live "clarify.request" event (batch
     * "questions" or legacy "question"/"choices", plus the "request_id" the
     * answer must reference), so reuse [EventParser] and feed the typed event
     * through [handleWsEvent] — the exact path a live question takes. Batch
     * replays may also carry locked per-question "answers".
     */
    private fun surfacePendingClarify(
        payload: Map<*, *>,
        sessionId: String?,
    ) {
        val clarifyId = (payload["clarify_id"] ?: payload["request_id"]) as? String
        if (clarifyId != null && _uiState.value.clarifyRequest?.clarifyId == clarifyId) {
            // Already on screen — avoid clobbering in-progress answer state.
            return
        }
        val clarifyPayload: Map<String, Any?> = payload.entries.associate { (k, v) -> k.toString() to v }
        val event =
            EventParser.parseParams(
                mapOf(
                    "type" to "clarify.request",
                    "session_id" to sessionId,
                    "payload" to clarifyPayload,
                ),
            ) as? WsEvent.ClarifyRequest ?: return
        if (event.questions.isEmpty() && event.text.isNullOrBlank() && event.options.isNullOrEmpty()) {
            return
        }
        // "answers" is replay-only (locked batch answers); mirror it into the
        // event so restored questions render their answered state.
        val lockedAnswers =
            (clarifyPayload["answers"] as? Map<*, *>)
                ?.mapNotNull { (qid, answer) ->
                    val id = qid as? String ?: return@mapNotNull null
                    val text = answer as? String ?: return@mapNotNull null
                    id to text
                }?.toMap()
                ?: emptyMap()
        handleWsEvent(event.copy(lockedAnswers = lockedAnswers))
    }

    private fun restoreResumeClarifyRequest(
        result: Map<String, Any?>,
        runtimeId: String,
    ) {
        // RpcChannel replays open requests before the resume result binds the runtime ID.
        // A distinct stored ID makes the reducer reject that early replay. Retry only the
        // validated resume snapshot, without replacing a prompt already accepted live.
        if (_uiState.value.clarifyRequest != null) return
        val openRequests = result["open_requests"] as? List<*> ?: return
        for (item in openRequests) {
            val replay = item as? Map<*, *> ?: continue
            if (replay["method"] != "clarify") continue
            val id = (replay["id"] as? String)?.takeIf { it.isNotBlank() } ?: continue

            @Suppress("UNCHECKED_CAST")
            val params = replay["params"] as? Map<String, Any?> ?: continue
            if (params["session_id"] != runtimeId) continue
            handleServerRequest(WsEvent.ServerRequest(id, "clarify", params, replayed = true))
            if (_uiState.value.clarifyRequest != null) return
        }
    }

    // ── RPC response handling ────────────────────────────────────────────

    private fun ownsTrackedResponseReceipt(id: String): Boolean = sendPipeline.ownsTrackedResponseReceipt(id)

    private fun hasAcceptedTrackedResponseReceipt(id: String): Boolean =
        sendPipeline.hasAcceptedTrackedResponseReceipt(id)

    private fun settleStaleOutgoingResult(
        requestId: String,
        method: String,
        result: Any?,
        request: SessionRequest,
    ) = sendPipeline.settleStaleOutgoingResult(requestId, method, result, request)

    private fun settleOutgoingResult(
        requestId: String,
        method: String,
        result: Any?,
    ) = sendPipeline.settleOutgoingResult(requestId, method, result)

    private fun handleRpcResult(
        id: String,
        result: Any?,
    ) {
        if (!ownsTrackedResponseReceipt(id)) {
            sendPipeline.forgetTrackedRequest(id)
            forgetRequest(id)
            return
        }
        val completed = requestTracker.complete(id) ?: return
        val method = completed.method
        val request = completed.request
        if (request != null && isStaleSessionRequest(request)) {
            settleStaleOutgoingResult(id, method, result, request)
            sendPipeline.handleStaleHardInterruptResult(id)
            return
        }
        if (method == WsMethods.PROMPT_SUBMIT ||
            method == WsMethods.SESSION_REDIRECT ||
            method == WsMethods.SESSION_STEER
        ) {
            settleOutgoingResult(id, method, result)
        }
        when (method) {
            WsMethods.SESSION_CREATE -> handleSessionCreateResult(result)
            WsMethods.SESSION_BRANCH, WsMethods.SESSION_BRANCH_WHOLE -> handleSessionBranchResult(result)
            WsMethods.SESSION_LIST -> handleSessionListResult(result)
            WsMethods.SESSION_RESUME -> handleSessionResumeResult(request, result)
            WsMethods.SESSION_INTERRUPT -> handleSessionInterruptResult(id, result)
            WsMethods.COMMANDS_CATALOG -> handleCommandsCatalogResult(result)
            WsMethods.COMMAND_DISPATCH -> handleDispatchResult(result)
            WsMethods.APPROVAL_RESPOND -> approvalsDelegate.handleApprovalRespondResult(result)
            WsMethods.APPROVAL_PENDING -> approvalsDelegate.handleApprovalPendingResult(result)
            WsMethods.CONFIG_SET -> modelSwitchDelegate.handleConfigSetResult(id, result)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSessionCreateResult(result: Any?) {
        val resultMap = result as? Map<String, Any?>
        val runtimeId = (resultMap?.get("session_id") as? String)?.takeIf { it.isNotBlank() }
        if (runtimeId == null) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    resumeError = UiText.res(R.string.chat_msg_invalid_session_create_response),
                )
            }
            return
        }
        val storageId = resultMap["stored_session_id"] as? String ?: runtimeId
        runtimeSessionId = runtimeId
        connectionOperationDelegate.bindSession(runtimeId)
        // The gateway persists the row lazily on the first prompt —
        // do not resume this key until presence is confirmed.
        sessionHasServerPresence = false
        sessionGoneRecoveryInFlight = false
        compressionDelegate.clearPendingCompression()
        _uiState.update {
            it.copy(
                currentSessionId = storageId,
                isSessionReady = true,
                isLoading = false,
                messages = if (sendPipeline.hasPendingInitialPrompt) it.messages else emptyList(),
                chatTitle = DEFAULT_CHAT_TITLE,
                usedContextTokens = null,
                fullContextTokens = null,
                contextBreakdown = null,
                compressionCount = null,
                sessionUsage = null,
                isCompressing = false,
                compressionStatus = null,
            )
        }

        // A gone-session recovery just landed — announce it now that
        // the message list has been reset by the create.
        if (pendingGoneSessionNotice) {
            pendingGoneSessionNotice = false
            addSystemMessage(SystemNotice.SESSION_EXPIRED_NEW_CHAT)
        }
        // Mirror the active session id app-wide so session-scoped
        // drawer screens (e.g. Processes, issue #532) can issue
        // session-scoped RPCs. See ActiveSessionHolder.
        ActiveSessionHolder.set(runtimeId, storageId)
        _streamingState.update { StreamingState() }
        addSystemMessage(SystemNotice.SESSION_CREATED, persist = true)
        loadSessions()
        fetchContextUsage()

        // Issue #969: Drain prompt queued while session creation was in-flight.
        sendPipeline.onSessionCreated(storageId, runtimeId)
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSessionBranchResult(result: Any?) {
        val resultMap = result as? Map<String, Any?> ?: return
        // The result carries BOTH ids: `session_id` is the runtime
        // registry id, `stored_session_id` is the DB key. currentSessionId
        // must stay the storage key — storing the runtime id here made
        // every later resume 4007 "session not found" (the DB lookup
        // misses) and the REST transcript 404.
        val runtimeId = (resultMap["session_id"] as? String)?.takeIf { it.isNotBlank() } ?: return
        val storageId = resultMap["stored_session_id"] as? String ?: runtimeId
        val generation =
            resetSessionState(
                sessionId = storageId,
                title = (resultMap["title"] as? String)?.takeIf { it.isNotBlank() } ?: DEFAULT_CHAT_TITLE,
                isLoading = false,
            )
        runtimeSessionId = runtimeId
        connectionOperationDelegate.bindSession(runtimeId)
        resumedGeneration = generation
        ActiveSessionHolder.set(runtimeId, storageId)
        sessionHasServerPresence = false
        sessionGoneRecoveryInFlight = false
        addSystemMessage(SystemNotice.SESSION_BRANCHED, persist = true)
        loadSessionMessages(storageId, generation)
        loadSessions()
        fetchContextUsage()
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSessionListResult(result: Any?) {
        val resultMap = result as? Map<String, Any?> ?: return
        val sessionsList = resultMap["sessions"] as? List<Map<String, Any?>> ?: return
        val sessions =
            sessionsList.map { s ->
                SessionUi(
                    id = s["id"] as? String ?: "",
                    title = s["title"] as? String ?: localized(UiText.res(R.string.history_untitled)),
                    messageCount = (s["message_count"] as? Number)?.toInt(),
                )
            }
        _uiState.update { state ->
            val newTitle = sessions.find { s -> s.id == state.currentSessionId }?.title
            state.copy(
                sessions = sessions,
                chatTitle = newTitle ?: state.chatTitle,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSessionResumeResult(
        request: SessionRequest?,
        result: Any?,
    ) {
        val resultMap = result as? Map<String, Any?>
        // A resume response may carry retained terminal state. Correlate the
        // exact request and stored session before binding the runtime id or
        // projecting any failure; a late response must not touch the new chat.
        val resumeRequest = request ?: return
        val sessionId = resumeRequest.sessionId ?: return
        if (sessionId != _uiState.value.currentSessionId) return
        val resumedStoredId = (resultMap?.get("resumed") as? String)?.takeIf { it.isNotBlank() }
        if (resumedStoredId != null && resumedStoredId != sessionId) return
        val runtimeId = (resultMap?.get("session_id") as? String)?.takeIf { it.isNotBlank() }
        if (runtimeId == null) {
            handleResumeFailure(
                sessionId,
                resumeRequest.generation,
                "Invalid session resume response",
                UiText.res(R.string.chat_msg_invalid_session_resume_response),
            )
            return
        }
        runtimeSessionId = runtimeId
        connectionOperationDelegate.bindSession(runtimeId)
        mainTurnBusy = resultMap["running"] as? Boolean ?: false
        if (!mainTurnBusy) clearTurnEndedWhileDetached()
        // Resume succeeded — the gateway confirmed the DB row.
        sessionHasServerPresence = true

        // Parse session info from backend — model, provider, reasoning_effort
        val infoMap = resultMap["info"] as? Map<String, Any?>
        val model = infoMap?.get("model") as? String
        val provider = infoMap?.get("provider") as? String
        val reasoningEffort = infoMap?.get("reasoning_effort") as? String
        val reasoningEffortWire = infoMap?.get("reasoning_effort_wire") as? String
        val terminalBackend = infoMap?.get("terminal_backend") as? String
        val serviceTier = (infoMap?.get("service_tier") as? String)?.trim()?.lowercase()
        val fastFlag =
            (infoMap?.get("fast") as? Boolean)
                ?: (if (serviceTier != null) serviceTier == "priority" else null)

        // B8 (Jun 20 2026, kanban t_session_resume): do NOT reload
        // cached messages here — switchSession() already did so before
        // the WS round-trip. Calling loadCachedMessages() here would
        // overwrite any message the user sent between switchSession() and
        // the server ack, making the chat appear to go blank.
        _uiState.update {
            it.copy(
                isLoading = false,
                errorMessage = null,
                currentSessionId = sessionId,
                currentSessionModel =
                    if (model != null && provider != null) {
                        "$provider/$model"
                    } else {
                        model ?: it.currentSessionModel
                    },
                reasoningLevel =
                    if (reasoningEffort.isNullOrEmpty()) {
                        null
                    } else {
                        reasoningEffort
                    },
                reasoningWireLevel =
                    if (reasoningEffortWire.isNullOrEmpty()) {
                        null
                    } else {
                        reasoningEffortWire
                    },
                fastMode = fastFlag ?: false,
                isFastModeChanging = false,
                terminalBackend = terminalBackend ?: it.terminalBackend,
            )
        }
        val resumedModelLabel =
            if (model != null && provider != null) {
                "$provider/$model"
            } else {
                model
            }
        if (resumedModelLabel != null) {
            if (contextUsageDelegate.lastConfirmedSessionModel != null &&
                !resumedModelLabel.equals(contextUsageDelegate.lastConfirmedSessionModel, ignoreCase = true)
            ) {
                contextUsageDelegate.invalidate()
                _uiState.update { it.copy(fullContextTokens = null) }
            }
            contextUsageDelegate.lastConfirmedSessionModel = resumedModelLabel
        }
        modelSwitchDelegate.syncCurrentModelCapabilities()
        // Mirror the active runtime session id app-wide (issue #532).
        ActiveSessionHolder.set(runtimeSessionId ?: sessionId, sessionId)
        fetchContextUsage()
        projectRetainedReplyFailure(resultMap["inflight"] as? Map<String, Any?>, runtimeId)
        val generation = resumeRequest.generation
        resumedGeneration = generation
        finishResumeWhenHydrated(generation)
        publishPendingSends()
        subagentsDelegate.hydrateSubagents(runtimeSessionId ?: sessionId)
        // Reconnect replay: resume payload can carry `pending_approval`
        // (server `_session_info_payload`); surface it, then ask for
        // the full queue in case more are parked.
        val pendingApproval = resultMap["pending_approval"] as? Map<*, *>
        if (pendingApproval != null) {
            approvalsDelegate.maybeSurfacePendingApproval(
                pendingApproval,
                runtimeSessionId ?: sessionId,
            )
        }
        // Reconnect replay: resume payload can carry "pending_clarify"
        // (server _live_session_payload) — restore the clarify bubble
        // so questions asked while the client was detached remain
        // answerable after leaving and re-entering the session.
        val pendingClarify = resultMap["pending_clarify"] as? Map<*, *>
        if (pendingClarify != null) {
            surfacePendingClarify(
                pendingClarify,
                runtimeSessionId ?: sessionId,
            )
        }
        restoreResumeClarifyRequest(resultMap, runtimeId)
        val activeSessionId = runtimeSessionId ?: sessionId
        // Reconnect replay: the backend-owned connector operation is
        // authoritative and uses the same full snapshot as the live
        // connection.request event. Feed it through the seq guard so
        // a late resume response cannot regress a newer live update.
        val pendingConnection = resultMap["pending_connection"] as? Map<String, Any?>
        val pendingSnapshot =
            pendingConnection?.let { ConnectionOperationParser.parse(it, activeSessionId) }
        request?.connectionCheckpoint?.let { checkpoint ->
            connectionOperationDelegate.reconcileResume(pendingSnapshot, checkpoint)
        }
        if (activeSessionId != null) approvalsDelegate.replayPendingApproval(activeSessionId)
    }

    /**
     * The turn finished while the socket was down. Its `message.complete` is replayed before
     * resume binds the runtime id and is dropped as foreign, so end the turn here; the durable
     * reply arrives with the REST page. Without this the chat stays "typing" and the partial
     * reply would be sealed as an extra message by the next turn.
     */
    private fun clearTurnEndedWhileDetached() {
        streamingController.resetStreaming()
        _streamingState.value = StreamingState()
        _uiState.update {
            it.copy(isAgentTyping = false, isThinking = false, thinkingText = "", streamingMessage = null)
        }
    }

    private fun handleSessionInterruptResult(
        id: String,
        result: Any?,
    ) {
        val hardInterrupt = sendPipeline.consumeHardInterrupt(id)
        val status = rpcResultMap(result)?.get("status")
        val targetsCurrentTurn = hardInterrupt == null || hardInterrupt.mainTurnEpoch == mainTurnEpoch
        if (targetsCurrentTurn && status in setOf("interrupted", "not_interrupted")) {
            // Never let a late result for an older same-session turn
            // erase a newer stream or make its replacement race it.
            streamingController.flushPendingTransition()
            val interruptedStream = _streamingState.value
            sealStreamingMessageIfAny()
            val interruptedMessage =
                interruptedStream.streamingMessage?.let { stream ->
                    _uiState.value.messages.firstOrNull { it.id == stream.id }
                }
            _uiState.update { it.copy(isAgentTyping = false) }
            _streamingState.update {
                interruptedStream.copy(
                    streamingMessage = null,
                    interruptedMessage = interruptedMessage,
                    isThinking = false,
                    thinkingText = "",
                    isReasoning = false,
                )
            }
            streamingController.resetStreaming()
            if (status == "interrupted") addSystemMessage(SystemNotice.SESSION_INTERRUPTED)
            mainTurnBusy = false
        }
        hardInterrupt?.let { tracked ->
            sendPipeline.dispatchHardInterruptReplacement(tracked, status, targetsCurrentTurn)
        }
    }

    private fun handleCommandsCatalogResult(result: Any?) {
        val map = result as? Map<*, *> ?: return
        val catalog = parseCommandCatalog(map)
        if (catalog != null) {
            _uiState.update { it.copy(commandCatalog = catalog) }
        }
    }

    /**
     * Replays a gateway-retained failed turn through the same reducer path as a
     * live terminal `message.complete(status=error)`. The assistant field is
     * the partial display projection; user/transcript fields are never exported
     * as diagnostics, and reducer effects intentionally do not persist it.
     */
    private fun projectRetainedReplyFailure(
        inflight: Map<String, Any?>?,
        runtimeId: String,
    ) {
        if (inflight?.get("status") != "error") return
        val result =
            ChatWsEventReducer.reduceRetainedReplyFailure(_uiState.value, inflight, runtimeId)
        _uiState.value = result.state
        _streamingState.value = result.streamingState
        dispatchReducerEffects(result.effects)
        streamingController.resetStreaming()
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleDispatchResult(result: Any?) {
        val map = result as? Map<*, *> ?: return
        val type = map["type"] as? String ?: return
        when (type) {
            "send" -> {
                val message = map["message"] as? String ?: ""
                submitPrompt(message)
            }

            "exec" -> {
                val output = map["output"] as? String ?: map["message"] as? String ?: ""
                addAssistantMessage(output)
            }

            "skill" -> {
                val message = map["message"] as? String ?: ""
                submitPrompt(message)
            }

            "plugin" -> {
                val output = map["output"] as? String ?: ""
                addAssistantMessage(output)
            }

            "alias" -> {
                val target = map["target"] as? String ?: return
                slashCommandsDelegate.handleSlashCommand(target)
            }

            "prefill" -> {
                val message = map["message"] as? String ?: ""
                val notice = map["notice"] as? String ?: ""
                handlePrefillResult(message, notice)
            }

            else -> {
                val output = map["output"] as? String ?: map.toString()
                addAssistantMessage(output)
            }
        }
    }

    private fun handleRpcError(
        id: String,
        error: Any?,
    ) {
        if (!ownsTrackedResponseReceipt(id) || hasAcceptedTrackedResponseReceipt(id)) {
            sendPipeline.forgetTrackedRequest(id)
            forgetRequest(id)
            return
        }
        val completed = requestTracker.complete(id) ?: return
        val method = completed.method
        val request = completed.request
        val pendingBranch = completed.pendingBranch
        if (request != null && isStaleSessionRequest(request)) {
            sendPipeline.handleStaleRpcError(id, request)
            return
        }
        val errorMsg =
            when (error) {
                is Map<*, *> -> error["message"] as? String ?: error.toString()
                else -> error.toString()
            }

        sendPipeline.handleRpcError(id, method, error)

        if (method == WsMethods.PROMPT_SUBMIT && !mainTurnBusy) {
            // A prompt rejection can arrive before message.start, leaving the
            // UI with only the optimistic typing state. Clear the live tail so
            // a failed generation cannot leave stale dots or reasoning behind.
            sealStreamingMessageIfAny()
            _uiState.update { it.copy(isAgentTyping = mainTurnBusy) }
            _streamingState.update { StreamingState() }
            streamingController.resetStreaming()
        }

        // Session resume failures go through the bounded retry (desktop
        // parity) instead of a one-shot snackbar — the session may be
        // mid-flush on the gateway or the WS may have just rebound, and a
        // brief backoff usually clears it. Persistent failure ends in the
        // explicit error + Retry state.
        if (method == WsMethods.SESSION_RESUME) {
            val sessionId = request?.sessionId ?: _uiState.value.currentSessionId
            if (sessionId != null) {
                val generation = request?.generation ?: sessionGeneration
                if (resumedGeneration == generation) resumedGeneration = -1L
                handleResumeFailure(sessionId, generation, errorMsg)
            }
            return
        }

        if (method == WsMethods.CONFIG_SET) {
            modelSwitchDelegate.handleConfigSetError(id, error)
        }

        if (method == WsMethods.SESSION_CREATE) {
            sendPipeline.onSessionCreateError(errorMsg)
        }

        if (method == WsMethods.SESSION_BRANCH_WHOLE) {
            if (rpcErrorCode(error) == RPC_METHOD_NOT_FOUND && pendingBranch != null &&
                pendingBranch.generation == sessionGeneration
            ) {
                branchWithoutBranchWhole(pendingBranch)
                return
            }
        }

        // Surface error in UI (these are server-pushed RpcError for
        // fire-and-forget RPCs — awaited RPCs handle their own failure
        // via the HermesWsClient.request() deferred).
        _uiState.update {
            it.copy(
                isLoading = false,
                errorMessage = UiText.res(R.string.chat_msg_rpc_error, method, errorMsg),
                resumeError = if (method == WsMethods.SESSION_CREATE) UiText.raw(errorMsg) else it.resumeError,
            )
        }
    }

    private fun isUnknownBranchWhole(event: WsEvent.RpcError): Boolean =
        requestTracker.isBranchWhole(event.id) && rpcErrorCode(event.error) == RPC_METHOD_NOT_FOUND

    private fun rpcErrorCode(error: Any?): Int? =
        (error as? JsonRpcError)?.code ?: (error as? Map<*, *>)?.get("code") as? Int

    /** `session.branch_whole` is unknown to the gateway: it is either newer (`session.mutate`) or older. */
    private fun branchWithoutBranchWhole(request: PendingBranchRequest) {
        val params = request.params
        viewModelScope.launch {
            val branchedId =
                try {
                    SessionMutations(ConnectionRpcCaller(wsClient, suppressErrorEvent = true))
                        .branch(params.sessionId, params.name)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (request.generation != sessionGeneration) return@launch
                    if ((e as? HermesWsClient.HermesRpcException)?.code == RPC_METHOD_NOT_FOUND) {
                        wsClient.send(
                            RpcMethods.SESSION_BRANCH,
                            SessionBranchParams(sessionId = params.sessionId, name = params.name),
                            onSent = { id -> trackSessionRequest(id, WsMethods.SESSION_BRANCH, request.generation) },
                        )
                    } else {
                        val error = UiText.res(R.string.chat_msg_rpc_error, "/branch", e.message.orEmpty())
                        _uiState.update { it.copy(errorMessage = error) }
                    }
                    return@launch
                }
            if (request.generation != sessionGeneration) return@launch
            // The copy is a stored session like any other: opening it subscribes to its events.
            switchSession(branchedId)
            addSystemMessage(SystemNotice.SESSION_BRANCHED, persist = true)
        }
    }

    // ── Send message ─────────────────────────────────────────────────────

    /** Authenticated gateway URL for a host `MEDIA:` path; kept out of the pure mapper (#1337). */
    private fun gatewayMediaUrl(path: String): String? =
        GatewayFileClient.buildMediaUrl(AuthManager.getBaseUrl(), AuthManager.getToken().orEmpty(), path)

    private fun sendScope(): String =
        listOf(
            AuthManager.getBaseUrl(),
            AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
            AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
        ).joinToString("\u001f")

    private fun keepPromptsOfUnstoredChat(provenGone: Boolean = false) =
        sendPipeline.keepPromptsOfUnstoredChat(provenGone)

    private fun publishPendingSends() = sendPipeline.publishPendingSends()

    internal fun expireOutgoingRequest(requestId: String) = sendPipeline.expireOutgoingRequest(requestId)

    private fun markPendingSend(
        messageId: String,
        state: PendingSendState,
    ) = sendPipeline.markPendingSend(messageId, state)

    private fun removePendingSend(messageId: String) = sendPipeline.removePendingSend(messageId)

    private fun releaseUnreferencedSnapshots() = sendPipeline.releaseUnreferencedSnapshots()

    private fun retireReceiptForPersistedTurn(turn: PersistedTurn?) = sendPipeline.retireReceiptForPersistedTurn(turn)

    private fun removeUnconfirmedBubble(messageId: String) = sendPipeline.removeUnconfirmedBubble(messageId)

    private fun drainPendingQueue() = sendPipeline.drainPendingQueue()

    private fun refreshSendReceipts() = sendPipeline.refreshSendReceipts()

    fun discardPendingSend(id: String) = sendPipeline.discardPendingSend(id)

    fun acknowledgePendingSend(id: String) = sendPipeline.acknowledgePendingSend(id)

    fun removeAcknowledgedPendingSend(snapshot: PendingSend) = sendPipeline.removeAcknowledgedPendingSend(snapshot)

    fun sendQueuedNow(id: String) = sendPipeline.sendQueuedNow(id)

    fun sendMessage(
        text: String,
        modeOverride: BusySendMode? = null,
        plainText: Boolean = false,
    ): Boolean = sendPipeline.sendMessage(text, modeOverride, plainText)

    /**
     * Starts the hands-free voice conversation (issue #9). The caller has already obtained the
     * RECORD_AUDIO permission. Replies of this session are spoken while the mode is on.
     */
    fun startVoiceConversation() {
        if (!canSubmitMessage()) {
            _uiState.update { it.copy(errorMessage = VoiceNotice.NotConnected.toUiText()) }
            return
        }
        voiceConversation.start()
    }

    /** Ends the voice conversation: microphone, playback and audio sockets are closed. */
    fun stopVoiceConversation() = voiceConversation.stop()

    /** Panel action: send the utterance now, or interrupt the spoken reply and listen. */
    fun voiceConversationAction() = voiceConversation.tap()

    /** Feeds this session's reply stream to the voice conversation (raw deltas, as the desktop does). */
    private fun forwardToVoiceConversation(event: WsEvent) {
        when (event) {
            is WsEvent.MessageStart -> {
                if (isCurrentSession(event.sessionId)) voiceConversation.onReplyStarted()
            }

            is WsEvent.MessageToken -> {
                if (isCurrentSession(event.sessionId) && _streamingState.value.interruptedMessage == null) {
                    voiceConversation.onReplyDelta(event.token)
                }
            }

            is WsEvent.MessageComplete -> {
                if (isCurrentSession(event.sessionId)) {
                    val failed =
                        replyFailureFromPayload(event.rawPayload, event.text) != null ||
                            GatewayNotice.isInterruptSentinel(event.text)
                    voiceConversation.onReplyCompleted(event.text, failed)
                }
            }

            is WsEvent.MessageDone -> {
                if (isCurrentSession(event.sessionId)) voiceConversation.onReplyCompleted("", failed = false)
            }

            else -> {}
        }
    }

    /** True while a voice-note transcription owns the mic-to-send pipeline. */
    private var voiceNoteTranscriptionInFlight = false

    /**
     * Transcribe a recorded voice note through the dashboard's server-side
     * STT relay (`POST /api/audio/transcribe` — the desktop client's voice
     * path) and submit the transcript as the next message. The profile's
     * configured STT provider answers, not the phone's on-device recognizer.
     *
     * The recording belongs to the session that was active when it was taken:
     * transcription takes long enough for the socket, the profile, or the user
     * to move on, so a transcript that can no longer land in that session or
     * connection/profile scope is preserved in the composer instead of being
     * dropped. Only one transcription runs at a time —
     * [voiceNoteTranscriptionInFlight] keeps every branch below single-flight
     * (review, PR #1250).
     *
     * The clip stays in [VoiceNoteStore] until the server has answered; what is
     * left there is offered again ([retryVoiceNote]).
     */
    fun sendVoiceNote(file: File) {
        val recordedDataScope = AuthManager.currentDataScope()
        val offline = !canSubmitMessage()
        if (voiceNoteTranscriptionInFlight || offline) {
            if (offline) _uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_voice_note_offline)) }
            viewModelScope.launch(ioDispatcher) {
                voiceNoteStore.keep(file, recordedDataScope)
                publishKeptVoiceNotes()
            }
            return
        }
        val recordedSessionId = _uiState.value.currentSessionId
        val recordedRuntimeSessionId = runtimeSessionId
        transcribeVoiceNote(clip = { voiceNoteStore.keep(file, recordedDataScope) }) { transcript ->
            // The recording also belongs to the connection/profile scope it was
            // taken on: both session IDs can still be null/null across a scope
            // switch while a replacement session create is pending, so the data
            // scope is the deciding identity for that window (review, PR #1250).
            deliverVoiceTranscript(
                transcript = transcript,
                recordedSessionId = recordedSessionId,
                recordedRuntimeSessionId = recordedRuntimeSessionId,
                recordedDataScope = recordedDataScope,
            )
        }
    }

    /**
     * Transcribes the oldest kept voice note again. The text goes to the input field instead of being
     * sent: the clip may be old and may belong to another chat.
     */
    fun retryVoiceNote() {
        if (voiceNoteTranscriptionInFlight) return
        if (wsClient.connectionStatus.value != ConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_voice_note_offline)) }
            return
        }
        val scope = AuthManager.currentDataScope()
        transcribeVoiceNote(clip = { voiceNoteStore.list(scope).firstOrNull() }) { transcript ->
            _uiState.update { it.copy(composerTextToRestore = transcript) }
        }
    }

    /** Deletes the kept voice notes of this server and profile. */
    fun discardVoiceNotes() {
        if (voiceNoteTranscriptionInFlight) return
        val scope = AuthManager.currentDataScope()
        viewModelScope.launch(ioDispatcher) {
            voiceNoteStore.list(scope).forEach { it.delete() }
            publishKeptVoiceNotes()
        }
    }

    private fun publishKeptVoiceNotes() {
        val inFlight = voiceNoteInFlight
        val count = voiceNoteStore.list(AuthManager.currentDataScope()).count { it != inFlight }
        _uiState.update { it.copy(keptVoiceNotes = count) }
    }

    private fun transcribeVoiceNote(
        clip: () -> File?,
        deliver: (String) -> Unit,
    ) {
        voiceNoteTranscriptionInFlight = true
        viewModelScope.launch {
            _uiState.update { it.copy(isTranscribingVoiceNote = true) }
            try {
                val file =
                    withContext(ioDispatcher) {
                        clip().also {
                            voiceNoteInFlight = it
                            publishKeptVoiceNotes()
                        }
                    } ?: return@launch
                when (val result = withContext(ioDispatcher) { voiceNoteRepository.transcribe(file) }) {
                    is NetworkResult.Success -> {
                        val transcript = result.data.trim()
                        if (transcript.isEmpty()) {
                            _uiState.update { it.copy(errorMessage = UiText.res(R.string.chat_msg_voice_note_empty)) }
                        } else {
                            deliver(transcript)
                        }
                        withContext(ioDispatcher) { file.delete() }
                    }

                    is NetworkResult.Failure -> {
                        Log.w(TAG, "Voice note transcription failed: ${result.error.message}")
                        _uiState.update {
                            it.copy(
                                errorMessage =
                                    UiText.res(R.string.chat_msg_voice_note_failed, result.error.toUiText()),
                            )
                        }
                    }
                }
            } finally {
                // Always release the single-flight flag and the composer's
                // transcription state, even if a branch above throws.
                voiceNoteTranscriptionInFlight = false
                voiceNoteInFlight = null
                _uiState.update { it.copy(isTranscribingVoiceNote = false) }
                viewModelScope.launch(ioDispatcher) { publishKeptVoiceNotes() }
            }
        }
    }

    /**
     * Submits a transcribed voice note, or keeps the transcript in the input
     * field when it can no longer land where it was recorded. The recording
     * is deleted right after this, so a rejected send restores the text
     * instead of losing it.
     */
    private fun deliverVoiceTranscript(
        transcript: String,
        recordedSessionId: String?,
        recordedRuntimeSessionId: String?,
        recordedDataScope: DataScope?,
    ) {
        val sessionChanged =
            _uiState.value.currentSessionId != recordedSessionId ||
                runtimeSessionId != recordedRuntimeSessionId
        // A connection/profile switch can leave the session IDs null on both
        // sides of the recording (a replacement session create may still be
        // pending), so the data scope is the ownership check that catches
        // that move (review, PR #1250).
        val scopeChanged = AuthManager.currentDataScope() != recordedDataScope
        if (sessionChanged || scopeChanged || !sendMessage(transcript)) {
            _uiState.update {
                it.copy(
                    composerTextToRestore = transcript,
                    errorMessage = UiText.res(R.string.chat_msg_voice_note_unsent),
                )
            }
        }
    }

    private fun canSubmitMessage(): Boolean = sendPipeline.canSubmitMessage()

    private suspend fun prepareTurnCorrelation(storageSessionId: String?) =
        sendPipeline.prepareTurnCorrelation(storageSessionId)

    fun addAttachment(
        uri: String,
        name: String,
        mimeType: String,
        size: Long,
    ) = attachmentsDelegate.addAttachment(uri, name, mimeType, size)

    fun addAttachments(attachments: List<Attachment>) = attachmentsDelegate.addAttachments(attachments)

    /** Send the pending image at [index] at full resolution instead of downscaled. */
    fun setAttachmentSendOriginal(
        index: Int,
        sendOriginal: Boolean,
    ) = attachmentsDelegate.setSendOriginal(index, sendOriginal)

    /** Toggle the user's tapback [emoji] (null clears) on the agent message [messageId]. */
    fun reactToMessage(
        messageId: String,
        emoji: String?,
    ) = reactionsDelegate.react(messageId, emoji)

    fun dismissGatewayNotice(key: String) = noticesDelegate.dismiss(key)

    /** Stages share-sheet content in the composer; the user reviews and sends it. */
    fun stageSharedContent(content: SharedContent) {
        attachmentsDelegate.addAttachments(content.attachments)
        content.text?.let { text ->
            _uiState.update { it.copy(pendingPrefillText = text, pendingPrefillAppends = true) }
        }
    }

    /** Clipboard reads are asynchronous: bind them to this exact session generation and server. */
    internal fun captureAttachmentTarget(): ChatAttachmentTarget? {
        val state = _uiState.value
        val sessionId = state.currentSessionId ?: return null
        // Connection status is combined into public uiState, not written to _uiState.
        if (wsClient.connectionStatus.value != ConnectionStatus.CONNECTED ||
            !state.isSessionReady || timelineDelegate.state.value.isHistorical
        ) {
            return null
        }
        return ChatAttachmentTarget(
            sessionId = sessionId,
            generation = sessionGeneration,
            baseUrl = AuthManager.getBaseUrl(),
            connectionProfileId = AuthManager.getSelectedProfileId(),
            agentProfileId = AuthManager.activeProfileId.value,
        )
    }

    internal fun addPastedAttachments(
        target: ChatAttachmentTarget,
        attachments: List<Attachment>,
    ): Boolean {
        if (captureAttachmentTarget() != target) return false
        attachmentsDelegate.addAttachments(attachments)
        return true
    }

    fun removeAttachment(index: Int) = attachmentsDelegate.removeAttachment(index)

    fun openAttachment(attachment: Attachment) = mediaDelegate.openAttachment(attachment)

    fun saveAttachment(
        attachment: Attachment,
        destination: android.net.Uri,
    ) = mediaDelegate.saveAttachment(attachment, destination)

    fun clearOpenError() {
        _uiState.update { it.copy(openError = null) }
    }

    fun consumeComposerTextRestore() {
        _uiState.update { it.copy(composerTextToRestore = null) }
    }

    fun gatewayPathFor(attachment: Attachment): String = mediaDelegate.gatewayPathFor(attachment)

    fun clearAttachments() = attachmentsDelegate.clearAttachments()

    /**
     * Queue a prompt to run after the current turn (backend contract
     * `prompt.submit` `queued=true` — hermes-agent methods_prompt.py:147,
     * _handle_busy_submit). The gateway then enqueues it as the next turn
     * and NEVER redirects/interrupts the live turn, regardless of
     * `display.busy_input_mode`. Intercepted client-side because the
     * `command.dispatch` `queue` shim only echoes the text back as a plain
     * submit, which loses the queued flag and hijacks the live turn.
     */
    private fun handleQueueCommand(
        command: String,
        userMessage: ChatMessage,
    ) = sendPipeline.handleQueueCommand(command, userMessage)

    // ── Side Questions via /btw (issue #1015) and update from chat (issue #862) ──

    fun dismissBtw() = slashCommandsDelegate.dismissBtw()

    fun submitSideQuestion(question: String) = slashCommandsDelegate.submitSideQuestion(question)

    fun openUpdateConfirm() = slashCommandsDelegate.openUpdateConfirm()

    fun closeUpdateConfirm() = slashCommandsDelegate.closeUpdateConfirm()

    /** Runs the backend update; see [ChatSlashCommandsDelegate.applyUpdate]. */
    fun applyUpdate() = slashCommandsDelegate.applyUpdate()

    /**
     * Submits [text] as a prompt to the current session via WS, without
     * adding a duplicate user message. Used by [handleDispatchResult] when
     * a slash command resolves to a normal user prompt (e.g. `/init` → "Scan this repo").
     */
    private fun submitPrompt(
        text: String,
        queued: Boolean = false,
    ) {
        if (text.isBlank()) return
        val sessionId = runtimeSessionId ?: return
        val storageSessionId = _uiState.value.currentSessionId
        _uiState.update { it.copy(isAgentTyping = true) }
        viewModelScope.launch(ioDispatcher) {
            // A queued prompt runs behind a turn that is already in flight, so
            // no clean lower bound exists for it (see /queue). It stays
            // uncorrelated rather than borrowing the running turn's boundary.
            if (!queued) {
                prepareTurnCorrelation(storageSessionId)
            }
            wsClient.sendMessage(
                sessionId,
                text,
                onSent = { id -> trackRequest(id, WsMethods.PROMPT_SUBMIT) },
                queued = queued,
            )
        }
    }

    /** Record producer order before IO scheduling can invert command and feedback writes. */
    private fun appendLocalTranscriptEvent(
        message: ChatMessage,
        persist: Boolean = true,
    ): ChatMessage = transcriptWriter.append(message, persist)

    /** Tool-display texts in the app's current language, for search and cache prewarming off the UI. */
    private fun toolText(): ToolText = ToolText.of(getApplication<Application>().resources)

    /** Resolves [text] now, for rows that are stored as text (local feedback, progress and subagent logs). */
    private fun localized(text: UiText): String = text.resolve(getApplication<Application>())

    private fun addAssistantMessage(text: UiText) = addAssistantMessage(localized(text))

    private fun addAssistantMessage(text: String) {
        appendLocalTranscriptEvent(
            ChatMessage(
                role = MessageRole.ASSISTANT,
                content = text,
                displayKind = DisplayKind.LOCAL_FEEDBACK,
            ),
        )
    }

    private fun handlePrefillResult(
        message: String,
        notice: String,
    ) {
        val storageSessionId = _uiState.value.currentSessionId
        if (message.isNotBlank()) {
            _uiState.update { it.copy(pendingPrefillText = message) }
        }
        val feedback =
            when {
                notice.isNotBlank() && message.isNotBlank() -> SystemNotice.noticeRewoundTo(notice, message)
                notice.isNotBlank() -> notice
                message.isNotBlank() -> SystemNotice.rewoundTo(message)
                else -> SystemNotice.REWOUND
            }
        if (storageSessionId != null) {
            val generation = sessionGeneration
            viewModelScope.launch {
                withContext(ioDispatcher) {
                    repo.clearMessagesForSession(storageSessionId)
                }
                _uiState.update { it.copy(messages = emptyList()) }
                loadSessionMessages(storageSessionId, generation)
                addSystemMessage(feedback, persist = true)
                fetchContextUsage()
            }
        } else {
            addSystemMessage(feedback, persist = false)
        }
    }

    /**
     * A full checkpoint restore (`rollback.restore` without a file) rewound the gateway's transcript by one turn.
     * Drop the cached rows and reload the history so the chat shows what the server now holds (issue #36).
     */
    fun reloadAfterCheckpointRewind(removed: Int) {
        val storageSessionId = _uiState.value.currentSessionId ?: return
        val generation = sessionGeneration
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repo.clearMessagesForSession(storageSessionId)
            }
            if (!isCurrentSessionRequest(storageSessionId, generation)) return@launch
            _uiState.update { it.copy(messages = emptyList()) }
            hydratedGeneration = -1L
            loadSessionMessages(storageSessionId, generation).join()
            if (!isCurrentSessionRequest(storageSessionId, generation)) return@launch
            if (removed > 0) addAssistantMessage(UiText.plural(R.plurals.chat_msg_checkpoint_rewound, removed))
            fetchContextUsage()
        }
    }

    fun consumePendingPrefill() {
        _uiState.update { it.copy(pendingPrefillText = null, pendingPrefillAppends = false) }
    }

    // ── Session management ───────────────────────────────────────────────

    fun interruptSession() {
        val sessionId = runtimeSessionId ?: return
        _uiState.value.currentSessionId?.let { storageId ->
            sendStore.park(sendScope(), storageId)
            publishPendingSends()
        }
        viewModelScope.launch(ioDispatcher) {
            wsClient.send(
                RpcMethods.SESSION_INTERRUPT,
                SessionInterruptParams(sessionId),
                onSent = { id -> trackRequest(id, WsMethods.SESSION_INTERRUPT) },
            )
        }
    }

    /**
     * `/stop`, matching the desktop app: interrupt the active turn (same path as the composer Stop button), then
     * kill every background process via `process.stop`. The button stays interrupt-only.
     */
    private fun stopSessionAndProcesses() {
        interruptSession()
        viewModelScope.launch(ioDispatcher) {
            val message =
                try {
                    val killed = wsClient.call(RpcMethods.PROCESS_STOP, ProcessStopParams).killed ?: 0
                    when {
                        killed > 0 -> SystemNotice.stoppedBackgroundProcesses(killed)
                        else -> SystemNotice.NO_BACKGROUND_PROCESSES
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    SystemNotice.stopBackgroundProcessesFailed(e.message ?: e.javaClass.simpleName)
                }
            addSystemMessage(message)
        }
    }

    /**
     * Send course-correction guidance to one live subagent via `subagent.steer` (issue #1030).
     * Hermes queues the text into the child itself; the parent turn is not disturbed.
     */
    fun steerSubagent(
        indicator: SubagentIndicator,
        message: String,
    ) {
        val trimmed = message.trim()
        if (trimmed.isBlank()) return
        val sessionId = runtimeSessionId ?: return
        val subagentId = indicator.subagentId?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch(ioDispatcher) {
            try {
                val result =
                    wsClient.call(RpcMethods.SUBAGENT_STEER, SubagentSteerParams(sessionId, subagentId, trimmed))
                if (result.queued) {
                    appendSubagentLog(
                        subagentId,
                        SubagentLogLine(
                            text = localized(UiText.res(R.string.chat_msg_subagent_course_correction, trimmed)),
                            isSummary = true,
                        ),
                        status = "steered",
                    )
                } else {
                    appendSubagentLog(
                        subagentId,
                        SubagentLogLine(
                            text = localized(UiText.res(R.string.chat_msg_subagent_steer_rejected)),
                            isError = true,
                        ),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                appendSubagentControlFailure(subagentId, e)
            }
        }
    }

    /**
     * Stop one live subagent early via `subagent.interrupt` (issue #1030). Only the child is
     * interrupted; `found = false` means it had already finished.
     */
    fun stopSubagent(indicator: SubagentIndicator) {
        val sessionId = runtimeSessionId ?: return
        val subagentId = indicator.subagentId?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch(ioDispatcher) {
            try {
                val result = wsClient.call(RpcMethods.SUBAGENT_INTERRUPT, SubagentTailParams(sessionId, subagentId))
                if (result.found) {
                    appendSubagentLog(
                        subagentId,
                        SubagentLogLine(
                            text = localized(UiText.res(R.string.chat_msg_subagent_stopped)),
                            isError = true,
                        ),
                        status = "cancelled",
                    )
                } else {
                    appendSubagentLog(
                        subagentId,
                        SubagentLogLine(text = localized(UiText.res(R.string.chat_msg_subagent_already_finished))),
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                appendSubagentControlFailure(subagentId, e)
            }
        }
    }

    private fun appendSubagentControlFailure(
        subagentId: String,
        error: Exception,
    ) {
        appendSubagentLog(
            subagentId,
            SubagentLogLine(
                text =
                    localized(
                        UiText.res(
                            R.string.chat_msg_subagent_control_failed,
                            error.message ?: error.javaClass.simpleName,
                        ),
                    ),
                isError = true,
            ),
        )
    }

    /** Appends [line] to the indicator of [subagentId] (and sets [status] when given); no-op if it is gone. */
    private fun appendSubagentLog(
        subagentId: String,
        line: SubagentLogLine,
        status: String? = null,
    ) {
        _uiState.update { current ->
            current.copy(
                subagentIndicators =
                    current.subagentIndicators.map { ind ->
                        if (ind.subagentId == subagentId) {
                            ind.copy(status = status ?: ind.status, logs = (ind.logs + line).takeLast(30))
                        } else {
                            ind
                        }
                    },
            )
        }
    }

    fun hydrateSubagents(sessionId: String? = null) {
        subagentsDelegate.hydrateSubagents(sessionId ?: sessionContext.effectiveSessionId)
    }

    /** Adaptive `process.list` polling while the chat is visible; returns only when cancelled. */
    suspend fun pollBackgroundProcesses() {
        processesDelegate.pollWhileVisible()
    }

    fun killBackgroundProcess(processId: String) {
        processesDelegate.kill(processId)
    }

    fun toggleSubagentTranscript(subagentId: String) {
        subagentsDelegate.toggleSubagentTranscript(subagentId)
    }

    fun retrySubagentTranscript() {
        subagentsDelegate.retryTranscript()
    }

    fun closeSubagentTranscript() {
        subagentsDelegate.closeSubagentTranscript()
    }

    /** Opens a fresh chat; with a [project] it runs in that project's folder (#1527). */
    fun startNewChat(project: ProjectInfo?) {
        createNewSession(project = project?.takeIf { it.launchCwd != null })
    }

    /** Loads the projects the picker offers; an unreachable or older gateway leaves it empty (no picker). */
    fun loadStartableProjects() {
        viewModelScope.launch(ioDispatcher) {
            val projects = projectsSource.fetchProjects()?.startable() ?: return@launch
            _uiState.update { it.copy(startableProjects = projects) }
        }
    }

    /**
     * Picks (or clears) the project of a chat that has not been prompted yet. The cwd is bound when the
     * gateway session is minted, so the unprompted session is re-minted; once a message exists it is locked.
     */
    fun selectStagedProject(project: ProjectInfo?) {
        val state = _uiState.value
        if (state.hasConversation || sessionHasServerPresence) return
        if (state.stagedProject?.id == project?.id) return
        remintUnpromptedSession(project)
    }

    /**
     * Replaces the gateway session of a chat that was never prompted. The user still sees the same
     * chat, so staged attachments and a first prompt that was never submitted go back to the composer.
     */
    private fun remintUnpromptedSession(project: ProjectInfo?) {
        val unsent = sendPipeline.takePendingInitialPrompt()
        val attachments = unsent?.attachments.orEmpty() + _uiState.value.pendingAttachments
        createNewSession(setLoading = false, project = project)
        _uiState.update { state ->
            state.copy(
                pendingAttachments = attachments,
                composerTextToRestore = unsent?.text,
                errorMessage =
                    if (unsent != null) UiText.res(R.string.chat_msg_first_prompt_unsent) else state.errorMessage,
            )
        }
    }

    fun createNewSession(
        setLoading: Boolean = true,
        project: ProjectInfo? = null,
    ) {
        keepPromptsOfUnstoredChat()
        // A fresh create has no persisted row until the first prompt.
        sessionHasServerPresence = false
        val generation = resetSessionState(sessionId = null, title = DEFAULT_CHAT_TITLE, isLoading = setLoading)
        val cwd = project?.launchCwd
        _uiState.update { it.copy(stagedProject = project.takeIf { cwd != null }) }
        viewModelScope.launch(ioDispatcher) {
            wsClient.send(
                RpcMethods.SESSION_CREATE,
                SessionCreateParams(
                    source = DESKTOP_SESSION_SOURCE,
                    cwd = cwd,
                    cwdExplicit = if (cwd != null) true else null,
                ),
                onSent = { id -> trackSessionRequest(id, WsMethods.SESSION_CREATE, generation) },
            )
        }
        // B7 safety timeout: clear loading state if RPC response never arrives
        val loadingTimeoutMs = timing.sessionCreateLoadingTimeoutMs
        if (setLoading && loadingTimeoutMs != null) {
            viewModelScope.launch {
                delay(loadingTimeoutMs)
                // Only clear if no newer session creation has started — prevents a
                // stale timeout from wiping the loading flag of a subsequent request.
                if (generation == sessionGeneration && _uiState.value.isLoading) {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    /** Flushes UI-only refreshes that were deferred while the app was backgrounded. */
    fun onForegroundResume() {
        if (!deferredForegroundRefresh || !isAppInForeground()) return
        deferredForegroundRefresh = false
        if (wsClient.isConnected) {
            loadSessions()
            fetchContextUsage()
            val currentId = _uiState.value.currentSessionId
            if (currentId != null && !_uiState.value.isSessionReady) {
                resumeSession(currentId, sessionGeneration)
            }
        } else {
            connectWebSocket(setLoading = false)
        }
    }

    fun loadSessions() {
        viewModelScope.launch(ioDispatcher) {
            wsClient.send(
                RpcMethods.SESSION_LIST,
                SessionListParams,
                onSent = { id -> trackRequest(id, WsMethods.SESSION_LIST) },
            )
        }
    }

    private fun fetchCommandCatalog() {
        viewModelScope.launch(ioDispatcher) {
            wsClient.send(
                RpcMethods.COMMANDS_CATALOG,
                CommandsCatalogParams,
                onSent = { id -> trackRequest(id, WsMethods.COMMANDS_CATALOG) },
            )
        }
    }

    fun refreshCurrentSession() {
        val sessionId = _uiState.value.currentSessionId ?: return
        // No server-side copy yet (created but never prompted): the REST
        // transcript 404s and would burn the resume retry budget for nothing.
        if (!sessionHasServerPresence) return
        loadSessionMessages(sessionId, sessionGeneration)
    }

    fun refreshSettings() {
        _uiState.update { state ->
            state.copy(
                typingEffectEnabled = AuthManager.isTypingEffectEnabled(),
                busySendMode = AuthManager.getBusySendMode(),
                typingEffectDelayMs = AuthManager.getTypingEffectDelayMs(),
                messageStatsEnabled = AuthManager.isMessageStatsEnabled(),
                showUserMessageTokens = AuthManager.isUserMessageTokensEnabled(),
                showAssistantMessageTokens = AuthManager.isAssistantMessageTokensEnabled(),
                showTokensPerSecond = AuthManager.isTokensPerSecondEnabled(),
                showModelProvider = AuthManager.isModelProviderShown(),
            )
        }
        publishPendingSends()
    }

    /**
     * Fetch the real per-turn tool-call budget (`agent.max_turns` — falling back
     * to the legacy top-level `max_turns`) from GET /api/config so the chat's
     * tool-call dividers can render `count/max` against the actual backend
     * limit. Never hardcoded. Null on failure — the divider degrades to a
     * bare count.
     */
    private fun refreshMaxToolCallsPerTurn() {
        viewModelScope.launch(ioDispatcher) {
            try {
                val response = ApiClient.hermesApi.getConfig()
                if (!response.isSuccessful) return@launch
                val config = response.body() ?: return@launch
                val agent = config["agent"] as? JsonObject
                val max =
                    (agent?.get("max_turns")?.jsonPrimitive?.intOrNull)
                        ?: config["max_turns"]?.jsonPrimitive?.intOrNull
                if (max != null && max > 0) {
                    _uiState.update { it.copy(maxToolCallsPerTurn = max) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch max tool calls per turn", e)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseCommandCatalog(map: Map<*, *>): CommandCatalog? =
        try {
            val jsonElement = map.toJsonElement()
            OkHttpProvider.json.decodeFromJsonElement<CommandCatalog>(jsonElement)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse command catalog", e)
            null
        }

    // ── In-session model picker (issue #589) ─────────────────────────────

    fun openModelPicker() = modelSwitchDelegate.openModelPicker()

    fun refreshModelOptions() = modelSwitchDelegate.refreshModelOptions()

    fun closeModelPicker() = modelSwitchDelegate.closeModelPicker()

    fun togglePinModel(
        providerSlug: String,
        modelName: String,
    ) = modelSwitchDelegate.togglePinModel(providerSlug, modelName)

    fun sendSlashModel(
        provider: String,
        model: String,
    ) = modelSwitchDelegate.sendSlashModel(provider, model)

    fun dismissModelSwitchConfirm() = modelSwitchDelegate.dismissModelSwitchConfirm()

    fun confirmModelSwitchExpensive() = modelSwitchDelegate.confirmModelSwitchExpensive()

    fun setReasoningLevel(level: String?) = modelSwitchDelegate.setReasoningLevel(level)

    fun toggleFastMode() = modelSwitchDelegate.toggleFastMode()

    fun getModelCapabilities(
        providerSlug: String,
        modelName: String,
    ): ModelCapabilities? = modelSwitchDelegate.getModelCapabilities(providerSlug, modelName)

    fun getCurrentModelCapabilities(): ModelCapabilities? = modelSwitchDelegate.getCurrentModelCapabilities()

    fun openTimeline() = timelineDelegate.openTimeline()

    fun closeTimeline() = timelineDelegate.closeTimeline()

    fun retryTimeline() = timelineDelegate.retryTimeline()

    fun loadMoreTimeline() = timelineDelegate.loadMoreTimeline()

    fun jumpToTimelineEntry(rowId: Int) = timelineDelegate.jumpToTimelineEntry(rowId)

    fun returnToLatestMessages() = timelineDelegate.returnToLatestMessages()

    fun switchSession(sessionId: String) {
        if (sessionId == _uiState.value.currentSessionId) return

        keepPromptsOfUnstoredChat()
        // The id came from the gateway's own session list / picker — its row
        // is expected to exist, so resume it optimistically on reconnect even
        // before the REST page confirms (a transient 500 must not strand the
        // user on an un-resumable session). Only VM-created (never prompted)
        // sessions stay unconfirmed: see createNewSession.
        sessionHasServerPresence = true
        sessionGoneRecoveryInFlight = false
        pendingGoneSessionNotice = false
        val title =
            _uiState.value.sessions
                .find { it.id == sessionId }
                ?.title ?: DEFAULT_CHAT_TITLE
        val generation = resetSessionState(sessionId, title, isLoading = true)
        AuthManager.setLastOpenedSessionId(sessionId)
        viewModelScope.launch {
            // Warm-cache fast-path (desktop parity): paint the cached Room
            // transcript immediately so the screen never sits blank, then load
            // the fresh server transcript in parallel. If the cache is empty
            // the spinner stays up until the server page lands.
            loadCachedMessages(sessionId, generation)
            // Resume the selected desktop session and hydrate its transcript.
            resumeSession(sessionId, generation)
            loadSessions()
        }
    }

    private fun resetTimelineState() {
        timelineDelegate.reset()
        historyCoordinator.resetReceiptLookup()
    }

    private fun loadCachedMessages(
        sessionId: String,
        generation: Long,
    ): Job = historyCoordinator.loadCachedMessages(sessionId, generation)

    private fun loadSessionMessages(
        sessionId: String,
        generation: Long,
    ): Job = historyCoordinator.loadSessionMessages(sessionId, generation)

    // ── Session resume recovery (desktop parity) ─────────────────────────

    /**
     * Persists the in-flight streaming message as-is (isStreaming=false) so an
     * interrupted turn keeps the text the user already saw on screen. No-op
     * when there is no streaming content/reasoning to save. (Issue #842
     * follow-up: replaces the old tool.start orphan seal — the streaming
     * message now survives tool calls, so interrupts are the only path that
     * would otherwise drop the partial text.)
     */
    private fun sealStreamingMessageIfAny() {
        val streaming = _streamingState.value.streamingMessage ?: return
        if (streaming.content.isBlank() && streaming.reasoningText.isBlank()) return
        val finalized =
            streaming.copy(
                isStreaming = false,
                finishTimestamp = System.currentTimeMillis(),
            )
        _uiState.update { it.copy(messages = (it.messages + finalized).dedupeById()) }
        val sid = _uiState.value.currentSessionId
        if (sid != null) {
            viewModelScope.launch(ioDispatcher) {
                repo.persistMessage(finalized, sid)
            }
        }
    }

    private fun resetSessionState(
        sessionId: String?,
        title: String,
        isLoading: Boolean,
    ): Long {
        val generation = sessionContext.invalidate()
        noticesDelegate.reset()
        // A slow drain belongs to the old session and must not block the resumed queue.
        sendPipeline.onSessionReset()
        connectionOperationDelegate.reset()
        mainTurnBusy = false
        lastMainCompletionAt = 0L
        cancelResumeRetry()
        contextUsageDelegate.reset()
        atContextDelegate.reset()
        modelSwitchDelegate.reset()
        compressionDelegate.clearPendingCompression()
        resumedGeneration = -1L
        runtimeSessionId = null
        ActiveSessionHolder.clear()
        historyCoordinator.resetOnSessionReset()
        timelineDelegate.reset()
        streamingController.resetStreaming()
        _streamingState.value = StreamingState()
        _uiState.update {
            it.copy(
                messages = emptyList(),
                isSessionReady = false,
                currentSessionId = sessionId,
                chatGeneration = generation,
                startedAsNewChat = sessionId == null,
                chatTitle = title,
                isAgentTyping = false,
                isSending = false,
                isThinking = false,
                thinkingText = "",
                isLoading = isLoading,
                isLoadingOlder = false,
                hasOlderMessages = false,
                streamingMessage = null,
                errorMessage = null,
                replyFailure = null,
                replyFailureProjection = null,
                openError = null,
                clarifyRequest = null,
                sudoPrompt = null,
                secretPrompt = null,
                vaultUnlockPrompt = null,
                vaultSaveLoginPrompt = null,
                vaultCodePrompt = null,
                showSessionPicker = false,
                showModelPicker = false,
                modelPickerLoading = false,
                modelSwitchConfirmMessage = null,
                currentSessionModel = null,
                currentModelCapabilities = null,
                reasoningLevel = null,
                reasoningWireLevel = null,
                pendingReasoningLevel = null,
                fastMode = false,
                isFastModeChanging = false,
                terminalBackend = null,
                usedContextTokens = null,
                fullContextTokens = null,
                contextBreakdown = null,
                compressionCount = null,
                sessionUsage = null,
                // #1433: compaction state belongs to the session being left.
                isCompressing = false,
                compressionStatus = null,
                pendingAttachments = emptyList(),
                composerTextToRestore = null,
                reactionKind = null,
                subagentIndicators = emptyList(),
                todos = emptyList(),
                todosHydrated = false,
                backgroundProcesses = emptyList(),
                killingProcessId = null,
                resumeError = null,
                isResumeRetrying = false,
                pendingPrefillText = null,
                pendingPrefillAppends = false,
                stagedProject = null,
            )
        }
        publishPendingSends()
        return generation
    }

    private fun resumeSession(
        sessionId: String,
        generation: Long,
    ) {
        resumedGeneration = -1L
        hydratedGeneration = -1L
        _uiState.update { it.copy(isSessionReady = false) }
        val requestSequence = ++resumeRequestSequence
        activeResumeRequestSequence = requestSequence
        val connectionCheckpoint = connectionOperationDelegate.resumeCheckpoint()
        val profile = AuthManager.activeProfileId.value
        val params =
            SessionResumeParams(
                sessionId = sessionId,
                source = DESKTOP_SESSION_SOURCE,
                omitMessages = true,
                profile = profile?.takeIf { it.isNotBlank() },
            )
        viewModelScope.launch(ioDispatcher) {
            wsClient.send(
                RpcMethods.SESSION_RESUME,
                params,
                onSent = { id ->
                    trackSessionRequest(
                        id = id,
                        method = WsMethods.SESSION_RESUME,
                        generation = generation,
                        resumeSequence = requestSequence,
                        sessionId = sessionId,
                        connectionCheckpoint = connectionCheckpoint,
                    )
                },
            )
        }
        loadSessionMessages(sessionId, generation)
    }

    private fun cancelResumeRetry() {
        resumeRetryJob?.cancel()
        resumeRetryJob = null
        resumeRetrySessionId = null
        resumeRetryAttempt = 0
    }

    private fun finishResumeWhenHydrated(generation: Long) {
        if (generation != sessionGeneration ||
            resumedGeneration != generation ||
            hydratedGeneration != generation
        ) {
            return
        }
        cancelResumeRetry()
        _uiState.update {
            it.copy(
                isLoading = false,
                isResumeRetrying = false,
                resumeError = null,
                errorMessage = null,
                isSessionReady = runtimeSessionId != null,
            )
        }
        drainPendingQueue()
    }

    private fun resumeRetryDelayMs(attempt: Int): Long =
        minOf(RESUME_RETRY_MAX_MS, RESUME_RETRY_BASE_MS * (1L shl attempt))

    /**
     * Bounded auto-retry for a failed session resume (mirrors the desktop's
     * use-route-resume). A failed resume — gateway RPC reject or REST
     * transcript failure — retries with exponential backoff (1s→2s→4s→8s),
     * capped at [MAX_RESUME_RETRIES]. After exhaustion the UI gets an
     * explicit error + manual Retry ([retryResumeSession]) instead of an
     * infinite spinner.
     *
     * Failures that PROVE the session is gone server-side — the resume RPC's
     * 4007 "session not found" (DB miss) and the REST transcript's 404 — are
     * terminal: retrying can never succeed, so they recover immediately with
     * a fresh chat ([recoverGoneSession]) instead of burning the budget.
     */

    private fun isDefinitiveSessionGone(message: String): Boolean =
        message.contains("session not found", ignoreCase = true) ||
            message.contains("404", ignoreCase = true)

    /**
     * The gateway definitively has no row for this session. Recover by
     * starting a fresh chat instead of dead-ending on a Retry button that
     * re-sends the same doomed key (the pre-fix behavior: 4007 popup whose
     * Retry never fixed anything). Dedupe: the WS reject and the REST 404 for
     * the same resume land close together — the first recovery switches
     * currentSessionId (on the create result), so a second call no-ops on the
     * sessionId guard; [sessionGoneRecoveryInFlight] closes the window before
     * that result lands.
     */
    private fun recoverGoneSession(sessionId: String) {
        if (_uiState.value.currentSessionId != sessionId) return
        if (sessionGoneRecoveryInFlight) return
        // A chat the gateway never stored has no transcript worth keeping, only its unsent prompt.
        if (_uiState.value.messages.isNotEmpty() && sessionHasServerPresence) {
            cancelResumeRetry()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isResumeRetrying = false,
                    resumeError = UiText.res(R.string.chat_msg_session_not_found_cached),
                )
            }
            return
        }
        sessionGoneRecoveryInFlight = true
        cancelResumeRetry()
        if (AuthManager.getLastOpenedSessionId() == sessionId) {
            AuthManager.clearLastOpenedSessionId()
        }
        _uiState.update {
            it.copy(
                isLoading = false,
                isResumeRetrying = false,
                resumeError = null,
            )
        }
        // createNewSession() clears messages immediately — queue the notice
        // until its result lands so the user actually sees it.
        pendingGoneSessionNotice = true
        keepPromptsOfUnstoredChat(provenGone = true)
        createNewSession(setLoading = false)
    }

    /**
     * Issue #1463: the gateway reclaimed a live runtime (broadcast to every client). Invalidate ONLY the runtime
     * this chat is bound to: the event must name it explicitly, and a stored id alone never matches, so a newer
     * runtime already resumed for the same conversation survives a late reclaim. History, drafts and pending-send
     * receipts are kept; the existing resume error + Retry ([retryResumeSession]) rebinds the stored session.
     */
    private fun handleSessionReclaimed(event: WsEvent.SessionReclaimed) {
        val boundRuntime = runtimeSessionId ?: return
        if (event.sessionId != boundRuntime) return
        val current = _uiState.value.currentSessionId
        if (event.storedSessionId != null && current != null && event.storedSessionId != current) return
        mainTurnBusy = false
        runtimeSessionId = null
        ActiveSessionHolder.clear()
        resumedGeneration = -1L
        hydratedGeneration = -1L
        activeResumeRequestSequence = ++resumeRequestSequence
        // Late results/errors tied to the reclaimed runtime are rejected as stale.
        sessionContext.invalidate()
        sendPipeline.cancelQueueDrain()
        cancelResumeRetry()
        _uiState.update {
            it.copy(
                isSessionReady = false,
                isLoading = false,
                isAgentTyping = false,
                isThinking = false,
                isResumeRetrying = false,
                resumeError = UiText.res(R.string.chat_msg_session_reclaimed),
            )
        }
    }

    /**
     * [errorMessage] is the raw failure text the recovery logic inspects (e.g. "session not found");
     * [displayMessage] is what the Retry overlay shows (defaults to the raw server text).
     */
    private fun handleResumeFailure(
        sessionId: String,
        generation: Long,
        errorMessage: String,
        displayMessage: UiText = UiText.raw(errorMessage),
    ) {
        // Only handle if still on this session.
        if (!isCurrentSessionRequest(sessionId, generation)) return
        _uiState.update { it.copy(errorMessage = null, isSessionReady = false) }

        // New session → reset the counter for a fresh backoff cycle.
        if (resumeRetrySessionId != sessionId) {
            resumeRetrySessionId = sessionId
            resumeRetryAttempt = 0
        }

        // A definitive "session not found" (4007 RPC / 404 REST) is permanent:
        // no backoff will fix it — recover with a fresh chat right away.
        if (isDefinitiveSessionGone(errorMessage)) {
            recoverGoneSession(sessionId)
            return
        }

        if (resumeRetryAttempt >= MAX_RESUME_RETRIES) {
            // Exhausted — surface the error + manual Retry affordance.
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isResumeRetrying = false,
                    resumeError = displayMessage,
                    errorMessage = null,
                )
            }
            return
        }

        // A WS RPC reject and the REST transcript failure for the same resume
        // land close together — treat them as ONE failure: if a retry is
        // already armed for this session, don't double-count or re-schedule.
        if (resumeRetrySessionId == sessionId && resumeRetryJob?.isActive == true) {
            return
        }

        val delayMs = resumeRetryDelayMs(resumeRetryAttempt)
        resumeRetryAttempt++

        _uiState.update {
            it.copy(
                isLoading = false,
                isResumeRetrying = true,
                resumeError = null,
                errorMessage = null,
            )
        }

        resumeRetryJob?.cancel()
        resumeRetryJob =
            viewModelScope.launch {
                delay(delayMs)
                // Re-check liveness at fire time: the user may have switched
                // sessions or the gateway may have reconnected meanwhile.
                if (!isCurrentSessionRequest(sessionId, generation)) return@launch

                _uiState.update { it.copy(isResumeRetrying = false) }
                if (_uiState.value.messages.isEmpty()) {
                    _uiState.update { it.copy(isLoading = true) }
                }
                // Retry the full resume: rebind the runtime via WS + refresh
                // the transcript via REST. Both are idempotent.
                resumeSession(sessionId, generation)
            }
    }

    /**
     * Manual retry after the bounded auto-retry exhausted. Clears the
     * exhausted latch and starts a fresh backoff cycle (mirrors the desktop's
     * resumeSession: reconnect / reselect / Retry all reset the counter).
     */
    fun retryResumeSession() {
        val sessionId = _uiState.value.currentSessionId
        if (sessionId == null) {
            createNewSession()
            return
        }
        val generation = sessionGeneration
        cancelResumeRetry()
        _uiState.update {
            it.copy(
                resumeError = null,
                isResumeRetrying = false,
                isLoading = true,
            )
        }
        resumeSession(sessionId, generation)
    }

    fun loadOlderMessages() = historyCoordinator.loadOlderMessages()

    fun syncCurrentSession() = historyCoordinator.syncCurrentSession()

    internal fun onModelSwitchInitiated() {
        contextUsageDelegate.onModelSwitchInitiated()
    }

    internal fun isMatchingModel(
        currentModel: String?,
        info: io.wutz.apollo.data.model.ModelInfoResponse?,
    ): Boolean = contextUsageDelegate.isMatchingModel(currentModel, info)

    internal fun isMatchingRpcModel(
        currentModel: String?,
        rpcModel: String?,
    ): Boolean = contextUsageDelegate.isMatchingRpcModel(currentModel, rpcModel)

    /** Refresh the context meter; see [ChatContextUsageDelegate.fetchContextUsage]. */
    fun fetchContextUsage(skipRestFallback: Boolean = false) {
        contextUsageDelegate.fetchContextUsage(skipRestFallback)
    }

    // ── UI actions ───────────────────────────────────────────────────────

    /**
     * Dismiss the active clarify prompt and reject it (tell the agent no answer
     * was given).
     *
     * The backend's clarify tool blocks the agent thread waiting for a response
     * (CLI timeout is 120s). A silent dismiss would leave the agent hanging
     * until that timeout, so we send an empty result frame for new gateways or
     * the legacy cancel sentinel for old notification-based gateways.
     *
     * This is a *reject*, not an instruction to proceed — the agent is told no
     * answer was provided and should re-ask or back off, NOT charge ahead.
     *
     * Unlike [respondToClarify] we do NOT append a user chat bubble: a dismiss
     * is not something the user typed, so faking a USER message would be
     * dishonest. We instead surface a short SYSTEM note so the dismissal is
     * visible in the transcript.
     */
    fun dismissClarify() {
        val sessionId = sessionContext.effectiveSessionId ?: return
        val clarify = _uiState.value.clarifyRequest
        val clarifyId = clarify?.clarifyId
        val serverRequestId = clarify?.serverRequestId
        // Raw batch questions (non-empty only for true batch payloads).
        // Legacy singles keep questions empty and rely on questionId (nullable).
        val isBatch = !clarify?.questions.isNullOrEmpty()
        val displayQuestions = clarify?.resolvedQuestions.orEmpty()
        _uiState.update { it.copy(clarifyRequest = null) }

        addSystemMessage(SystemNotice.CLARIFY_DISMISSED, persist = true)

        viewModelScope.launch(ioDispatcher) {
            if (serverRequestId != null) {
                wsClient.respondToServerRequest(serverRequestId, buildJsonObject {})
                return@launch
            }
            if (isBatch) {
                // Send dismissal for every question in the batch
                for (q in displayQuestions) {
                    val params =
                        mutableMapOf<String, Any>(
                            "session_id" to sessionId,
                            "response" to CLARIFY_DISMISS_RESPONSE,
                            "answer" to CLARIFY_DISMISS_RESPONSE,
                            "question_id" to q.qid,
                        )
                    if (clarifyId != null) {
                        params["clarify_id"] = clarifyId
                        params["request_id"] = clarifyId
                    }
                    wsClient.send(
                        method = WsMethods.CLARIFY_RESPOND,
                        params = params,
                        onSent = { id -> trackRequest(id, WsMethods.CLARIFY_RESPOND) },
                    )
                }
            } else {
                // Legacy: only send question_id when the original payload had one.
                val questionId = clarify?.questionId
                val params =
                    mutableMapOf<String, Any>(
                        "session_id" to sessionId,
                        "response" to CLARIFY_DISMISS_RESPONSE,
                        "answer" to CLARIFY_DISMISS_RESPONSE,
                    )
                if (clarifyId != null) {
                    params["clarify_id"] = clarifyId
                    params["request_id"] = clarifyId
                }
                if (questionId != null) {
                    params["question_id"] = questionId
                }
                wsClient.send(
                    method = WsMethods.CLARIFY_RESPOND,
                    params = params,
                    onSent = { id -> trackRequest(id, WsMethods.CLARIFY_RESPOND) },
                )
            }
        }
    }

    fun respondToClarify(option: String) = clarifyDelegate.respondToClarify(option)

    fun respondToClarifyBatch(
        answers: Map<String, String>,
        singleFallbackAnswer: String? = null,
    ) = clarifyDelegate.respondToClarifyBatch(answers, singleFallbackAnswer)

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearBackgroundComplete() {
        _uiState.update { it.copy(backgroundCompleteMessage = null) }
    }

    /** Consume the /resume · /history navigation request (issue #864). */
    fun consumeOpenHistoryRequest() {
        _uiState.update { it.copy(openHistoryRequested = false) }
    }

    // ── Approval flow ───────────────────────────────────────────────────

    fun respondToApproval(
        action: String,
        messageId: String? = null,
    ) = approvalsDelegate.respondToApproval(action, messageId)

    // ── Sudo / secret prompt flow (issue #524) ──────────────────────────

    fun dismissSudo() = credentialPromptsDelegate.dismissSudo()

    fun dismissSecret() = credentialPromptsDelegate.dismissSecret()

    fun respondToSudo(password: String) = credentialPromptsDelegate.respondToSudo(password)

    fun respondToSecret(value: String) = credentialPromptsDelegate.respondToSecret(value)

    // ── Vault prompt flow (issue #1090) ──────────────────────────────────

    fun dismissVaultUnlock() = credentialPromptsDelegate.dismissVaultUnlock()

    fun respondToVaultUnlock(password: String) = credentialPromptsDelegate.respondToVaultUnlock(password)

    fun dismissVaultSaveLogin() = credentialPromptsDelegate.dismissVaultSaveLogin()

    fun respondToVaultSaveLogin(
        identifier: String,
        password: String,
    ) = credentialPromptsDelegate.respondToVaultSaveLogin(identifier, password)

    fun dismissVaultCode() = credentialPromptsDelegate.dismissVaultCode()

    fun respondToVaultCode(code: String) = credentialPromptsDelegate.respondToVaultCode(code)

    fun reconnect() {
        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
            )
        }
        viewModelScope.launch(ioDispatcher) {
            wsClient.rejectAllPending()
            wsClient.disconnect()
        }
        viewModelScope.launch {
            delay(500)
            connectWebSocket(setLoading = true)
        }
    }

    fun relogin(
        username: String,
        password: String,
        onResult: (Boolean, UiText?) -> Unit,
    ) {
        viewModelScope.launch {
            val error = reloginAuthenticator.relogin(username, password)
            onResult(error == null, error)
            if (error == null) reconnect()
        }
    }

    private fun addSystemMessage(
        text: String,
        persist: Boolean = false,
    ) {
        val msg = ChatMessage(role = MessageRole.SYSTEM, content = text)
        val sessionId = _uiState.value.currentSessionId

        _uiState.update { it.copy(messages = it.messages + msg) }

        // Persist — OUTSIDE update{}
        if (persist && sessionId != null) {
            viewModelScope.launch(ioDispatcher) {
                repo.persistMessage(msg, sessionId)
            }
        }
    }

    // ── Pending request tracking ─────────────────────────────────────────

    private fun trackRequest(
        id: String,
        method: String,
    ) = requestTracker.track(id, method)

    private fun trackSessionRequest(
        id: String,
        method: String,
        generation: Long,
        resumeSequence: Long = 0L,
        sessionId: String? = null,
        connectionCheckpoint: ConnectionResumeCheckpoint? = null,
        receiptScope: String? = null,
        receiptAttempt: Int? = null,
    ) = requestTracker.trackSession(
        id,
        method,
        generation,
        resumeSequence,
        sessionId,
        connectionCheckpoint,
        receiptScope,
        receiptAttempt,
    )

    private fun isCurrentSessionRequest(
        sessionId: String,
        generation: Long,
    ): Boolean = requestTracker.isCurrentSessionRequest(sessionId, generation)

    private fun isStaleSessionRequest(id: String): Boolean = requestTracker.isStale(id)

    private fun isStaleSessionRequest(request: SessionRequest): Boolean = requestTracker.isStale(request)

    private fun forgetRequest(id: String) = requestTracker.forget(id)

    // ── Search ────────────────────────────────────────────────────────────
    // Compatibility façade: stable public API around ChatSearchDelegate.
    // These thin delegates keep ChatViewModel's public surface intact while
    // the search logic now lives in the delegate. Safe to remove once all
    // callers migrate directly to the delegate.

    fun toggleSearch() = searchDelegate.toggleSearch()

    fun setSearchQuery(query: String) = searchDelegate.setSearchQuery(query)

    fun navigateSearchMatch(direction: Int) = searchDelegate.navigateSearchMatch(direction)

    fun clearSearch() = searchDelegate.clearSearch()

    /** Changes with every page, also with a server page that only repeats rows loaded from the cache. */
    private fun olderHistoryPosition() = historyCoordinator.olderHistoryPosition()

    /** Loads older pages until the open search gains a match, the history ends or the user moves on. */
    fun searchOlderMessages() {
        if (searchOlderJob?.isActive == true) return
        val query = searchState.query
        if (query.isBlank()) return
        val generation = sessionGeneration

        fun stillWanted() = searchState.isActive && searchState.query == query && generation == sessionGeneration
        searchState.isSearchingOlder = true
        searchOlderJob =
            viewModelScope.launch {
                try {
                    val matchesBefore = searchState.matchTotal
                    while (stillWanted() && _uiState.value.hasOlderMessages) {
                        val positionBefore = olderHistoryPosition()
                        loadOlderMessages()
                        historyCoordinator.joinOlderJob()
                        if (!stillWanted()) break
                        searchDelegate.rescan()
                        if (searchState.matchTotal > matchesBefore) break
                        // A failed or refused page moves nothing; its error is already on screen.
                        if (olderHistoryPosition() == positionBefore) break
                    }
                } finally {
                    searchState.isSearchingOlder = false
                }
            }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────

    fun respondToConnection(
        target: String,
        env: Map<String, String>,
        approved: Boolean,
    ) {
        viewModelScope.launch { connectionOperationDelegate.respond(target, env, approved) }
    }

    fun continueConnectionOperation() {
        viewModelScope.launch { connectionOperationDelegate.continueOperation() }
    }

    fun wakeConnectionOperation(operationId: String) {
        viewModelScope.launch { connectionOperationDelegate.wake(operationId) }
    }

    override fun onCleared() {
        voiceConversation.stop()
        super.onCleared()
        subagentsDelegate.closeSubagentTranscript()
        compressionDelegate.clearPendingCompression()
        // PERF-16: Don't disconnect the global HermesWsClient singleton when
        // leaving the Chat screen — it's used by background notification reply.
    }

    companion object {
        /** Max auto-retry attempts for a failed session.resume (desktop parity). */
        const val MAX_RESUME_RETRIES = 4

        /** Base backoff for resume retries — doubles per attempt, capped at 8s. */
        const val RESUME_RETRY_BASE_MS = 1_000L

        /** Upper bound for the resume retry backoff delay. */
        const val RESUME_RETRY_MAX_MS = 8_000L
    }
}
