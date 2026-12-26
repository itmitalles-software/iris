package io.wutz.apollo.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.wutz.apollo.R
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bottom controls row for the chat composer, rendered inside the composer card.
 *
 * Layout: [+ attach] [model · reasoning pill ──free space──] [mic] [action]
 *
 * All controls are flat and borderless; hierarchy comes from fill brightness.
 * The pill shows the model and the reasoning level side by side — tapping the
 * model half opens the model picker, tapping the level half opens the level menu.
 *
 * The trailing action button morphs: while a send is possible it sends,
 * otherwise it carries the mic action. The flat mic button only appears next
 * to it while it is in send mode, so dictation stays reachable at all times.
 *
 * The reasoning menu picks a level (instead of cycling).
 * When [canDisableReasoning] is false the "None" level is disabled with a
 * "reasoning always on" hint (issue #946). Absent key (null) means no
 * restriction is known — full scale offered.
 * When [supportsReasoning] is false the model takes no reasoning parameter
 * and the level menu is disabled.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ComposerToolbar(
    isConnected: Boolean,
    currentSessionModel: String?,
    reasoningLevel: String?,
    isListening: Boolean,
    onAttachTap: () -> Unit,
    onModelTap: () -> Unit,
    onReasoningSelected: (String?) -> Unit,
    onMicTap: () -> Unit,
    modifier: Modifier = Modifier,
    canSend: Boolean = false,
    showSend: Boolean = canSend,
    onSend: () -> Unit = {},
    canDisableReasoning: Boolean? = null,
    supportsReasoning: Boolean? = null,
    fastMode: Boolean = false,
    fastSupported: Boolean = false,
    isFastModeChanging: Boolean = false,
    onToggleFastMode: () -> Unit = {},
    showModelProvider: Boolean = false,
    reasoningWireLevel: String? = null,
    pendingReasoningLevel: String? = null,
    isSessionReady: Boolean = true,
    canInterrupt: Boolean = false,
    onMicHoldStart: () -> Unit = {},
    onMicHoldEnd: () -> Unit = {},
    onMicHoldCancel: () -> Unit = {},
    onMicLock: () -> Unit = {},
    isVoiceNoteLocked: Boolean = false,
    onSlideProgress: (Float) -> Unit = {},
    onStopGeneration: () -> Unit = {},
) {
    var showReasoningMenu by remember { mutableStateOf(false) }
    val palette = composerPalette()
    val reasoningDisabledForModel = supportsReasoning == false
    val canDisable = canDisableReasoning

    // Telegram-style voice notes: hold to record, release to send, slide left
    // to cancel, slide up to lock hands-free. Both mic controls run the same
    // single pointer loop (micHoldHandler), which owns the whole press until
    // finger-up — so the release that submits the note can never be lost
    // between recompositions.
    val currentIsConnected = rememberUpdatedState(isConnected)
    val currentShowSend = rememberUpdatedState(showSend)
    val currentCanInterrupt = rememberUpdatedState(canInterrupt)
    val currentIsVoiceNoteLocked = rememberUpdatedState(isVoiceNoteLocked)
    val currentOnMicHoldStart = rememberUpdatedState(onMicHoldStart)
    val currentOnMicHoldEnd = rememberUpdatedState(onMicHoldEnd)
    val currentOnMicHoldCancel = rememberUpdatedState(onMicHoldCancel)
    val currentOnMicLock = rememberUpdatedState(onMicLock)
    val currentOnSlideProgress = rememberUpdatedState(onSlideProgress)
    // The mic button is under the thumb during the gesture, so the outcome —
    // lock or cancel — must be felt as well as seen.
    val haptic = LocalHapticFeedback.current
    // Telegram's slide-to-cancel span: a third of the composer width, capped
    // at [MAX_CANCEL_DISTANCE_DP]. The gesture modifier sits on the mic button
    // itself (only ~40 dp wide), so the span derives from the screen width.
    val cancelDistancePx =
        with(LocalDensity.current) {
            minOf(
                LocalConfiguration.current.screenWidthDp.dp
                    .toPx() * 0.35f,
                MAX_CANCEL_DISTANCE_DP.dp.toPx(),
            )
        }
    // The composer mirrors in a right-to-left layout, so the free side of the mic does too.
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val flatMicGesture =
        Modifier.pointerInput(isRtl) {
            micHoldHandler(
                isEnabled = {
                    currentIsConnected.value && currentShowSend.value && !currentCanInterrupt.value &&
                        !currentIsVoiceNoteLocked.value
                },
                onHoldStart = { currentOnMicHoldStart.value() },
                onHoldEnd = { currentOnMicHoldEnd.value() },
                onHoldCancel = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnMicHoldCancel.value()
                },
                onHoldLock = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnMicLock.value()
                },
                onSlideProgress = { currentOnSlideProgress.value(it) },
                cancelDistance = cancelDistancePx,
                isRtl = isRtl,
            )
        }
    // TalkBack and Switch Access cannot hold and slide: offer the locked recording mode (Cancel/Send panel)
    // as a custom action that runs the same start + lock steps as the gesture.
    val recordVoiceNoteLabel = stringResource(R.string.a11y_record_voice_note)

    fun voiceNoteActions(enabled: Boolean): List<CustomAccessibilityAction> =
        if (enabled) {
            listOf(
                CustomAccessibilityAction(recordVoiceNoteLabel) {
                    currentOnMicHoldStart.value()
                    currentOnMicLock.value()
                    true
                },
            )
        } else {
            emptyList()
        }
    val actionMicGesture =
        Modifier.pointerInput(isRtl) {
            micHoldHandler(
                isEnabled = {
                    currentIsConnected.value && !currentShowSend.value && !currentCanInterrupt.value &&
                        !currentIsVoiceNoteLocked.value
                },
                onHoldStart = { currentOnMicHoldStart.value() },
                onHoldEnd = { currentOnMicHoldEnd.value() },
                onHoldCancel = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnMicHoldCancel.value()
                },
                onHoldLock = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnMicLock.value()
                },
                onSlideProgress = { currentOnSlideProgress.value(it) },
                cancelDistance = cancelDistancePx,
                isRtl = isRtl,
            )
        }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 6.dp)
                .testTag("composer_toolbar"),
        verticalAlignment = Alignment.CenterVertically,
        // Controls take 48dp touch boxes around 36dp circles; the boxes' own margin spaces them.
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Attach button
        ComposerCircleButton(
            onClick = onAttachTap,
            enabled = isConnected,
            colors = flatIconButtonColors(palette),
            modifier = Modifier.testTag("attachment_button"),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = stringResource(R.string.chat_attach_file),
            )
        }

        // Model + reasoning pill — wraps its content inside the free space,
        // pushing the mic/action buttons to the far end
        val modelScrollState = rememberScrollState()
        val reasoningLevelLabels = rememberReasoningLevelLabels()
        val modelLabel =
            currentSessionModel?.let { model ->
                composerModelLabel(model, showProvider = showModelProvider)
            } ?: stringResource(R.string.chat_composer_model)
        LaunchedEffect(modelLabel) {
            modelScrollState.scrollTo(0)
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            ModelPillLayout(
                modifier =
                    Modifier
                        .height(ControlSize)
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.control),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .clipToBounds()
                            .horizontalScroll(modelScrollState)
                            .clickable(
                                onClickLabel = stringResource(R.string.a11y_change_model),
                                role = Role.Button,
                                onClick = onModelTap,
                            ).testTag("model_chip"),
                ) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onControl,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier =
                            Modifier
                                .fillMaxHeight()
                                .wrapContentHeight()
                                .padding(start = 16.dp, end = 6.dp),
                    )
                }

                Box {
                    val reasoningInteractive = isConnected && isSessionReady && pendingReasoningLevel == null
                    Row(
                        modifier =
                            Modifier
                                .fillMaxHeight()
                                .clickable(
                                    enabled = reasoningInteractive,
                                    onClickLabel = stringResource(R.string.a11y_reasoning_options),
                                    role = Role.Button,
                                ) { showReasoningMenu = true }
                                .padding(start = 6.dp, end = 12.dp)
                                .testTag("reasoning_chip"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val levelColor =
                            palette.onControlVariant.copy(
                                alpha = if (reasoningInteractive) 1f else 0.38f,
                            )
                        if (fastMode) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = stringResource(R.string.chat_fast_mode_label),
                                tint = levelColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (pendingReasoningLevel != null) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text =
                                if (reasoningDisabledForModel) {
                                    if (fastMode) {
                                        stringResource(R.string.chat_fast_mode_label)
                                    } else {
                                        stringResource(R.string.chat_reasoning_off_label)
                                    }
                                } else {
                                    val targetEffort = pendingReasoningLevel ?: reasoningLevel
                                    val wire = if (pendingReasoningLevel != null) null else reasoningWireLevel
                                    val rLabel =
                                        buildReasoningLabel(
                                            level = targetEffort,
                                            wireLevel = wire,
                                            defaultLabel = stringResource(R.string.chat_reasoning_default),
                                            levelLabel = { reasoningLevelLabels[it] ?: it },
                                        )
                                    if (fastMode) {
                                        "${stringResource(
                                            R.string.chat_fast_mode_label,
                                        )} · $rLabel"
                                    } else {
                                        rLabel
                                    }
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = levelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // A shortened label leaves the chevron its place.
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        // Chevron marks the level half of the pill as a menu trigger
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = stringResource(R.string.chat_reasoning_menu_desc),
                            tint = levelColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showReasoningMenu,
                        onDismissRequest = { showReasoningMenu = false },
                        modifier = Modifier.widthIn(min = 220.dp),
                    ) {
                        // ── Fast Mode Toggle Item ──
                        val fastAvailable = isConnected && fastSupported
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Bolt,
                                    contentDescription = null,
                                    tint =
                                        if (fastMode) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            text = {
                                Column {
                                    Text(
                                        text = stringResource(R.string.chat_fast_mode_label),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (fastMode) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    if (!fastSupported) {
                                        Text(
                                            text = stringResource(R.string.chat_fast_mode_unavailable),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            trailingIcon = {
                                if (isFastModeChanging) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    Switch(
                                        checked = fastMode,
                                        onCheckedChange = null, // MenuItem click owns the trigger
                                        enabled = fastAvailable && !isFastModeChanging,
                                        modifier =
                                            Modifier
                                                .scale(0.85f)
                                                .testTag("fast_mode_switch"),
                                    )
                                }
                            },
                            onClick = {
                                if (fastAvailable && !isFastModeChanging) {
                                    onToggleFastMode()
                                }
                            },
                            // The trailing switch is display-only, so the item itself carries the on/off state.
                            modifier =
                                Modifier.semantics {
                                    role = Role.Switch
                                    toggleableState = ToggleableState(fastMode)
                                },
                            enabled = fastAvailable && !isFastModeChanging,
                        )

                        HorizontalDivider()

                        Text(
                            text = stringResource(R.string.chat_reasoning_header),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                        if (canDisable == false) {
                            Text(
                                text = stringResource(R.string.chat_reasoning_always_on),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            )
                        }
                        if (reasoningDisabledForModel) {
                            Text(
                                text = stringResource(R.string.chat_reasoning_unsupported),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            )
                        }
                        val allLevels = REASONING_LEVELS.map { it to (reasoningLevelLabels[it] ?: it) }
                        allLevels.forEach { (level, label) ->
                            val isNone = level == "none"
                            val noneDisabled = isNone && (canDisable == false || reasoningDisabledForModel)
                            val isSelected = (pendingReasoningLevel ?: reasoningLevel) == level
                            val isClampedTarget =
                                isSelected && reasoningWireLevel != null &&
                                    !reasoningWireLevel.equals(level, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = label,
                                            fontWeight =
                                                if (isSelected) {
                                                    MaterialTheme.typography.bodyMedium.fontWeight
                                                } else {
                                                    null
                                                },
                                            color =
                                                when {
                                                    noneDisabled -> {
                                                        MaterialTheme.colorScheme.onSurface.copy(
                                                            alpha = 0.38f,
                                                        )
                                                    }

                                                    isSelected -> {
                                                        MaterialTheme.colorScheme.primary
                                                    }

                                                    else -> {
                                                        MaterialTheme.colorScheme.onSurface
                                                    }
                                                },
                                        )
                                        if (isClampedTarget) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        R.string.chat_reasoning_clamped_desc,
                                                        label,
                                                        buildReasoningLabel(
                                                            reasoningWireLevel,
                                                            defaultLabel = "",
                                                            levelLabel = { reasoningLevelLabels[it] ?: it },
                                                        ),
                                                    ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    showReasoningMenu = false
                                    onReasoningSelected(level)
                                },
                                enabled = !noneDisabled && !reasoningDisabledForModel && pendingReasoningLevel == null,
                            )
                        }
                    }
                }
            }
        }

        // Flat slot — mic while idle. While a generation can be interrupted and a
        // draft exists, Stop moves here so the rightmost action button stays
        // Send (desktop parity: a payload keeps Send primary mid-turn; an empty
        // draft makes Stop primary). During session preparation the mic stays
        // here and the action button is a disabled send: Stop must not appear
        // when there is nothing to interrupt (review, PR #1250).
        AnimatedVisibility(
            visible = showSend,
            enter = fadeIn() + scaleIn(initialScale = 0.8f),
            exit = fadeOut() + scaleOut(targetScale = 0.8f),
        ) {
            if (canInterrupt) {
                ComposerCircleButton(
                    onClick = onStopGeneration,
                    colors = flatIconButtonColors(palette),
                    modifier = Modifier.testTag("stop_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = stringResource(R.string.chat_voice_stop_generating),
                    )
                }
            } else {
                // Plain Box, not FilledIconButton: the hold gesture must sit
                // innermost in the pointer-modifier chain so it consumes the
                // release before the tap handler — impossible while the button
                // supplies its own clickable (review, PR #1280). Same
                // arrangement as the action button below.
                val micColors = if (isListening) listeningIconButtonColors() else flatIconButtonColors(palette)
                val micInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier =
                        Modifier
                            .size(TouchTargetSize)
                            .semantics {
                                customActions =
                                    voiceNoteActions(
                                        isConnected && showSend && !canInterrupt && !isVoiceNoteLocked,
                                    )
                            }.combinedClickable(
                                interactionSource = micInteraction,
                                indication = null,
                                enabled = isConnected,
                                role = Role.Button,
                                onClick = onMicTap,
                            ).testTag(if (isListening) "mic_stop_button" else "mic_button")
                            .then(flatMicGesture)
                            .padding(TouchInset)
                            .clip(MaterialTheme.shapes.small)
                            .background(
                                if (isConnected) micColors.containerColor else micColors.disabledContainerColor,
                            ).indication(micInteraction, ripple()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isListening) Icons.Default.Stop else Icons.Outlined.Mic,
                        contentDescription =
                            stringResource(
                                if (isListening) R.string.chat_mic_stop_listening else R.string.chat_mic_desc,
                            ),
                        tint = if (isConnected) micColors.contentColor else micColors.disabledContentColor,
                    )
                }
            }
        }

        // Action button — send when a send is possible, mic / stop otherwise
        // While a recording is locked this button finishes the voice note, so
        // it must stay enabled even when the draft alone would not send
        // (review, PR #1280).
        // Stop owns the action button only when there is no draft to send;
        // with a draft it lives in the flat slot above.
        val actionStops = canInterrupt && !showSend
        val actionEnabled =
            if (isVoiceNoteLocked) {
                true
            } else if (showSend) {
                canSend
            } else {
                isConnected
            }
        val actionInteraction = remember { MutableInteractionSource() }
        Box(
            modifier =
                Modifier
                    // Always a 48dp touch box; the drawn circle is 48dp for send, 36dp otherwise.
                    .size(TouchTargetSize)
                    .semantics {
                        customActions =
                            voiceNoteActions(
                                isConnected && !showSend && !canInterrupt && !isVoiceNoteLocked,
                            )
                    }.combinedClickable(
                        interactionSource = actionInteraction,
                        indication = null,
                        enabled = actionEnabled,
                        role = Role.Button,
                        onClick = {
                            when {
                                // A locked recording always finishes with this
                                // button, draft or agent state regardless
                                // (review, PR #1280).
                                isVoiceNoteLocked -> onMicTap()

                                actionStops -> onStopGeneration()

                                showSend -> onSend()

                                else -> onMicTap()
                            }
                        },
                    ).testTag(
                        when {
                            isVoiceNoteLocked -> "voice_note_send_button"
                            actionStops -> "stop_button"
                            showSend -> "send_button"
                            isListening -> "mic_stop_button"
                            else -> "mic_button"
                        },
                    ).then(if (showSend || canInterrupt) Modifier else actionMicGesture)
                    .padding(if (showSend) 0.dp else TouchInset)
                    .clip(MaterialTheme.shapes.small)
                    .background(
                        if (!showSend && isListening) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            palette.action
                        },
                    ).indication(actionInteraction, ripple()),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(
                targetState =
                    when {
                        isVoiceNoteLocked -> ActionGlyph.SEND
                        actionStops -> ActionGlyph.STOP
                        showSend -> ActionGlyph.SEND
                        isListening -> ActionGlyph.STOP
                        else -> ActionGlyph.VOICE
                    },
                label = "composer_action_glyph",
            ) { glyph ->
                when (glyph) {
                    ActionGlyph.SEND -> {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription =
                                if (isVoiceNoteLocked) {
                                    stringResource(R.string.chat_voice_send_desc)
                                } else {
                                    stringResource(R.string.chat_send_desc)
                                },
                            tint = palette.onAction,
                        )
                    }

                    ActionGlyph.STOP -> {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription =
                                if (canInterrupt) {
                                    stringResource(R.string.chat_voice_stop_generating)
                                } else {
                                    stringResource(R.string.chat_mic_stop_listening)
                                },
                            tint =
                                if (isListening && !canInterrupt) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    palette.onAction
                                },
                        )
                    }

                    ActionGlyph.VOICE -> {
                        Icon(
                            imageVector = Icons.Outlined.Mic,
                            contentDescription = stringResource(R.string.chat_mic_desc),
                            tint = palette.onAction,
                        )
                    }
                }
            }
        }
    }
}

