package io.github.mangi.eta.agent.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import com.rosan.dhizuku.api.DhizukuUserServiceArgs
import io.github.mangi.eta.core.AndroidAgentLogger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

internal enum class PrivilegedApiProvider { NONE, SHIZUKU, DHIZUKU }

internal enum class PrivilegedApiStatus {
    UNKNOWN,
    UNAVAILABLE,
    NOT_GRANTED,
    GRANTED,
    DENIED,
}

internal data class PrivilegedApiState(
    val status: PrivilegedApiStatus = PrivilegedApiStatus.UNKNOWN,
    val provider: PrivilegedApiProvider = PrivilegedApiProvider.NONE,
    val shizukuPresent: Boolean = false,
    val dhizukuPresent: Boolean = false,
    val shizukuGranted: Boolean = false,
    val dhizukuGranted: Boolean = false,
) {
    val isGranted: Boolean get() = status == PrivilegedApiStatus.GRANTED
}

/**
 * 系统 API 的 shell 授权。Shizuku 与 Dhizuku 都只提供 shell UID，不替代 Root。
 * 读取状态不会弹出授权；只有 request 会请求一次。
 */
internal object PrivilegedApiAccess {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val DHIZUKU_PACKAGE = "com.rosan.dhizuku"

    private val mutableState = MutableStateFlow(PrivilegedApiState())
    val state: StateFlow<PrivilegedApiState> = mutableState.asStateFlow()
    val isGranted: Boolean get() = mutableState.value.isGranted
    private val binder = AtomicReference<IPrivilegedShellService?>(null as IPrivilegedShellService?)

