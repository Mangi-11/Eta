package io.github.mangi.eta.agent.voice.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.ui.components.SpeechReadAloudButton
import io.github.mangi.eta.ui.components.chat.AgentTimelineEntry
import io.github.mangi.eta.ui.components.chat.AgentWorkProcess
import io.github.mangi.eta.ui.components.chat.AnswerActionButton
import io.github.mangi.eta.ui.components.chat.ChatActionIcons
import io.github.mangi.eta.ui.components.chat.GeneratedImageMessageCard
import io.github.mangi.eta.ui.components.chat.ToolImageMessageCard
import io.github.mangi.eta.ui.components.chat.MessageSourcesPill
import io.github.mangi.eta.ui.components.chat.rememberModelRetryStatusText
import io.github.mangi.eta.ui.components.chat.toTimelineEntries
import io.github.mangi.eta.ui.markdown.EditorialLineHeightStyle
import io.github.mangi.eta.ui.markdown.MarkdownContent
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StreamingGfmParserSession
import io.github.mangi.eta.ui.markdown.StreamingMarkdownState
import io.github.mangi.eta.ui.markdown.rememberMarkdownStyle
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val CardEnterVisibilityThreshold = 0.0005f
private const val ViewportSpringResponseSeconds = 0.30f
private const val ViewportSettledEpsilonPx = 0.5f
private val CalmScrollEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * 判断当前会话状态是否已具备独立回复卡片的展示内容。
 *
 * 思考与工具执行尚未产出正文前保持界面通透，仅由底部悬浮输入胶囊承接进度与停止按钮，
 * 避免提前弹出一张空白大卡片遮挡用户正在浏览的屏幕。
 */
internal fun hasReplyCardContent(
    messages: List<AgentChatMessageUi>,
    phase: EtaVoicePhase,
): Boolean {
    for (message in messages) {
        when (message) {
            is AgentMessageUi -> if (message.content.isNotBlank()) return true
            is SystemNoticeMessageUi -> return true
            is ToolActivityMessageUi -> if (message.toolName == ImageGenToolCatalog.TOOL_NAME) return true
            else -> Unit
        }
    }
    return phase != EtaVoicePhase.PROCESSING && messages.any { it !is UserMessageUi }
}

internal data class SmoothHeightStep(
    val heightPx: Float,
    val velocityPxPerSec: Float,
    val settled: Boolean,
)

/**
 * 临界阻尼二阶弹簧（ζ = 1）的解析步进：无条件数值稳定、严格无过冲，
 * 且在流式文本连续换行时自然承接已有速度，把离散的行高跳变转化为连续丝滑的视口生长。
 */
internal fun advanceCriticallyDampedHeight(
    currentPx: Float,
    velocityPxPerSec: Float,
    targetPx: Float,
    elapsedSeconds: Float,
    responseSeconds: Float = ViewportSpringResponseSeconds,
): SmoothHeightStep {
    val dt = elapsedSeconds.coerceIn(0f, 0.05f)
    val displacement = currentPx - targetPx
    if (abs(displacement) <= ViewportSettledEpsilonPx) {
        return SmoothHeightStep(heightPx = targetPx, velocityPxPerSec = 0f, settled = true)
    }
    if (dt <= 0f) {
        return SmoothHeightStep(heightPx = currentPx, velocityPxPerSec = velocityPxPerSec, settled = false)
    }
    val omega = (2.0 * PI / responseSeconds).toFloat()
    // 限制朝目标方向的速度不超过临界包络，数学上杜绝目标连续跳动后的过冲回弹。
    val clampedVelocity = if (displacement < 0f) {
        velocityPxPerSec.coerceIn(0f, -omega * displacement)
    } else {
        velocityPxPerSec.coerceIn(-omega * displacement, 0f)
    }
    val decay = exp(-omega * dt)
    val b = clampedVelocity + omega * displacement
    val nextDisplacement = (displacement + b * dt) * decay
    val nextVelocity = (clampedVelocity - omega * b * dt) * decay
    val rawNext = targetPx + nextDisplacement
    val boundedNext = if (displacement < 0f) {
        rawNext.coerceIn(currentPx, targetPx)
    } else {
        rawNext.coerceIn(targetPx, currentPx)
    }
    val settled = abs(targetPx - boundedNext) <= ViewportSettledEpsilonPx
    return if (settled) {
        SmoothHeightStep(heightPx = targetPx, velocityPxPerSec = 0f, settled = true)
    } else {
        SmoothHeightStep(heightPx = boundedNext, velocityPxPerSec = nextVelocity, settled = false)
    }
}