private val ControlSize = 36.dp

/** Minimum touch target (DESIGN.md); the drawn controls stay [ControlSize]. */
private val TouchTargetSize = 48.dp

/** Transparent margin between a 48dp touch box and its drawn 36dp control. */
private val TouchInset = (TouchTargetSize - ControlSize) / 2

/**
 * The model half (first child) and the reasoning half (second child) side by side, as wide as their content. When
 * space runs out, see [modelPillWidths].
 */
@Composable
private fun ModelPillLayout(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { (model, reasoning), constraints ->
        val height = constraints.maxHeight
        val (modelWidth, reasoningWidth) =
            modelPillWidths(
                available = constraints.maxWidth,
                model = model.maxIntrinsicWidth(height),
                reasoning = reasoning.maxIntrinsicWidth(height),
                minModel = TouchTargetSize.roundToPx(),
            )
        val modelPlaceable = model.measure(Constraints.fixed(modelWidth, height))
        val reasoningPlaceable = reasoning.measure(Constraints.fixed(reasoningWidth, height))
        layout(modelWidth + reasoningWidth, height) {
            modelPlaceable.placeRelative(0, 0)
            reasoningPlaceable.placeRelative(modelWidth, 0)
        }
    }
}

/**
 * Widths of the model and reasoning halves. The scrollable model name gives way first, but keeps [minModel] (or its
 * own width, if that is smaller) so it can still be seen and tapped; then the reasoning label is shortened.
 */
