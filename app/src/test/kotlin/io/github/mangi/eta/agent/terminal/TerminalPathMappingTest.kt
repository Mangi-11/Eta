package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPathMappingTest {
    private val mounts = listOf(
        SharedFolderMount(name = "code", sourcePath = "/storage/emulated/0/Code"),
        SharedFolderMount(name = "app", sourcePath = "/storage/emulated/0/Code/app"),
    )
    private val chroot = TerminalExecutionContext(
        linuxEnvironment = TerminalEnvironment.DEBIAN,
        linuxRootfsPath = "/data/user/0/eta/files/terminal/debian/rootfs",
        userWorkspacePath = "/data/user/0/eta/files/terminal-user/workspace",
        sharedMounts = mounts,
        publicStorageGranted = false,
    )
    private val proot = chroot.copy(linuxRootfsPath = "/data/user/0/eta/files/terminal-user/proot/debian/rootfs")

    @Test fun androidPathsMapIntoLinuxWithMostSpecificSharedFolderFirst() {
        assertEquals("/workspace/mounts/app/src", chroot.linuxPathOf("/storage/emulated/0/Code/app/src"))
        assertEquals("/workspace/mounts/code/other", chroot.linuxPathOf("/storage/emulated/0/Code/other"))
        assertEquals("/workspace/repo", chroot.linuxPathOf("/data/local/tmp/eta/repo/"))
        assertEquals("/sdcard/Download", chroot.linuxPathOf("/sdcard/Download"))
        assertEquals("/data/local/tmp/tools", chroot.linuxPathOf("/data/local/tmp/tools"))
        assertNull(chroot.linuxPathOf("/data/data/com.example"))
    }

    @Test fun hostMountPointsAreNeverTreatedAsSharedContent() {
        // chroot 宿主工作区下的 mounts 只是空挂载点，真实内容在共享文件夹源目录。
        assertNull(chroot.linuxPathOf("/data/local/tmp/eta/mounts/code"))
        assertEquals("/workspace/mountsfile", chroot.linuxPathOf("/data/local/tmp/eta/mountsfile"))
    }

    @Test fun linuxPathsMapBackToAndroid() {
        assertEquals("/storage/emulated/0/Code/app/src", chroot.androidPathOf("/workspace/mounts/app/src"))
        assertNull(chroot.androidPathOf("/workspace/mounts/unknown"))
        assertNull(chroot.androidPathOf("/workspace/mounts"))
        assertEquals("/data/local/tmp/eta/repo", chroot.androidPathOf("/workspace/repo"))
        assertEquals("/data/user/0/eta/files/terminal/debian/rootfs/root/app", chroot.androidPathOf("/root/app"))
        assertTrue(chroot.isLinuxPrivatePath("/root/app"))
        assertFalse(chroot.isLinuxPrivatePath("/workspace/repo"))
        assertNull(chroot.androidPathOf("/proc/self"))
    }

    @Test fun prootWorkspaceAndStorageFollowPermissions() {
        assertEquals("/data/user/0/eta/files/terminal-user/workspace/repo", proot.androidPathOf("/workspace/repo"))
        assertEquals("/workspace/repo", proot.linuxPathOf("/data/user/0/eta/files/terminal-user/workspace/repo"))
        assertNull(proot.copy(sharedMounts = emptyList()).linuxPathOf("/sdcard/Download"))
        val granted = proot.copy(sharedMounts = emptyList(), publicStorageGranted = true)
        assertEquals("/storage/emulated/0/Download", granted.linuxPathOf("/sdcard/Download"))
        assertEquals("/storage/emulated/0/Download", granted.androidPathOf("/storage/emulated/0/Download"))
    }
}
