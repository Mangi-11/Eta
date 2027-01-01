package io.github.mangi.eta.agent.terminal

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.BackgroundJobWakeupCoordinator
import java.io.File
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths

internal enum class LinuxExecutionBackend(val wireName: String) {
    CHROOT("chroot"),
    PROOT("proot"),
}

/** App 进程的终端运行条件；读取能力不会触发 su 授权。 */
internal object TerminalRuntime {
    const val ROOT_WORKSPACE_PATH = "/data/local/tmp/eta"
    const val LINUX_WORKSPACE_PATH = "/workspace"

    @Volatile private var appContext: Context? = null
    private var backgroundJobs: BackgroundTerminalJobs? = null

    @Synchronized
    fun backgroundJobs(context: Context): BackgroundTerminalJobs {
        val app = context.applicationContext
        return backgroundJobs ?: run {
            val supervisor = DetachedTaskSupervisor(AndroidAgentLogger, DetachedTaskSupervisor.defaultRecordsFile(app))
            BackgroundTerminalJobs(
                supervisor = supervisor,
                logger = AndroidAgentLogger,
                acquireLease = { onStop -> AgentExecutionService.acquire(app, "terminal-background-commands", onStop = onStop) },
                releaseLease = { AgentExecutionService.release("terminal-background-commands") },
                onCompleted = { task ->
                    BackgroundCommandNotification.show(app, task)
                    val logs = supervisor.readLogs(task.id, BackgroundJobWakeupCoordinator.INLINE_TAIL_READ_BYTES)
                    BackgroundJobWakeupCoordinator.onTaskCompleted(
                        context = app,
                        task = task,
                        outputPath = supervisor.hostDaemonPath(task, task.logPath),
                        logs = logs,
                    )
                },
                completionNotificationsEnabled = { app.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() },
                onActiveChanged = { tasks ->
                    AgentExecutionService.updateBackgroundCommands(
                        tasks.sortedByDescending { it.startedAt }.map { it.description.ifBlank { it.command } },
                    )
                },
            ).also { backgroundJobs = it }
        }
    }

    fun acquireUserTask(id: String, onStop: () -> Unit): Boolean =
        appContext?.let { AgentExecutionService.acquire(it, id, onStop = onStop) } ?: true

    fun releaseUserTask(id: String) {
        if (appContext != null) AgentExecutionService.release(id)
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
        File(userWorkspacePath).mkdirs()
    }

    val rootAvailable: Boolean get() = RootAccess.isGranted
    val publicStorageGranted: Boolean get() = appContext != null && android.os.Environment.isExternalStorageManager()
    val nativeLibraryDir: File? get() = appContext?.applicationInfo?.nativeLibraryDir?.let(::File)
    val userWorkspacePath: String get() = appContext?.let {
        TerminalPrivateStorage.workspace(it.filesDir).absolutePath
    } ?: File(System.getProperty("java.io.tmpdir"), "eta-terminal-workspace").absolutePath
    val temporaryDirectory: File get() = appContext?.let { File(it.cacheDir, "terminal/proot") }
        ?: File(System.getProperty("java.io.tmpdir"), "eta-proot")

    fun defaultIdentity(environment: TerminalEnvironment, rootfsPath: String? = null): String = when {
        environment.isLinux -> if (LinuxEnvironmentPaths.backendOf(rootfsPath) == LinuxExecutionBackend.PROOT) "user" else "root"
        rootAvailable -> "root"
        else -> "user"
    }

    /** 终端会话的默认 Android 目录，与 Agent 共用 [TerminalExecutionContext.androidWorkspaceFor] 的规则。 */
    fun workspace(identity: String): String =
        appContext?.let { TerminalExecutionContext.capture(it).androidWorkspaceFor(identity) }
            ?: if (identity == "root") ROOT_WORKSPACE_PATH else userWorkspacePath

    fun nativeExecutable(name: String): File? = nativeLibraryDir?.let { File(it, name) }
        ?.takeIf { it.isFile && it.canExecute() }
}