/**
 * 悬浮卡片正文视口的平滑高度控制器。
 *
 * - 首帧直接以真实内容高度落地，绝不从 0dp 弹出放大；
 * - 生长阶段由临界阻尼弹簧平滑推进外框高度；
 * - 触达最大高度上限后外框完全静止，视口保持固定交由用户自行滚动。
 */
@Stable
internal class SmoothStreamingViewportState {
    private val wakeups = Channel<Unit>(capacity = Channel.CONFLATED)
    private var viewportNode: SmoothStreamingViewportNode? = null

    internal var initialized: Boolean = false
        private set
    internal var latestContentPx: Int = 0
    internal var currentHeightPx: Float = 0f
        private set
    private var velocityPxPerSec: Float = 0f
    private var targetHeightPx: Float = 0f
    private var highWaterPx: Float = 0f
    private var settledContentPx: Int = -1
    private var minHeightPx: Int = 0
    private var maxHeightPx: Int = 0
    private var monotonic: Boolean = false

    private val growingState = mutableStateOf(false)

    val isGrowing: Boolean get() = growingState.value

    internal fun attach(node: SmoothStreamingViewportNode) {
        viewportNode = node
        if (abs(targetHeightPx - currentHeightPx) > ViewportSettledEpsilonPx) {
            wakeups.trySend(Unit)
        }
    }

    internal fun detach(node: SmoothStreamingViewportNode) {
        if (viewportNode === node) viewportNode = null
    }

    internal fun onContentMeasured(heightPx: Int) {
        val changed = latestContentPx != heightPx
        latestContentPx = heightPx
        if (changed && initialized) {
            syncTarget(minHeightPx = minHeightPx, maxHeightPx = maxHeightPx, monotonic = monotonic)
        }
    }

    internal fun initialize(
        initialHeightPx: Int,
        minHeightPx: Int,
        maxHeightPx: Int,
        monotonic: Boolean,
    ) {
        this.minHeightPx = minHeightPx
        this.maxHeightPx = maxHeightPx
        this.monotonic = monotonic
        val height = initialHeightPx.toFloat()
        initialized = true
        currentHeightPx = height
        targetHeightPx = height
        velocityPxPerSec = 0f
        highWaterPx = if (monotonic) height else 0f
        settledContentPx = if (monotonic) -1 else latestContentPx
        updateDerivedFlags()
    }

    internal fun syncTarget(
        minHeightPx: Int,
        maxHeightPx: Int,
        monotonic: Boolean,
    ) {
        this.minHeightPx = minHeightPx
        this.maxHeightPx = maxHeightPx
        this.monotonic = monotonic
        if (!initialized) return

        // 自然高度上限收紧（如窗口尺寸变化）时立即夹紧当前高度。
        val maxFloat = maxHeightPx.toFloat()
        val minFloat = minHeightPx.toFloat()
        if (currentHeightPx > maxFloat) {
            currentHeightPx = maxFloat
            if (velocityPxPerSec > 0f) velocityPxPerSec = 0f
        } else if (currentHeightPx < minFloat) {
            currentHeightPx = minFloat
            if (velocityPxPerSec < 0f) velocityPxPerSec = 0f
        }

        val desired = latestContentPx.coerceIn(minHeightPx, maxHeightPx).toFloat()
        val effectiveTarget = if (monotonic) {
            highWaterPx = maxOf(highWaterPx, desired)
            settledContentPx = -1
            highWaterPx.coerceIn(minFloat, maxFloat)
        } else {
            if (settledContentPx < 0) {
                settledContentPx = latestContentPx
            } else if (latestContentPx != settledContentPx) {
                // 流式完全稳定后若内容主动变化（如手动折叠/展开思考过程），释放单调下限以平滑伸缩。
                highWaterPx = 0f
                settledContentPx = latestContentPx
            }
            maxOf(desired, highWaterPx).coerceIn(minFloat, maxFloat)
        }

        targetHeightPx = effectiveTarget
        updateDerivedFlags()
        if (abs(targetHeightPx - currentHeightPx) > ViewportSettledEpsilonPx) {
            wakeups.trySend(Unit)
        }
    }