internal fun modelPillWidths(
    available: Int,
    model: Int,
    reasoning: Int,
    minModel: Int,
): Pair<Int, Int> {
    val reasoningWidth = minOf(reasoning, available - minOf(model, minModel)).coerceAtLeast(0)
    return minOf(model, available - reasoningWidth) to reasoningWidth
}

/**
 * A flat composer control: a 48dp touch box around a drawn [ControlSize] circle. The ripple
 * stays inside the circle, so the control looks exactly like the former 36dp button.
 */
@Composable
private fun ComposerCircleButton(
    onClick: () -> Unit,
    colors: IconButtonColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier =
            modifier
                .size(TouchTargetSize)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(TouchInset)
                .clip(MaterialTheme.shapes.small)
                .background(if (enabled) colors.containerColor else colors.disabledContainerColor)
                .indication(interactionSource, ripple()),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (enabled) colors.contentColor else colors.disabledContentColor,
        ) {
            content()
        }
    }
}

private enum class ActionGlyph { SEND, STOP, VOICE }

@Composable
private fun flatIconButtonColors(palette: ComposerPalette): IconButtonColors =
    IconButtonDefaults.filledIconButtonColors(
        containerColor = palette.control,
        contentColor = palette.onControl,
    )

@Composable
private fun listeningIconButtonColors(): IconButtonColors =
    IconButtonDefaults.filledIconButtonColors(
        containerColor = MaterialTheme.colorScheme.error,
        contentColor = MaterialTheme.colorScheme.onError,
    )

