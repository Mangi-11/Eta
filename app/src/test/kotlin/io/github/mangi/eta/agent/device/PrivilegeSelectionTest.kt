package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegeSelectionTest {
    @Test
    fun selectedMethodDoesNotFallBackToTheOtherShellProvider() {
        assertEquals(
            PrivilegedApiProvider.NONE,
            PrivilegedApiAccess.privilegedProviderFor(PrivilegeMethod.DHIZUKU, shizukuGranted = true, dhizukuGranted = false),
        )
        assertEquals(
            PrivilegedApiProvider.DHIZUKU,
            PrivilegedApiAccess.privilegedProviderFor(PrivilegeMethod.DHIZUKU, shizukuGranted = true, dhizukuGranted = true),
        )
        assertEquals(
            PrivilegedApiProvider.NONE,
            PrivilegedApiAccess.privilegedProviderFor(PrivilegeMethod.ROOT, shizukuGranted = true, dhizukuGranted = true),
        )
    }

    @Test
    fun shellLimitationRepeatsUntilDismissed() {
        assertTrue(shouldShowShellLimitation(shellActive = true, dismissed = false, elapsedSinceShownMs = 12 * 60 * 60 * 1000L))
        assertFalse(shouldShowShellLimitation(shellActive = true, dismissed = true, elapsedSinceShownMs = Long.MAX_VALUE))
        assertFalse(shouldShowShellLimitation(shellActive = true, dismissed = false, elapsedSinceShownMs = 12 * 60 * 60 * 1000L - 1))
    }
}
