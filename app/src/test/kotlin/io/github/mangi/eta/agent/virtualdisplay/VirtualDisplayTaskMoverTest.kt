package io.github.mangi.eta.agent.virtualdisplay

import android.view.Display
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayTaskMover.TaskCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayTaskMoverTest {

    @Test
    fun selectTaskIgnoresTasksAlreadyOnMainDisplayEvenWhenPackageMatches() {
        val candidates = listOf(
            TaskCandidate(taskId = 10, displayId = Display.DEFAULT_DISPLAY, packageName = "com.target.app", visible = true),
            TaskCandidate(taskId = 11, displayId = Display.DEFAULT_DISPLAY, packageName = "io.github.mangi.eta", visible = true),
        )
        assertNull(
            VirtualDisplayTaskMover.selectTaskForMainHandoff(
                candidates = candidates,
                virtualDisplayId = 3,
                expectedPackage = "com.target.app",
            ),
        )
    }

    @Test
    fun selectTaskPrefersVisibleTaskOnVirtualDisplayAndNeverOverwritesWithMainTask() {
        val candidates = listOf(
            // 虚拟屏内从 appA 跳到了 appB，但 snapshot 里的包名仍滞留在 appA；同时主屏存在旧的 appA 任务
            TaskCandidate(taskId = 22, displayId = 4, packageName = "com.example.appB", visible = true),
            TaskCandidate(taskId = 21, displayId = 4, packageName = "com.example.appA", visible = false),
            TaskCandidate(taskId = 12, displayId = Display.DEFAULT_DISPLAY, packageName = "com.example.appA", visible = false),
        )
        val selected = VirtualDisplayTaskMover.selectTaskForMainHandoff(
            candidates = candidates,
            virtualDisplayId = 4,
            expectedPackage = "com.example.appA",
        )
        assertEquals(22, selected?.taskId)
    }

    @Test
    fun selectTaskPrefersMatchingVisiblePackageOverOtherVisibleTasksOnVirtualDisplay() {
        val candidates = listOf(
            TaskCandidate(taskId = 31, displayId = 5, packageName = "com.example.other", visible = true),
            TaskCandidate(taskId = 32, displayId = 5, packageName = "com.example.target", visible = true),
        )
        val selected = VirtualDisplayTaskMover.selectTaskForMainHandoff(
            candidates = candidates,
            virtualDisplayId = 5,
            expectedPackage = "com.example.target",
        )
        assertEquals(32, selected?.taskId)
    }

    @Test
    fun selectTaskSkipsEmptyRootTasksAndRejectsInvalidDisplays() {
        val candidates = listOf(
            TaskCandidate(taskId = 40, displayId = 6, packageName = "", visible = true, hasRunningActivity = false),
            TaskCandidate(taskId = 41, displayId = 6, packageName = "com.example.real", visible = false, hasRunningActivity = true),
        )
        assertEquals(
            41,
            VirtualDisplayTaskMover.selectTaskForMainHandoff(candidates, virtualDisplayId = 6, expectedPackage = "")?.taskId,
        )
        assertNull(
            VirtualDisplayTaskMover.selectTaskForMainHandoff(candidates, virtualDisplayId = Display.DEFAULT_DISPLAY, expectedPackage = "com.example.real"),
        )
        assertNull(
            VirtualDisplayTaskMover.selectTaskForMainHandoff(candidates, virtualDisplayId = Display.INVALID_DISPLAY, expectedPackage = "com.example.real"),
        )
    }

    @Test
    fun moveVirtualTaskPrefersRootTaskInfosOnDisplayAndFocusesWhenRequested() {
        @Suppress("unused")
        class FakeRootTask(
            val taskId: Int,
            val displayId: Int,
            val packageName: String,
            val visible: Boolean,
            val isRunning: Boolean = true,
        )

        @Suppress("unused")
        class FakeAtm {
            var queriedDisplayId: Int = -1
            var movedTaskId: Int = -1
            var movedTargetDisplay: Int = -1
            var focusedTaskId: Int = -1

            fun getAllRootTaskInfosOnDisplay(displayId: Int): List<Any> {
                queriedDisplayId = displayId
                return listOf(
                    FakeRootTask(taskId = 88, displayId = displayId, packageName = "com.example.shop", visible = true),
                )
            }

            fun moveRootTaskToDisplay(taskId: Int, displayId: Int) {
                movedTaskId = taskId
                movedTargetDisplay = displayId
            }

            fun setFocusedRootTask(taskId: Int) {
                focusedTaskId = taskId
            }
        }

        val atm = FakeAtm()
        val result = VirtualDisplayTaskMover.moveVirtualTaskToMainDisplay(
            atmService = atm,
            virtualDisplayId = 7,
            expectedPackage = "com.example.shop",
            focusAfterMove = true,
        )
        assertTrue(result.ok)
        assertEquals("OK", result.code)
        assertEquals("root_tasks", result.source)
        assertEquals(7, atm.queriedDisplayId)
        assertEquals(88, atm.movedTaskId)
        assertEquals(Display.DEFAULT_DISPLAY, atm.movedTargetDisplay)
        assertEquals(88, atm.focusedTaskId)
    }

    @Test
    fun moveVirtualTaskFallsBackToRunningTasksAndResolvesParentRootTaskId() {
        @Suppress("unused")
        class FakeRunningTask(
            val taskId: Int,
            val parentTaskId: Int,
            val displayId: Int,
            val packageName: String,
            val isVisible: Boolean,
            val isRunning: Boolean = true,
        )

        @Suppress("unused")
        class FallbackAtm {
            var movedTaskId: Int = -1
            var movedTargetDisplay: Int = -1

            fun getAllRootTaskInfosOnDisplay(displayId: Int): List<Any> {
                throw SecurityException("denied")
            }

            fun getTasks(maxNum: Int, filterOnlyVisibleRecents: Boolean, keepIntentExtra: Boolean, displayId: Int): List<Any> =
                listOf(
                    FakeRunningTask(taskId = 99, parentTaskId = 77, displayId = displayId, packageName = "com.example.app", isVisible = true),
                )

            fun moveRootTaskToDisplay(taskId: Int, displayId: Int) {
                movedTaskId = taskId
                movedTargetDisplay = displayId
            }
        }

        val atm = FallbackAtm()
        val result = VirtualDisplayTaskMover.moveVirtualTaskToMainDisplay(
            atmService = atm,
            virtualDisplayId = 9,
            expectedPackage = "com.example.app",
            focusAfterMove = false,
        )
        assertTrue(result.ok)
        assertEquals("running_tasks", result.source)
        assertEquals(77, atm.movedTaskId)
        assertEquals(Display.DEFAULT_DISPLAY, atm.movedTargetDisplay)
    }

    @Test
    fun moveVirtualTaskReportsQueryAndMoveFailuresExplicitly() {
        @Suppress("unused")
        class DeniedAtm {
            fun getAllRootTaskInfosOnDisplay(displayId: Int): List<Any> = throw SecurityException("no permission")
            fun getTasks(maxNum: Int): List<Any> = throw SecurityException("no permission")
        }

        val denied = VirtualDisplayTaskMover.moveVirtualTaskToMainDisplay(
            atmService = DeniedAtm(),
            virtualDisplayId = 3,
            expectedPackage = "com.example.app",
        )
        assertFalse(denied.ok)
        assertEquals("TASK_QUERY_FAILED", denied.code)
        assertEquals("SecurityException", denied.errorType)

        @Suppress("unused")
        class ThrowingMoveAtm {
            inner class FakeTask(
                val taskId: Int,
                val displayId: Int,
                val packageName: String,
                val visible: Boolean,
                val isRunning: Boolean = true,
            )

            fun getAllRootTaskInfosOnDisplay(displayId: Int): List<Any> =
                listOf(FakeTask(taskId = 55, displayId = displayId, packageName = "com.example.app", visible = true))

            fun moveRootTaskToDisplay(taskId: Int, displayId: Int) {
                throw IllegalArgumentException("already on display")
            }
        }

        val failedMove = VirtualDisplayTaskMover.moveVirtualTaskToMainDisplay(
            atmService = ThrowingMoveAtm(),
            virtualDisplayId = 3,
            expectedPackage = "com.example.app",
        )
        assertFalse(failedMove.ok)
        assertEquals("MOVE_EXCEPTION", failedMove.code)
        assertEquals("IllegalArgumentException", failedMove.errorType)
    }

    @Test
    fun parseBridgeResultExtractsLastStructuredLineAndHandlesMalformedOutput() {
        val okStdout = """
            WARNING: linker warning
            ETA_VD_RESULT:{"ok":true,"code":"OK","task_id":42,"target_display_id":0,"source":"root_tasks"}
        """.trimIndent()
        val parsedOk = VirtualDisplayTaskMover.parseBridgeResult(okStdout)
        assertTrue(parsedOk?.ok == true)
        assertEquals(42, parsedOk?.taskId)
        assertEquals("root_tasks", parsedOk?.source)

        val failStdout = """ETA_VD_RESULT:{"ok":false,"code":"MOVE_EXCEPTION","error_type":"IllegalStateException"}"""
        val parsedFail = VirtualDisplayTaskMover.parseBridgeResult(failStdout)
        assertFalse(parsedFail?.ok == true)
        assertEquals("MOVE_EXCEPTION", parsedFail?.code)
        assertEquals("IllegalStateException", parsedFail?.errorType)

        assertNull(VirtualDisplayTaskMover.parseBridgeResult("no result line"))
        assertNull(VirtualDisplayTaskMover.parseBridgeResult("ETA_VD_RESULT:not-json"))
    }
}