/**
 * Model label for the composer pill:
 * When [showProvider] is true, shows the session's "provider/model" id with
 * only the "custom:" marker removed from the provider ("custom:acme/glm-5.3"
 * → "acme/glm-5.3"). The provider is kept so the same model served by
 * different providers never renders identically.
 * When [showProvider] is false (default), shows only the model name ("openai/gpt-5"
 * → "gpt-5", "custom:acme/glm-5.3" → "glm-5.3").
 */
internal fun composerModelLabel(
    sessionModel: String,
    showProvider: Boolean = false,
): String {
    val slash = sessionModel.indexOf('/')
    if (slash <= 0) return sessionModel

    val rawProvider = sessionModel.substring(0, slash)
    val model = sessionModel.substring(slash + 1)
    if (model.isBlank()) return sessionModel

    if (rawProvider == CUSTOM_PROVIDER_PREFIX) return sessionModel

    if (!showProvider) {
        val leaf = sessionModel.substringAfterLast('/')
        return if (leaf.isNotBlank()) leaf else sessionModel
    }

    val provider =
        if (rawProvider.startsWith(CUSTOM_PROVIDER_PREFIX) && rawProvider.length > CUSTOM_PROVIDER_PREFIX.length) {
            rawProvider.removePrefix(CUSTOM_PROVIDER_PREFIX)
        } else {
            rawProvider
        }
    return "$provider/$model"
}