    suspend fun runFrameClock() {
        while (currentCoroutineContext().isActive) {
            if (!initialized || abs(targetHeightPx - currentHeightPx) <= ViewportSettledEpsilonPx) {
                if (initialized && currentHeightPx != targetHeightPx) {
                    currentHeightPx = targetHeightPx
                    velocityPxPerSec = 0f
                    updateDerivedFlags()
                    viewportNode?.invalidateMeasurement()
                }
                wakeups.receive()
                continue
            }

            var previousFrameNanos = withFrameNanos { it }
            while (currentCoroutineContext().isActive) {
                if (!initialized || abs(targetHeightPx - currentHeightPx) <= ViewportSettledEpsilonPx) {
                    currentHeightPx = targetHeightPx
                    velocityPxPerSec = 0f
                    updateDerivedFlags()
                    viewportNode?.invalidateMeasurement()
                    break
                }
                val frameNanos = withFrameNanos { it }
                val elapsed = ((frameNanos - previousFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                previousFrameNanos = frameNanos
                val step = advanceCriticallyDampedHeight(
                    currentPx = currentHeightPx,
                    velocityPxPerSec = velocityPxPerSec,
                    targetPx = targetHeightPx,
                    elapsedSeconds = elapsed,
                )
                currentHeightPx = step.heightPx.coerceIn(minHeightPx.toFloat(), maxHeightPx.toFloat())
                velocityPxPerSec = step.velocityPxPerSec
                updateDerivedFlags()
                viewportNode?.invalidateMeasurement()
                if (step.settled) break
            }
        }
    }

    private fun updateDerivedFlags() {
        val nextGrowing = initialized && (targetHeightPx - currentHeightPx) > 1f
        if (growingState.value != nextGrowing) {
            growingState.value = nextGrowing
        }
    }
}

private fun Modifier.smoothStreamingViewport(
    state: SmoothStreamingViewportState,
    minHeightPx: Int,
    maxHeightPx: Int,
    monotonic: Boolean,
): Modifier = this then SmoothStreamingViewportElement(
    state = state,
    minHeightPx = minHeightPx,
    maxHeightPx = maxHeightPx,
    monotonic = monotonic,
)

private data class SmoothStreamingViewportElement(
    val state: SmoothStreamingViewportState,
    val minHeightPx: Int,
    val maxHeightPx: Int,
    val monotonic: Boolean,
) : ModifierNodeElement<SmoothStreamingViewportNode>() {
    override fun create(): SmoothStreamingViewportNode = SmoothStreamingViewportNode(
        state = state,
        minHeightPx = minHeightPx,
        maxHeightPx = maxHeightPx,
        monotonic = monotonic,
    )

    override fun update(node: SmoothStreamingViewportNode) {
        node.updateParams(state, minHeightPx, maxHeightPx, monotonic)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "smoothStreamingViewport"
    }
}

internal class SmoothStreamingViewportNode(
    private var state: SmoothStreamingViewportState,
    private var minHeightPx: Int,
    private var maxHeightPx: Int,
    private var monotonic: Boolean,
) : Modifier.Node(), LayoutModifierNode {
    override fun onAttach() {
        state.attach(this)
    }

    override fun onDetach() {
        state.detach(this)
    }

    fun updateParams(
        nextState: SmoothStreamingViewportState,
        nextMinHeightPx: Int,
        nextMaxHeightPx: Int,
        nextMonotonic: Boolean,
    ) {
        val stateChanged = state !== nextState
        val boundsChanged = minHeightPx != nextMinHeightPx || maxHeightPx != nextMaxHeightPx
        val policyChanged = monotonic != nextMonotonic
        if (stateChanged && isAttached) state.detach(this)
        state = nextState
        minHeightPx = nextMinHeightPx
        maxHeightPx = nextMaxHeightPx
        monotonic = nextMonotonic
        if (stateChanged && isAttached) state.attach(this)
        if (boundsChanged || policyChanged) {
            state.syncTarget(minHeightPx, maxHeightPx, monotonic)
            if (boundsChanged && isAttached) invalidateMeasurement()
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        // 区分两层边界：
        // - preferredMax：自然内容高度上限（如 56% 屏高），由流式弹簧追踪，不被软键盘临时压扁篡改；
        // - layoutMax：本帧实际剩余空间（同步响应 IME 与多行输入），在同一 Measure Pass 直接夹紧输出高度。
        val preferredMax = maxHeightPx.coerceAtLeast(0)
        val preferredMin = minHeightPx.coerceIn(0, preferredMax)
        val layoutMax = constraints.maxHeight.coerceIn(0, preferredMax)
        val layoutMin = minHeightPx.coerceIn(0, layoutMax)
        if (!state.initialized) {
            val childConstraints = Constraints(
                minWidth = constraints.minWidth,
                maxWidth = constraints.maxWidth,
                minHeight = layoutMin,
                maxHeight = layoutMax,
            )
            val placeable = measurable.measure(childConstraints)
            val contentPx = if (state.latestContentPx > 0) state.latestContentPx else placeable.height
            val naturalInitialPx = contentPx.coerceIn(preferredMin, preferredMax)
            state.initialize(
                initialHeightPx = naturalInitialPx,
                minHeightPx = preferredMin,
                maxHeightPx = preferredMax,
                monotonic = monotonic,
            )
            val renderPx = naturalInitialPx.coerceIn(layoutMin, layoutMax)
            return layout(placeable.width, renderPx) {
                placeable.place(0, 0)
            }
        }

        val renderPx = state.currentHeightPx.roundToInt().coerceIn(layoutMin, layoutMax)
        val childConstraints = Constraints(
            minWidth = constraints.minWidth,
            maxWidth = constraints.maxWidth,
            minHeight = renderPx,
            maxHeight = renderPx,
        )
        val placeable = measurable.measure(childConstraints)
        state.syncTarget(minHeightPx = preferredMin, maxHeightPx = preferredMax, monotonic = monotonic)
        return layout(placeable.width, renderPx) {
            placeable.place(0, 0)
        }
    }
}

private fun Modifier.reportViewportContentHeight(state: SmoothStreamingViewportState): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        state.onContentMeasured(placeable.height)
        layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }

/**
 * 独立悬浮回复卡片：四角 `28.dp` Miuix 纯色悬浮表面，悬停在底部输入胶囊上方。
 *
 * - 入场仅做固定短距垂直轻滑（`18.dp`）与淡入，零缩放变形、不与正文高度耦合；
 * - 流式生长由 [SmoothStreamingViewportState] 的临界阻尼弹簧平滑推进，触顶后外框与视口完全固定，
 *   不自动向下抢滚，交由用户按自己的阅读速度自由滑动。
 */
@Composable
internal fun AssistantReplyCard(
    messages: List<AgentChatMessageUi>,
    isStreaming: Boolean,
    colors: EtaVoicePanelColors,
    maxBodyHeight: Dp,
    canOpenConversation: Boolean,
    handoffRunning: Boolean,
    onClose: () -> Unit,
    onOpenConversation: () -> Unit,
    onDragDismissProgress: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scrollState = rememberScrollState()
    val viewportState = remember { SmoothStreamingViewportState() }
    val workStreamingStates = remember { mutableStateMapOf<String, StreamingMarkdownState>() }
    val timelineEntries = remember(messages) { messages.toTimelineEntries() }
    val activeWorkProcessKey = if (isStreaming) {
        timelineEntries
            .dropLastWhile { it is AgentTimelineEntry.ToolMedia }
            .lastOrNull()
            .let { it as? AgentTimelineEntry.WorkProcess }
            ?.key
    } else {
        null
    }
    val activeMessageIds = remember(messages) { messages.mapTo(HashSet()) { it.id } }
    SideEffect {
        val stale = workStreamingStates.keys.filterNot { it in activeMessageIds }
        stale.forEach(workStreamingStates::remove)
    }

    val latestAnswer = remember(messages) {
        messages.lastOrNull { it is AgentMessageUi && it.content.isNotBlank() } as? AgentMessageUi
    }
    val hasFooter = latestAnswer != null

    LaunchedEffect(viewportState) {
        viewportState.runFrameClock()
    }

    // 流式输出期间固定阅读视口，绝不自动向下滚动打断阅读；
    // 仅当用户发起多轮追问（第 2 轮及以上）时平滑带入新问题一次，随后立即停止。
    val userTurnIds = remember(messages) {
        messages.mapNotNull { (it as? UserMessageUi)?.id }
    }
    val latestFollowUpTurnId = if (userTurnIds.size > 1) userTurnIds.last() else null
    LaunchedEffect(latestFollowUpTurnId) {
        if (latestFollowUpTurnId == null) return@LaunchedEffect
        withFrameNanos { }
        val target = scrollState.maxValue
        if (target > scrollState.value) {
            try {
                scrollState.animateScrollTo(
                    value = target,
                    animationSpec = tween(durationMillis = 320, easing = CalmScrollEasing),
                )
            } catch (cancelled: CancellationException) {
                if (!isActive) throw cancelled
            }
        }
    }

    // 入场动效：固定 18dp 轻盈上浮 + 柔滑淡入，不做任何 scaleX/scaleY 缩放变形，也不乘以实时高度。
    val enterOffsetPx = with(density) { 18.dp.toPx() }
    val enterProgress = remember { Animatable(0f, visibilityThreshold = CardEnterVisibilityThreshold) }
    val enterAlpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        coroutineScope {
            launch {
                enterAlpha.animateTo(1f, tween(durationMillis = 200, easing = FastOutSlowInEasing))
            }
            launch {
                enterProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = folmeSpring(
                        damping = 0.95f,
                        response = 0.34f,
                        visibilityThreshold = CardEnterVisibilityThreshold,
                    ),
                )
            }
        }
    }

