package io.github.mangi.eta.agent.terminal.linux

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
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend

class AlpineEnvironmentInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactSelectionUsesFirstSupportedAbiWithPinnedIntegrityMetadata() {
        val artifact = AlpineEnvironmentInstaller.artifactForAbis(
            listOf("armeabi-v7a", "arm64-v8a", "x86_64"),
        )

        requireNotNull(artifact)
        assertEquals("3.24.1", artifact.version)
        assertTrue(artifact.fileName.endsWith("-aarch64.tar.gz"))
        assertTrue(artifact.url.startsWith("https://dl-cdn.alpinelinux.org/alpine/v3.24/"))
        assertEquals(
            listOf(
                "https://mirrors.aliyun.com/alpine/v3.24/releases/aarch64/alpine-minirootfs-3.24.1-aarch64.tar.gz",
            ),
            artifact.preferredUrls,
        )
        assertEquals(64, artifact.sha256.length)
        assertEquals(4_023_732L, artifact.sizeBytes)
    }

    @Test
    fun unsupportedAbiDoesNotGuessAnArtifact() {
        assertNull(AlpineEnvironmentInstaller.artifactForAbis(listOf("armeabi-v7a", "x86")))
    }

    @Test
    fun readinessUsesInstallerMarkerAndTracksCommonToolsSeparately() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        val ready = File(rootfs, AlpineEnvironmentPaths.READY_MARKER)

        assertFalse(AlpineEnvironmentPaths.rootfsReady(rootfs.absolutePath))
        ready.writeText("version=3.24.1\n")
        assertTrue(AlpineEnvironmentPaths.rootfsReady(rootfs.absolutePath))
        assertFalse(AlpineEnvironmentPaths.commonToolsReady(rootfs.absolutePath))

        File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).writeText("3.24.1\n")
        assertFalse(AlpineEnvironmentPaths.commonToolsReady(rootfs.absolutePath))

        File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).writeText(
            "alpine=3.24.1\ntoolset=${AlpineEnvironmentPaths.TOOLSET_REVISION}\nprofiles=agent\n",
        )
        assertTrue(AlpineEnvironmentPaths.commonToolsReady(rootfs.absolutePath))
    }

    @Test
    fun baseToolsetContainsAgentEssentialsWithoutPythonOrInteractiveEditors() {
        val packages = AlpineEnvironmentInstaller.AGENT_PACKAGES

        assertTrue(packages.containsAll(listOf("ripgrep", "fd", "diffutils", "patch", "rsync")))
        assertFalse(packages.contains("python3"))
        assertFalse(packages.contains("uv"))
        assertFalse(packages.contains("nodejs"))
        assertFalse(packages.contains("npm"))
        assertFalse(packages.contains("vim"))
        assertFalse(packages.contains("nano"))
        assertEquals(packages.distinct(), packages)
    }

    @Test
    fun apkMirrorsKeepDomesticCandidatesBeforeOfficialFallback() {
        assertEquals(
            listOf(
                "https://mirrors.aliyun.com/alpine",
                "https://dl-cdn.alpinelinux.org/alpine",
            ),
            AlpineEnvironmentInstaller.APK_MIRROR_BASE_URLS,
        )
        val script = AlpineEnvironmentInstaller.apkMirrorScript()
        assertTrue(script.indexOf("mirrors.aliyun.com") < script.indexOf("dl-cdn.alpinelinux.org"))
        assertFalse(script.contains("mirrors.ustc.edu.cn"))
        assertFalse(script.contains("mirrors.tuna.tsinghua.edu.cn"))
        assertTrue(script.contains("apk add --no-cache --timeout 30"))
        assertTrue(script.contains("apk update --timeout 30"))
        assertFalse(script.contains("apk update && apk add --no-cache"))
    }

    @Test
    fun apkMirrorScriptIsValidPosixShell() {
        assertValidPosixShell(AlpineEnvironmentInstaller.apkMirrorScript())
    }

    @Test
    fun rootfsInstallCommandActivatesRootfsAndWritesCleanResolvConf() {
        val workspace = temporaryFolder.newFolder("alpine-install")
        val archive = File(workspace, "alpine-minirootfs-3.24.1-aarch64.tar.gz").apply {
            writeText("fake-alpine-tarball")
        }
        val sha256 = sha256Hex(archive)
        val artifact = VerifiedArtifact(
            id = "alpine-minirootfs-test",
            version = "3.24.1",
            fileName = archive.name,
            url = "https://example.invalid/${archive.name}",
            sha256 = sha256,
            sizeBytes = archive.length(),
        )
        val environmentDir = File(workspace, "alpine").apply { mkdirs() }
        val rootfs = File(environmentDir, "rootfs")
        File(rootfs, "dev").mkdirs()
        val temporaryRootfs = File(environmentDir, "rootfs.installing")

        val command = AlpineEnvironmentInstaller.rootfsInstallCommand(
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
            listOf(
                "${AlpineEnvironmentInstaller.APK_MIRROR_BASE_URLS.first()}/v3.24/main",
                "${AlpineEnvironmentInstaller.APK_MIRROR_BASE_URLS.first()}/v3.24/community",
            ),
            File(rootfs, "etc/apk/repositories").readLines(),
        )
        val etaApk = File(rootfs, "usr/local/bin/eta-apk")
        assertTrue(etaApk.isFile)
        assertTrue(etaApk.canExecute())
        assertValidPosixShell(etaApk.readText())
        assertTrue(AlpineEnvironmentPaths.rootfsReady(rootfs.absolutePath))
        assertEquals(
            listOf("version=3.24.1", "sha256=$sha256"),
            File(rootfs, AlpineEnvironmentPaths.READY_MARKER).readLines(),
        )
    }

    @Test
    fun rootfsInstallFailureRejectsExitZeroWhenMarkerIsMissing() {
        val rootfs = temporaryFolder.newFolder("unactivated-alpine")

        assertEquals(
            AlpineInstallResult.Failed(
                AlpineInstallStage.EXTRACTING,
                AlpineEnvironmentInstaller.ENVIRONMENT_ACTIVATION_FAILED,
                "activation failed",
            ),
            AlpineEnvironmentInstaller.rootfsInstallFailure(0, rootfs) { "activation failed" },
        )
        assertEquals(
            AlpineInstallResult.Failed(AlpineInstallStage.EXTRACTING),
            AlpineEnvironmentInstaller.rootfsInstallFailure(69, rootfs) { "activation failed" },
        )

        File(rootfs, AlpineEnvironmentPaths.READY_MARKER).writeText("version=3.24.1\n")
        assertNull(AlpineEnvironmentInstaller.rootfsInstallFailure(0, rootfs) { "activation failed" })
    }

    @Test
    fun commonToolsInstallCommandIsValidPosixShellWithoutHeredoc() {
        val command = AlpineEnvironmentInstaller.commonToolsInstallCommand()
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
                    mkdir -p "${'$'}dest/etc/apk"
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
    fun ensurePackagesCommandSkipsAlreadyInstalledPackagesAndRefreshesHelperWhenMissing() {
        val alpineScript = linuxEnsurePackagesCommand(LinuxDistribution.ALPINE, listOf("openssh"))
        val debianScript = linuxEnsurePackagesCommand(
            LinuxDistribution.DEBIAN,
            listOf("openssh-client", "openssh-server"),
        )
        listOf(alpineScript, debianScript).forEach { script ->
            val syntax = ProcessBuilder("sh", "-n").start()
            syntax.outputStream.use { it.write(script.toByteArray()) }
            assertEquals(0, syntax.waitFor())
        }

        // 用伪造 apk 验证：包已安装时不触发网络安装，直接以 0 返回。
        val fakeBin = temporaryFolder.newFolder("fake-apk-bin")
        File(fakeBin, "apk").apply {
            writeText("#!/bin/sh\nif [ \"\$1\" = info ] && [ \"\$2\" = -e ] && [ \"\$3\" = openssh ]; then exit 0; fi\nexit 99\n")
            setExecutable(true)
        }
        val runInstalled = ProcessBuilder("sh", "-c", alpineScript).apply {
            environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
        }.start()
        assertEquals(0, runInstalled.waitFor())
    }

    @Test
    fun packageProfilesCoverExpectedToolchains() {
        val alpinePython = LinuxPackageProfiles.PYTHON.spec(LinuxDistribution.ALPINE)
        val debianPython = LinuxPackageProfiles.PYTHON.spec(LinuxDistribution.DEBIAN)
        assertTrue(alpinePython.packages.isEmpty())
        assertEquals(ManagedLinuxTool.UV, alpinePython.managedTool)
        assertTrue(alpinePython.setupScript.orEmpty().contains("uv python install --default --force"))
        assertTrue(debianPython.packages.isEmpty())
        assertEquals(ManagedLinuxTool.UV, debianPython.managedTool)
        assertTrue(debianPython.setupScript.orEmpty().contains("UV_PYTHON_BIN_DIR=/usr/local/bin"))
        assertTrue(
            LinuxPackageProfiles.NODE.spec(LinuxDistribution.ALPINE).packages
                .containsAll(listOf("nodejs-current", "npm")),
        )
        assertEquals(
            ManagedLinuxTool.NODE,
            LinuxPackageProfiles.NODE.spec(LinuxDistribution.DEBIAN).managedTool,
        )
        // Node 官方 arm64 二进制依赖 libatomic.so.1，Debian 规格必须补装 libatomic1。
        assertTrue(
            LinuxPackageProfiles.NODE.spec(LinuxDistribution.DEBIAN).packages.contains("libatomic1"),
        )
        LinuxDistribution.entries.forEach { distribution ->
            assertTrue(LinuxPackageProfiles.SSH.spec(distribution).packages.isNotEmpty())
        }
        LinuxPackageProfiles.ALL.forEach { profile ->
            assertTrue(profile.markerName.startsWith(".eta-"))
            profile.specs.values.forEach { spec ->
                assertEquals(spec.packages.distinct(), spec.packages)
            }
        }
        assertEquals(LinuxPackageProfiles.ALL.map { it.id }.distinct(), LinuxPackageProfiles.ALL.map { it.id })
    }

    @Test
    fun packageProfileReadinessUsesItsOwnMarker() {
        val rootfs = temporaryFolder.newFolder("profile-rootfs")
        val profile = LinuxPackageProfiles.PYTHON

        assertFalse(linuxPackageProfileReady(rootfs, profile))
        File(rootfs, profile.markerName).writeText("profile=0\n")
        assertFalse(linuxPackageProfileReady(rootfs, profile))
        File(rootfs, profile.markerName).writeText("profile=${profile.revision}\n")
        assertTrue(linuxPackageProfileReady(rootfs, profile))
    }

    @Test
    fun pinnedUvAndNodeArtifactsUseLatestStableReleaseMetadata() {
        val alpineUv = PinnedLinuxToolArtifacts.artifactFor(
            ManagedLinuxTool.UV,
            LinuxDistribution.ALPINE,
            listOf("arm64-v8a"),
        )
        val debianUv = PinnedLinuxToolArtifacts.artifactFor(
            ManagedLinuxTool.UV,
            LinuxDistribution.DEBIAN,
            listOf("arm64-v8a"),
        )
        val debianNode = PinnedLinuxToolArtifacts.artifactFor(
            ManagedLinuxTool.NODE,
            LinuxDistribution.DEBIAN,
            listOf("arm64-v8a"),
        )

        requireNotNull(alpineUv)
        requireNotNull(debianUv)
        requireNotNull(debianNode)
        assertEquals("0.12.7", alpineUv.version)
        assertTrue(alpineUv.fileName.contains("musl"))
        assertEquals("0.12.7", debianUv.version)
        assertTrue(debianUv.fileName.contains("gnu"))
        assertEquals("26.8.1", debianNode.version)
        assertTrue(debianNode.url.startsWith("https://nodejs.org/"))
        assertTrue(debianNode.preferredUrls.single().startsWith("https://cdn.npmmirror.com/"))
        assertNull(
            PinnedLinuxToolArtifacts.artifactFor(
                ManagedLinuxTool.NODE,
                LinuxDistribution.ALPINE,
                listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun apkAnalysisReadinessUsesCurrentMarker() {
        val rootfs = temporaryFolder.newFolder("analysis-rootfs")

        File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).writeText("profile=0\n")
        assertFalse(linuxApkAnalysisReady(rootfs))

        File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).writeText(
            "profile=${AlpineEnvironmentPaths.APK_ANALYSIS_REVISION}\n",
        )
        assertTrue(linuxApkAnalysisReady(rootfs))
    }

    @Test
    fun toolsInstallFailureClassifiesLaunchErrorsSeparatelyFromApkErrors() {
        assertEquals(
            AlpineEnvironmentInstaller.ToolsInstallFailure.StageFailure("LINUX_MOUNT_FAILED", R.string.linux_launch_mount_failed),
            AlpineEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(125, "ETA_LINUX_MOUNT_FAILED:proc_mount"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            AlpineEnvironmentInstaller.ToolsInstallFailure.StageFailure("PROOT_WORKSPACE_FAILED", R.string.linux_proot_workspace_failed),
            AlpineEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(125, "ETA_LINUX_MOUNT_FAILED:proot_workspace"),
                LinuxExecutionBackend.PROOT,
            ),
        )
        assertEquals(
            AlpineEnvironmentInstaller.ToolsInstallFailure.BusyBoxUnavailable,
            AlpineEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(127, "ETA_LINUX_BUSYBOX_MISSING"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            AlpineEnvironmentInstaller.ToolsInstallFailure.StageFailure("PROCESS_START_FAILED", R.string.linux_process_start_failed),
            AlpineEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(-1, ""),
                LinuxExecutionBackend.CHROOT,
            ),
        )
        assertEquals(
            AlpineEnvironmentInstaller.ToolsInstallFailure.StageFailure(null, null),
            AlpineEnvironmentInstaller.classifyToolsInstallFailure(
                InstallerCommandResult(70, "ERROR: unable to select packages"),
                LinuxExecutionBackend.CHROOT,
            ),
        )
    }
}