private const val CUSTOM_PROVIDER_PREFIX = "custom:"

/** Reasoning effort wire levels in menu order. */
private val REASONING_LEVELS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

/** Compact English labels; also the fallback when no localized resolver is passed. */
private fun englishReasoningLevelLabel(level: String): String =
    when (level) {
        "none" -> "None"
        "minimal" -> "Minimal"
        "low" -> "Low"
        "medium" -> "Med"
        "high" -> "High"
        "xhigh" -> "XHigh"
        "max" -> "Max"
        "ultra" -> "Ultra"
        else -> level
    }

/** Localized compact labels for [REASONING_LEVELS]. */
@Composable
private fun rememberReasoningLevelLabels(): Map<String, String> {
    // The toolbar recomposes while streaming; resolve the labels once per locale/configuration.
    val resources = LocalResources.current
    return remember(resources, LocalConfiguration.current) {
        mapOf(
            "none" to resources.getString(R.string.chat_reasoning_level_none),
            "minimal" to resources.getString(R.string.chat_reasoning_level_minimal),
            "low" to resources.getString(R.string.chat_reasoning_level_low),
            "medium" to resources.getString(R.string.chat_reasoning_level_medium),
            "high" to resources.getString(R.string.chat_reasoning_level_high),
            "xhigh" to resources.getString(R.string.chat_reasoning_level_xhigh),
            "max" to resources.getString(R.string.chat_reasoning_level_max),
            "ultra" to resources.getString(R.string.chat_reasoning_level_ultra),
        )
    }
}

