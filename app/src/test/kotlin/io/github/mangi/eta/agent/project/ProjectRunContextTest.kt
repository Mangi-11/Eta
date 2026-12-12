package io.github.mangi.eta.agent.project

import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMount
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.repository.ProjectRepository
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectRunContextTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun normalizeWorkspaceRelativePathAcceptsCleanPathsAndRejectsTraversal() {
        assertEquals("eta-demo", ProjectRepository.normalizeWorkspaceRelativePath("eta-demo"))
        assertEquals("apps/eta", ProjectRepository.normalizeWorkspaceRelativePath("/workspace/apps/eta/"))
        assertEquals(".", ProjectRepository.normalizeWorkspaceRelativePath("/workspace"))
        assertEquals(".", ProjectRepository.normalizeWorkspaceRelativePath("."))
        assertNull(ProjectRepository.normalizeWorkspaceRelativePath("../etc"))
        assertNull(ProjectRepository.normalizeWorkspaceRelativePath("apps/../../etc"))
        assertNull(ProjectRepository.normalizeWorkspaceRelativePath("/storage/emulated/0"))
        assertNull(ProjectRepository.normalizeWorkspaceRelativePath("bad\u0000name"))
    }

    @Test
    fun workingDirResolverMapsWorkspaceAndAndroidMountsAccurately() {
        val workspaceRoot = tempFolder.newFolder("workspace")
        val subProjectDir = File(workspaceRoot, "my-app").apply { mkdirs() }
        val androidDir = tempFolder.newFolder("android-projects")
        val nestedAndroid = File(androidDir, "mobile/eta").apply { mkdirs() }

        val baseContext = TerminalExecutionContext(
            linuxEnvironment = TerminalEnvironment.ALPINE,
            linuxRootfsPath = null,
            userWorkspacePath = workspaceRoot.absolutePath,
            sharedMounts = listOf(SharedFolderMount(name = "code", sourcePath = androidDir.absolutePath)),
        )

        val workspaceProject = Project(
            id = "p-ws",
            name = "My App",
            workingDirKind = ProjectWorkingDirKind.WORKSPACE,
            workingDirPath = "my-app",
        )
        val resolvedWorkspace = ProjectWorkingDirResolver.resolve(workspaceProject, baseContext)
        assertNotNull(resolvedWorkspace)
        assertEquals("/workspace/my-app", resolvedWorkspace!!.linuxCwd)
        assertEquals("${workspaceRoot.absolutePath}/my-app", resolvedWorkspace.androidCwd)
        assertEquals(subProjectDir.canonicalFile, resolvedWorkspace.readableHostDir?.canonicalFile)

        val mountedAndroidProject = Project(
            id = "p-mount",
            name = "Mounted Android",
            workingDirKind = ProjectWorkingDirKind.ANDROID,
            workingDirPath = nestedAndroid.absolutePath,
        )
        val resolvedMount = ProjectWorkingDirResolver.resolve(mountedAndroidProject, baseContext)
        assertNotNull(resolvedMount)
        assertEquals(nestedAndroid.absolutePath, resolvedMount!!.androidCwd)
        assertEquals("/workspace/mounts/code/mobile/eta", resolvedMount.linuxCwd)
        assertEquals(nestedAndroid, resolvedMount.readableHostDir)

        val unmountedAndroidProject = Project(
            id = "p-unmounted",
            name = "Unmounted Android",
            workingDirKind = ProjectWorkingDirKind.ANDROID,
            workingDirPath = "/data/local/custom/app",
        )
        val resolvedUnmounted = ProjectWorkingDirResolver.resolve(unmountedAndroidProject, baseContext)
        assertNotNull(resolvedUnmounted)
        assertEquals("/data/local/custom/app", resolvedUnmounted!!.androidCwd)
        assertNull(resolvedUnmounted.linuxCwd)

        // Root + Chroot 模式下：/data/local/tmp/eta/<dir> 映射到 /workspace/<dir>，其他 /data/local/tmp 同路径映射。
        val chrootRootfs = tempFolder.newFolder("chroot-rootfs")
        val chrootContext = TerminalExecutionContext(
            linuxEnvironment = TerminalEnvironment.ALPINE,
            linuxRootfsPath = chrootRootfs.absolutePath,
            userWorkspacePath = workspaceRoot.absolutePath,
        )
        val chrootWorkspaceProject = Project(
            id = "p-chroot-ws",
            name = "Daily Chat",
            workingDirKind = ProjectWorkingDirKind.WORKSPACE,
            workingDirPath = "daily-chat",
        )
        val resolvedChrootWs = ProjectWorkingDirResolver.resolve(chrootWorkspaceProject, chrootContext)
        assertNotNull(resolvedChrootWs)
        assertEquals("/workspace/daily-chat", resolvedChrootWs!!.linuxCwd)
        assertEquals("/data/local/tmp/eta/daily-chat", resolvedChrootWs.androidCwd)

        val chrootLocalProject = Project(
            id = "p-chroot-local",
            name = "Daily Chat Local",
            workingDirKind = ProjectWorkingDirKind.ANDROID,
            workingDirPath = "/data/local/tmp/eta/daily-chat/",
        )
        val resolvedChrootLocal = ProjectWorkingDirResolver.resolve(chrootLocalProject, chrootContext)
        assertNotNull(resolvedChrootLocal)
        assertEquals("/data/local/tmp/eta/daily-chat", resolvedChrootLocal!!.androidCwd)
        assertEquals("/workspace/daily-chat", resolvedChrootLocal.linuxCwd)

        val chrootTmpProject = Project(
            id = "p-chroot-tmp",
            name = "Tmp Repo",
            workingDirKind = ProjectWorkingDirKind.ANDROID,
            workingDirPath = "/data/local/tmp/other-repo",
        )
        val resolvedChrootTmp = ProjectWorkingDirResolver.resolve(chrootTmpProject, chrootContext)
        assertNotNull(resolvedChrootTmp)
        assertEquals("/data/local/tmp/other-repo", resolvedChrootTmp!!.linuxCwd)

        val storageProject = Project(
            id = "p-storage",
            name = "Shared Storage",
            workingDirKind = ProjectWorkingDirKind.ANDROID,
            workingDirPath = "/storage/emulated/0/Projects/eta",
        )
        val resolvedStorage = ProjectWorkingDirResolver.resolve(storageProject, baseContext)
        assertNotNull(resolvedStorage)
        assertEquals("/storage/emulated/0/Projects/eta", resolvedStorage!!.androidCwd)
        assertEquals("/storage/emulated/0/Projects/eta", resolvedStorage.linuxCwd)
    }

    @Test
    fun linuxProjectsMapBackToAndroidAndKeepRootfsDirectoriesLinuxOnly() {
        val rootfs = tempFolder.newFolder("terminal", "debian", "rootfs")
        val sharedSource = tempFolder.newFolder("shared-code")
        val context = TerminalExecutionContext(
            linuxEnvironment = TerminalEnvironment.DEBIAN,
            linuxRootfsPath = rootfs.absolutePath,
            userWorkspacePath = tempFolder.newFolder("private-workspace").absolutePath,
            sharedMounts = listOf(SharedFolderMount(name = "code", sourcePath = sharedSource.absolutePath)),
        )

        val workspaceProject = Project(
            id = "p-linux-ws",
            name = "Workspace",
            workingDirKind = ProjectWorkingDirKind.LINUX,
            workingDirPath = "/workspace/app/",
        )
        val resolvedWorkspace = ProjectWorkingDirResolver.resolve(workspaceProject, context)!!
        assertEquals("/workspace/app", resolvedWorkspace.linuxCwd)
        assertEquals("/data/local/tmp/eta/app", resolvedWorkspace.androidCwd)
        assertFalse(resolvedWorkspace.linuxPrivate)

        val mountProject = workspaceProject.copy(workingDirPath = "/workspace/mounts/code/repo")
        val resolvedMount = ProjectWorkingDirResolver.resolve(mountProject, context)!!
        assertEquals("${sharedSource.absolutePath}/repo", resolvedMount.androidCwd)

        val homeProject = workspaceProject.copy(workingDirPath = "/root/code/app")
        val resolvedHome = ProjectWorkingDirResolver.resolve(homeProject, context)!!
        assertEquals("/root/code/app", resolvedHome.linuxCwd)
        assertEquals("${rootfs.absolutePath}/root/code/app", resolvedHome.androidCwd)
        assertTrue(resolvedHome.linuxPrivate)
        // rootfs 内部目录不作为 Android 默认 cwd，但会在项目说明中给出对应路径。
        val runContext = ProjectRunContext(homeProject, resolvedHome, guide = null)
        assertEquals("/data/local/tmp/eta", runContext.applyTo(context).androidCwdFor("root"))
        assertTrue(runContext.buildSystemGuidance().contains("Linux rootfs"))

        assertNull(ProjectRepository.normalizeLinuxPath("relative/path"))
        assertNull(ProjectRepository.normalizeLinuxPath("/"))
        assertEquals("/root/app", ProjectRepository.normalizeLinuxPath("/root//./app/"))
        assertEquals("/workspace/demo", ProjectRepository.linuxPathOf(workspaceProject.copy(workingDirKind = ProjectWorkingDirKind.WORKSPACE, workingDirPath = "demo")))
    }

    @Test
    fun instructionLoaderPrefersAgentsMdFallsBackToClaudeMdAndBlocksSymlinkEscape() {
        val dir = tempFolder.newFolder("repo")
        File(dir, "CLAUDE.md").writeText("Secondary guide")
        val fallback = ProjectInstructionLoader.load(dir)
        assertNotNull(fallback)
        assertEquals("CLAUDE.md", fallback!!.fileName)
        assertEquals("Secondary guide", fallback.content)
        assertFalse(fallback.truncated)

        File(dir, "AGENTS.md").writeText("Primary agents guide")
        val primary = ProjectInstructionLoader.load(dir)
        assertNotNull(primary)
        assertEquals("AGENTS.md", primary!!.fileName)
        assertEquals("Primary agents guide", primary.content)

        // 验证超长文件按字符预算截断
        val truncatedDir = tempFolder.newFolder("repo-long")
        File(truncatedDir, "AGENTS.md").writeText("A".repeat(200))
        val truncated = ProjectInstructionLoader.load(truncatedDir, maxChars = 64)
        assertNotNull(truncated)
        assertEquals(64, truncated!!.content.length)
        assertTrue(truncated.truncated)

        // 验证指向目录外的符号链接会被拒绝
        val escapeDir = tempFolder.newFolder("repo-escape")
        val secretOutside = tempFolder.newFile("secret.md").apply { writeText("TOP_SECRET") }
        Files.createSymbolicLink(File(escapeDir, "AGENTS.md").toPath(), secretOutside.toPath())
        assertNull(ProjectInstructionLoader.load(escapeDir))
    }

    @Test
    fun projectRunContextAppliesCwdAndBuildsStructuredGuidance() {
        val workspaceRoot = tempFolder.newFolder("ws-run")
        val repoDir = File(workspaceRoot, "demo").apply { mkdirs() }
        File(repoDir, "AGENTS.md").writeText("Use Kotlin idioms.")

        val base = TerminalExecutionContext(
            linuxEnvironment = TerminalEnvironment.ALPINE,
            linuxRootfsPath = null,
            userWorkspacePath = workspaceRoot.absolutePath,
        )
        val project = Project(
            id = "p-1",
            name = "Demo App",
            instructions = "Keep answers concise.",
            workingDirKind = ProjectWorkingDirKind.WORKSPACE,
            workingDirPath = "demo",
        )
        val resolvedDir = ProjectWorkingDirResolver.resolve(project, base)
        val guide = ProjectInstructionLoader.load(resolvedDir?.readableHostDir)
        val runContext = ProjectRunContext(project = project, workingDir = resolvedDir, guide = guide)

        val applied = runContext.applyTo(base)
        assertEquals("/workspace/demo", applied.effectiveLinuxCwd)
        assertEquals("${workspaceRoot.absolutePath}/demo", applied.androidCwdFor("user"))
        assertTrue(applied.description(rootAvailable = false).contains("/workspace/demo"))

        val guidance = runContext.buildSystemGuidance()
        assertTrue(guidance.contains("Demo App"))
        assertTrue(guidance.contains("<project_instructions>"))
        assertTrue(guidance.contains("Keep answers concise."))
        assertTrue(guidance.contains("<project_guide file=\"AGENTS.md\">"))
        assertTrue(guidance.contains("Use Kotlin idioms."))
    }
}
