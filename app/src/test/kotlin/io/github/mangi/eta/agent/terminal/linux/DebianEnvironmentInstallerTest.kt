package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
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
        val script = DebianEnvironmentInstaller.aptMirrorScript()
        assertEquals(listOf("#!/bin/sh", "set -u"), script.lineSequence().take(2).toList())
        assertValidPosixShell(script)
    }

    @Test
    fun rootfsInstallCommandActivatesRootfsWithMultilineAptConfig() {
        assertTrue(DebianEnvironmentInstaller.APT_NETWORK_CONFIG.contains('\n'))

        val workspace = temporaryFolder.newFolder("debian-install")
        val archive = File(workspace, "debian-trixie-aarch64-pd-v4.29.0.tar.xz").apply {
            writeText("fake-debian-tarball")
        }
        val sha256 = sha256Hex(archive)
        val artifact = VerifiedArtifact(
            id = "debian-trixie-test",
            version = "13",
            fileName = archive.name,
            url = "https://example.invalid/${archive.name}",
            sha256 = sha256,
            sizeBytes = archive.length(),
        )
        val environmentDir = File(workspace, "debian").apply { mkdirs() }
        val rootfs = File(environmentDir, "rootfs")
        // 复现残留未激活目录（如仅存 dev/），确认激活时会被替换而非嵌套。
        File(rootfs, "dev").mkdirs()
        val temporaryRootfs = File(environmentDir, "rootfs.installing")

        val command = DebianEnvironmentInstaller.rootfsInstallCommand(
            artifact = artifact,
            archive = archive,
            rootfs = rootfs,
            temporaryRootfs = temporaryRootfs,
        )
        assertFalse(command.contains("<<"))
        assertValidPosixShell(command)

        val fakeBin = createFakeBusyBoxBin(workspace)
        val outputFile = File(workspace, "install.log")
        val process = ProcessBuilder("sh")
            .redirectErrorStream(true)
            .redirectOutput(outputFile)
            .apply {
                environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
            }
            .start()
        process.outputStream.use { it.write(command.toByteArray()) }
        assertTrue("rootfs install script timed out", process.waitFor(10, TimeUnit.SECONDS))
        assertEquals(outputFile.readText(), 0, process.exitValue())

        assertFalse(temporaryRootfs.exists())
        assertTrue(rootfs.isDirectory)
        assertTrue(File(rootfs, ".extracted").isFile)
        assertFalse(File(rootfs, "rootfs.installing").exists())
        assertEquals(
            listOf("nameserver 223.5.5.5", "nameserver 119.29.29.29", "nameserver 1.1.1.1"),
            File(rootfs, "etc/resolv.conf").readLines(),
        )
        assertEquals(
            DebianEnvironmentInstaller.APT_NETWORK_CONFIG + "\n",
            File(rootfs, "etc/apt/apt.conf.d/99eta-network").readText(),
        )
        assertEquals(
            listOf(
                "deb ${DebianEnvironmentInstaller.APT_MIRRORS.first().archiveBaseUrl} trixie main",
                "deb ${DebianEnvironmentInstaller.APT_MIRRORS.first().archiveBaseUrl} trixie-updates main",
                "deb ${DebianEnvironmentInstaller.APT_MIRRORS.first().securityBaseUrl} trixie-security main",
            ),
            File(rootfs, "etc/apt/sources.list").readLines(),
        )
        val etaApt = File(rootfs, "usr/local/bin/eta-apt")
        assertTrue(etaApt.isFile)
        assertTrue(etaApt.canExecute())
        assertValidPosixShell(etaApt.readText())
        assertTrue(DebianEnvironmentInstaller.baseRootfsReady(rootfs))
        assertEquals(
            listOf("version=13", "distribution=debian", "sha256=$sha256"),
            File(rootfs, LinuxEnvironmentPaths.READY_MARKER).readLines(),
        )
    }

    @Test
    fun rootfsInstallFailureRejectsExitZeroWhenMarkerIsMissing() {
        val rootfs = temporaryFolder.newFolder("unactivated-debian")

        assertEquals(
            DebianInstallResult.Failed(
                DebianInstallStage.EXTRACTING,
                DebianEnvironmentInstaller.ENVIRONMENT_ACTIVATION_FAILED,
                "activation failed",
            ),
            DebianEnvironmentInstaller.rootfsInstallFailure(0, rootfs) { "activation failed" },
        )
        assertEquals(
            DebianInstallResult.Failed(DebianInstallStage.EXTRACTING),
            DebianEnvironmentInstaller.rootfsInstallFailure(69, rootfs) { "activation failed" },
        )

        File(rootfs, LinuxEnvironmentPaths.READY_MARKER).writeText("version=13\n")
        assertNull(DebianEnvironmentInstaller.rootfsInstallFailure(0, rootfs) { "activation failed" })
    }

    @Test
    fun commonToolsInstallCommandIsValidPosixShellWithoutHeredoc() {
        val command = DebianEnvironmentInstaller.commonToolsInstallCommand()
        assertFalse(command.contains("<<"))
        assertValidPosixShell(command)
    }

    private fun assertValidPosixShell(script: String) {
        val process = ProcessBuilder("sh", "-n").start()
        process.outputStream.use { it.write(script.toByteArray()) }
        assertEquals(0, process.waitFor())
    }

    private fun sha256Hex(file: File): String =
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun createFakeBusyBoxBin(workspace: File): File {
        val bin = File(workspace, "fake-bin").apply { mkdirs() }
        File(bin, "busybox").apply {
            writeText(
                """
                #!/bin/sh
                set -eu
                cmd="${'$'}1"
                shift
                case "${'$'}cmd" in
                  sha256sum)
                    if command -v sha256sum >/dev/null 2>&1; then
                      exec sha256sum "${'$'}@"
                    else
                      exec shasum -a 256 "${'$'}@"
                    fi
                    ;;
                  tar)
                    dest=""
                    prev=""
                    for arg in "${'$'}@"; do
                      if [ "${'$'}prev" = "-C" ]; then
                        dest="${'$'}arg"
                        prev=""
                        continue
                      fi
                      prev="${'$'}arg"
                    done
                    mkdir -p "${'$'}dest/etc/apt"
                    ln -sf /run/systemd/resolve/stub-resolv.conf "${'$'}dest/etc/resolv.conf"
                    printf 'extracted\n' > "${'$'}dest/.extracted"
                    ;;
                  awk|mkdir|rm|chmod|ln|mv)
                    exec "${'$'}cmd" "${'$'}@"
                    ;;
                  *)
                    echo "unexpected busybox applet: ${'$'}cmd" >&2
                    exit 99
                    ;;
                esac
                """.trimIndent() + "\n",
            )
            check(setExecutable(true))
        }
        return bin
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
