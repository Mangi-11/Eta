package io.github.mangi.eta.agent.device

internal enum class ScrollEvidence {
    MOVED_BY_EVENT,
    MOVED_BY_ANCHOR_MOTION,
    MOVED_BY_CONTENT_CHANGE,
    DIRECTION_MISMATCH,
    AT_BOUNDARY,
    UNVERIFIED,
}

internal enum class ScrollMovementSource {
    EVENT,
    ANCHOR_MOTION,
}

internal object ScrollEvidenceContract {
    fun normalizeAccessibilityDelta(value: Int): Int? =
        value.takeUnless { it == ACCESSIBILITY_UNDEFINED }

    /**
     * 综合滚动事件与锚点位移：
     * 信息流滚动时顶栏收缩或微幅回弹可能触发极小的反向事件，若真实内容锚点显示了同向大幅位移，以锚点为准。
     */
    fun resolveMovement(
        direction: ScrollDirection,
        eventDelta: Int?,
        anchorDelta: Int?,
    ): Pair<Int?, ScrollMovementSource?> {
        val meaningfulEvent = eventDelta?.takeIf { it != 0 }
        val meaningfulAnchor = anchorDelta?.takeIf { it != 0 }
        if (
            meaningfulEvent != null &&
            meaningfulAnchor != null &&
            meaningfulEvent.sign() != direction.scrollDeltaSign &&
            meaningfulAnchor.sign() == direction.scrollDeltaSign &&
            kotlin.math.abs(meaningfulEvent) < MINOR_EVENT_JITTER_PX &&
            kotlin.math.abs(meaningfulAnchor) >= SUBSTANTIAL_ANCHOR_MOTION_PX
        ) {
            return meaningfulAnchor to ScrollMovementSource.ANCHOR_MOTION
        }
        return when {
            meaningfulEvent != null -> meaningfulEvent to ScrollMovementSource.EVENT
            meaningfulAnchor != null -> meaningfulAnchor to ScrollMovementSource.ANCHOR_MOTION
            else -> null to null
        }
    }

    fun classify(
        direction: ScrollDirection,
        delta: Int?,
        movementSource: ScrollMovementSource?,
        atBoundary: Boolean,
        contentChanged: Boolean = false,
    ): ScrollEvidence {
        if (
            delta != null &&
            delta != 0 &&
            delta.sign() != direction.scrollDeltaSign
        ) {
            return ScrollEvidence.DIRECTION_MISMATCH
        }
        if (delta != null && delta != 0) {
            return when (movementSource) {
                ScrollMovementSource.EVENT -> ScrollEvidence.MOVED_BY_EVENT
                ScrollMovementSource.ANCHOR_MOTION -> ScrollEvidence.MOVED_BY_ANCHOR_MOTION
                null -> ScrollEvidence.UNVERIFIED
            }
        }
        if (contentChanged) return ScrollEvidence.MOVED_BY_CONTENT_CHANGE
        if (atBoundary) return ScrollEvidence.AT_BOUNDARY
        return ScrollEvidence.UNVERIFIED
    }

    /**
     * 整屏翻页后旧列表项可能全部滚出视野，导致前后锚点交集不足以算出像素差；
     * 若容器内的可见语义内容（文本或描述）已发生实质性更替，同样证明滚动生效。
     */
    fun hasSubstantialContentTurnover(
        beforeAnchorKeys: List<String>,
        afterAnchorKeys: List<String>,
    ): Boolean {
        val beforeSemantic = beforeAnchorKeys.mapNotNullTo(hashSetOf(), ::semanticSignature)
        val afterSemantic = afterAnchorKeys.mapNotNullTo(hashSetOf(), ::semanticSignature)
        if (beforeSemantic.isEmpty() || afterSemantic.isEmpty()) return false
        val unionSize = (beforeSemantic + afterSemantic).size
        if (unionSize < MIN_TURNOVER_UNION_ANCHORS) return false
        val overlap = beforeSemantic.count { it in afterSemantic }
        val changed = unionSize - overlap
        return changed * 100 >= unionSize * MIN_TURNOVER_PERCENT
    }

    private fun semanticSignature(key: String): String? {
        // key 结构为 uniqueId|className|viewId|text|desc；只看末两段语义内容，排除动态刷新但不换内容的空容器。
        val parts = key.split('|', limit = 5)
        if (parts.size < 5) return null
        val text = parts[3].trim()
        val desc = parts[4].trim()
        if (text.isBlank() && desc.isBlank()) return null
        return "$text|$desc"
    }

    private fun Int.sign(): Int = when {
        this > 0 -> 1
        this < 0 -> -1
        else -> 0
    }

    private const val ACCESSIBILITY_UNDEFINED = -1
    private const val MINOR_EVENT_JITTER_PX = 24
    private const val SUBSTANTIAL_ANCHOR_MOTION_PX = 48
    private const val MIN_TURNOVER_UNION_ANCHORS = 3
    private const val MIN_TURNOVER_PERCENT = 40
}