/**
 * Build a human-readable label from a reasoning effort level.
 *
 * @param level One of: "none", "minimal", "low", "medium", "high",
 *              "xhigh", "max", "ultra", or null for model default.
 * @param levelLabel Maps a known level to its display label; defaults to compact English labels.
 * @return Display string such as "None", "Low", "XHigh", "Ultra", etc.
 */
fun buildReasoningLabel(
    level: String?,
    wireLevel: String? = null,
    defaultLabel: String = "Default",
    levelLabel: (String) -> String = ::englishReasoningLevelLabel,
): String {
    val reqLabel =
        when (level) {
            null -> defaultLabel
            in REASONING_LEVELS -> levelLabel(level)
            else -> level
        }
    if (wireLevel != null && !wireLevel.equals(level, ignoreCase = true) && level != "none") {
        val wireLabel = if (wireLevel != "none" && wireLevel in REASONING_LEVELS) levelLabel(wireLevel) else wireLevel
        return "$reqLabel→$wireLabel"
    }
    return reqLabel
}

/**
 * Telegram-style mic gesture: press and hold past [HOLD_TO_RECORD_THRESHOLD_MS]
 * records a voice note, release sends it, dragging into the cancel zone
 * cancels, and sliding up past [MIC_SLIDE_LOCK_DP] locks the recording
 * hands-free. Short taps use the control's normal click handler for dictation,
 * so touch and accessibility actions share one callback path.
 *
 * Distances and outcomes mirror Telegram's recorder: the full cancel distance
 * is a third of the composer capped at [MAX_CANCEL_DISTANCE_DP]; releasing
 * below [CANCEL_RELEASE_ALPHA] of it cancels (dragging back out before release
 * un-cancels); dragging all the way cancels mid-gesture; [onSlideProgress]
 * reports the 1 → 0 drag fraction so the recording strip can track and fade
 * its hint; locking only arms while the gesture stays clear of the cancel zone
 * ([LOCK_MIN_ALPHA]).
 *
 * The whole down-to-up sequence lives in this one pointer loop, so the release
 * that submits can never be lost to a recomposition between press and
 * finger-up — an earlier interaction-source based approach could lose it and
 * leave the recorder running until some later tap "sent" the stale clip.
 *
 * Once the hold phase arms, every event is consumed: the shared click handler
 * otherwise also observes the stationary release that ends a hold (there is no
 * drag to cancel it), and re-dispatches the tap action — the system dictation
 * intent launched every time a voice note was sent (regression, #1247).
 */
