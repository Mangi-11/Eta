package io.github.mangi.eta.agent.overlay.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.mangi.eta.agent.overlay.AgentOverlayDockGeometry
import io.github.mangi.eta.agent.overlay.OverlayAnchor
import io.github.mangi.eta.agent.overlay.OverlayCardMetrics
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayRect
import io.github.mangi.eta.agent.overlay.OverlayViewport
import io.github.mangi.eta.agent.overlay.OverlayWindowBounds

/**
 * 浮窗在屏幕空间中的连续几何状态桥。
 *
 * 帧率级属性（[collapsedRect]、[miniProgress]、[peekProgress]、[isPressed]）全部设计为在
 * Compose 的 `layout` / `graphicsLayer` / `Shape.createOutline` 阶段读取，避免拖拽与弹簧飞行触发组合期重组。
 */
@Stable
internal class AgentOverlaySpatialState(
    initialViewport: OverlayViewport,
    initialAnchor: OverlayAnchor = OverlayAnchor.TopCenter,
) {
    var viewport: OverlayViewport by mutableStateOf(initialViewport)
    var metrics: OverlayCardMetrics by mutableStateOf(OverlayCardMetrics.fromDensity(initialViewport.density))
    var anchor: OverlayAnchor by mutableStateOf(initialAnchor)
    /** 展开舞台时锁定的起飞锚点，确保从展开态直接触发贴边飞回时舞台起点不发生瞬间跳变。 */
    var stageOriginAnchor: OverlayAnchor by mutableStateOf(initialAnchor)
    var activeEdge: OverlayDockEdge by mutableStateOf(resolveEdge(initialAnchor))

    var collapsedRect: OverlayRect by mutableStateOf(
        AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = initialAnchor,
            viewport = initialViewport,
            metrics = OverlayCardMetrics.fromDensity(initialViewport.density),
            virtualDisplayActive = false,
        ),
    )
    var compactBounds: OverlayWindowBounds by mutableStateOf(
        AgentOverlayDockGeometry.resolveCompactWindowBounds(
            cardRect = collapsedRect,
            anchor = initialAnchor,
            viewport = initialViewport,
            metrics = metrics,
        ),
    )

    var miniProgress: Float by mutableFloatStateOf(AgentOverlayDockGeometry.anchorToMiniProgress(initialAnchor))
    var peekProgress: Float by mutableFloatStateOf(AgentOverlayDockGeometry.anchorToPeekProgress(initialAnchor))
    var isPressed: Boolean by mutableStateOf(false)

    fun snapToAnchor(
        targetAnchor: OverlayAnchor,
        virtualDisplayActive: Boolean,
    ) {
        anchor = targetAnchor
        activeEdge = resolveEdge(targetAnchor)
        val rect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = targetAnchor,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = virtualDisplayActive,
        )
        collapsedRect = rect
        miniProgress = AgentOverlayDockGeometry.anchorToMiniProgress(targetAnchor)
        peekProgress = AgentOverlayDockGeometry.anchorToPeekProgress(targetAnchor)
        compactBounds = AgentOverlayDockGeometry.resolveCompactWindowBounds(
            cardRect = rect,
            anchor = targetAnchor,
            viewport = viewport,
            metrics = metrics,
        )
    }

    companion object {
        fun resolveEdge(anchor: OverlayAnchor): OverlayDockEdge = when (anchor) {
            OverlayAnchor.TopCenter -> OverlayDockEdge.RIGHT
            is OverlayAnchor.SideMini -> anchor.edge
            is OverlayAnchor.EdgePeek -> anchor.edge
        }
    }
}
