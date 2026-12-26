package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerTriggerGuard
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerTriggerDetectorTest {

    @Test
    fun detectsHalfWidthAndFullWidthSlashAndAt() {
        val slash = ComposerTriggerDetector.detect("/comp", cursor = 5)
        assertNotNull(slash)
        assertEquals(ComposerTriggerKind.SLASH, slash!!.kind)
        assertEquals("comp", slash.query)
        assertTrue(slash.isLeading)

        val fullSlash = ComposerTriggerDetector.detect("／压缩", cursor = 3)
        assertNotNull(fullSlash)
        assertEquals(ComposerTriggerKind.SLASH, fullSlash!!.kind)
        assertEquals("压缩", fullSlash.query)
        assertEquals('／', fullSlash.rawTrigger)

        val fullAt = ComposerTriggerDetector.detect("请看＠屏幕", cursor = 5)
        assertNull("紧贴普通汉字后不应直接误触 @", fullAt)

        val punctAt = ComposerTriggerDetector.detect("请看，＠屏幕", cursor = 6)
        assertNotNull(punctAt)
        assertEquals(ComposerTriggerKind.AT, punctAt!!.kind)
        assertEquals("屏幕", punctAt.query)
        assertEquals('＠', punctAt.rawTrigger)
        assertFalse(punctAt.isLeading)
    }

    @Test
    fun exemptsUrlsDoubleSlashAndEmails() {
        assertNull(ComposerTriggerDetector.detect("https://example.com", cursor = 8))
        assertNull(ComposerTriggerDetector.detect("https:/foo", cursor = 10))
        assertNull(ComposerTriggerDetector.detect("file:/data", cursor = 10))
        assertNull(ComposerTriggerDetector.detect("//comment", cursor = 9))
        assertNull(ComposerTriggerDetector.detect("src/main", cursor = 8))
        assertNull(ComposerTriggerDetector.detect("user@host.com", cursor = 9))
        assertNull(ComposerTriggerDetector.detect("a_1@b", cursor = 5))
    }

    @Test
    fun supportsChineseBracketsAndUnclosedQuotedPath() {
        val bracketed = ComposerTriggerDetector.detect("参考（@Agent", cursor = 9)
        assertNotNull(bracketed)
        assertEquals(ComposerTriggerKind.AT, bracketed!!.kind)
        assertEquals("Agent", bracketed.query)

        val quoted = ComposerTriggerDetector.detect("对比 @\"my folder/sub file", cursor = 23)
        assertNotNull(quoted)
        assertEquals(ComposerTriggerKind.AT, quoted!!.kind)
        assertTrue(quoted.quoted)
        assertEquals("my folder/sub file", quoted.query)
        assertEquals(3, quoted.triggerStart)

        // 闭合引号后继续输入不再识别为未闭合路径。
        assertNull(ComposerTriggerDetector.detect("对比 @\"my folder\" test", cursor = 20))
    }

    @Test
    fun enforcesThreeTierGuardAndStopsSlashAtWhitespace() {
        assertNull(
            ComposerTriggerDetector.detect("/compact", cursor = 8, guard = ComposerTriggerGuard.CLAIMED),
        )
        assertNotNull(
            ComposerTriggerDetector.detect("@file", cursor = 5, guard = ComposerTriggerGuard.CLAIMED),
        )
        assertNull(
            ComposerTriggerDetector.detect("@file", cursor = 5, guard = ComposerTriggerGuard.FROZEN),
        )

        // `/` 遇空格即结束触发。
        assertNull(ComposerTriggerDetector.detect("/compact hello", cursor = 14))
    }

    @Test
    fun shieldsConfirmedInlineTokensAndHonorsDismissedHit() {
        val token = ComposerInlineToken(
            id = "tok-1",
            start = 0,
            end = 14,
            displayText = "/skill-creator",
            triggerKind = ComposerTriggerKind.SLASH,
            payload = ComposerItemPayload.Skill("skill-creator", "skill-creator"),
        )
        // 光标位于已确认胶囊内部或尾端不二次触发。
        assertNull(ComposerTriggerDetector.detect("/skill-creator ", cursor = 14, inlineTokens = listOf(token)))
        // 胶囊之后可以正常触发 `@`。
        val after = ComposerTriggerDetector.detect("/skill-creator @src", cursor = 19, inlineTokens = listOf(token))
        assertNotNull(after)
        assertEquals(ComposerTriggerKind.AT, after!!.kind)
        assertEquals("src", after.query)

        val dismissed = ComposerTriggerDetector.toDismissedHit(after)
        assertNull(
            ComposerTriggerDetector.detect(
                text = "/skill-creator @src",
                cursor = 19,
                inlineTokens = listOf(token),
                dismissed = dismissed,
            ),
        )
        // 继续键入字符后自动解除静默。
        val resumed = ComposerTriggerDetector.detect(
            text = "/skill-creator @src/a",
            cursor = 21,
            inlineTokens = listOf(token),
            dismissed = dismissed,
        )
        assertNotNull(resumed)
        assertEquals("src/a", resumed!!.query)
    }
}
