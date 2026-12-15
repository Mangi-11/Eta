package io.github.mangi.eta.agent.terminal

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxLaunchDiagnostics

class ShellProcessSupervisorTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test
    fun missingSetsidFailsClosedWhenTreeFallbackIsDisabled() {
        val supervisor = ShellProcessSupervisor(
            allowTreeFallback = false,
            setsidCommand = "eta-test-missing-setsid",
        )

        val process = supervisor.startShellProcess(
            identity = "user",
            command = "echo should-not-run",
            mergeStderr = false,
        )

        assertNull(process)
    }

    @Test
    fun rootAndroidPayloadUsesDiscoveredBusyBoxWithoutChangingUserShell() {
        val supervisor = ShellProcessSupervisor()

        val rootPayload = supervisor.buildAndroidPayload("root", "command -v xz")
        val userPayload = supervisor.buildAndroidPayload("user", "id")

        assertTrue(rootPayload.contains("/data/adb/magisk/busybox"))
        assertTrue(rootPayload.contains("ASH_STANDALONE=1"))
        assertEquals("sh -c 'id'", userPayload)
    }

    @Test
    fun linuxPayloadKeepsShellQuotesAndMountsPrivateExchangeDirectory() {
        val supervisor = ShellProcessSupervisor()

        val payload = supervisor.buildLinuxPayload(
            rootfsPath = "/data/user/0/io.github.mangi.eta/files/terminal/alpine/rootfs",
            command = "printf '%s' \"hello\"",
        )

        assertFalse(payload.contains("\\\""))
        assertTrue(payload.contains("unshare -m --propagation private"))
        assertTrue(payload.contains("\"\$eta_busybox\" ash -c "))
        assertTrue(payload.contains("mkdir -p /data/local/tmp/eta"))
        assertTrue(payload.indexOf("mkdir -p /data/local/tmp/eta") < payload.indexOf("unshare -m --propagation private"))
        assertTrue(payload.contains("mount -t proc"))
        assertTrue(payload.contains("eta_mount_required /data/local/tmp"))
        assertTrue(payload.contains("eta_mount_required /data/local/tmp/eta"))
        assertTrue(payload.contains("eta_rootfs/workspace"))
        assertTrue(payload.contains("chroot"))
        assertTrue(payload.contains(AlpineEnvironmentPaths.READY_MARKER))
        assertTrue(payload.contains("/bin/busybox env -i"))
        // Alpine 的 /bin/sh 是绝对符号链接，Android 侧就绪检查必须放行符号链接。
        assertTrue(payload.contains("[ -h \"\$eta_rootfs/bin/sh\" ]"))

        val debianPayload = supervisor.buildLinuxPayload(
            rootfsPath = "/data/user/0/io.github.mangi.eta/files/terminal/debian/rootfs",
            command = "python3 --version",
        )
        assertTrue(debianPayload.contains("/usr/bin/env -i"))
    }

    @Test
    fun ptyLauncherUsesNativePtyForEveryIdentity() {
        val executable = File("/data/app/eta/lib/arm64/libeta_pty.so")
        val supervisor = ShellProcessSupervisor(ptyExecutable = { executable })
        listOf("user", "root").forEach { identity ->
            val launcher = supervisor.buildTrackedShellLauncher(
                ownershipFile = File(System.getProperty("java.io.tmpdir"), "eta-pty-test.owner"),
                ownershipToken = "token123",
                command = null,
                identity = identity,
                environment = TerminalEnvironment.ANDROID,
                linuxRootfsPath = null,
                pty = true,
                ptyCols = 120,
                ptyRows = 40,
            )

            assertTrue(launcher.contains("exec '${executable.absolutePath}' 40 120 -- sh -c"))
            assertTrue(launcher.contains("TERM=xterm-256color"))
            assertTrue(launcher.contains(" group"))
            assertFalse(launcher.contains("script -qfc"))
        }
    }

    @Test(expected = IOException::class)
    fun ptyLauncherRejectsMissingNativePty() {
        ShellProcessSupervisor(ptyExecutable = { null }).buildTrackedShellLauncher(
            ownershipFile = File(System.getProperty("java.io.tmpdir"), "eta-pty-test.owner"),
            ownershipToken = "token123",
            command = null,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
            linuxRootfsPath = null,
            pty = true,
        )
    }

    @Test
    fun interactiveRootConsoleAvoidsBusyBoxAshWithSigwinchBug() {
        val supervisor = ShellProcessSupervisor()

        val payload = supervisor.buildAndroidPayload("root", command = null, interactivePty = true)

        assertTrue(payload.contains("*' v1.35.'*|*' v1.36.'*)"))
        assertTrue(payload.contains("--install -s '/data/local/tmp/eta/.busybox'"))
        assertTrue(payload.contains("export PATH=\"${'$'}PATH:\"'/data/local/tmp/eta/.busybox'; sh;;"))
        assertTrue(payload.contains("*) export ASH_STANDALONE=1; \"${'$'}eta_busybox\" ash ;;"))
        val syntax = ProcessBuilder("sh", "-n", "-c", payload).redirectErrorStream(true).start()
        val output = syntax.inputStream.bufferedReader().readText()
        assertEquals(output, 0, syntax.waitFor())
    }

    @Test
    fun nonInteractiveRootCommandsKeepBusyBoxAsh() {
        val payload = ShellProcessSupervisor().buildAndroidPayload("root", "id")

        assertFalse(payload.contains("v1.36."))
        assertTrue(payload.contains("ash -c 'id'"))
    }

    @Test
    fun interactiveLinuxChrootSelectsBashOnDebianAndFallsBackToShOnAlpine() {
        val supervisor = ShellProcessSupervisor()
        val fakeBusybox = File(temporary.root, "busybox").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$@\"\n")
            setExecutable(true)
        }

        fun runExecScript(rootfs: File, mode: String, payload: String = "", termType: String = "xterm-256color"): List<String> {
            val script = "eta_rootfs=\$1; eta_busybox=\$2; eta_mode=\$3; eta_payload=\$4\n" +
                supervisor.buildLinuxChrootExecScript(termType)
            val process = ProcessBuilder(
                "sh", "-c", script, "eta-test", rootfs.absolutePath, fakeBusybox.absolutePath, mode, payload,
            ).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            assertEquals(lines.joinToString("\n"), 0, process.waitFor())
            return lines
        }

        // Debian 13 (usrmerged: bin -> usr/bin, /usr/bin/bash + /usr/bin/env)
        val debianMerged = temporary.newFolder("debian-merged").apply {
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/env").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            File(this, "usr/bin/bash").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            Files.createSymbolicLink(File(this, "bin").toPath(), Paths.get("usr/bin"))
        }
        val mergedArgs = runExecScript(debianMerged, mode = "interactive")
        assertTrue(mergedArgs.contains("SHELL=/bin/bash"))
        assertTrue(mergedArgs.contains("TERM=xterm-256color"))
        assertEquals("/bin/bash", mergedArgs.last())

        // Debian 仅存在 /usr/bin/bash（或 bin 为无法在宿主解析的绝对链接）
        val debianUsrOnly = temporary.newFolder("debian-usr-only").apply {
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/env").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            File(this, "usr/bin/bash").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        }
        val usrOnlyArgs = runExecScript(debianUsrOnly, mode = "interactive")
        assertTrue(usrOnlyArgs.contains("SHELL=/usr/bin/bash"))
        assertEquals("/usr/bin/bash", usrOnlyArgs.last())

        // Alpine 无 bash，应回退到 /bin/sh
        val alpine = temporary.newFolder("alpine").apply {
            File(this, "bin").mkdirs()
            File(this, "bin/busybox").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            File(this, "bin/sh").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        }
        val alpineArgs = runExecScript(alpine, mode = "interactive")
        assertTrue(alpineArgs.contains("SHELL=/bin/sh"))
        assertTrue(alpineArgs.contains("TERM=xterm-256color"))
        assertEquals("/bin/sh", alpineArgs.last())

        // 命令模式与非 PTY 常驻会话（Agent 工具 / 块式终端）即使存在 bash 也保持 /bin/sh
        val commandArgs = runExecScript(debianMerged, mode = "command", payload = "echo ok", termType = "dumb")
        assertTrue(commandArgs.contains("SHELL=/bin/sh"))
        assertTrue(commandArgs.contains("NO_COLOR=1"))
        assertEquals(listOf("/bin/sh", "-lc", "echo ok"), commandArgs.takeLast(3))

        val sessionArgs = runExecScript(debianMerged, mode = "session", termType = "dumb")
        assertTrue(sessionArgs.contains("SHELL=/bin/sh"))
        assertEquals("/bin/sh", sessionArgs.last())
    }

    @Test
    fun interactiveLinuxPayloadUsesInteractiveModeAndXtermAndPassesSyntaxCheck() {
        val executable = File("/data/app/eta/lib/arm64/libeta_pty.so")
        val supervisor = ShellProcessSupervisor(ptyExecutable = { executable })
        val rootfs = "/data/user/0/io.github.mangi.eta/files/terminal/debian/rootfs"
        val payload = supervisor.buildLinuxPayload(
            rootfsPath = rootfs,
            command = null,
            interactivePty = true,
        )
        assertTrue(payload.contains("TERM=xterm-256color"))
        assertTrue(payload.contains(" interactive ''"))

        val launcher = supervisor.buildTrackedShellLauncher(
            ownershipFile = File(temporary.root, "eta-linux-pty.owner"),
            ownershipToken = "tok",
            command = null,
            identity = "root",
            environment = TerminalEnvironment.DEBIAN,
            linuxRootfsPath = rootfs,
            pty = true,
        )

        assertTrue(launcher.contains("TERM=xterm-256color"))
        assertTrue(launcher.contains(" interactive "))
        listOf(payload, launcher).forEach { script ->
            val syntax = ProcessBuilder("sh", "-n", "-c", script).redirectErrorStream(true).start()
            val output = syntax.inputStream.bufferedReader().readText()
            assertEquals(output, 0, syntax.waitFor())
        }
    }

    @Test
    fun chrootMountScriptEmitsStructuredStagesAndFallsBackFromDevRbindToBind() {
        val supervisor = ShellProcessSupervisor()
        val rootfs = temporary.newFolder("mount-rootfs")
        val logFile = File(temporary.root, "busybox.log")
        val fakeBusybox = File(temporary.root, "fake-busybox").apply {
            writeText(
                """
                #!/bin/sh
                printf '%s\n' "${'$'}*" >> ${shellQuote(logFile.absolutePath)}
                if [ "${'$'}1" = mkdir ]; then
                  shift
                  exec /bin/mkdir "${'$'}@"
                fi
                if [ "${'$'}1" = mount ]; then
                  if [ "${'$'}2" = -t ] && [ "${'$'}3" = proc ] && [ -n "${'$'}{FAIL_PROC:-}" ]; then
                    echo 'mount: proc denied' >&2
                    exit 1
                  fi
                  if [ "${'$'}2" = -o ] && [ "${'$'}3" = rbind ] && [ "${'$'}4" = /dev ] && [ -n "${'$'}{FAIL_DEV_RBIND:-}" ]; then
                    echo 'mount: rbind unsupported' >&2
                    exit 1
                  fi
                  if [ "${'$'}2" = -o ] && [ "${'$'}3" = bind ] && [ "${'$'}4" = /dev ] && [ -n "${'$'}{FAIL_DEV_BIND:-}" ]; then
                    echo 'mount: bind denied' >&2
                    exit 1
                  fi
                  exit 0
                fi
                exit 0
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }

        fun runMountScript(env: Map<String, String>): Pair<Int, String> {
            logFile.writeText("")
            val process = ProcessBuilder(
                "sh", "-c", supervisor.buildLinuxChrootMountScript(), "eta-mount-test",
                rootfs.absolutePath, fakeBusybox.absolutePath, "command", "",
            ).apply {
                environment().putAll(env)
                redirectErrorStream(true)
            }.start()
            val output = process.inputStream.bufferedReader().readText()
            return process.waitFor() to output
        }

        // 1. proc 挂载失败应返回 125 并输出受控 proc_mount 标记
        val (procCode, procOutput) = runMountScript(mapOf("FAIL_PROC" to "1"))
        assertEquals(LinuxLaunchDiagnostics.LAUNCH_SETUP_FAILED_EXIT_CODE, procCode)
        assertEquals("mount_proc_mount", LinuxLaunchDiagnostics.extractFailureTag(procCode, procOutput))

        // 2. /dev rbind 失败且 bind 也失败时应输出 dev_mount 标记
        val (devCode, devOutput) = runMountScript(mapOf("FAIL_DEV_RBIND" to "1", "FAIL_DEV_BIND" to "1"))
        assertEquals(LinuxLaunchDiagnostics.LAUNCH_SETUP_FAILED_EXIT_CODE, devCode)
        assertEquals("mount_dev_mount", LinuxLaunchDiagnostics.extractFailureTag(devCode, devOutput))

        // 3. /dev rbind 失败但 bind 成功时应继续执行到后续检查（macOS 宿主无 /data/local/tmp 时落在 local_tmp_mkdir）
        val (fallbackCode, fallbackOutput) = runMountScript(mapOf("FAIL_DEV_RBIND" to "1"))
        val calls = logFile.readLines()
        assertTrue(calls.any { it.contains("mount -o rbind /dev ") })
        assertTrue(calls.any { it.contains("mount -o bind /dev ") })
        if (!File("/data/local/tmp").isDirectory) {
            assertEquals(LinuxLaunchDiagnostics.LAUNCH_SETUP_FAILED_EXIT_CODE, fallbackCode)
            assertEquals("mount_local_tmp_mkdir", LinuxLaunchDiagnostics.extractFailureTag(fallbackCode, fallbackOutput))
        }
    }
}
