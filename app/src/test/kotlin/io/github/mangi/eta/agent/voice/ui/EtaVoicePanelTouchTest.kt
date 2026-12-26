package io.github.mangi.eta.agent.voice.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.app.AgentAppTheme
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h896dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EtaVoicePanelTouchTest {
    @Test
    fun processingWithoutAnswerStaysCompactInComposerWithoutPrematureCardOrDuplicateStatus() = withPanel { panel ->
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕内容"),
                ThinkingMessageUi(id = "t1", content = "先识别当前界面结构", isStreaming = true),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(40)
        assertNull("正文产出前不应提前弹出大卡片遮挡屏幕", panel.findByTag("eta_assistant_reply_card"))
        assertNotNull("等待态应在底部悬浮胶囊内展示进度状态", panel.findByTag("eta_assistant_processing_status"))
        val analyzingLabel = panel.string(R.string.work_analyzing)
        val occurrences = panel.collectAllVisibleTexts().count { it == analyzingLabel }
        assertEquals("等待状态文案只能出现一次，不能重复堆叠", 1, occurrences)
    }

    @Test
    fun streamingMarkdownRendersFormattedTextEvenWhenProjectorMarksRenderMarkdownFalse() = withPanel { panel ->
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕内容"),
                AgentMessageUi(
                    id = "reply-md",
                    content = "**状态栏**\n\n- 时间 16:23",
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(40)
        assertNotNull("首段正文到达后应滑出独立悬浮回复卡片", panel.findByTag("eta_assistant_reply_card"))
        val renderedTexts = panel.collectAllVisibleTexts()
        assertTrue("流式回复应解析出正文内容：$renderedTexts", renderedTexts.any { "状态栏" in it })
        assertTrue("流式回复应解析出列表项：$renderedTexts", renderedTexts.any { "时间 16:23" in it })
        assertFalse("流式回复不应把原始 Markdown 星号直接暴露给用户：$renderedTexts", renderedTexts.any { "**" in it })
    }

    @Test
    fun streamingGrowthGlidesSmoothlyAcrossFramesInsteadOfSnappingInOneJump() = withPanel { panel ->
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕"),
                AgentMessageUi(
                    id = "reply-smooth",
                    content = "当前是系统桌面。\n第一行概要。",
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(40)
        val initialHeight = panel.cardBounds().height

        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕"),
                AgentMessageUi(
                    id = "reply-smooth",
                    content = (1..12).joinToString("\n") { "第 $it 行：这是一段连续输出的流式测试文本。" },
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        val heights = mutableListOf<Float>()
        repeat(45) {
            panel.advance(1)
            heights += panel.cardBounds().height
        }
        val finalHeight = heights.last()
        assertTrue("新增多行后悬浮卡片应显著长高：initial=$initialHeight final=$finalHeight", finalHeight > initialHeight + panel.dp(60f))
        var maxSingleFrameDelta = 0f
        var prev = initialHeight
        for (h in heights) {
            assertTrue("生长过程必须单调不回弹：prev=$prev cur=$h", h >= prev - 1f)
            maxSingleFrameDelta = maxOf(maxSingleFrameDelta, h - prev)
            prev = h
        }
        val totalGrowth = finalHeight - initialHeight
        assertTrue(
            "卡片高度应经由临界阻尼弹簧跨多帧柔滑展开，而非单帧瞬移：maxStep=$maxSingleFrameDelta total=$totalGrowth",
            maxSingleFrameDelta < totalGrowth * 0.55f,
        )
    }

    @Test
    fun criticallyDampedHeightStepHasZeroOvershootAndPreservesVelocity() {
        var h = 100f
        var v = 0f
        var stepCount = 0
        for (frame in 1..40) {
            val step = advanceCriticallyDampedHeight(
                currentPx = h,
                velocityPxPerSec = v,
                targetPx = 220f,
                elapsedSeconds = 0.016f,
            )
            assertTrue("临界阻尼生长不应倒退：prev=$h next=${step.heightPx}", step.heightPx >= h)
            assertTrue("临界阻尼生长绝不过冲：next=${step.heightPx}", step.heightPx <= 220f)
            h = step.heightPx
            v = step.velocityPxPerSec
            stepCount = frame
            if (step.settled) break
        }
        assertEquals(220f, h, 0.5f)
        assertTrue("应在合理帧数内平滑收敛：steps=$stepCount", stepCount in 4..30)

        // 中途连续增高时保持速度并依然无过冲
        val mid = advanceCriticallyDampedHeight(100f, 0f, 160f, 0.016f)
        val continued = advanceCriticallyDampedHeight(mid.heightPx, mid.velocityPxPerSec, 240f, 0.016f)
        assertTrue("连续追高应承接速度加速平滑推进", continued.heightPx - mid.heightPx > mid.heightPx - 100f)
        assertTrue("连续追高依然无过冲", continued.heightPx <= 240f)
    }

    @Test
    fun calmStreamPolicyHoldsOpeningFragmentAndCommitsOnParagraphOrSentenceBeats() {
        // 仅收到头几个零碎字且未超时：暂不开卡，保持底栏等待态。
        val tiny = decideCalmStreamCommit(
            committedLength = 0,
            fullText = "这是一段",
            isStreaming = true,
            elapsedSinceLastCommitMs = 80L,
        )
        assertEquals(0, tiny.commitLength)
        assertTrue(tiny.retryDelayMs > 0L)

        // 开篇超过超时上限时即使模型较慢也会显现，不会卡死。
        val slowInitial = decideCalmStreamCommit(
            committedLength = 0,
            fullText = "这是一段开头。",
            isStreaming = true,
            elapsedSinceLastCommitMs = CalmStreamPolicy.INITIAL_MAX_WAIT_MS,
        )
        assertEquals("这是一段开头。".length, slowInitial.commitLength)

        // 开篇已凑够可读字数且含句末标点：立即提交到句末边界。
        val openingEssay = "这是一段围绕时间、技术演进与城市生活展开的长篇散文。站在深圳前海的高楼之间，黄昏的光线总是以一种近乎精确的倾斜角度切过玻璃幕墙。" +
            "风从伶仃洋的方向吹过来"
        val openingDecision = decideCalmStreamCommit(
            committedLength = 0,
            fullText = openingEssay,
            isStreaming = true,
            elapsedSinceLastCommitMs = 120L,
        )
        assertTrue(
            "开篇应落到完整句末标点：${openingEssay.substring(0, openingDecision.commitLength)}",
            openingEssay.substring(0, openingDecision.commitLength).endsWith("。"),
        )

        // 刚提交后进入静止阅读窗口：400ms 内即使又有新段落也不打断阅读。
        val fullWithSecondPara = "$openingEssay。\n\n第二段正文已经到达。\n\n第三段"
        val quietWindow = decideCalmStreamCommit(
            committedLength = openingDecision.commitLength,
            fullText = fullWithSecondPara,
            isStreaming = true,
            elapsedSinceLastCommitMs = 200L,
        )
        assertEquals(openingDecision.commitLength, quietWindow.commitLength)
        assertTrue(quietWindow.retryDelayMs > 0L)

        // 超过最小静止窗口后：按段落边界一次性推进整段，不截断未写完的半段。
        val paragraphBeat = decideCalmStreamCommit(
            committedLength = openingDecision.commitLength,
            fullText = fullWithSecondPara,
            isStreaming = true,
            elapsedSinceLastCommitMs = CalmStreamPolicy.MIN_PARAGRAPH_BEAT_MS,
        )
        val committedPrefix = fullWithSecondPara.substring(0, paragraphBeat.commitLength)
        assertTrue("应推进到第二段末尾空行：$committedPrefix", committedPrefix.endsWith("\n\n"))
        assertFalse("不应提前切出未成形的第三段片段：$committedPrefix", "第三段" in committedPrefix)

        // 流式结束：无论经过多久立即全量提交。
        val finished = decideCalmStreamCommit(
            committedLength = paragraphBeat.commitLength,
            fullText = fullWithSecondPara,
            isStreaming = false,
            elapsedSinceLastCommitMs = 0L,
        )
        assertEquals(fullWithSecondPara.length, finished.commitLength)
        assertEquals(0L, finished.retryDelayMs)
    }

    @Test
    fun streamingMarkdownListDoesNotInflatePrematureBlankHeightForUnrevealedItems() = withPanel { panel ->
        // 首段先落地，让 SmoothTextReveal 进入逐字显现态，再一次性注入多条长列表项。
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕"),
                AgentMessageUi(
                    id = "reply-list",
                    content = "画面内容如下：",
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(25)
        val singleLineHeight = panel.cardBounds().height

        val manyBullets = buildString {
            appendLine("画面内容如下：")
            appendLine()
            for (i in 1..10) {
                appendLine("- 第 $i 项：设置、天气、相册、笔记、计算器与文件管理")
            }
        }
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "总结屏幕"),
                AgentMessageUi(
                    id = "reply-list",
                    content = manyBullets,
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        // 仅推进 3 帧：此时绝大部分列表项尚未开始显现，不应因未显现圆点与间距一次性撑出大块空白。
        panel.advance(3)
        val earlyHeight = panel.cardBounds().height
        panel.advance(120)
        val fullHeight = panel.cardBounds().height
        assertTrue(
            "全部列表项显现后卡片应显著高于初始单行高度：single=$singleLineHeight full=$fullHeight",
            fullHeight > singleLineHeight + panel.dp(100f),
        )
        assertTrue(
            "未显现的尾部列表项不应提前在底部撑出大块空白：early=$earlyHeight full=$fullHeight",
            earlyHeight < fullHeight - panel.dp(60f),
        )
    }

    @Test
    fun handleDragDownBeyondThresholdClosesOverlayAndShortDragRebounds() = withPanel { panel ->
        panel.showReply()
        val baseline = panel.handleBounds().top
        panel.dragBy(40f)
        assertEquals("未达关闭阈值时卡片应回弹归位", baseline, panel.handleBounds().top, panel.dp(2f))
        assertEquals(0, panel.closed)

        panel.dragBy(140f)
        assertEquals("超过关闭阈值松手应关闭浮窗", 1, panel.closed)
        assertEquals(0, panel.opened)
    }

    @Test
    fun handleCanHandoffAfterReplyCompletesWithoutDuplicateFooterOpenButton() = withPanel { panel ->
        panel.showReply(processing = true)
        panel.state.value = panel.state.value.copy(phase = EtaVoicePhase.READY)
        panel.advance(40)
        assertNull("顶部把手已支持上拉接管，不应在右下角重复放置全屏按钮", panel.findByTag("eta_assistant_open_conversation"))
        panel.dragBy(-80f)
        assertEquals(1, panel.opened)
        assertEquals(0, panel.closed)
    }

    @Test
    fun cancelledHandleDragDoesNotHandoffOrDismiss() = withPanel { panel ->
        panel.showReply()
        panel.dragBy(-80f, cancel = true)
        panel.dragBy(140f, cancel = true)
        assertEquals(0, panel.opened)
        assertEquals(0, panel.closed)
    }

    @Test
    fun streamingReplyGrowsMonotonicallyWithoutPostCompletionBounceOrDrop() = withPanel { panel ->
        var previousTop = Float.POSITIVE_INFINITY
        for (lineCount in listOf(2, 6, 12, 24)) {
            panel.state.value = EtaVoiceUiState(
                messages = listOf(
                    UserMessageUi(id = "u1", content = "测试"),
                    AgentMessageUi(
                        id = "reply",
                        content = (1..lineCount).joinToString("\n") { "Eta 流式回复第 $it 行" },
                        renderMarkdown = false,
                        isStreaming = true,
                    ),
                ),
                phase = EtaVoicePhase.PROCESSING,
            )
            panel.advance(30)
            val currentTop = panel.handleBounds().top
            assertTrue(
                "流式文本增行时卡片顶部应单调上移或锁顶，不应回落：prev=$previousTop cur=$currentTop",
                currentTop <= previousTop + 1f,
            )
            previousTop = currentTop
        }
        val topBeforeComplete = panel.handleBounds().top
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "测试"),
                AgentMessageUi(
                    id = "reply",
                    content = (1..24).joinToString("\n") { "Eta 流式回复第 $it 行" },
                    renderMarkdown = false,
                    isStreaming = false,
                ),
            ),
            phase = EtaVoicePhase.READY,
        )
        var prevTopAfterComplete = topBeforeComplete
        repeat(90) {
            panel.advance(1)
            val top = panel.handleBounds().top
            assertTrue(
                "流式结束后继续显现收口时面板顶部应单调不回落：prev=$prevTopAfterComplete cur=$top",
                top <= prevTopAfterComplete + 1f,
            )
            prevTopAfterComplete = top
        }
        val settledTop = panel.handleBounds().top
        repeat(30) {
            panel.advance(1)
            assertEquals("显现排空并切换静态态后面板位置应完全静止无跳变", settledTop, panel.handleBounds().top, 1f)
        }
    }

    @Test
    fun longStreamingReplyKeepsTopViewportFixedWithoutAutoScrollingAway() = withPanel { panel ->
        val openingLine = "开篇第一段锚点文本：用于确认长文流式输出期间视口保持在顶部不自动滚走。"
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "写一篇长文"),
                AgentMessageUi(
                    id = "reply-fixed-scroll",
                    content = (1..24).joinToString("\n\n") { index ->
                        if (index == 1) openingLine else "第 $index 段正文内容，持续撑超卡片最大高度以验证不自动向下抢滚。"
                    },
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(60)
        val anchorBeforeMore = requireNotNull(panel.findTextNodeContaining("开篇第一段锚点文本")).boundsInRoot
        val cardBounds = panel.cardBounds()
        assertTrue(
            "开篇首段应在卡片顶部可见区域内：anchor=$anchorBeforeMore card=$cardBounds",
            anchorBeforeMore.top >= cardBounds.top && anchorBeforeMore.top < cardBounds.top + panel.dp(120f),
        )

        // 继续追加大量新段落：不应自动把开篇首段滚出视口。
        panel.state.value = EtaVoiceUiState(
            messages = listOf(
                UserMessageUi(id = "u1", content = "写一篇长文"),
                AgentMessageUi(
                    id = "reply-fixed-scroll",
                    content = (1..55).joinToString("\n\n") { index ->
                        if (index == 1) openingLine else "第 $index 段正文内容，持续撑超卡片最大高度以验证不自动向下抢滚。"
                    },
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            ),
            phase = EtaVoicePhase.PROCESSING,
        )
        panel.advance(60)
        val anchorAfterMore = requireNotNull(panel.findTextNodeContaining("开篇第一段锚点文本")).boundsInRoot
        assertEquals(
            "继续输出超长内容时开篇首段位置应固定不动，交由用户自行滚动",
            anchorBeforeMore.top,
            anchorAfterMore.top,
            panel.dp(2f),
        )
    }

    @Test
    fun disabledRecognitionWaitsForBothWakeAndContentRevealBeforeKeyboard() =
        withPanel(recognitionEnabled = false, initialFrames = 1) { panel ->
            panel.gainWindowFocus()
            panel.advance(10)
            assertEquals(0, panel.entrances)
            assertEquals(0, panel.keyboardShows)
            assertFalse(panel.hasTextInput())
            assertFalse(panel.hasMicrophone())
            panel.advanceUntil { panel.entrances == 1 }
            panel.advance(1)
            assertEquals(1, panel.entrances)
            assertTrue(panel.hasTextInput())
            assertEquals("输入栏尚在显现时不能交接焦点，实际显现耗时=${panel.revealDurationMs}", 0, panel.contentReveals)
            assertEquals(0, panel.keyboardShows)
            panel.advanceUntil { panel.contentReveals == 1 }
            assertTrue("显现应形成可感知的独立阶段", panel.revealDurationMs >= 200)
            panel.advance(8)
            assertEquals(1, panel.contentReveals)
            assertTrue("入场结束后输入框应取得焦点", panel.textInputFocused())
            assertTrue("输入框取得焦点后应请求键盘", panel.keyboardShows > 0)
            assertFalse(panel.hasMicrophone())
            assertEquals(0, panel.microphoneStarts)
            panel.recognitionEnabled.value = true
            panel.advance()
            assertTrue(panel.hasMicrophone())
            assertEquals(1, panel.entrances)
            assertEquals(1, panel.contentReveals)
        }

    @Test
    fun revealedInputStillWaitsForWindowFocus() = withPanel(recognitionEnabled = false) { panel ->
        assertEquals(1, panel.contentReveals)
        assertEquals(0, panel.keyboardShows)
        panel.gainWindowFocus()
        panel.advance(8)
        assertTrue(panel.textInputFocused())
        assertTrue(panel.keyboardShows > 0)
    }

    @Test
    fun dismissingDuringTextRevealDoesNotRequestKeyboardLater() =
        withPanel(recognitionEnabled = false, initialFrames = 1) { panel ->
            panel.gainWindowFocus()
            panel.advanceUntil { panel.entrances == 1 }
            panel.advance(1)
            assertEquals(1, panel.entrances)
            assertEquals(0, panel.contentReveals)
            panel.close()
            panel.advance()
            assertEquals(0, panel.contentReveals)
            assertEquals(0, panel.keyboardShows)
        }

    @Test
    fun manualInputFocusDuringRevealCancelsAutomaticKeyboardRequest() =
        withPanel(recognitionEnabled = false, initialFrames = 1) { panel ->
            panel.gainWindowFocus()
            panel.advanceUntil { panel.entrances == 1 }
            panel.advance(1)
            assertEquals(0, panel.contentReveals)
            panel.focusTextInput()
            panel.advanceUntil { panel.contentReveals == 1 }
            panel.advance(8)
            assertTrue(panel.textInputFocused())
            assertEquals(0, panel.keyboardShows)
        }

    @Test
    fun textInputTracksImeInsetsWithoutApplyingAnotherAnimation() =
        withPanel(recognitionEnabled = false) { panel ->
            panel.setImeBottom(0)
            panel.advance(2)
            val baseline = panel.textInputBottom()
            for (imeBottom in listOf(120, 240, 360, 240, 0)) {
                panel.setImeBottom(imeBottom)
                panel.advance(2)
                assertEquals("输入栏应与当前键盘边界保持同步", baseline - imeBottom, panel.textInputBottom(), 1f)
            }
        }

    @Test
    fun floatingCardAndComposerKeepMarginsGapAndAvoidNavigationBar() {
        for (theme in listOf(AppearanceThemeMode.LIGHT, AppearanceThemeMode.DARK)) {
            withPanel(appearance = AppearanceSettings(themeMode = theme)) { panel ->
                panel.showReply()
                for (navigationBottom in listOf(48, 144)) {
                    panel.setBottomInsets(navigationBottom = navigationBottom)
                    panel.advance(3)
                    panel.assertFloatingLayoutGeometry(navigationBottom)
                }
            }
        }
    }

    @Test
    fun keyboardAndNavigationInsetsAreNotAddedTogether() = withPanel { panel ->
        panel.showReply()
        panel.setBottomInsets(navigationBottom = 48)
        panel.advance(3)
        val baseline = panel.textInputBottom()
        for (imeBottom in listOf(120, 240, 360, 240, 0)) {
            panel.setBottomInsets(navigationBottom = 48, imeBottom = imeBottom)
            panel.advance(3)
            assertEquals(baseline - (maxOf(48, imeBottom) - 48), panel.textInputBottom(), 1f)
        }
    }

    @Test
    fun replyCardTracksImeOpenAndCloseWithoutTopOvershootOrDropRebound() = withPanel { panel ->
        val statusTop = 84
        val navBottom = 48
        panel.setSystemAndImeInsets(statusTop = statusTop, navigationBottom = navBottom, imeBottom = 0)
        panel.showReply()
        val restCard = panel.cardBounds()
        val safeTop = statusTop + panel.dp(12f)

        var previousTop = restCard.top
        for (imeBottom in listOf(120, 240, 360, 480, 600, 720, 780)) {
            panel.setSystemAndImeInsets(statusTop = statusTop, navigationBottom = navBottom, imeBottom = imeBottom)
            panel.advance(1)
            val card = panel.cardBounds()
            assertTrue(
                "键盘弹起逐帧时卡片顶边应单调上移或锁在顶部安全线，不应先冲过头再掉回：ime=$imeBottom prev=$previousTop cur=${card.top}",
                card.top <= previousTop + 0.5f,
            )
            assertTrue(
                "键盘弹起时卡片顶边不应侵入状态栏安全区：ime=$imeBottom top=${card.top} safeTop=$safeTop",
                card.top >= safeTop - 1f,
            )
            previousTop = card.top
        }
        val openedTop = panel.cardBounds().top
        assertTrue("长卡片在键盘全开时应已被压缩至顶部安全线附近", openedTop <= safeTop + 2f)

        previousTop = openedTop
        for (imeBottom in listOf(660, 520, 360, 200, 80, 0)) {
            panel.setSystemAndImeInsets(statusTop = statusTop, navigationBottom = navBottom, imeBottom = imeBottom)
            panel.advance(1)
            val card = panel.cardBounds()
            assertTrue(
                "键盘收起逐帧时卡片顶边应单调下移或稳停，不应反向回弹：ime=$imeBottom prev=$previousTop cur=${card.top}",
                card.top >= previousTop - 0.5f,
            )
            assertTrue(
                "键盘收起时卡片顶边不应跌破静止位置：ime=$imeBottom cur=${card.top} rest=${restCard.top}",
                card.top <= restCard.top + 0.5f,
            )
            previousTop = card.top
        }

        val landedCard = panel.cardBounds()
        assertEquals("键盘落地当帧卡片顶边应立即归位，不滞后回弹", restCard.top, landedCard.top, 1f)
        assertEquals("键盘落地当帧卡片高度应立即恢复满高", restCard.height, landedCard.height, 1f)

        repeat(30) {
            panel.advance(1)
            assertEquals("键盘收起落地后卡片顶边应完全静止", restCard.top, panel.cardBounds().top, 0.5f)
        }
    }

    @Test
    fun inputAvoidsSideNavigationAndDisplayCutouts() = withPanel { panel ->
        panel.showReply()
        panel.setBottomInsets(navigationBottom = 0, navigationRight = 96, cutoutLeft = 72)
        panel.advance(3)
        panel.assertHorizontalInsetsRespected(left = 72, right = 96)
    }

    @Test
    fun dismissingDuringEntranceDoesNotRequestKeyboardLater() =
        withPanel(recognitionEnabled = false, initialFrames = 1) { panel ->
            panel.advance(10)
            assertEquals(0, panel.entrances)
            panel.close()
            panel.advance()
            assertEquals(0, panel.entrances)
            assertEquals(0, panel.keyboardShows)
        }

    @Test
    fun voiceCapsuleSwitchesSmoothlyBetweenListeningAndKeyboard() = withPanel { panel ->
        panel.speech.value = EtaSpeechState(phase = EtaSpeechPhase.LISTENING)
        panel.advance(30)
        assertFalse(panel.hasTextInput())
        assertTrue(panel.hasActionDescription(R.string.voice_use_keyboard))
        assertTrue(panel.hasActionDescription(R.string.voice_finish_speech))
        panel.assertSuggestionCapsulesTopUnclipped()
        panel.clickActionDescription(R.string.voice_use_keyboard)
        assertEquals(1, panel.keyboardSwitches)
        panel.speech.value = EtaSpeechState()
        panel.advance(30)
        assertTrue(panel.hasTextInput())
        assertTrue(panel.hasMicrophone())
        panel.assertSuggestionCapsulesTopUnclipped()
    }

    @Test
    fun floatingCardTopSpanUnclippedAndNoHardOuterShadowCut() =
        withPanel(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) { panel ->
            panel.showReply()
            panel.assertCardTopSpanUnclipped()
            panel.assertTopCornerShadowNoRectangularCut()
        }

    @Test
    fun handleDragTracksPointerDownwardWithoutJitterAcrossFrames() = withPanel { panel ->
        panel.showReply()
        val startBounds = panel.handleBounds()
        val startX = startBounds.center.x
        val startY = startBounds.center.y
        val topsDuringMove = mutableListOf<Float>()
        val topsDuringHold = mutableListOf<Float>()
        var topBeforeRelease = startBounds.top
        var topRightAfterRelease = startBounds.top

        panel.runFrameSteppedTouch(
            startX = startX,
        ) { send, advanceOneFrame ->
            send(MotionEvent.ACTION_DOWN, startY)
            advanceOneFrame()
            var currentY = startY
            repeat(6) {
                currentY += panel.dp(10f)
                send(MotionEvent.ACTION_MOVE, currentY)
                advanceOneFrame()
                topsDuringMove += panel.handleBounds().top
            }
            repeat(4) {
                send(MotionEvent.ACTION_MOVE, currentY)
                advanceOneFrame()
                topsDuringHold += panel.handleBounds().top
            }
            topBeforeRelease = panel.handleBounds().top
            send(MotionEvent.ACTION_UP, currentY)
            advanceOneFrame()
            topRightAfterRelease = panel.handleBounds().top
        }

        assertTrue("下拉过程顶部把手应平滑下移", topsDuringMove.last() > startBounds.top + panel.dp(30f))
        for (i in 1 until topsDuringMove.size) {
            assertTrue(
                "下拉逐帧不应反向回跳：frame=${i - 1}->$i prev=${topsDuringMove[i - 1]} cur=${topsDuringMove[i]}",
                topsDuringMove[i] >= topsDuringMove[i - 1] - 0.5f,
            )
        }
        val holdBaseline = topsDuringHold.first()
        for (holdTop in topsDuringHold) {
            assertEquals("手指停驻期间顶部把手应保持静止不振荡", holdBaseline, holdTop, 0.5f)
        }
        assertTrue(
            "松手第一帧不应闪回拖动前位置：before=$topBeforeRelease after=$topRightAfterRelease",
            kotlin.math.abs(topRightAfterRelease - topBeforeRelease) <= panel.dp(14f),
        )
    }

    private fun withPanel(
        recognitionEnabled: Boolean = true,
        initialFrames: Int = 180,
        appearance: AppearanceSettings = AppearanceSettings(),
        block: (Panel) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val panel = Panel(controller.get(), recognitionEnabled, appearance) { controller.windowFocusChanged(true) }
        try {
            panel.advance(initialFrames)
            block(panel)
        } finally {
            panel.close()
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private class Panel(
        private val activity: ComponentActivity,
        recognitionEnabled: Boolean,
        appearance: AppearanceSettings,
        private val onGainWindowFocus: () -> Unit,
    ) {
        val state = mutableStateOf(EtaVoiceUiState())
        val speech = mutableStateOf(EtaSpeechState())
        val recognitionEnabled = mutableStateOf(recognitionEnabled)
        private val entranceComplete = mutableStateOf(false)
        private val inputFocusRequestKey = mutableStateOf(-1)
        var entrances = 0
        var contentReveals = 0
        private var wakeFinishedAt = 0L
        var revealDurationMs = 0L
        private var inputActivated = false
        var keyboardShows = 0
        var keyboardSwitches = 0
        var microphoneStarts = 0
        private val keyboard = object : SoftwareKeyboardController {
            override fun show() { keyboardShows++ }
            override fun hide() = Unit
        }
        var opened = 0
        var closed = 0
        private val frameClock = BroadcastFrameClock()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        private val recomposer = Recomposer(scope.coroutineContext)

        init {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(appearance) {
                    CompositionLocalProvider(
                        LocalSquircleEnabled provides false,
                        LocalSoftwareKeyboardController provides keyboard,
                    ) {
                        EtaVoicePanel(
                            speechLevel = { 0f },
                            state = state.value,
                            input = remember { TextFieldState() },
                            speech = speech.value,
                            recognitionEnabled = this.recognitionEnabled.value,
                            entranceComplete = entranceComplete.value,
                            onEntranceFinished = {
                                entrances++
                                wakeFinishedAt = SystemClock.uptimeMillis()
                                entranceComplete.value = true
                            },
                            onContentReady = {
                                contentReveals++
                                revealDurationMs = SystemClock.uptimeMillis() - wakeFinishedAt
                                if (!this.recognitionEnabled.value && !inputActivated) inputFocusRequestKey.value++
                            },
                            onInputFocus = { inputActivated = true },
                            onMicrophone = { microphoneStarts++ },
                            onCancelSpeech = {},
                            onFinishSpeech = {},
                            onOpenSpeechSettings = {},
                            onKeyboard = { keyboardSwitches++ },
                            inputFocusRequestKey = inputFocusRequestKey.value,
                            canOpenConversation = state.value.phase == EtaVoicePhase.READY &&
                                state.value.messages.any { it is AgentMessageUi && it.content.isNotBlank() },
                            handoffRunning = false,
                            exitRequested = false,
                            onInputEdited = {},
                            onSuggestionClick = {},
                            onSubmit = {},
                            onStop = {},
                            onClose = { closed++ },
                            onOpenConversation = { opened++ },
                        )
                    }
                }
            }
            activity.setContentView(view)
        }

        fun close() {
            recomposer.cancel()
            scope.cancel()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        fun showReply(processing: Boolean = false) {
            state.value = EtaVoiceUiState(
                messages = listOf(
                    UserMessageUi(id = "u1", content = "测试问题"),
                    AgentMessageUi(
                        id = "reply",
                        content = (1..70).joinToString("\n") { "Eta 测试回复 $it" },
                        renderMarkdown = false,
                        isStreaming = processing,
                    ),
                ),
                phase = if (processing) EtaVoicePhase.PROCESSING else EtaVoicePhase.READY,
            )
            advance()
        }

        fun advance(frames: Int = 180) {
            repeat(frames) {
                Snapshot.sendApplyNotifications()
                shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                root().measureAndLayoutForTest()
            }
        }

        fun advanceUntil(condition: () -> Boolean) {
            repeat(180) {
                if (condition()) return
                advance(1)
            }
            assertTrue("动画应在有界帧数内完成", condition())
        }

        fun dp(value: Float): Float = value * root().density.density

        fun string(resId: Int): String = activity.getString(resId)

        fun viewWidth(): Int = root().view.width

        fun viewHeight(): Int = root().view.height

        fun gainWindowFocus() = onGainWindowFocus()

        fun hasTextInput(): Boolean = findTextInput(root().semanticsOwner.unmergedRootSemanticsNode) != null

        fun textInputFocused(): Boolean = findTextInput(root().semanticsOwner.unmergedRootSemanticsNode)
            ?.config?.getOrNull(SemanticsProperties.Focused) == true

        fun focusTextInput() {
            val node = requireNotNull(findTextInput(root().semanticsOwner.unmergedRootSemanticsNode))
            assertTrue(node.config[SemanticsActions.RequestFocus].action?.invoke() == true)
        }

        fun textInputBounds(): Rect = requireNotNull(findTextInput(root().semanticsOwner.unmergedRootSemanticsNode))
            .boundsInRoot

        fun textInputBottom(): Float = textInputBounds().bottom

        fun cardBounds(): Rect = requireNotNull(findByTag("eta_assistant_reply_card")) { "未找到回复卡片" }
            .boundsInRoot

        fun composerBounds(): Rect = requireNotNull(findByTag("eta_assistant_composer")) { "未找到底部输入胶囊" }
            .boundsInRoot

        fun collectAllVisibleTexts(): List<String> {
            val out = mutableListOf<String>()
            fun walk(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
                node.children.forEach(::walk)
            }
            walk(root().semanticsOwner.unmergedRootSemanticsNode)
            return out
        }

        fun findTextNodeContaining(snippet: String): SemanticsNode? {
            fun find(node: SemanticsNode): SemanticsNode? {
                if (node.config.getOrNull(SemanticsProperties.Text)?.any { snippet in it.text } == true) {
                    return node
                }
                return node.children.firstNotNullOfOrNull(::find)
            }
            return find(root().semanticsOwner.unmergedRootSemanticsNode)
        }

        fun assertFloatingLayoutGeometry(navigationBottom: Int) {
            val view = root().view
            val card = cardBounds()
            val composer = composerBounds()
            assertTrue("悬浮卡片左侧应保留呼吸边距：left=${card.left}", card.left >= dp(14f))
            assertTrue("悬浮卡片右侧应保留呼吸边距：right=${card.right} width=${view.width}", card.right <= view.width - dp(14f))
            assertEquals("悬浮卡片与底部输入胶囊左右边缘应对齐", card.left, composer.left, dp(2f))
            assertEquals("悬浮卡片与底部输入胶囊左右边缘应对齐", card.right, composer.right, dp(2f))
            assertTrue(
                "悬浮卡片与底部输入胶囊之间应保持独立呼吸间距：cardBottom=${card.bottom} composerTop=${composer.top}",
                composer.top - card.bottom >= dp(8f),
            )
            assertTrue("底部输入胶囊必须避开导航区域", composer.bottom < view.height - navigationBottom)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val cardInteriorColor = bitmap.getPixel(card.center.x.toInt(), card.center.y.toInt())
                assertEquals("悬浮卡片内部必须绘制为不透明表面", 255, cardInteriorColor ushr 24)
            } finally {
                bitmap.recycle()
            }
        }

        fun setImeBottom(bottom: Int) {
            root().view.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, bottom))
                    .setVisible(WindowInsets.Type.ime(), bottom > 0)
                    .build(),
            )
        }

        fun setBottomInsets(navigationBottom: Int, imeBottom: Int = 0, navigationRight: Int = 0, cutoutLeft: Int = 0) {
            root().view.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, navigationRight, navigationBottom))
                    .setVisible(WindowInsets.Type.navigationBars(), true)
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.of(cutoutLeft, 0, 0, 0))
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imeBottom))
                    .setVisible(WindowInsets.Type.ime(), imeBottom > 0)
                    .build(),
            )
        }

        fun setSystemAndImeInsets(statusTop: Int, navigationBottom: Int, imeBottom: Int) {
            root().view.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, statusTop, 0, 0))
                    .setVisible(WindowInsets.Type.statusBars(), statusTop > 0)
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, navigationBottom))
                    .setVisible(WindowInsets.Type.navigationBars(), navigationBottom > 0)
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imeBottom))
                    .setVisible(WindowInsets.Type.ime(), imeBottom > 0)
                    .build(),
            )
        }

        fun assertHorizontalInsetsRespected(left: Int, right: Int) {
            val bounds = textInputBounds()
            assertTrue("输入框必须避开左侧挖孔", bounds.left >= left)
            assertTrue("输入框必须避开侧边导航栏", bounds.right <= root().view.width - right)
        }

        fun assertSuggestionCapsulesTopUnclipped() {
            val view = root().view
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                for (resId in listOf(
                    R.string.voice_i18n_suggestion_summarize_screen,
                    R.string.voice_i18n_suggestion_explain_page,
                    R.string.voice_i18n_suggestion_extract_key_info,
                )) {
                    val label = activity.getString(resId)
                    val node = requireNotNull(findByText(label)) { "未找到建议胶囊：$label" }
                    val bounds = node.boundsInRoot
                    val sampleX = bounds.center.x.toInt()
                    val topPixel = bitmap.getPixel(sampleX, (bounds.top + dp(3f)).toInt())
                    val bottomPixel = bitmap.getPixel(sampleX, (bounds.bottom - dp(3f)).toInt())
                    assertTrue(
                        "建议胶囊顶部不应被斜向裁切：$label topAlpha=${topPixel ushr 24}",
                        (topPixel ushr 24) > 235,
                    )
                    assertTrue(
                        "建议胶囊上下边缘亮度应连续一致：$label top=${Integer.toHexString(topPixel)} bottom=${Integer.toHexString(bottomPixel)}",
                        kotlin.math.abs(((topPixel shr 16) and 0xFF) - ((bottomPixel shr 16) and 0xFF)) <= 8,
                    )
                }
            } finally {
                bitmap.recycle()
            }
        }

        fun assertCardTopSpanUnclipped() {
            val view = root().view
            val card = cardBounds()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val sampleY = (card.top + dp(6f)).toInt()
                val leftPixel = bitmap.getPixel((card.left + dp(34f)).toInt(), sampleY)
                val rightPixel = bitmap.getPixel((card.right - dp(34f)).toInt(), sampleY)
                assertTrue("回复卡片左上圆角内侧应饱满绘制：alpha=${leftPixel ushr 24}", (leftPixel ushr 24) >= 245)
                assertTrue("回复卡片右上圆角内侧应饱满绘制：alpha=${rightPixel ushr 24}", (rightPixel ushr 24) >= 245)
            } finally {
                bitmap.recycle()
            }
        }

        fun assertTopCornerShadowNoRectangularCut() {
            val view = root().view
            val card = cardBounds()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val yAbove = (card.top + dp(4f)).toInt()
                val yBelow = (card.top + dp(8f)).toInt()
                val leftX = (card.left + dp(2f)).toInt()
                val rightX = (card.right - dp(2f)).toInt()
                val leftAboveAlpha = bitmap.getPixel(leftX, yAbove) ushr 24
                val leftBelowAlpha = bitmap.getPixel(leftX, yBelow) ushr 24
                val rightAboveAlpha = bitmap.getPixel(rightX, yAbove) ushr 24
                val rightBelowAlpha = bitmap.getPixel(rightX, yBelow) ushr 24
                assertTrue(
                    "左上圆角外侧不应出现矩形截断阴影：above=$leftAboveAlpha below=$leftBelowAlpha",
                    kotlin.math.abs(leftAboveAlpha - leftBelowAlpha) <= 4,
                )
                assertTrue(
                    "右上圆角外侧不应出现矩形截断阴影：above=$rightAboveAlpha below=$rightBelowAlpha",
                    kotlin.math.abs(rightAboveAlpha - rightBelowAlpha) <= 4,
                )
            } finally {
                bitmap.recycle()
            }
        }

        fun findByTag(tag: String): SemanticsNode? {
            fun find(node: SemanticsNode): SemanticsNode? {
                if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
                for (child in node.children) find(child)?.let { return it }
                return null
            }
            return find(root().semanticsOwner.unmergedRootSemanticsNode)
        }

        fun clickByTag(tag: String) {
            val node = requireNotNull(findByTag(tag)) { "未找到节点：$tag" }
            assertTrue(node.config[SemanticsActions.OnClick].action?.invoke() == true)
        }

        private fun findByText(text: String): SemanticsNode? {
            fun find(node: SemanticsNode): SemanticsNode? {
                val texts = node.config.getOrNull(SemanticsProperties.Text)
                if (texts?.any { it.text == text } == true &&
                    node.config.getOrNull(SemanticsProperties.Role) != null
                ) {
                    return node
                }
                return node.children.firstNotNullOfOrNull(::find)
            }
            return find(root().semanticsOwner.unmergedRootSemanticsNode)
                ?: run {
                    fun findTextParent(node: SemanticsNode): SemanticsNode? {
                        if (node.children.any { child ->
                                child.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                            }
                        ) {
                            return node
                        }
                        return node.children.firstNotNullOfOrNull(::findTextParent)
                    }
                    findTextParent(root().semanticsOwner.unmergedRootSemanticsNode)
                }
        }

        fun hasMicrophone(): Boolean = hasActionDescription(R.string.voice_tap_to_speak)

        fun hasActionDescription(resId: Int): Boolean = findByDescription(resId) != null

        fun clickActionDescription(resId: Int) {
            val node = requireNotNull(findByDescription(resId))
            assertTrue(node.config[SemanticsActions.OnClick].action?.invoke() == true)
        }

        private fun findByDescription(resId: Int): SemanticsNode? {
            val description = activity.getString(resId)
            fun find(node: SemanticsNode): SemanticsNode? {
                if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true) {
                    return node
                }
                return node.children.firstNotNullOfOrNull(::find)
            }
            return find(root().semanticsOwner.unmergedRootSemanticsNode)
        }

        private fun findTextInput(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.EditableText) != null) return node
            return node.children.firstNotNullOfOrNull(::findTextInput)
        }

        fun handleBounds(): Rect = requireNotNull(findByTag("eta_assistant_drag_handle")) { "未找到顶部把手" }
            .boundsInRoot

        fun dragBy(distanceDp: Float, cancel: Boolean = false) {
            val view = root().view
            val bounds = handleBounds()
            val node = findByTag("eta_assistant_drag_handle")!!
            assertTrue(
                "把手应已完成布局：bounds=$bounds size=${node.size} " +
                    "position=${node.positionInRoot} view=${view.width}x${view.height}",
                bounds.width > 0 && bounds.height > 0,
            )
            val start = bounds.center
            val downTime = SystemClock.uptimeMillis()
            fun send(action: Int, y: Float) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, start.x, y, 0)
                try {
                    view.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
                shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            }
            send(MotionEvent.ACTION_DOWN, start.y)
            repeat(10) { index ->
                send(MotionEvent.ACTION_MOVE, start.y + dp(distanceDp) * (index + 1) / 10f)
            }
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, start.y + dp(distanceDp))
            advance()
        }

        fun runFrameSteppedTouch(
            startX: Float,
            block: (send: (Int, Float) -> Unit, advanceOneFrame: () -> Unit) -> Unit,
        ) {
            val view = root().view
            val downTime = SystemClock.uptimeMillis()
            fun send(action: Int, y: Float) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, startX, y, 0)
                try {
                    view.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
                shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            }
            block(::send) { advance(1) }
        }

        private fun root(): ViewRootForTest = findRoot(activity.window.decorView) ?: error("未找到 Compose Root")

        private fun findRoot(view: View): ViewRootForTest? {
            if (view is ViewRootForTest) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                findRoot(view.getChildAt(index))?.let { return it }
            }
            return null
        }
    }
}
