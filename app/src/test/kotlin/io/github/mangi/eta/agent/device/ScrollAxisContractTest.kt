package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollAxisContractTest {
    @Test
    fun `horizontal only target rejects vertical request`() {
        assertTrue(
            ScrollAxisContract.exposesOnlyOppositeAxis(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = false,
                hasHorizontalActions = true,
            ),
        )
    }

    @Test
    fun `vertical only target rejects horizontal request`() {
        assertTrue(
            ScrollAxisContract.exposesOnlyOppositeAxis(
                requestedAxis = ScrollAxis.HORIZONTAL,
                hasVerticalActions = true,
                hasHorizontalActions = false,
            ),
        )
    }

    @Test
    fun `same axis both axes and unknown axis do not reject prematurely`() {
        assertFalse(
            ScrollAxisContract.exposesOnlyOppositeAxis(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = true,
                hasHorizontalActions = false,
            ),
        )
        assertFalse(
            ScrollAxisContract.exposesOnlyOppositeAxis(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = true,
                hasHorizontalActions = true,
            ),
        )
        assertFalse(
            ScrollAxisContract.exposesOnlyOppositeAxis(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = false,
                hasHorizontalActions = false,
            ),
        )
    }

    @Test
    fun `legacy forward backward alone is never assumed vertical`() {
        assertFalse(
            ScrollAxisContract.mayTreatLegacyActionsAsVertical(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = false,
                hasHorizontalActions = false,
            ),
        )
        assertFalse(
            ScrollAxisContract.mayTreatLegacyActionsAsVertical(
                requestedAxis = ScrollAxis.HORIZONTAL,
                hasVerticalActions = false,
                hasHorizontalActions = true,
            ),
        )
        assertTrue(
            ScrollAxisContract.mayTreatLegacyActionsAsVertical(
                requestedAxis = ScrollAxis.VERTICAL,
                hasVerticalActions = true,
                hasHorizontalActions = false,
            ),
        )
    }

    @Test
    fun `legacy ViewPager without vertical actions is rejected for vertical scroll while ViewPager2 stays eligible`() {
        assertTrue(
            ScrollAxisContract.isOppositeAxisContainerClass(
                requestedAxis = ScrollAxis.VERTICAL,
                className = "androidx.viewpager.widget.ViewPager",
                hasMatchingAxisActions = false,
            ),
        )
        assertTrue(
            ScrollAxisContract.isOppositeAxisContainerClass(
                requestedAxis = ScrollAxis.VERTICAL,
                className = "android.widget.HorizontalScrollView",
                hasMatchingAxisActions = false,
            ),
        )
        assertFalse(
            ScrollAxisContract.isOppositeAxisContainerClass(
                requestedAxis = ScrollAxis.VERTICAL,
                className = "androidx.viewpager2.widget.ViewPager2",
                hasMatchingAxisActions = false,
            ),
        )
        assertFalse(
            ScrollAxisContract.isOppositeAxisContainerClass(
                requestedAxis = ScrollAxis.VERTICAL,
                className = "androidx.viewpager.widget.ViewPager",
                hasMatchingAxisActions = true,
            ),
        )
    }

    @Test
    fun `directional child list beats slightly larger non-directional outer wrapper`() {
        val outerWrapper = ScrollAxisContract.CandidateMetric(area = 2_850_000L, supportRank = 0, depth = 3)
        val innerRecycler = ScrollAxisContract.CandidateMetric(area = 2_590_000L, supportRank = 4, depth = 4)
        val tinyBadge = ScrollAxisContract.CandidateMetric(area = 50_000L, supportRank = 4, depth = 6)

        assertEquals(1, ScrollAxisContract.selectBestCandidateIndex(listOf(outerWrapper, innerRecycler)))
        // 极小控件不足最大容器面积 20%，不能抢走主体容器。
        assertEquals(0, ScrollAxisContract.selectBestCandidateIndex(listOf(outerWrapper, tinyBadge)))
    }

    @Test
    fun `nested scroll bounds match inner recycler while rejecting unrelated toolbar`() {
        // 评论区 RecyclerView 位于外层 ViewPager 内部
        assertTrue(
            ScrollAxisContract.matchesNestedScrollBounds(
                sourceLeft = 0, sourceTop = 1103, sourceRight = 1440, sourceBottom = 2905,
                targetLeft = 0, targetTop = 1103, targetRight = 1440, targetBottom = 3080,
            ),
        )
        // 顶部独立标签栏不在下方评论容器范围内
        assertFalse(
            ScrollAxisContract.matchesNestedScrollBounds(
                sourceLeft = 0, sourceTop = 200, sourceRight = 1440, sourceBottom = 320,
                targetLeft = 0, targetTop = 1103, targetRight = 1440, targetBottom = 3080,
            ),
        )
    }
}
