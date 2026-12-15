package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotCommandBuilderTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun packagedExecutableReceivesQuotedGuestArgumentsAndPrivateLoader() {
        val native = temporary.newFolder("native")
        File(native, "libproot_exec.so").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$PROOT_LOADER\" \"\$PROOT_TMP_DIR\" \"\$@\"\n")
            setExecutable(true)
        }
        File(native, "libproot_loader.so").apply { writeText("loader"); setExecutable(true) }
        val workspace = File(temporary.root, "workspace 'with quotes")
        val tmp = File(temporary.root, "tmp")
        val rootfs = File(temporary.root, "rootfs 'quote").path
        val command = "printf '%s' '\$(touch /unexpected)'"
        val script = ProotCommandBuilder.payload(rootfs, command, nativeDirectory = native, workspace = workspace.path, tempDirectory = tmp)
        val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        val args = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor())
        assertEquals(File(native, "libproot_loader.so").path, args[0])
        assertEquals(tmp.path, args[1])
        assertTrue(args.contains(rootfs))
        assertTrue(args.contains("${workspace.path}:/workspace"))
        assertTrue(args.contains("--kill-on-exit"))
        assertEquals(command, args.last())
        assertTrue(workspace.isDirectory)
        assertFalse(script.contains("su -c"))
    }

    @Test fun publicSharesRequireExplicitAndroidStorageGrant() {
        assertFalse(ProotCommandBuilder.permittedSharedSource("/storage/emulated/0/Documents", false))
        assertFalse(ProotCommandBuilder.permittedSharedSource("/sdcard/Documents", false))
        assertTrue(ProotCommandBuilder.permittedSharedSource("/storage/emulated/0/Documents", true))
        assertTrue(ProotCommandBuilder.permittedSharedSource(temporary.root.path, false))
    }

    @Test fun missingNativeComponentsFailBeforeGuestLaunch() {
        val process = ProcessBuilder("sh", "-c", ProotCommandBuilder.payload("/rootfs", "echo hello", nativeDirectory = null)).start()
        assertEquals(127, process.waitFor())
        assertEquals("ETA_PROOT_UNAVAILABLE", process.errorStream.bufferedReader().readText().trim())
    }

    @Test fun workspaceCreationFailureEmitsStructuredMountMarker() {
        val native = temporary.newFolder("native-fail-ws")
        File(native, "libproot_exec.so").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        File(native, "libproot_loader.so").apply { writeText("loader"); setExecutable(true) }
        val blockingFile = temporary.newFile("workspace-blocker")
        val script = ProotCommandBuilder.payload(
            rootfsPath = temporary.newFolder("rootfs-fail-ws").path,
            command = "echo hello",
            nativeDirectory = native,
            workspace = File(blockingFile, "nested").path,
            tempDirectory = File(temporary.root, "tmp-fail-ws"),
        )
        val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        assertEquals(LinuxLaunchDiagnostics.LAUNCH_SETUP_FAILED_EXIT_CODE, exitCode)
        assertEquals("mount_proot_workspace", LinuxLaunchDiagnostics.extractFailureTag(exitCode, output))
    }

    @Test fun interactivePtySelectsBashOnDebianAndFallsBackToShOnAlpine() {
        val native = temporary.newFolder("native-interactive")
        File(native, "libproot_exec.so").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$@\"\n")
            setExecutable(true)
        }
        File(native, "libproot_loader.so").apply { writeText("loader"); setExecutable(true) }
        val workspace = File(temporary.root, "ws-interactive")
        val tmp = File(temporary.root, "tmp-interactive")

        fun runProotArgs(rootfs: File, command: String?, interactivePty: Boolean): List<String> {
            val script = ProotCommandBuilder.payload(
                rootfsPath = rootfs.path,
                command = command,
                interactivePty = interactivePty,
                nativeDirectory = native,
                workspace = workspace.path,
                tempDirectory = tmp,
            )
            val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val args = process.inputStream.bufferedReader().readLines()
            assertEquals(args.joinToString("\n"), 0, process.waitFor())
            return args
        }

        // Debian (bin -> usr/bin, usr/bin/bash)
        val debianMerged = temporary.newFolder("proot-debian").apply {
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/bash").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            Files.createSymbolicLink(File(this, "bin").toPath(), Paths.get("usr/bin"))
        }
        val debianArgs = runProotArgs(debianMerged, command = null, interactivePty = true)
        assertTrue(debianArgs.contains("SHELL=/bin/bash"))
        assertTrue(debianArgs.contains("TERM=xterm-256color"))
        assertEquals("/bin/bash", debianArgs.last())

        // Debian 仅 /usr/bin/bash
        val debianUsrOnly = temporary.newFolder("proot-debian-usr").apply {
            File(this, "usr/bin").mkdirs()
            File(this, "usr/bin/bash").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        }
        val debianUsrArgs = runProotArgs(debianUsrOnly, command = null, interactivePty = true)
        assertTrue(debianUsrArgs.contains("SHELL=/usr/bin/bash"))
        assertEquals("/usr/bin/bash", debianUsrArgs.last())

        // Alpine 无 bash，回退 /bin/sh
        val alpine = temporary.newFolder("proot-alpine").apply {
            File(this, "bin").mkdirs()
            File(this, "bin/sh").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        }
        val alpineArgs = runProotArgs(alpine, command = null, interactivePty = true)
        assertTrue(alpineArgs.contains("SHELL=/bin/sh"))
        assertTrue(alpineArgs.contains("TERM=xterm-256color"))
        assertEquals("/bin/sh", alpineArgs.last())

        // 命令模式与非 PTY 会话保持 /bin/sh
        val commandArgs = runProotArgs(debianMerged, command = "echo hi", interactivePty = false)
        assertTrue(commandArgs.contains("SHELL=/bin/sh"))
        assertTrue(commandArgs.contains("NO_COLOR=1"))
        assertEquals(listOf("/bin/sh", "-lc", "echo hi"), commandArgs.takeLast(3))

        val nonPtySessionArgs = runProotArgs(debianMerged, command = null, interactivePty = false)
        assertTrue(nonPtySessionArgs.contains("SHELL=/bin/sh"))
        assertEquals("/bin/sh", nonPtySessionArgs.last())
    }
}
