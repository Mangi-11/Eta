package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebianEnvironmentInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactSelectionUsesPinnedTrixieIntegrityMetadata() {
        val artifact = DebianEnvironmentInstaller.artifactForAbis(
            listOf("armeabi-v7a", "arm64-v8a", "x86_64"),
        )

        requireNotNull(artifact)
        assertEquals("13", artifact.version)
        assertEquals("debian-trixie-aarch64-pd-v4.29.0.tar.xz", artifact.fileName)
        assertTrue(artifact.url.contains("termux/proot-distro/releases/download/v4.29.0"))
        assertEquals(1, artifact.preferredUrls.size)
        assertTrue(artifact.preferredUrls.single().startsWith("https://gh-proxy.com/"))
        assertTrue(artifact.preferredUrls.all { it.contains(artifact.fileName) })
        assertEquals(64, artifact.sha256.length)
        assertEquals(35_409_704L, artifact.sizeBytes)
    }

    @Test
    fun unsupportedAbiDoesNotGuessAnArtifact() {
        assertNull(DebianEnvironmentInstaller.artifactForAbis(listOf("armeabi-v7a", "x86")))
    }

    @Test
    fun readinessUsesInstallerMarkerOnly() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        val marker = File(rootfs, LinuxEnvironmentPaths.READY_MARKER)

        assertFalse(LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath))
        marker.writeText("version=13\n")
        assertTrue(LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath))
    }

    @Test
    fun baseToolsetContainsGlibcAndAgentEssentials() {
        val packages = DebianEnvironmentInstaller.AGENT_PACKAGES

        assertTrue(packages.containsAll(listOf("bash", "coreutils", "git", "jq", "ripgrep", "sqlite3", "xz-utils")))
        assertFalse(packages.contains("nodejs"))
        assertFalse(packages.contains("npm"))
        assertFalse(packages.contains("python3"))
        assertFalse(packages.contains("python3-pip"))
        assertEquals(packages.distinct(), packages)
    }

    @Test
    fun aptMirrorsKeepDomesticCandidatesBeforeOfficialFallback() {
        assertEquals(listOf("tuna", "official"), DebianEnvironmentInstaller.APT_MIRRORS.map { it.id })
        assertTrue(DebianEnvironmentInstaller.APT_MIRRORS.dropLast(1).all { it.archiveBaseUrl.startsWith("https://mirrors.") })
        assertEquals(
            "https://security.debian.org/debian-security",
            DebianEnvironmentInstaller.APT_MIRRORS.first().securityBaseUrl,
        )
        val script = DebianEnvironmentInstaller.aptMirrorScript()
        assertTrue(script.contains("apt-get -o Acquire::Retries=2"))
        assertTrue(script.contains("-o Acquire::http::Timeout=30"))
        assertTrue(script.contains("-o Acquire::https::Timeout=30"))
        assertTrue(script.contains("-o Acquire::ForceIPv4=true"))
        assertTrue(DebianEnvironmentInstaller.APT_NETWORK_CONFIG.contains("Acquire::http::Timeout \"30\";"))
        assertTrue(DebianEnvironmentInstaller.APT_NETWORK_CONFIG.contains("Acquire::ForceIPv4 \"true\";"))
        assertFalse(script.contains("mirrors.ustc.edu.cn"))
        assertFalse(script.contains("mirrors.aliyun.com"))
    }

    @Test
    fun aptMirrorScriptIsValidPosixShell() {
        val process = ProcessBuilder("sh", "-n").start()
        process.outputStream.use { output ->
            output.write(DebianEnvironmentInstaller.aptMirrorScript().toByteArray())
        }
        assertEquals(0, process.waitFor())
    }

    @Test
    fun launchFailuresAreSeparatedFromAptErrorsAndUseAllowlistedTags() {
        assertEquals(
            "mount_workspace_mkdir",
            LinuxLaunchDiagnostics.extractFailureTag(125, "mkdir: failed\nETA_LINUX_MOUNT_FAILED:workspace_mkdir\n"),
        )
        assertEquals(
            "launch_setup_failed",
            LinuxLaunchDiagnostics.extractFailureTag(125, "ETA_LINUX_MOUNT_FAILED:/secret/path\n"),
        )
        assertNull(LinuxLaunchDiagnostics.extractFailureTag(127, "/bin/sh: foo: not found\n"))
        assertEquals(
            LinuxLaunchDiagnostics.LaunchFailureKind.BUSYBOX_MISSING,
            LinuxLaunchDiagnostics.classifyLaunchFailure(127, "ETA_LINUX_BUSYBOX_MISSING\n"),
        )
        assertNull(LinuxLaunchDiagnostics.classifyLaunchFailure(127, "command not found"))

        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("LINUX_MOUNT_FAILED", R.string.linux_launch_mount_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(125, "ETA_LINUX_MOUNT_FAILED:local_tmp_mkdir"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("PROOT_WORKSPACE_FAILED", R.string.linux_proot_workspace_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(125, "ETA_LINUX_MOUNT_FAILED:proot_workspace"),
                LinuxExecutionBackend.PROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.BusyBoxUnavailable,
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(127, "ETA_LINUX_BUSYBOX_MISSING"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.BaseNotInstalled,
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(127, "ETA_LINUX_ENVIRONMENT_NOT_READY"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.EnvironmentUnavailable,
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(127, "ETA_PROOT_UNAVAILABLE"),
                LinuxExecutionBackend.PROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("PROCESS_START_FAILED", R.string.linux_process_start_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(-1, ""),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("APT_REPAIR_FAILED", R.string.linux_debian_repair_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(DebianEnvironmentInstaller.APT_REPAIR_FAILED_EXIT_CODE, ""),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("INSTALL_TIMEOUT", R.string.linux_debian_install_timeout),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(-2, ""),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("APT_INSTALL_FAILED", R.string.linux_debian_install_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(1, "E: Failed to fetch"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            DebianEnvironmentInstaller.ToolsInstallFailure.StageFailure("APT_INSTALL_FAILED", R.string.linux_debian_install_failed),
            DebianEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(127, "apt-get: not found"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
    }
}
