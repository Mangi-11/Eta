package io.github.mangi.eta.ui.components.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundJobNoticeParserTest {

    @Test
    fun englishSuccessExtractsTheCommandAndKeepsTheOutputTail() {
        val notice = parseBackgroundJobNotice(englishNotice)

        assertEquals("job_1234abcd", notice.jobId)
        assertEquals("completed", notice.statusLabel)
        assertEquals(0, notice.exitCode)
        assertEquals("printf done", notice.command)
        assertEquals("1200 ms", notice.elapsed)
        assertFalse(notice.failed)
        assertEquals(
            """
            Exit code: 0
            End reason: Normal exit
            Working directory: /workspace
            Delivery: wakeup

            Elapsed: 1200 ms
            output_path: /tmp/job_1234abcd.log
            Output tail:
            done
            """.trimIndent(),
            notice.detailText,
        )
    }

    @Test
    fun simplifiedChineseFailureExtractsExitCodeAndKeepsMultilineOutput() {
        val notice = parseBackgroundJobNotice(
            """
            任务 job_3a20f04c 的后台命令已终止
            退出码：1
            结束原因：正常退出
            命令：sh job.sh
            cwd：/workspace
            delivery：wakeup

            耗时：251 毫秒
            output_path：/tmp/job_3a20f04c.log
            输出末尾：
            Traceback (most recent call last):
              File "job.py", line 1

            RuntimeError: sample error
            """.trimIndent(),
        )

        assertEquals("job_3a20f04c", notice.jobId)
        assertEquals("已终止", notice.statusLabel)
        assertEquals(1, notice.exitCode)
        assertEquals("sh job.sh", notice.command)
        assertEquals("251 毫秒", notice.elapsed)
        assertTrue(notice.failed)
        assertFalse(notice.detailText.contains("命令：sh job.sh"))
        assertEquals(
            "Traceback (most recent call last):\n  File \"job.py\", line 1\n\nRuntimeError: sample error",
            notice.detailText.substringAfter("输出末尾：\n"),
        )
    }

    @Test
    fun traditionalChineseStoppedNoticeFailsWithUnknownExitCode() {
        val notice = parseBackgroundJobNotice(
            """
            任務 dm_1234abcd 的背景命令已停止
            結束碼：未知
            結束原因：stopped
            命令：sleep 5
            工作目錄：/workspace
            通知方式：wakeup

            耗時：92 毫秒
            output_path：/tmp/dm_1234abcd.log
            輸出末尾：
            無可用輸出
            """.trimIndent(),
        )

        assertEquals("dm_1234abcd", notice.jobId)
        assertEquals("已停止", notice.statusLabel)
        assertNull(notice.exitCode)
        assertEquals("sleep 5", notice.command)
        assertEquals("92 毫秒", notice.elapsed)
        assertTrue(notice.failed)
        assertTrue(notice.detailText.contains("結束碼：未知"))
        assertTrue(notice.detailText.endsWith("輸出末尾：\n無可用輸出"))
    }

    @Test
    fun failureStatusesCountEvenWhenExitCodeIsZero() {
        val headings = listOf(
            "Background command job_1234abcd ended",
            "Background command job_1234abcd stopped",
            "Background command job_1234abcd failed",
            "Background command job_1234abcd terminated",
            "任务 job_1234abcd 的后台命令被停止",
            "任務 job_1234abcd 的背景命令已終止",
        )
        headings.forEach { heading ->
            val notice = parseBackgroundJobNotice("$heading\nExit code: 0")

            assertEquals(0, notice.exitCode)
            assertTrue(heading, notice.failed)
        }
    }

    @Test
    fun modelChangeBannersCanPrecedeOrFollowTheNotice() {
        val banners = listOf(
            "[Updated from current conversation settings. Model old → new, reasoning effort medium.]",
            "[运行配置已按当前会话设置更新：模型 old → new，思考深度 medium]",
            "[執行設定已依目前對話更新：模型 old → new，思考深度 medium]",
        )
        val parsed = parseBackgroundJobNotice(englishNotice)
        for (banner in banners) {
            val prepended = parseBackgroundJobNotice("$banner\r\n\r\n$englishNotice")
            val appended = parseBackgroundJobNotice("$englishNotice\n$banner")

            assertEquals(parsed.copy(detailText = "$banner\n\n${parsed.detailText}"), prepended)
            assertEquals(parsed.copy(detailText = "${parsed.detailText}\n$banner"), appended)
        }
    }

    @Test
    fun outputLinesDoNotSupplyMissingNoticeFields() {
        val output = "Output tail:\nExit code: 17\nCommand: sample output\nElapsed: 99 ms"
        val notice = parseBackgroundJobNotice("Background command job_1234abcd completed\n\n$output")

        assertEquals(output, notice.detailText)
        assertNull(notice.exitCode)
        assertNull(notice.command)
        assertNull(notice.elapsed)
        assertFalse(notice.failed)
    }

    @Test
    fun arbitraryAndBlankTextRemainAvailableWithoutInventedMetadata() {
        for (text in listOf("Background command status is unavailable.\r\nExit code: 1  ", "")) {
            val notice = parseBackgroundJobNotice(text)

            assertEquals(BackgroundJobNotice(detailText = text), notice)
            assertFalse(notice.failed)
        }
    }

    private val englishNotice = """
        Background command job_1234abcd completed
        Exit code: 0
        End reason: Normal exit
        Command: printf done
        Working directory: /workspace
        Delivery: wakeup

        Elapsed: 1200 ms
        output_path: /tmp/job_1234abcd.log
        Output tail:
        done
    """.trimIndent()
}
