package io.github.mangi.eta.agent.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedCommandPolicyTest {
    @Test
    fun shellAllowsSystemCommandsButNotRootDataOrChroot() {
        assertTrue(PrivilegedCommandPolicy.allowsShell("settings get global airplane_mode_on"))
        assertTrue(PrivilegedCommandPolicy.allowsShell("cmd appops get io.github.mangi.eta"))
        assertFalse(PrivilegedCommandPolicy.allowsShell("cat /data/data/com.example/databases/a.db"))
        assertFalse(PrivilegedCommandPolicy.allowsShell("unshare --mount chroot /data/local/tmp/rootfs sh"))
        assertFalse(PrivilegedCommandPolicy.allowsShell("app_process /system/bin io.github.mangi.eta.agent.phone.PhoneCommandMain"))
        assertFalse(PrivilegedCommandPolicy.allowsShell(
            "uiautomator dump --compressed /data/local/tmp/eta_window.xml >/dev/null && cat /data/local/tmp/eta_window.xml",
        ))
        assertTrue(PrivilegedCommandPolicy.allowsShell("uiautomator dump --compressed /data/local/tmp/eta_window.xml"))
        assertTrue(PrivilegedCommandPolicy.allowsShell("cat /data/local/tmp/eta_window.xml"))
        assertTrue(PrivilegedCommandPolicy.allowsShell("rm -f /data/local/tmp/eta_window.xml"))
        assertFalse(PrivilegedCommandPolicy.allowsDeviceOwner("settings get global airplane_mode_on"))
        assertFalse(PrivilegedCommandPolicy.allowsDeviceOwner("pm list users"))
        assertFalse(PrivilegedCommandPolicy.allowsDeviceOwner("cmd wifi status"))
        assertFalse(PrivilegedCommandPolicy.allowsDeviceOwner("appops get io.github.mangi.eta"))
        assertFalse(PrivilegedCommandPolicy.allowsDeviceOwner("logcat -d"))
        assertFalse(PrivilegedCommandPolicy.allowsShell("cat /data/user/0/com.example/databases/a.db"))
    }
}
