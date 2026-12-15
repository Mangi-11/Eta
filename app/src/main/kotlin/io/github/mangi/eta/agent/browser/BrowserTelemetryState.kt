package io.github.mangi.eta.agent.browser

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap

internal enum class BrowserViewportMode(val wireName: String) {
    MOBILE("mobile"),
    DESKTOP("desktop");

    companion object {
        fun fromWire(value: String?): BrowserViewportMode? = when (value?.trim()?.lowercase()) {
            "mobile" -> MOBILE
            "desktop" -> DESKTOP
            else -> null
        }
    }
}

@Immutable
internal data class BrowserNormalizedPoint(
    val x: Float,
    val y: Float,
)

@Immutable
internal data class BrowserNormalizedRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

@Immutable
internal data class BrowserPendingDialogState(
    val id: String,
    val kind: String,
    val message: String,
    val defaultValue: String? = null,
    val origin: String = "",
)

/**
 * 面向 Compose 120fps 矢量轨迹层的归一化视觉事件。
 *
 * 全部坐标均以 0..1 归一化表示，使手机画中画舞台、微缩镜与平板伴随分屏共享同一事件流且不随容器缩放偏移。
 */
@Immutable
internal sealed interface BrowserLiveVisualEffect {
    val sequence: Long
    val label: String

    @Immutable
    data class CursorMove(
        override val sequence: Long,
        val target: BrowserNormalizedPoint,
        override val label: String = "",
        val rect: BrowserNormalizedRect? = null,
    ) : BrowserLiveVisualEffect

    @Immutable
    data class TapRipple(
        override val sequence: Long,
        val point: BrowserNormalizedPoint,
        val longPress: Boolean = false,
        val doubleTap: Boolean = false,
        override val label: String = "",
        val rect: BrowserNormalizedRect? = null,
    ) : BrowserLiveVisualEffect

    @Immutable
    data class SwipeTrail(
        override val sequence: Long,
        val start: BrowserNormalizedPoint,
        val end: BrowserNormalizedPoint,
        val durationMs: Int = 360,
        override val label: String = "",
    ) : BrowserLiveVisualEffect

    @Immutable
    data class ScanBeam(
        override val sequence: Long,
        override val label: String = "",
    ) : BrowserLiveVisualEffect

    @Immutable
    data class InputPulse(
        override val sequence: Long,
        val rect: BrowserNormalizedRect? = null,
        val point: BrowserNormalizedPoint? = null,
        val sensitive: Boolean = false,
        override val label: String = "",
    ) : BrowserLiveVisualEffect

    @Immutable
    data class TargetHighlight(
        override val sequence: Long,
        val rect: BrowserNormalizedRect,
        override val label: String = "",
    ) : BrowserLiveVisualEffect
}

/** 内存直传的实时预览帧，避免预览路径反复执行 JPEG/Base64 编解码。 */
@Immutable
internal data class BrowserLiveFrame(
    val sequence: Long,
    val bitmap: ImageBitmap,
    val width: Int,
    val height: Int,
)

/** 单次浏览器操作的关键帧回执，用于聊天流工具组展开后的横向胶片带回溯。 */
@Immutable
internal data class BrowserActionReceipt(
    val id: String,
    val action: String,
    val label: String,
    val host: String,
    val timestampMs: Long,
    val thumbnail: ImageBitmap? = null,
    val focusPoint: BrowserNormalizedPoint? = null,
    val focusRect: BrowserNormalizedRect? = null,
    val sensitiveSkipped: Boolean = false,
)

internal data class BrowserSessionSnapshot(
    val available: Boolean = false,
    val url: String = "",
    val displayUrl: String = "",
    val host: String = "",
    val title: String = "",
    val isLoading: Boolean = false,
    val isPageVisible: Boolean = false,
    val hasCommittedPage: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val error: String? = null,
    val isUserControlling: Boolean = false,
    val lastAgentRunId: String? = null,
    val lastAgentToolCallId: String? = null,
    val isAgentActive: Boolean = false,
    val activeAction: String? = null,
    val activeActionLabel: String? = null,
    val viewportMode: BrowserViewportMode = BrowserViewportMode.DESKTOP,
    val viewportWidth: Int = 1_280,
    val viewportHeight: Int = 800,
    val pendingDialog: BrowserPendingDialogState? = null,
    val needsUserAttention: Boolean = false,
    val attentionMessage: String? = null,
    val audioMuted: Boolean = true,
    val lastVisualEffect: BrowserLiveVisualEffect? = null,
    val frameSequence: Long = 0L,
)

internal data class BrowserSnapshotElement(
    val ref: String,
    val role: String,
    val name: String,
    val text: String = "",
    val value: String? = null,
    val disabled: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val expanded: Boolean? = null,
    val sensitive: Boolean = false,
    val inViewport: Boolean = true,
    val cssX: Float = 0f,
    val cssY: Float = 0f,
    val cssWidth: Float = 0f,
    val cssHeight: Float = 0f,
    val normalizedRect: BrowserNormalizedRect? = null,
    val frameId: String? = null,
    val frameOrigin: String? = null,
)
