package io.github.mangi.eta.agent.virtualdisplay

import android.os.IBinder
import android.view.Display
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayPowerKeeperTest {

    @Test
    fun acquireUsesThreeArgDisplayScopedWakeLockAndReleasesIdempotently() {
        val fakeLock = FakeWakeLock()
        val fakePm = FakeDisplayPowerManager(fakeLock)

        val handle = VirtualDisplayPowerKeeper.acquire(fakePm, displayId = 7)
        assertNotNull(handle)
        assertEquals(1, fakePm.threeArgCalls)
        assertEquals(0, fakePm.twoArgCalls)
        assertEquals(VirtualDisplayPowerKeeper.VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS, fakePm.lastFlags)
        assertEquals(VirtualDisplayPowerKeeper.DEFAULT_WAKE_LOCK_TAG, fakePm.lastTag)
        assertEquals(7, fakePm.lastDisplayId)
        assertEquals(false, fakeLock.refCountedFlag)
        assertEquals(1, fakeLock.acquireCalls)
        assertTrue(fakeLock.isHeld())

        handle!!.close()
        assertEquals(1, fakeLock.releaseCalls)
        assertFalse(fakeLock.isHeld())
        assertTrue(handle.isClosed)

        // 重复 close 不应二次 release
        handle.close()
        assertEquals(1, fakeLock.releaseCalls)
    }

    @Test
    fun acquireRejectsDefaultOrInvalidDisplayAndNeverFallsBackToTwoArgGlobalLock() {
        val fakeLock = FakeWakeLock()
        val fakePm = FakeDisplayPowerManager(fakeLock)

        assertNull(VirtualDisplayPowerKeeper.acquire(fakePm, displayId = Display.DEFAULT_DISPLAY))
        assertNull(VirtualDisplayPowerKeeper.acquire(fakePm, displayId = Display.INVALID_DISPLAY))
        assertEquals(0, fakePm.threeArgCalls)
        assertEquals(0, fakePm.twoArgCalls)

        val globalOnlyPm = FakeGlobalOnlyPowerManager(fakeLock)
        assertNull(VirtualDisplayPowerKeeper.acquire(globalOnlyPm, displayId = 9))
        assertEquals(0, globalOnlyPm.twoArgCalls)
        assertEquals(0, fakeLock.acquireCalls)
    }

    @Test
    fun wakeDisplayPrefersBinderWakeUpWithDisplayIdAndNeverCallsGlobalWakeUp() {
        val binderService = FakePowerService()
        val manager = FakeDisplayPowerManager(FakeWakeLock())

        assertTrue(
            VirtualDisplayPowerKeeper.wakeDisplay(
                displayId = 12,
                powerManager = manager,
                powerService = binderService,
                uptimeMillis = 123_456L,
            ),
        )
        assertEquals(1, binderService.wakeCalls)
        assertEquals(12, binderService.lastDisplayId)
        assertEquals(123_456L, binderService.lastTime)
        assertEquals("android", binderService.lastPackage)
        assertEquals(0, manager.fourArgWakeCalls)

        // 无 Binder 代理时回退到 4 参 PowerManager.wakeUp(..., displayId)
        assertTrue(
            VirtualDisplayPowerKeeper.wakeDisplay(
                displayId = 15,
                powerManager = manager,
                powerService = null,
                uptimeMillis = 999L,
            ),
        )
        assertEquals(1, manager.fourArgWakeCalls)
        assertEquals(15, manager.lastWakeDisplayId)
        assertEquals(0, manager.threeArgWakeCalls)

        // Android 14/15 无 wakeUpWithDisplayId 且无 4 参 wakeUp 时，走绑定 displayId 的一次性 ACQUIRE_CAUSES_WAKEUP
        val legacyLock = FakeWakeLock()
        val legacyApi34Pm = FakeLegacyApi34PowerManager(legacyLock)
        assertTrue(
            VirtualDisplayPowerKeeper.wakeDisplay(
                displayId = 21,
                powerManager = legacyApi34Pm,
                powerService = null,
                uptimeMillis = 1L,
            ),
        )
        assertEquals(1, legacyApi34Pm.threeArgWakeLockCalls)
        assertEquals(0, legacyApi34Pm.threeArgWakeUpCalls)
        assertEquals(VirtualDisplayPowerKeeper.VIRTUAL_DISPLAY_WAKEUP_FLAGS, legacyApi34Pm.lastFlags)
        assertEquals(21, legacyApi34Pm.lastDisplayId)
        assertEquals(1, legacyLock.acquireCalls)
        assertEquals(1, legacyLock.releaseCalls)
        assertFalse(legacyLock.isHeld())

        // 主屏 / 非法 displayId 拒绝唤醒；仅有 3 参全局 wakeUp 与 2 参全局锁的对象绝不调用
        assertFalse(VirtualDisplayPowerKeeper.wakeDisplay(Display.DEFAULT_DISPLAY, manager, binderService, 1L))
        val globalOnly = FakeGlobalOnlyPowerManager(FakeWakeLock())
        assertFalse(VirtualDisplayPowerKeeper.wakeDisplay(15, powerManager = globalOnly, uptimeMillis = 1L))
        assertEquals(0, globalOnly.threeArgWakeCalls)
        assertEquals(0, globalOnly.twoArgCalls)
    }

    @Test
    fun acquireFallsBackToDirectPowerServiceWithDisplayId() {
        val binderService = FakePowerService()
        val token = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "hashCode" -> 42
                "equals" -> false
                "toString" -> "FakeToken"
                else -> null
            }
        } as IBinder

        val handle = VirtualDisplayPowerKeeper.acquire(
            powerManager = null,
            displayId = 19,
            powerService = binderService,
            tokenProvider = { token },
        )
        assertNotNull(handle)
        assertEquals(1, binderService.acquireCalls)
        assertEquals(19, binderService.lastAcquireDisplayId)
        assertEquals(VirtualDisplayPowerKeeper.VIRTUAL_DISPLAY_WAKE_LOCK_FLAGS, binderService.lastAcquireFlags)
        assertEquals("android", binderService.lastAcquirePackage)

        handle!!.close()
        assertEquals(1, binderService.releaseCalls)
        handle.close()
        assertEquals(1, binderService.releaseCalls)
    }

    @Suppress("unused")
    private class FakeWakeLock {
        var refCountedFlag: Boolean = true
        var acquireCalls: Int = 0
        var releaseCalls: Int = 0
        private var held: Boolean = false

        fun setReferenceCounted(value: Boolean) {
            refCountedFlag = value
        }

        fun acquire() {
            acquireCalls++
            held = true
        }

        fun isHeld(): Boolean = held

        fun release() {
            releaseCalls++
            held = false
        }
    }

    @Suppress("unused")
    private class FakeDisplayPowerManager(
        private val lock: FakeWakeLock,
    ) {
        var twoArgCalls = 0
        var threeArgCalls = 0
        var lastFlags = 0
        var lastTag = ""
        var lastDisplayId = -1
        var threeArgWakeCalls = 0
        var fourArgWakeCalls = 0
        var lastWakeDisplayId = -1

        fun newWakeLock(flags: Int, tag: String): FakeWakeLock {
            twoArgCalls++
            return lock
        }

        fun newWakeLock(flags: Int, tag: String, displayId: Int): FakeWakeLock {
            threeArgCalls++
            lastFlags = flags
            lastTag = tag
            lastDisplayId = displayId
            return lock
        }

        fun wakeUp(time: Long, reason: Int, details: String) {
            threeArgWakeCalls++
        }

        fun wakeUp(time: Long, reason: Int, details: String, displayId: Int) {
            fourArgWakeCalls++
            lastWakeDisplayId = displayId
        }
    }

    @Suppress("unused")
    private class FakeLegacyApi34PowerManager(
        private val lock: FakeWakeLock,
    ) {
        var threeArgWakeLockCalls = 0
        var threeArgWakeUpCalls = 0
        var lastFlags = 0
        var lastDisplayId = -1

        fun newWakeLock(flags: Int, tag: String, displayId: Int): FakeWakeLock {
            threeArgWakeLockCalls++
            lastFlags = flags
            lastDisplayId = displayId
            return lock
        }

        fun wakeUp(time: Long, reason: Int, details: String) {
            threeArgWakeUpCalls++
        }
    }

    @Suppress("unused")
    private class FakeGlobalOnlyPowerManager(
        private val lock: FakeWakeLock,
    ) {
        var twoArgCalls = 0
        var threeArgWakeCalls = 0

        fun newWakeLock(flags: Int, tag: String): FakeWakeLock {
            twoArgCalls++
            return lock
        }

        fun wakeUp(time: Long, reason: Int, details: String) {
            threeArgWakeCalls++
        }
    }

    @Suppress("unused")
    private class FakePowerService {
        var wakeCalls = 0
        var lastTime = 0L
        var lastReason = -1
        var lastDetails = ""
        var lastPackage = ""
        var lastDisplayId = -1
        var acquireCalls = 0
        var releaseCalls = 0
        var lastAcquireFlags = 0
        var lastAcquirePackage = ""
        var lastAcquireDisplayId = -1

        fun acquireWakeLock(
            lock: IBinder,
            flags: Int,
            tag: String,
            packageName: String,
            workSource: Any?,
            historyTag: String?,
            displayId: Int,
            callback: Any?,
        ) {
            acquireCalls++
            lastAcquireFlags = flags
            lastAcquirePackage = packageName
            lastAcquireDisplayId = displayId
        }

        fun releaseWakeLock(lock: IBinder, flags: Int) {
            releaseCalls++
        }

        fun wakeUpWithDisplayId(
            time: Long,
            reason: Int,
            details: String,
            opPackageName: String,
            displayId: Int,
        ) {
            wakeCalls++
            lastTime = time
            lastReason = reason
            lastDetails = details
            lastPackage = opPackageName
            lastDisplayId = displayId
        }
    }
}