    // 顶部把手手势：下拉跟手关闭、未达阈值平滑回弹、上拉接管进入完整会话。
    val dismissThresholdPx = with(density) { 88.dp.toPx() }
    val handoffThresholdPx = with(density) { 24.dp.toPx() }
    val maxHandoffVisualPx = with(density) { 24.dp.toPx() }
    var measuredCardHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var reboundTrigger by remember { mutableIntStateOf(0) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var handoffPullPx by remember { mutableFloatStateOf(0f) }
    var thresholdHapticSent by remember { mutableStateOf(false) }
    val reboundAnim = remember { Animatable(0f) }
    val canHandoff by rememberUpdatedState(canOpenConversation && !handoffRunning)
    val currentDragDismissProgress by rememberUpdatedState(onDragDismissProgress)

    val handoffReady = canHandoff && handoffPullPx >= handoffThresholdPx
    val handoffProgress = if (canHandoff && handoffThresholdPx > 0f && handoffPullPx > 0f) {
        (handoffPullPx / handoffThresholdPx).coerceIn(0f, 1f)
    } else {
        0f
    }
    LaunchedEffect(handoffReady) {
        if (handoffReady && !thresholdHapticSent) {
            thresholdHapticSent = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        } else if (!handoffReady) {
            thresholdHapticSent = false
        }
    }
    LaunchedEffect(dragOffsetPx, measuredCardHeightPx) {
        val denominator = maxOf(measuredCardHeightPx.toFloat(), dismissThresholdPx * 2f)
        val progress = if (dragOffsetPx > 0f && denominator > 0f) {
            (dragOffsetPx / denominator).coerceIn(0f, 1f)
        } else {
            0f
        }
        currentDragDismissProgress(progress)
    }
    LaunchedEffect(reboundTrigger) {
        if (reboundTrigger == 0 || isDragging) return@LaunchedEffect
        if (abs(dragOffsetPx) > 0.5f) {
            reboundAnim.snapTo(dragOffsetPx)
            reboundAnim.animateTo(0f, folmeSpring(damping = 0.85f, response = 0.35f)) {
                if (!isDragging) dragOffsetPx = value
            }
        } else {
            dragOffsetPx = 0f
            reboundAnim.snapTo(0f)
        }
    }

    val startDrag = rememberUpdatedState {
        isDragging = true
        handoffPullPx = 0f
    }
    val dragBy = rememberUpdatedState { deltaRootY: Float ->
        if (handoffRunning) return@rememberUpdatedState
        val raw = if (dragOffsetPx < 0f) {
            -handoffPullPx + deltaRootY
        } else {
            dragOffsetPx + deltaRootY
        }
        if (raw < 0f && canHandoff) {
            val pull = -raw
            handoffPullPx = pull
            dragOffsetPx = -(pull * 0.32f).coerceAtMost(maxHandoffVisualPx)
        } else if (raw < 0f) {
            handoffPullPx = 0f
            dragOffsetPx = (raw * 0.14f).coerceAtLeast(-10f * density.density)
        } else {
            handoffPullPx = 0f
            dragOffsetPx = raw
        }
    }
    val finishDrag = rememberUpdatedState<(Boolean) -> Unit> { commit ->
        val shouldDismiss = commit && dragOffsetPx >= dismissThresholdPx
        val shouldHandoff = commit && canHandoff && handoffPullPx >= handoffThresholdPx
        handoffPullPx = 0f
        isDragging = false
        when {
            shouldDismiss -> onClose()
            shouldHandoff -> {
                dragOffsetPx = 0f
                onOpenConversation()
            }
            else -> {
                reboundTrigger++
            }
        }
    }

    val topFadeAlpha by animateFloatAsState(
        targetValue = if (scrollState.canScrollBackward) 1f else 0f,
        animationSpec = tween(150),
        label = "assistant_card_top_fade",
    )
    val bottomFadeAlpha by animateFloatAsState(
        targetValue = if (scrollState.canScrollForward || viewportState.isGrowing) 1f else 0f,
        animationSpec = tween(140),
        label = "assistant_card_bottom_fade",
    )
    val minBodyHeightPx = with(density) { 44.dp.roundToPx() }
    val maxBodyHeightPx = with(density) { maxBodyHeight.roundToPx().coerceAtLeast(minBodyHeightPx) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { measuredCardHeightPx = it.height }
            .graphicsLayer {
                alpha = enterAlpha.value
                translationY = enterOffsetPx * (1f - enterProgress.value) + dragOffsetPx
            }
            .assistantFloatingCard(
                surfaceColor = colors.content,
                borderColor = colors.cardBorder,
                dark = colors.dark,
                cornerRadius = 28.dp,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .testTag("eta_assistant_reply_card"),
    ) {
        var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        AssistantCardDragHandle(
            colors = colors,
            handoffReady = handoffReady,
            handoffProgress = handoffProgress,
            modifier = Modifier
                .onGloballyPositioned { handleCoords = it }
                .pointerInput(Unit) {
                    handleCardVerticalDrag(
                        getCoords = { handleCoords },
                        onDragStart = { startDrag.value() },
                        onDrag = { deltaY -> dragBy.value(deltaY) },
                        onDragEnd = { finishDrag.value(true) },
                        onDragCancel = { finishDrag.value(false) },
                    )
                },
        )

        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .smoothStreamingViewport(
                    state = viewportState,
                    minHeightPx = minBodyHeightPx,
                    maxHeightPx = maxBodyHeightPx,
                    monotonic = isStreaming,
                )
                .drawWithContent {
                    drawContent()
                    val topFadePx = 24.dp.toPx()
                    val bottomFadePx = 32.dp.toPx()
                    if (topFadeAlpha > 0.01f && size.height > topFadePx * 1.5f) {
                        val baseAlpha = colors.content.alpha * topFadeAlpha
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to colors.content.copy(alpha = baseAlpha),
                                0.52f to colors.content.copy(alpha = baseAlpha * 0.48f),
                                1f to Color.Transparent,
                                startY = 0f,
                                endY = topFadePx,
                            ),
                            topLeft = Offset.Zero,
                            size = Size(size.width, topFadePx),
                        )
                    }
                    if (bottomFadeAlpha > 0.01f && size.height > bottomFadePx * 1.5f) {
                        val baseAlpha = colors.content.alpha * bottomFadeAlpha
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.45f to colors.content.copy(alpha = baseAlpha * 0.48f),
                                1f to colors.content.copy(alpha = baseAlpha),
                                startY = size.height - bottomFadePx,
                                endY = size.height,
                            ),
                            topLeft = Offset(0f, size.height - bottomFadePx),
                            size = Size(size.width, bottomFadePx),
                        )
                    }
                }
                .verticalScroll(scrollState),
        ) {
            AssistantReplyScrollBody(
                entries = timelineEntries,
                activeWorkProcessKey = activeWorkProcessKey,
                workStreamingStates = workStreamingStates,
                colors = colors,
                modifier = Modifier.reportViewportContentHeight(viewportState),
            )
        }

        if (hasFooter) {
            AssistantCardFooter(
                latestAnswer = latestAnswer,
                colors = colors,
            )
        } else {
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun AssistantReplyScrollBody(
    entries: List<AgentTimelineEntry>,
    activeWorkProcessKey: String?,
    workStreamingStates: Map<String, StreamingMarkdownState>,
    colors: EtaVoicePanelColors,
    modifier: Modifier = Modifier,
) {
    val userTurnCount = remember(entries) {
        entries.count { it is AgentTimelineEntry.Message && it.message is UserMessageUi }
    }
    var seenUserTurns = 0

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { entry ->
            key(entry.key) {
                when (entry) {
                    is AgentTimelineEntry.WorkProcess -> {
                        AgentWorkProcess(
                            id = entry.key,
                            active = entry.key == activeWorkProcessKey,
                            messages = entry.messages,
                            assistantOverlay = true,
                            onOpenBrowser = {},
                            currentBrowserMessageId = null,
                            retainedStreamingStates = workStreamingStates,
                        )
                    }
                    is AgentTimelineEntry.ToolMedia -> {
                        ToolImageMessageCard(
                            messageId = entry.message.id,
                            payload = entry.payload,
                            assistantOverlay = true,
                            onAttachImage = null,
                        )
                    }
                    is AgentTimelineEntry.Message -> {
                        when (val message = entry.message) {
                            is UserMessageUi -> {
                                seenUserTurns++
                                if (userTurnCount > 1 && seenUserTurns > 1 && message.content.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.CenterEnd,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = 260.dp)
                                                .clip(RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                                                .background(colors.userBubble)
                                                .padding(horizontal = 12.dp, vertical = 7.dp),
                                        ) {
                                            Text(
                                                text = message.content,
                                                color = colors.inputPrimary,
                                                fontSize = 14.sp,
                                                lineHeight = 20.sp,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            is AgentMessageUi -> {
                                if (message.content.isNotBlank()) {
                                    AssistantAnswerContent(
                                        message = message,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp),
                                    )
                                }
                            }
                            is SystemNoticeMessageUi -> {
                                AssistantNoticeContent(
                                    message = message,
                                    colors = colors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp),
                                )
                            }
                            is ToolActivityMessageUi -> {
                                if (message.toolName == ImageGenToolCatalog.TOOL_NAME) {
                                    GeneratedImageMessageCard(
                                        message = message,
                                        assistantOverlay = true,
                                        onEditImage = null,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

/**
 * 浮窗正文渲染器：流式阶段与终态共享同一棵 `SelectionContainer` + `MarkdownContent` 树。
 *
 * 运行期事件投影在流式阶段固定将 [AgentMessageUi.renderMarkdown] 置为 false，
 * 因此曾进入过流式态的消息始终走 [AssistantCalmMarkdown]：首帧开篇直接同步解析以落准初始高度，
 * 后续分拍在后台线程增量解析，取消逐字裁剪与离屏 `saveLayer`，彻底消除流式抖动并降低功耗。
 */
@Composable
private fun AssistantAnswerContent(
    message: AgentMessageUi,
    modifier: Modifier = Modifier,
) {
    val useCalmMarkdown = remember(message.id) { message.isStreaming || message.renderMarkdown }
    Column(modifier = modifier) {
        SelectionContainer {
            if (useCalmMarkdown) {
                AssistantCalmMarkdown(
                    messageId = message.id,
                    content = message.content,
                    isStreaming = message.isStreaming,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = message.content,
                    style = MiuixTheme.textStyles.body1.copy(
                        lineHeight = 24.sp,
                        lineHeightStyle = EditorialLineHeightStyle,
                    ),
                    color = MiuixTheme.colorScheme.onSurface,
                )
            }
        }
        if (!message.isStreaming && message.sources.isNotEmpty()) {
            MessageSourcesPill(
                messageId = message.id,
                sources = message.sources,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun AssistantCalmMarkdown(
    messageId: String,
    content: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val style = rememberMarkdownStyle(MarkdownTone.Answer)
    val parserSession = remember(messageId) { StreamingGfmParserSession() }
    var snapshot by remember(messageId) {
        val initial = if (content.isNotEmpty() && content.length <= 1_200) {
            parserSession.parse(content, isComplete = !isStreaming, style = style.inline)
        } else {
            null
        }
        mutableStateOf(initial)
    }
    LaunchedEffect(parserSession, content, isStreaming, style.inline) {
        val current = snapshot
        if (current != null &&
            current.originalSource == content &&
            current.isComplete == !isStreaming &&
            current.document.inlineStyle == style.inline
        ) {
            return@LaunchedEffect
        }
        val parsed = withContext(Dispatchers.Default) {
            parserSession.parse(content, isComplete = !isStreaming, style = style.inline)
        }
        snapshot = parsed
    }

    val parsed = snapshot
    if (parsed != null) {
        MarkdownContent(
            document = parsed.document,
            style = style,
            reveal = null,
            modifier = modifier,
        )
    } else if (content.isNotEmpty()) {
        Text(
            text = content,
            style = style.body,
            modifier = modifier,
        )
    }
}

@Composable
private fun AssistantNoticeContent(
    message: SystemNoticeMessageUi,
    colors: EtaVoicePanelColors,
    modifier: Modifier = Modifier,
) {
    if (message.code == SystemNoticeCode.ModelRetry) {
        Text(
            text = rememberModelRetryStatusText(message),
            color = colors.inputSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = modifier,
        )
        return
    }
    val summary = stringResource(
        when (message.code) {
            SystemNoticeCode.Stopped -> R.string.system_notice_stopped
            SystemNoticeCode.EmptyResult -> R.string.system_notice_empty_result
            SystemNoticeCode.ContextCompaction -> R.string.context_compaction
            SystemNoticeCode.ModelRetry -> R.string.system_notice_model_retry
            SystemNoticeCode.RuntimeFailed -> R.string.system_notice_runtime_failed
            SystemNoticeCode.Interrupted -> R.string.system_notice_interrupted
        },
    )
    val text = buildString {
        append(summary)
        message.detail?.takeIf(String::isNotBlank)?.let { detail ->
            append("\n")
            append(detail)
        }
    }
    SelectionContainer {
        Text(
            text = text,
            color = if (message.code == SystemNoticeCode.RuntimeFailed) colors.error else colors.inputSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            modifier = modifier,
        )
    }
}

@Composable
private fun AssistantCardFooter(
    latestAnswer: AgentMessageUi,
    colors: EtaVoicePanelColors,
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var copied by remember(latestAnswer.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    val answerReady = !latestAnswer.isStreaming && latestAnswer.content.isNotBlank()
    val answerActionsAlpha by animateFloatAsState(
        targetValue = if (answerReady) 1f else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "assistant_footer_answer_alpha",
    )

    // 底部操作栏保持固定 40dp 高度占位：流式输出期间不露半透明孤立按钮，结束后图标平滑浮现且卡片零跳高。
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (answerActionsAlpha > 0.01f) {
            Row(
                modifier = Modifier.graphicsLayer { alpha = answerActionsAlpha },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnswerActionButton(
                    icon = if (copied) ChatActionIcons.Check else ChatActionIcons.Copy,
                    contentDescription = stringResource(
                        if (copied) R.string.copy_copied else R.string.copy_answer,
                    ),
                    onClick = {
                        if (!answerReady) return@AnswerActionButton
                        @Suppress("DEPRECATION")
                        clipboard.setText(AnnotatedString(latestAnswer.content))
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        copied = true
                    },
                    tint = if (copied) colors.accent else null,
                )
                if (answerReady) {
                    SpeechReadAloudButton(latestAnswer.id, latestAnswer.content)
                }
            }
        }
    }
}

@Composable
private fun AssistantCardDragHandle(
    colors: EtaVoicePanelColors,
    handoffReady: Boolean,
    handoffProgress: Float,
    modifier: Modifier = Modifier,
) {
    val handleWidth by animateDpAsState(
        targetValue = if (handoffReady) 46.dp else 36.dp,
        animationSpec = folmeSpring(damping = 0.88f, response = 0.26f),
        label = "assistant_handle_width",
    )
    val handleColor by animateColorAsState(
        targetValue = if (handoffReady) colors.accent else colors.tertiary,
        animationSpec = tween(160),
        label = "assistant_handle_color",
    )
    val hintAlpha by animateFloatAsState(
        targetValue = if (handoffProgress > 0.18f) 1f else 0f,
        animationSpec = tween(140),
        label = "assistant_handoff_hint_alpha",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("eta_assistant_drag_handle"),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .graphicsLayer { translationY = -3.dp.toPx() * hintAlpha }
                .size(width = handleWidth, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(handleColor),
        )
        if (hintAlpha > 0.01f) {
            Text(
                text = stringResource(
                    if (handoffReady) R.string.voice_handoff_release else R.string.voice_handoff_pull,
                ),
                color = if (handoffReady) colors.accent else colors.inputSecondary,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 0.dp)
                    .graphicsLayer { alpha = hintAlpha },
            )
        }
    }
}

private suspend fun PointerInputScope.handleCardVerticalDrag(
    getCoords: () -> LayoutCoordinates?,
    onDragStart: () -> Unit,
    onDrag: (deltaRootY: Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        var activeId = down.id
        val startRoot = getCoords().toRootOffset(down.position)
        var lastRootY = startRoot.y
        val touchSlop = viewConfiguration.touchSlop
        var started = false
        var finished = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val changes = event.changes
                val activeChange = changes.firstOrNull { it.id == activeId }
                if (activeChange == null) {
                    if (started) onDragCancel()
                    finished = true
                    break
                }
                if (!activeChange.pressed) {
                    val nextPointer = changes.firstOrNull { it.pressed }
                    if (nextPointer != null) {
                        activeId = nextPointer.id
                        lastRootY = getCoords().toRootOffset(nextPointer.position).y
                        if (started) nextPointer.consume()
                        continue
                    }
                    if (started) {
                        val releasedCleanly = activeChange.changedToUpIgnoreConsumed() && !activeChange.isConsumed
                        if (releasedCleanly) onDragEnd() else onDragCancel()
                    }
                    finished = true
                    break
                }
                if (activeChange.isConsumed) {
                    if (started) onDragCancel()
                    finished = true
                    break
                }
                val currentRoot = getCoords().toRootOffset(activeChange.position)
                if (!started) {
                    val totalDx = currentRoot.x - startRoot.x
                    val totalDy = currentRoot.y - startRoot.y
                    if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                        finished = true
                        break
                    }
                    if (abs(totalDy) > touchSlop && abs(totalDy) >= abs(totalDx)) {
                        started = true
                        onDragStart()
                        val overSlop = totalDy - sign(totalDy) * touchSlop
                        activeChange.consume()
                        lastRootY = currentRoot.y
                        if (overSlop != 0f) onDrag(overSlop)
                    }
                } else {
                    val deltaRootY = currentRoot.y - lastRootY
                    lastRootY = currentRoot.y
                    activeChange.consume()
                    if (deltaRootY != 0f) onDrag(deltaRootY)
                }
            }
        } finally {
            if (started && !finished) onDragCancel()
        }
    }
}

private fun LayoutCoordinates?.toRootOffset(localPosition: Offset): Offset {
    val coords = this?.takeIf { it.isAttached } ?: return localPosition
    return coords.localToRoot(localPosition)
}