    private val shizukuListener = Shizuku.OnBinderReceivedListener {
        context?.let(::refresh)
    }
    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        binder.set(null)
        context?.let(::refresh)
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult != PackageManager.PERMISSION_GRANTED) clearShizukuPermissionCache()
        context?.let(::refresh)
    }

    @Volatile
    private var context: Context? = null

    fun initialize(context: Context) {
        val app = context.applicationContext
        if (this.context != null) return
        this.context = app
        Shizuku.addBinderReceivedListenerSticky(shizukuListener)
        Shizuku.addBinderDeadListener(shizukuDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refresh(app)
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        this.context = app
        val shizukuPresent = packagePresent(app, SHIZUKU_PACKAGE)
        val dhizukuPresent = packagePresent(app, DHIZUKU_PACKAGE)
        val shizukuReady = shizukuPresent && Shizuku.pingBinder()
        val shizukuGranted = shizukuReady && shizukuPermissionGranted()
        val dhizukuGranted = dhizukuPresent &&
            runCatching { Dhizuku.init(app) && Dhizuku.isPermissionGranted() }.getOrDefault(false)
        val provider = selectedProvider(shizukuGranted, dhizukuGranted)
        if (provider != mutableState.value.provider) binder.set(null)
        mutableState.value = PrivilegedApiState(
            status = when {
                provider != PrivilegedApiProvider.NONE -> PrivilegedApiStatus.GRANTED
                !shizukuPresent && !dhizukuPresent -> PrivilegedApiStatus.UNAVAILABLE
                shizukuReady && Shizuku.shouldShowRequestPermissionRationale() -> PrivilegedApiStatus.DENIED
                else -> PrivilegedApiStatus.NOT_GRANTED
            },
            provider = provider,
            shizukuPresent = shizukuPresent,
            dhizukuPresent = dhizukuPresent,
            shizukuGranted = shizukuGranted,
            dhizukuGranted = dhizukuGranted,
        )
    }

    private fun selectedProvider(shizukuGranted: Boolean, dhizukuGranted: Boolean): PrivilegedApiProvider =
        privilegedProviderFor(PrivilegePolicy.method.value, shizukuGranted, dhizukuGranted)

internal fun privilegedProviderFor(
    method: PrivilegeMethod,
    shizukuGranted: Boolean,
    dhizukuGranted: Boolean,
): PrivilegedApiProvider = when (method) {
    PrivilegeMethod.SHIZUKU -> if (shizukuGranted) PrivilegedApiProvider.SHIZUKU else PrivilegedApiProvider.NONE
    PrivilegeMethod.DHIZUKU -> if (dhizukuGranted) PrivilegedApiProvider.DHIZUKU else PrivilegedApiProvider.NONE
    PrivilegeMethod.ROOT -> PrivilegedApiProvider.NONE
}

    fun request(context: Context) {
        requestShizuku(context)
    }

    fun requestShizuku(context: Context) {
        val app = context.applicationContext
        refresh(app)
        if (mutableState.value.shizukuPresent && Shizuku.pingBinder() && !shizukuPermissionGranted()) {
            Shizuku.requestPermission(1)
        }
    }

    fun requestDhizuku(context: Context) {
        val app = context.applicationContext
        refresh(app)
        if (!mutableState.value.dhizukuPresent) return
        Dhizuku.init(app)
        Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
            override fun onRequestPermission(grantResult: Int) {
                refresh(app)
            }
        })
    }

    fun execute(command: String, input: ByteArray? = null, timeoutMillis: Long = 8_000L, maxOutputBytes: Int = 256 * 1024): Result {
        if (!isGranted) return Result.failed("PRIVILEGED_API_REQUIRED")
        if (mutableState.value.provider == PrivilegedApiProvider.DHIZUKU) {
            if (!PrivilegedCommandPolicy.allowsDeviceOwner(command)) return Result.failed("ROOT_REQUIRED")
            return executeProcess(command, input, timeoutMillis, maxOutputBytes)
        }
        val service = ensureService() ?: return Result.failed("PRIVILEGED_API_UNAVAILABLE")
        val appUid = appContext()?.applicationInfo?.uid
        if (appUid != null && service.identity() == appUid) return Result.failed("PRIVILEGED_API_IDENTITY_REJECTED")
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val completion = CountDownLatch(1)
        val outcome = AtomicReference(Result.failed("PRIVILEGED_API_OUTPUT_FAILED"))
        val callback = object : IPrivilegedShellCallback.Stub() {
            override fun onOutput(stream: Int, data: ByteArray, length: Int) {
                val target = if (stream == 2) stderr else stdout
                target.write(data, 0, length.coerceAtMost(data.size))
            }

            override fun onComplete(exitCode: Int, timedOut: Boolean, truncated: Boolean) {
                outcome.set(
                    Result(
                        exitCode = exitCode,
                        stdout = stdout.toString(Charsets.UTF_8.name()),
                        stderr = stderr.toString(Charsets.UTF_8.name()),
                        timedOut = timedOut,
                        truncated = truncated,
                    ),
                )
                completion.countDown()
            }
        }
        return runCatching {
            val worker = thread(name = "eta-privileged-call", isDaemon = true) {
                runCatching { service.execute(command, input, timeoutMillis, maxOutputBytes, callback) }
                    .onFailure {
                        outcome.set(Result.failed("PRIVILEGED_API_UNAVAILABLE"))
                        completion.countDown()
                    }
            }
            val completed = completion.await(timeoutMillis + 2_000L, TimeUnit.MILLISECONDS)
            if (!completed) {
                worker.interrupt()
                Result.failed("PRIVILEGED_API_TIMEOUT")
            } else {
                outcome.get()
            }
        }.getOrElse {
            binder.set(null)
            Result.failed("PRIVILEGED_API_UNAVAILABLE")
        }
    }

    private fun executeProcess(
        command: String,
        input: ByteArray?,
        timeoutMillis: Long,
        maxOutputBytes: Int,
    ): Result {
        val process = runCatching { startProcess(command) }.getOrElse {
            return Result.failed("PRIVILEGED_API_UNAVAILABLE")
        }
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val stdoutDone = thread(name = "eta-privileged-stdout", isDaemon = true) {
            process.inputStream.use { stream -> stream.copyBounded(stdout, maxOutputBytes) }
        }
        val stderrDone = thread(name = "eta-privileged-stderr", isDaemon = true) {
            process.errorStream.use { stream -> stream.copyBounded(stderr, maxOutputBytes) }
        }
        val writer = if (input == null) {
            runCatching { process.outputStream.close() }
            null
        } else thread(name = "eta-privileged-stdin", isDaemon = true) {
            runCatching { process.outputStream.use { output -> output.write(input) } }
        }
        val finished = runCatching {
            process.waitFor(timeoutMillis.coerceIn(500L, 30_000L), TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroy() }
            runCatching { process.waitFor(250L, TimeUnit.MILLISECONDS) }
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
        runCatching { stdoutDone.join(1_000) }
        runCatching { stderrDone.join(1_000) }
        if (writer != null) runCatching { writer.join(1_000) }
        return Result(
            exitCode = if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -2,
            stdout = stdout.toString(Charsets.UTF_8.name()),
            stderr = stderr.toString(Charsets.UTF_8.name()),
            timedOut = !finished,
            truncated = false,
        )
    }

    private fun ensureService(): IPrivilegedShellService? {
        binder.get()?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val context = appContext() ?: return null
        val connected = when (mutableState.value.provider) {
            PrivilegedApiProvider.SHIZUKU -> bindShizuku()
            PrivilegedApiProvider.DHIZUKU -> bindDhizuku(context)
            PrivilegedApiProvider.NONE -> null
        } ?: return null
        binder.set(connected)
        return connected
    }

    private fun bindShizuku(): IPrivilegedShellService? {
        val context = appContext() ?: return null
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, PrivilegedShellUserService::class.java.name),
        ).daemon(false).processNameSuffix("privileged-shell").debuggable(false).version(1)
        val remote = connect { connection ->
            Shizuku.bindUserService(args, connection)
        }
        return remote?.let(IPrivilegedShellService.Stub::asInterface)
    }

    private fun bindDhizuku(context: Context): IPrivilegedShellService? {
        val initialized = runCatching { Dhizuku.init(context) }.onFailure { failure ->
            AndroidAgentLogger.warn("Dhizuku init failed: ${failure.javaClass.simpleName}: ${failure.message?.take(160)}")
        }.getOrDefault(false)
        if (!initialized) return null
        val args = DhizukuUserServiceArgs(
            ComponentName(context.packageName, PrivilegedShellUserService::class.java.name),
        )
        val remote = connect { connection ->
            val bound = runCatching { Dhizuku.bindUserService(args, connection) }.getOrElse { failure ->
                AndroidAgentLogger.warn(
                    "Dhizuku bind failed: ${failure.javaClass.simpleName}: ${failure.message?.take(160)}",
                )
                false
            }
            if (!bound) connection.onServiceDisconnected(args.componentName)
        }
        return remote?.let(IPrivilegedShellService.Stub::asInterface)
    }

    private fun connect(bind: (ServiceConnection) -> Unit): IBinder? {
        val ready = CountDownLatch(1)
        val remote = AtomicReference<IBinder?>(null)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                remote.set(service)
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                binder.set(null)
                ready.countDown()
            }
        }
        return runCatching {
            bind(connection)
            if (!ready.await(8, TimeUnit.SECONDS)) null else remote.get()?.takeIf(IBinder::isBinderAlive)
        }.onFailure { failure ->
            AndroidAgentLogger.warn(
                "Privileged shell bind failed: ${failure.javaClass.simpleName}: ${failure.message?.take(160)}",
            )
        }.getOrNull()
    }

    private fun packagePresent(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

    private fun shizukuPermissionGranted(): Boolean {
        if (Shizuku.getBinder() == null) return false
        clearShizukuPermissionCache()
        return runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
            .getOrDefault(false)
    }

    private fun clearShizukuPermissionCache() {
        runCatching {
            val field = Shizuku::class.java.getDeclaredField("permissionGranted")
            field.isAccessible = true
            field.setBoolean(null, false)
        }
    }

    fun startProcess(command: String, mergeStderr: Boolean = false): Process {
        val script = if (mergeStderr) "$command 2>&1" else command
        val arguments = arrayOf("/system/bin/sh", "-c", script)
        return when (mutableState.value.provider) {
            PrivilegedApiProvider.SHIZUKU -> invokeShizukuProcess(arguments)
            PrivilegedApiProvider.DHIZUKU -> Dhizuku.newProcess(arguments, null, null)
            PrivilegedApiProvider.NONE -> error("privileged api is not granted")
        }
    }

    private fun invokeShizukuProcess(arguments: Array<String>): Process {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        return method.invoke(null, arguments, null, null) as Process
    }

    private fun appContext(): Context? = context

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean,
        val truncated: Boolean,
        val errorCode: String = "",
    ) {
        val ok: Boolean get() = exitCode == 0 && !timedOut && errorCode.isBlank()

        companion object {
            fun failed(code: String) = Result(-1, "", "", timedOut = false, truncated = false, errorCode = code)
        }
    }
}

private fun InputStream.copyBounded(target: ByteArrayOutputStream, limit: Int) {
    val buffer = ByteArray(8 * 1024)
    var sent = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) return
        val remaining = limit - sent
        if (remaining > 0) {
            val count = read.coerceAtMost(remaining)
            target.write(buffer, 0, count)
            sent += count
        }
    }
}
