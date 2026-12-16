package io.github.mangi.eta.agent.device

/** 滚动容器轴语义、候选排序与嵌套滚动事件归属判定。 */
internal object ScrollAxisContract {
    data class CandidateMetric(
        val area: Long,
        val supportRank: Int,
        val depth: Int,
    )

    /** 明确暴露另一滚动轴时禁止手势兜底，避免把滚动误变成列表项侧滑。 */
    fun exposesOnlyOppositeAxis(
        requestedAxis: ScrollAxis,
        hasVerticalActions: Boolean,
        hasHorizontalActions: Boolean,
    ): Boolean = when (requestedAxis) {
        ScrollAxis.VERTICAL -> hasHorizontalActions && !hasVerticalActions
        ScrollAxis.HORIZONTAL -> hasVerticalActions && !hasHorizontalActions
    }

    /**
     * 传统 `ViewPager` / `HorizontalScrollView` 只支持横向滑动，且常只暴露无轴语义的
     * `ACTION_SCROLL_FORWARD/BACKWARD`。请求纵向滚动且节点没有明确纵向动作时应排除，
     * 避免比内部 `RecyclerView` 面积略大的外层分页器抢走滚动目标。
     * 注意：`ViewPager2` 支持纵向翻页（如短视频流），不在排除之列。
     */
    fun isOppositeAxisContainerClass(
        requestedAxis: ScrollAxis,
        className: String,
        hasMatchingAxisActions: Boolean,
    ): Boolean {
        if (hasMatchingAxisActions) return false
        val simpleName = className.substringAfterLast('.')
        return when (requestedAxis) {
            ScrollAxis.VERTICAL -> simpleName == "ViewPager" || simpleName == "HorizontalScrollView"
            ScrollAxis.HORIZONTAL -> simpleName == "ScrollView" || simpleName == "NestedScrollView"
        }
    }

    /** FORWARD/BACKWARD 没有轴语义；仅在已有明确纵向且无横向证据时可作纵向兼容。 */
    fun mayTreatLegacyActionsAsVertical(
        requestedAxis: ScrollAxis,
        hasVerticalActions: Boolean,
        hasHorizontalActions: Boolean,
    ): Boolean =
        requestedAxis == ScrollAxis.VERTICAL &&
            hasVerticalActions &&
            !hasHorizontalActions

    /**
     * 选择最佳滚动容器：
     * 在面积达到最大候选 20% 以上的主体容器中，优先选择明确支持目标方向（`supportRank > 0`）的容器，
     * 再按面积与浅层度排序；避免略大的无方向外层壳抢走内部真实列表。
     */
    fun selectBestCandidateIndex(candidates: List<CandidateMetric>): Int? {
        if (candidates.isEmpty()) return null
        val maxArea = candidates.maxOf(CandidateMetric::area)
        val areaFloor = (maxArea / 5L).coerceAtLeast(1L)
        val indexed = candidates.withIndex()
        val directionalPrimary = indexed.filter { (_, c) -> c.area >= areaFloor && c.supportRank > 0 }
        if (directionalPrimary.isNotEmpty()) {
            return directionalPrimary.maxWithOrNull(
                compareBy<IndexedValue<CandidateMetric>> { it.value.supportRank }
                    .thenBy { it.value.area }
                    .thenBy { -it.value.depth },
            )?.index
        }
        return indexed.maxWithOrNull(
            compareBy<IndexedValue<CandidateMetric>> { it.value.area }
                .thenBy { it.value.supportRank }
                .thenBy { -it.value.depth },
        )?.index
    }

    /**
     * 手势滑动外层容器（如 `CoordinatorLayout` / `SwipeRefreshLayout` / `ViewPager`）时，
     * 真实发出 `TYPE_VIEW_SCROLLED` 的常是内部子 `RecyclerView`。
     * 当事件源超过 50% 面积落在目标容器范围内时，认定为本次手势驱动的嵌套滚动。
     */
    fun matchesNestedScrollBounds(
        sourceLeft: Int,
        sourceTop: Int,
        sourceRight: Int,
        sourceBottom: Int,
        targetLeft: Int,
        targetTop: Int,
        targetRight: Int,
        targetBottom: Int,
    ): Boolean {
        val srcW = (sourceRight - sourceLeft).toLong()
        val srcH = (sourceBottom - sourceTop).toLong()
        val tgtW = (targetRight - targetLeft).toLong()
        val tgtH = (targetBottom - targetTop).toLong()
        if (srcW <= 0L || srcH <= 0L || tgtW <= 0L || tgtH <= 0L) return false
        val overlapW = (minOf(sourceRight, targetRight) - maxOf(sourceLeft, targetLeft)).toLong()
        val overlapH = (minOf(sourceBottom, targetBottom) - maxOf(sourceTop, targetTop)).toLong()
        if (overlapW <= 0L || overlapH <= 0L) return false
        val sourceArea = srcW * srcH
        val overlapArea = overlapW * overlapH
        return overlapArea * 2L >= sourceArea
    }
}
