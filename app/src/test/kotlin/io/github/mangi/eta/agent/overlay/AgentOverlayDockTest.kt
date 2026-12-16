package io.github.mangi.eta.agent.overlay

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentOverlayDockTest {

    private val viewport = OverlayViewport(
        widthPx = 1080,
        heightPx = 2400,
        safeTopPx = 96,
        safeBottomPx = 72,
        density = 3f,
    )
    private val metrics = OverlayCardMetrics.fromDensity(3f)

    @Test
    fun dragMiniProgressIncreasesContinuouslyAsFingerLeavesTopCenter() {
        val topRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = OverlayAnchor.TopCenter,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertEquals(
            0f,
            AgentOverlayDockGeometry.computeDragMiniProgress(topRect.centerX, topRect.centerY, topRect, viewport),
            0.001f,
        )

        val midProgress = AgentOverlayDockGeometry.computeDragMiniProgress(
            currentCenterX = topRect.centerX + viewport.dpToPx(45f),
            currentCenterY = topRect.centerY + viewport.dpToPx(20f),
            topCenterRect = topRect,
            viewport = viewport,
        )
        assertTrue("Expected intermediate morph progress, got $midProgress", midProgress in 0.1f..0.9f)

        val fullProgress = AgentOverlayDockGeometry.computeDragMiniProgress(
            currentCenterX = topRect.centerX,
            currentCenterY = topRect.centerY + viewport.dpToPx(120f),
            topCenterRect = topRect,
            viewport = viewport,
        )
        assertEquals(1f, fullProgress, 0.001f)
    }

    @Test
    fun velocityFlingProjectsAcrossCenterlineAndSnapsToTargetSide() {
        // 手指仍在屏幕右半侧（x = 640），但以较快初速度向左轻甩，应预测落点跨过中线并吸附到左边缘。
        val currentRect = OverlayRect(left = 600f, top = 700f, width = 144f, height = 258f)
        val anchor = AgentOverlayDockGeometry.resolveReleaseAnchor(
            startAnchor = OverlayAnchor.TopCenter,
            currentRect = currentRect,
            velocityX = -2600f,
            velocityY = 200f,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertTrue("Expected SideMini on LEFT, got $anchor", anchor is OverlayAnchor.SideMini)
        assertEquals(OverlayDockEdge.LEFT, (anchor as OverlayAnchor.SideMini).edge)
    }

    @Test
    fun outwardSwipeNearEdgeAndUpwardSwipeFromTopTuckIntoEdgePeek() {
        // 1. 从顶中胶囊快速上推 -> 直接归边半隐为光刃耳标，让出顶部栏。
        val topRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = OverlayAnchor.TopCenter,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        val fromTopSwipeUp = AgentOverlayDockGeometry.resolveReleaseAnchor(
            startAnchor = OverlayAnchor.TopCenter,
            currentRect = topRect,
            velocityX = 120f,
            velocityY = -2400f,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertTrue("Expected EdgePeek on upward swipe, got $fromTopSwipeUp", fromTopSwipeUp is OverlayAnchor.EdgePeek)

        // 2. 在右侧微缩挂件上向屏幕外侧轻拨 -> 滑入右边缘化为 EdgePeek。
        val rightMini = OverlayAnchor.SideMini(OverlayDockEdge.RIGHT, 0.35f)
        val rightRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = rightMini,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        val outwardTuck = AgentOverlayDockGeometry.resolveReleaseAnchor(
            startAnchor = rightMini,
            currentRect = rightRect,
            velocityX = 1900f,
            velocityY = 80f,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertTrue("Expected EdgePeek on outward flick, got $outwardTuck", outwardTuck is OverlayAnchor.EdgePeek)
        assertEquals(OverlayDockEdge.RIGHT, (outwardTuck as OverlayAnchor.EdgePeek).edge)
    }

    @Test
    fun draggingBackIntoTopFunnelRestoresTopCenterCapsule() {
        val sideOrigin = OverlayAnchor.SideMini(OverlayDockEdge.LEFT, 0.4f)
        val nearTopCenter = OverlayRect(
            left = 420f,
            top = viewport.safeTopPx + 24f,
            width = 144f,
            height = 258f,
        )
        val restored = AgentOverlayDockGeometry.resolveReleaseAnchor(
            startAnchor = sideOrigin,
            currentRect = nearTopCenter,
            velocityX = 50f,
            velocityY = -40f,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertEquals(OverlayAnchor.TopCenter, restored)
    }

    @Test
    fun imePopupLiftsLowerDockedOverlayAndRestoresWhenDismissed() {
        val lowAnchor = OverlayAnchor.SideMini(OverlayDockEdge.RIGHT, verticalFraction = 0.9f)
        val restingRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = lowAnchor,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        val imeHeight = 960
        val viewportWithIme = viewport.copy(imeBottomPx = imeHeight)
        val liftedRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = lowAnchor,
            viewport = viewportWithIme,
            metrics = metrics,
            virtualDisplayActive = true,
        )

        val keyboardTop = viewport.heightPx - imeHeight
        assertTrue(
            "Lifted bottom (${liftedRect.bottom}) should stay above keyboard top ($keyboardTop)",
            liftedRect.bottom <= keyboardTop - metrics.verticalSafePaddingPx + 0.5f,
        )
        assertTrue(liftedRect.top < restingRect.top)

        // 软键盘收起后回到原比例高度。
        val restoredRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = lowAnchor,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        assertEquals(restingRect.top, restoredRect.top, 0.01f)

        // 展开态舞台（如补充指令输入）在软键盘弹起时同样避开键盘遮挡。
        val stageRect = AgentOverlayDockGeometry.resolveExpandedStageRect(
            originAnchor = lowAnchor,
            viewport = viewportWithIme,
            metrics = metrics,
            stageWidthPx = viewport.dpToPx(296f),
            stageHeightPx = viewport.dpToPx(220f),
        )
        assertTrue(stageRect.bottom <= keyboardTop - metrics.verticalSafePaddingPx + 0.5f)
    }

    @Test
    fun compactWindowBoundsKeepEdgePeekTightAgainstScreenBorder() {
        val peekAnchor = OverlayAnchor.EdgePeek(OverlayDockEdge.RIGHT, 0.25f)
        val peekRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = peekAnchor,
            viewport = viewport,
            metrics = metrics,
            virtualDisplayActive = true,
        )
        val winBounds = AgentOverlayDockGeometry.resolveCompactWindowBounds(
            cardRect = peekRect,
            anchor = peekAnchor,
            viewport = viewport,
            metrics = metrics,
        )
        assertEquals(viewport.widthPx, winBounds.x + winBounds.width)
        assertTrue(
            "EdgePeek window width (${winBounds.width}px) must stay narrow to preserve system back gesture",
            winBounds.width <= viewport.dpToPx(28f),
        )
    }

    @Test
    fun dockStorePersistsUserChoiceAndRestoresEdgePeekAsVisibleSideMini() {
        val memoryPrefs = InMemorySharedPreferences()
        val store = AgentOverlayDockStore { memoryPrefs }

        val initial = store.load()
        assertFalse(initial.userCustomized)
        assertEquals(OverlayAnchor.TopCenter, initial.anchor)

        store.saveUserAnchor(OverlayAnchor.SideMini(OverlayDockEdge.LEFT, 0.38f))
        val savedSide = store.load()
        assertTrue(savedSide.userCustomized)
        assertEquals(OverlayAnchor.SideMini(OverlayDockEdge.LEFT, 0.38f), savedSide.anchor)

        // 以贴边半隐结束时，下次新会话恢复为同侧同高度的可见微缩挂件。
        store.saveUserAnchor(OverlayAnchor.EdgePeek(OverlayDockEdge.RIGHT, 0.62f))
        val restoredFromPeek = store.load()
        assertTrue(restoredFromPeek.userCustomized)
        assertEquals(OverlayAnchor.SideMini(OverlayDockEdge.RIGHT, 0.62f), restoredFromPeek.anchor)

        // 用户主动拖回顶中后保留 customized 标记，后续不再自动移往侧边。
        store.saveUserAnchor(OverlayAnchor.TopCenter)
        val savedTop = store.load()
        assertTrue(savedTop.userCustomized)
        assertEquals(OverlayAnchor.TopCenter, savedTop.anchor)
    }

    @Test
    fun coverAlphasKeepEdgePeekFreeOfCapsuleAndMiniLeakage() {
        val topAlphas = AgentOverlayDockGeometry.resolveCoverAlphas(
            miniProgress = AgentOverlayDockGeometry.anchorToMiniProgress(OverlayAnchor.TopCenter),
            peekProgress = AgentOverlayDockGeometry.anchorToPeekProgress(OverlayAnchor.TopCenter),
            expandProgress = 0f,
        )
        assertEquals(1f, topAlphas.capsule, 0.001f)
        assertEquals(0f, topAlphas.mini, 0.001f)
        assertEquals(0f, topAlphas.peek, 0.001f)

        val sideMiniAnchor = OverlayAnchor.SideMini(OverlayDockEdge.LEFT, 0.3f)
        val miniAlphas = AgentOverlayDockGeometry.resolveCoverAlphas(
            miniProgress = AgentOverlayDockGeometry.anchorToMiniProgress(sideMiniAnchor),
            peekProgress = AgentOverlayDockGeometry.anchorToPeekProgress(sideMiniAnchor),
            expandProgress = 0f,
        )
        assertEquals(0f, miniAlphas.capsule, 0.001f)
        assertEquals(1f, miniAlphas.mini, 0.001f)
        assertEquals(0f, miniAlphas.peek, 0.001f)

        for (edge in OverlayDockEdge.entries) {
            val peekAnchor = OverlayAnchor.EdgePeek(edge, 0.3f)
            val peekAlphas = AgentOverlayDockGeometry.resolveCoverAlphas(
                miniProgress = AgentOverlayDockGeometry.anchorToMiniProgress(peekAnchor),
                peekProgress = AgentOverlayDockGeometry.anchorToPeekProgress(peekAnchor),
                expandProgress = 0f,
            )
            assertEquals("EdgePeek($edge) must not leak capsule layer", 0f, peekAlphas.capsule, 0.001f)
            assertEquals("EdgePeek($edge) must not leak mini layer", 0f, peekAlphas.mini, 0.001f)
            assertEquals("EdgePeek($edge) must show peek blade at full opacity", 1f, peekAlphas.peek, 0.001f)
        }

        // 侧边拖入边缘过渡区（miniP=1, peekP=0.6..0.85）以及极端组合（miniP=0, peekP=1）均不得负负得正泄漏。
        val draggingIntoPeek = AgentOverlayDockGeometry.resolveCoverAlphas(
            miniProgress = 1f,
            peekProgress = 0.85f,
            expandProgress = 0f,
        )
        assertEquals(0f, draggingIntoPeek.capsule, 0.001f)
        assertEquals(0f, draggingIntoPeek.mini, 0.001f)
        assertTrue(draggingIntoPeek.peek > 0.7f)

        val crossExtreme = AgentOverlayDockGeometry.resolveCoverAlphas(
            miniProgress = 0f,
            peekProgress = 1f,
            expandProgress = 0f,
        )
        assertEquals(0f, crossExtreme.capsule, 0.001f)
        assertEquals(0f, crossExtreme.mini, 0.001f)
        assertEquals(1f, crossExtreme.peek, 0.001f)

        // 展开舞台完全显现时三层收起态外壳均应归零。
        val expanded = AgentOverlayDockGeometry.resolveCoverAlphas(
            miniProgress = 1f,
            peekProgress = 1f,
            expandProgress = 1f,
        )
        assertEquals(0f, expanded.capsule, 0.001f)
        assertEquals(0f, expanded.mini, 0.001f)
        assertEquals(0f, expanded.peek, 0.001f)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
                apply { pending[key] = values?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }
}