private suspend fun PointerInputScope.micHoldHandler(
    isEnabled: () -> Boolean,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onHoldCancel: () -> Unit,
    onHoldLock: () -> Unit,
    onSlideProgress: (Float) -> Unit,
    cancelDistance: Float,
    isRtl: Boolean,
) {
    val lockSlop = MIC_SLIDE_LOCK_DP.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!isEnabled()) {
            return@awaitEachGesture
        }

        fun slideAlpha(position: Offset): Float =
            slideToCancelAlpha(position.x - down.position.x, cancelDistance, isRtl)

        fun slidUp(position: Offset): Boolean = position.y - down.position.y < -lockSlop

        // Phase 1 — a finger-up before the threshold is a plain tap, left to
        // the click handler. Dragging into the cancel zone aborts the gesture.
        // Events are not consumed yet, so the tap path stays intact.
        var earlyUp = false
        var gestureAborted = false
        withTimeoutOrNull(HOLD_TO_RECORD_THRESHOLD_MS) {
            while (true) {
                val event = awaitPointerEvent()
                val change =
                    event.changes.firstOrNull { it.id == down.id }
                        ?: run {
                            gestureAborted = true
                            return@withTimeoutOrNull
                        }
                if (!change.pressed) {
                    earlyUp = true
                    return@withTimeoutOrNull
                }
                if (change.isConsumed || slideAlpha(change.position) < CANCEL_RELEASE_ALPHA) {
                    gestureAborted = true
                    return@withTimeoutOrNull
                }
            }
        }
        if (gestureAborted) {
            return@awaitEachGesture
        }
        if (earlyUp) {
            return@awaitEachGesture
        }

        // Phase 2 — the threshold passed with the finger down: record until
        // the finger lifts (send, unless dragged into the cancel zone), drags
        // all the way to the cancel side, or slides up (lock hands-free).
        onHoldStart()
        var send = false
        var lock = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val alpha = slideAlpha(change.position)
                onSlideProgress(alpha)
                if (!change.pressed) {
                    change.consume()
                    send = alpha >= CANCEL_RELEASE_ALPHA
                    break
                }
                if (change.isConsumed) {
                    change.consume()
                    break
                }
                if (alpha <= 0f) {
                    change.consume()
                    break
                }
                if (slidUp(change.position) && alpha >= LOCK_MIN_ALPHA) {
                    lock = true
                    change.consume()
                    break
                }
                change.consume()
            }
        } finally {
            onSlideProgress(1f)
            when {
                lock -> onHoldLock()
                send -> onHoldEnd()
                else -> onHoldCancel()
            }
        }
    }
}

/** 1 → 0 fraction of a horizontal drag toward the cancel side: left, or right in a right-to-left layout. */
internal fun slideToCancelAlpha(
    dragX: Float,
    cancelDistance: Float,
    isRtl: Boolean,
): Float = (1f + (if (isRtl) -dragX else dragX) / cancelDistance).coerceIn(0f, 1f)

/** A press shorter than this is a tap; longer arms voice-note recording. */
private const val HOLD_TO_RECORD_THRESHOLD_MS = 400L

/** Sliding this far up from the mic button locks the recording hands-free. */
private const val MIC_SLIDE_LOCK_DP = 57

/** Full slide-to-cancel distance: a third of the composer (Telegram). */
private const val MAX_CANCEL_DISTANCE_DP = 140

/** Releasing below this drag fraction of the cancel distance cancels. */
private const val CANCEL_RELEASE_ALPHA = 0.45f

/** Locking only arms while the gesture stays clear of the cancel zone. */
private const val LOCK_MIN_ALPHA = 0.7f
