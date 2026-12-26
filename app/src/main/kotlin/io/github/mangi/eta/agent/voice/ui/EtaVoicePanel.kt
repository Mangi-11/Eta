package io.github.mangi.eta.agent.voice.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.anim.DecelerateEasing

internal enum class EtaVoicePhase {
    READY,
    PROCESSING,
    ERROR,
}

internal data class EtaVoiceUiState(
    val messages: List<AgentChatMessageUi> = emptyList(),
    val phase: EtaVoicePhase = EtaVoicePhase.READY,
)

private val AssistantEnterEasing = CubicBezierEasing(0.20f, 0f, 0f, 1f)
private val AssistantExitEasing = CubicBezierEasing(0.30f, 0f, 1f, 1f)
private val SheetDimEasing = DecelerateEasing(1.5f)

@Composable
internal fun EtaVoicePanel(
    speechLevel: () -> Float,
    state: EtaVoiceUiState,
    input: TextFieldState,
    speech: EtaSpeechState,
    recognitionEnabled: Boolean?,
    entranceComplete: Boolean,
    onEntranceFinished: () -> Unit,
    onContentReady: () -> Unit,
    onInputFocus: () -> Unit,
    onMicrophone: (holdToTalk: Boolean) -> Unit,
    onCancelSpeech: () -> Unit,
    onFinishSpeech: () -> Unit,
    onOpenSpeechSettings: () -> Unit,
    onKeyboard: () -> Unit,
    inputFocusRequestKey: Int,
    canOpenConversation: Boolean,
    handoffRunning: Boolean,
    exitRequested: Boolean,
    onInputEdited: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onSubmit: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
    onOpenConversation: () -> Unit,
) {
    val colors = rememberEtaVoicePanelColors()
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val entryProgress = remember { Animatable(0f) }
    val entryAlpha = remember { Animatable(0f) }
    val scrimProgress = remember { Animatable(0f) }
    val contentVisible = recognitionEnabled != null && (recognitionEnabled || entranceComplete)
    val contentReady by rememberUpdatedState(onContentReady)
    val entryOffsetPx = with(density) { (if (recognitionEnabled == false) 18.dp else 14.dp).toPx() }
    val exitOffsetPx = with(density) { (if (handoffRunning) (-18).dp else 22.dp).toPx() }

    val exitProgress by animateFloatAsState(
        targetValue = if (exitRequested) 1f else 0f,
        animationSpec = tween(210, easing = AssistantExitEasing),
        label = "assistant_exit",
    )

    val hasMessages = state.messages.isNotEmpty()
    val displayMessages = rememberCalmDisplayMessages(
        messages = state.messages,
        isStreaming = state.phase == EtaVoicePhase.PROCESSING,
    )
    val showReplyCard = remember(displayMessages, state.phase) {
        hasReplyCardContent(displayMessages, state.phase)
    }
    var dragDismissProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(showReplyCard) {
        if (!showReplyCard) dragDismissProgress = 0f
    }

    val cardScrimMix by animateFloatAsState(
        targetValue = if (showReplyCard) 1f else 0f,
        animationSpec = tween(260, easing = SheetDimEasing),
        label = "assistant_card_scrim_mix",
    )
    val voiceCushionAlpha by animateFloatAsState(
        targetValue = if (contentVisible && speech.active && !showReplyCard) 1f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "assistant_voice_cushion",
    )
    val textCushionAlpha by animateFloatAsState(
        targetValue = if (contentVisible && !speech.active && !showReplyCard) 1f else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "assistant_text_cushion",
    )
    val imeInsets = WindowInsets.ime
    val navigationInsets = WindowInsets.navigationBars

    LaunchedEffect(Unit) {
        delay(50)
        scrimProgress.animateTo(1f, tween(240, easing = SheetDimEasing))
    }

    LaunchedEffect(contentVisible) {
        if (!contentVisible) return@LaunchedEffect
        coroutineScope {
            launch {
                entryAlpha.animateTo(
                    1f,
                    tween(durationMillis = if (recognitionEnabled == false) 200 else 180, easing = FastOutSlowInEasing),
                )
            }
            launch {
                entryProgress.animateTo(
                    1f,
                    tween(durationMillis = if (recognitionEnabled == false) 280 else 250, easing = AssistantEnterEasing),
                )
            }
        }
        // 焦点会主动唤起 IME；必须等显现和位移都结束，不能在仍透明时交出输入焦点。
        contentReady()
    }

    val exitFade = 1f - exitProgress
    val textMenuProvider = rememberAssistantTextContextMenuToolbarProvider()
    var rootCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null, policy = neverEqualPolicy()) }
    LaunchedEffect(exitRequested) {
        if (exitRequested) {
            textMenuProvider.cancel()
        }
    }

    CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides textMenuProvider) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .filterAssistantTextContextMenuComponents()
                .onGloballyPositioned { rootCoordinates = it }
                .drawBehind {
                    val baseScrim = lerp(colors.idleScrim, colors.cardScrim, cardScrimMix)
                    val dragFade = 1f - dragDismissProgress * 0.7f
                    val scrimAlpha = baseScrim.alpha * scrimProgress.value * exitFade * dragFade
                    if (scrimAlpha > 0.002f) {
                        drawRect(baseScrim.copy(alpha = scrimAlpha))
                    }

                    val bottomInsetPx = maxOf(
                        imeInsets.getBottom(this),
                        navigationInsets.getBottom(this),
                    ).toFloat()

                    val voiceCushion = scrimProgress.value * voiceCushionAlpha * exitFade
                    if (voiceCushion > 0.005f) {
                        val bandPx = 228.dp.toPx()
                        val startY = (size.height - bottomInsetPx - bandPx).coerceAtLeast(0f)
                        val baseAlpha = colors.voiceBottomCushion.alpha * voiceCushion
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.36f to colors.voiceBottomCushion.copy(alpha = baseAlpha * 0.22f),
                                0.70f to colors.voiceBottomCushion.copy(alpha = baseAlpha * 0.64f),
                                1f to colors.voiceBottomCushion.copy(alpha = baseAlpha),
                                startY = startY,
                                endY = size.height,
                            ),
                            topLeft = Offset(0f, startY),
                            size = Size(size.width, size.height - startY),
                        )
                    }

                    val textCushion = scrimProgress.value * textCushionAlpha * exitFade
                    if (textCushion > 0.005f) {
                        val bandPx = 136.dp.toPx()
                        val startY = (size.height - bottomInsetPx - bandPx).coerceAtLeast(0f)
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.58f to colors.textBottomCushion.copy(alpha = colors.textBottomCushion.alpha * 0.50f * textCushion),
                                1f to colors.textBottomCushion.copy(alpha = colors.textBottomCushion.alpha * textCushion),
                                startY = startY,
                                endY = size.height,
                            ),
                            topLeft = Offset(0f, startY),
                            size = Size(size.width, size.height - startY),
                        )
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
            )

            EtaAssistantEdgeGlow(
                active = (speech.active || !entranceComplete) && !exitRequested,
                onEntranceFinished = onEntranceFinished,
                level = speechLevel,
            )
            EtaAssistantWave(
                active = (speech.active || !entranceComplete) && !exitRequested,
                level = speechLevel,
                modifier = Modifier.align(Alignment.BottomCenter),
            )

            if (contentVisible) BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = entryAlpha.value * exitFade
                        translationY = (1f - entryProgress.value) * entryOffsetPx + exitProgress * exitOffsetPx
                    },
            ) {
                val keyboardVisible by remember(density, imeInsets, navigationInsets) {
                    derivedStateOf { imeInsets.getBottom(density) > navigationInsets.getBottom(density) }
                }
                val bottomReservedPx = maxOf(
                    imeInsets.getBottom(density),
                    navigationInsets.getBottom(density),
                )
                val statusTopPx = WindowInsets.statusBars.getTop(density)
                val maxBodyHeight = with(density) {
                    val availablePx = maxHeight.toPx() - statusTopPx - bottomReservedPx - 172.dp.toPx()
                    val upperCapPx = maxHeight.toPx() * 0.56f
                    minOf(availablePx, upperCapPx).coerceAtLeast(120.dp.toPx()).toDp()
                }
                val bottomInsetsModifier = Modifier
                    .windowInsetsPadding(
                        WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
                    )
                    .windowInsetsPadding(
                        WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Horizontal),
                    )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .then(bottomInsetsModifier),
                ) {
                    if (showReplyCard) {
                        AssistantReplyCard(
                            messages = displayMessages,
                            isStreaming = state.phase == EtaVoicePhase.PROCESSING,
                            colors = colors,
                            maxBodyHeight = maxBodyHeight,
                            canOpenConversation = canOpenConversation,
                            handoffRunning = handoffRunning,
                            onClose = onClose,
                            onOpenConversation = onOpenConversation,
                            onDragDismissProgress = { dragDismissProgress = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    } else {
                        EtaAssistantSuggestions(
                            onSuggestionClick = { suggestion ->
                                keyboard?.hide()
                                onSuggestionClick(suggestion)
                            },
                            colors = colors,
                            visible = !hasMessages && !speech.hasFeedback,
                        )
                    }
                    AssistantComposer(
                        state = state,
                        input = input,
                        speech = speech,
                        speechLevel = speechLevel,
                        recognitionEnabled = recognitionEnabled == true,
                        inputFocusRequestKey = inputFocusRequestKey,
                        onInputFocus = onInputFocus,
                        onMicrophone = onMicrophone,
                        onCancelSpeech = onCancelSpeech,
                        onFinishSpeech = onFinishSpeech,
                        onOpenSpeechSettings = onOpenSpeechSettings,
                        onKeyboard = onKeyboard,
                        keyboardVisible = keyboardVisible,
                        colors = colors,
                        onInputEdited = onInputEdited,
                        onSubmit = {
                            keyboard?.hide()
                            onSubmit()
                        },
                        onStop = onStop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 2.dp,
                                bottom = 12.dp,
                            ),
                    )
                }
            }

            if (contentVisible && !exitRequested) {
                textMenuProvider.Overlay(
                    colors = colors,
                    anchorCoordinates = { rootCoordinates },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
