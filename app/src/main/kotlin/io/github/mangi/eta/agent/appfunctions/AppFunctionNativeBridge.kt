package io.github.mangi.eta.agent.appfunctions

import android.app.PendingIntent
import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.AppFunctionManager
import android.app.appfunctions.AppFunctionMetadata
import android.app.appfunctions.AppFunctionName
import android.app.appfunctions.AppFunctionPackageMetadata
import android.app.appfunctions.AppFunctionSearchSpec
import android.app.appfunctions.AppFunctionState
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import android.os.SystemClock
import android.util.Base64
import androidx.annotation.RequiresApi
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android 16/17 原生 `AppFunctionManager` 桥接层。
 *
 * API 36 与 API 37 平台类完全隔离在独立的内部对象中，避免 `minSdk = 34` / API 36 设备
 * 在加载本类时触发 ART 类验证失败；提供方包名列表附带短 TTL 缓存以规避热路径重复 IPC。
 */
internal object AppFunctionNativeBridge {
    private const val PERM_DISCOVER = "android.permission.DISCOVER_APP_FUNCTIONS"
    private const val PERM_EXECUTE = "android.permission.EXECUTE_APP_FUNCTIONS"
    private const val PERM_EXECUTE_SYSTEM = "android.permission.EXECUTE_APP_FUNCTIONS_SYSTEM"
    private const val PERM_BIND_SERVICE = "android.permission.BIND_APP_FUNCTION_SERVICE"
    private const val ACTION_APP_FUNCTION_SERVICE = "android.app.appfunctions.AppFunctionService"
    private const val MAX_INDEXED_PROVIDERS = 24
    private const val MAX_JSON_DEPTH = 10
    private const val PROVIDER_CACHE_TTL_MS = 30_000L

    private data class ProviderCacheEntry(val timestampMs: Long, val packages: List<String>)

    @Volatile
    private var providerCache: ProviderCacheEntry? = null

    private val callbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "eta-appfunctions-callback").apply { isDaemon = true }
    }

    sealed interface NativeExecuteOutcome {
        data class Completed(val result: AppFunctionExecutionResult) : NativeExecuteOutcome
        data class InvalidArgument(val message: String) : NativeExecuteOutcome
        data class Unavailable(val reason: String) : NativeExecuteOutcome
    }

    fun hasDiscoverPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 37) return false
        return context.checkSelfPermission(PERM_DISCOVER) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(PERM_EXECUTE) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(PERM_EXECUTE_SYSTEM) == PackageManager.PERMISSION_GRANTED
    }

    fun hasExecutePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        return context.checkSelfPermission(PERM_EXECUTE) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(PERM_EXECUTE_SYSTEM) == PackageManager.PERMISSION_GRANTED
    }

    /** 原生免 Root 完整闭环需同时具备发现与执行能力（Android 17+）。 */
    fun isNativeReady(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 37 && hasDiscoverPermission(context) && hasExecutePermission(context)

    /**
     * 通过 PackageManager 静态扫描声明了 `AppFunctionService` 且受系统绑定权限保护的已安装包名。
     * 仅返回经过包名正则校验的纯包名（不读取第三方不可信 `android:label`），并做 30s TTL 缓存。
     */
    fun listInstalledProviderPackages(context: Context, forceRefresh: Boolean = false): List<String> {
        if (Build.VERSION.SDK_INT < 36) return emptyList()
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh) {
            providerCache?.takeIf { now - it.timestampMs < PROVIDER_CACHE_TTL_MS }?.let { return it.packages }
        }
        val pm = context.packageManager
        val services = runCatching {
            pm.queryIntentServices(Intent(ACTION_APP_FUNCTION_SERVICE), 0)
        }.getOrDefault(emptyList())
        val packages = services
            .asSequence()
            .mapNotNull { it.serviceInfo }
            .filter { it.enabled && it.permission == PERM_BIND_SERVICE }
            .map { it.packageName.trim() }
            .filter(AppFunctionMetadataParser::isValidPackageName)
            .distinct()
            .sorted()
            .take(MAX_INDEXED_PROVIDERS)
            .toList()
        providerCache = ProviderCacheEntry(now, packages)
        return packages
    }

    fun discover(
        context: Context,
        packageNameFilter: String? = null,
        timeoutMs: Long = 10_000L,
        appLabelResolver: (String) -> String = { "" },
    ): Result<List<AppFunctionPackageInfo>> {
        if (Build.VERSION.SDK_INT < 37) {
            return Result.failure(UnsupportedOperationException("Native discovery requires Android 17+"))
        }
        return Api37.discover(context, packageNameFilter, timeoutMs, appLabelResolver)
    }

    fun execute(
        context: Context,
        packageName: String,
        functionId: String,
        arguments: JSONObject,
        descriptor: AppFunctionDescriptor?,
        dataTypes: Map<String, AppFunctionDataType>,
        timeoutMs: Long,
        cancellationSignal: CancellationSignal,
    ): NativeExecuteOutcome {
        if (Build.VERSION.SDK_INT < 36) {
            return NativeExecuteOutcome.Unavailable("Native execution requires Android 16+")
        }
        return Api36.execute(
            context = context,
            packageName = packageName,
            functionId = functionId,
            arguments = arguments,
            descriptor = descriptor,
            dataTypes = dataTypes,
            timeoutMs = timeoutMs,
            cancellationSignal = cancellationSignal,
        )
    }

    @RequiresApi(37)
    private object Api37 {
        fun discover(
            context: Context,
            packageNameFilter: String?,
            timeoutMs: Long,
            appLabelResolver: (String) -> String,
        ): Result<List<AppFunctionPackageInfo>> = runCatching {
            val manager = context.getSystemService(AppFunctionManager::class.java)
                ?: error("AppFunctionManager service unavailable")
            val specBuilder = AppFunctionSearchSpec.Builder()
                .setScopes(setOf(AppFunctionMetadata.SCOPE_GLOBAL))
            if (!packageNameFilter.isNullOrBlank()) {
                specBuilder.setPackageNames(setOf(packageNameFilter))
            }
            val latch = CountDownLatch(1)
            val resultRef = AtomicReference<List<AppFunctionMetadata>>()
            val errorRef = AtomicReference<Throwable>()
            manager.searchAppFunctions(
                specBuilder.build(),
                callbackExecutor,
                object : OutcomeReceiver<List<AppFunctionMetadata>, Exception> {
                    override fun onResult(result: List<AppFunctionMetadata>) {
                        resultRef.set(result)
                        latch.countDown()
                    }

                    override fun onError(error: Exception) {
                        errorRef.set(error)
                        latch.countDown()
                    }
                },
            )
            val completed = try {
                latch.await(timeoutMs.coerceIn(1_000L, 30_000L), TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            if (!completed) {
                error("AppFunction discovery timed out")
            }
            errorRef.get()?.let { throw it }
            val metadataList = resultRef.get().orEmpty()
            val runtimeStates = queryRuntimeStates(manager, metadataList, timeoutMs)
            convertMetadataList(metadataList, runtimeStates, appLabelResolver)
        }

        private fun queryRuntimeStates(
            manager: AppFunctionManager,
            metadataList: List<AppFunctionMetadata>,
            timeoutMs: Long,
        ): Map<AppFunctionName, Boolean> {
            if (metadataList.isEmpty()) return emptyMap()
            val latch = CountDownLatch(1)
            val statesRef = AtomicReference<List<AppFunctionState>>()
            try {
                manager.getAppFunctionStates(
                    metadataList.map { it.name },
                    callbackExecutor,
                    object : OutcomeReceiver<List<AppFunctionState>, Exception> {
                        override fun onResult(result: List<AppFunctionState>) {
                            statesRef.set(result)
                            latch.countDown()
                        }

                        override fun onError(error: Exception) {
                            latch.countDown()
                        }
                    },
                )
                latch.await(timeoutMs.coerceAtMost(3_000L), TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                // 运行时状态查询失败时降级使用 enabledByDefault
            }
            return statesRef.get().orEmpty().associate { it.functionName to it.isEnabled }
        }

        private fun convertMetadataList(
            metadataList: List<AppFunctionMetadata>,
            runtimeStates: Map<AppFunctionName, Boolean>,
            appLabelResolver: (String) -> String,
        ): List<AppFunctionPackageInfo> {
            val grouped = metadataList.groupBy { it.name.packageName }
            return grouped.entries.mapNotNull { (packageName, items) ->
                if (!AppFunctionMetadataParser.isValidPackageName(packageName)) return@mapNotNull null
                val dataTypes = linkedMapOf<String, AppFunctionDataType>()
                var displayDescription = ""
                var instructions = ""

                items.firstNotNullOfOrNull { it.packageMetadata }?.let { pkgMeta ->
                    extractPackageMetadata(pkgMeta, dataTypes).let { (desc, inst) ->
                        displayDescription = desc
                        instructions = inst
                    }
                }

                val functions = items.mapNotNull { meta ->
                    val docJson = genericDocumentToJson(meta.metadataDocument)
                    if (!docJson.has("functionId")) {
                        docJson.put("functionId", meta.name.functionIdentifier)
                    }
                    AppFunctionMetadataParser.parseStaticMetadataDocument(
                        packageName = packageName,
                        staticDoc = docJson,
                        runtimeEnabledOverride = runtimeStates[meta.name],
                    )
                }.sortedBy { it.functionId.lowercase(Locale.ROOT) }

                if (functions.isEmpty()) {
                    null
                } else {
                    AppFunctionPackageInfo(
                        packageName = packageName,
                        appLabel = appLabelResolver(packageName),
                        displayDescription = displayDescription,
                        instructions = instructions,
                        functions = functions,
                        dataTypes = dataTypes,
                    )
                }
            }.sortedBy { it.packageName.lowercase(Locale.ROOT) }
        }

        private fun extractPackageMetadata(
            packageMetadata: AppFunctionPackageMetadata,
            dataTypes: MutableMap<String, AppFunctionDataType>,
        ): Pair<String, String> {
            var displayDescription = ""
            var instructions = ""
            val rootDoc = packageMetadata.metadataDocument
            val rootJson = genericDocumentToJson(rootDoc)

            fun inspectDoc(docJson: JSONObject) {
                AppFunctionMetadataParser.parseDataTypesMap(docJson, dataTypes)
                val desc = AppFunctionMetadataParser.firstString(docJson, "displayDescription")
                val inst = AppFunctionMetadataParser.firstString(docJson, "instructions")
                if (desc.isNotEmpty() && displayDescription.isEmpty()) displayDescription = desc
                if (inst.isNotEmpty() && instructions.isEmpty()) instructions = inst
            }

            inspectDoc(rootJson)
            rootDoc.getPropertyDocumentArray(AppFunctionPackageMetadata.PROPERTY_TOP_LEVEL_DOCUMENTS)
                ?.forEach { child -> inspectDoc(genericDocumentToJson(child)) }
            return displayDescription to instructions
        }
    }

    @RequiresApi(36)
    private object Api36 {
        fun execute(
            context: Context,
            packageName: String,
            functionId: String,
            arguments: JSONObject,
            descriptor: AppFunctionDescriptor?,
            dataTypes: Map<String, AppFunctionDataType>,
            timeoutMs: Long,
            cancellationSignal: CancellationSignal,
        ): NativeExecuteOutcome {
            val manager = context.getSystemService(AppFunctionManager::class.java)
                ?: return NativeExecuteOutcome.Unavailable("AppFunctionManager service unavailable")
            val request = try {
                val paramDoc = jsonObjectToGenericDocument(
                    json = arguments,
                    paramTypes = descriptor?.parameters?.associate { it.name to it.dataType }.orEmpty(),
                    dataTypes = dataTypes,
                )
                ExecuteAppFunctionRequest.Builder(packageName, functionId)
                    .setParameters(paramDoc)
                    .build()
            } catch (e: IllegalArgumentException) {
                return NativeExecuteOutcome.InvalidArgument(
                    AppFunctionMetadataParser.sanitizeErrorMessage(e.message ?: "参数类型与函数声明不匹配"),
                )
            } catch (e: Throwable) {
                return NativeExecuteOutcome.Unavailable(e.javaClass.simpleName)
            }

            val latch = CountDownLatch(1)
            val responseRef = AtomicReference<ExecuteAppFunctionResponse>()
            val errorRef = AtomicReference<AppFunctionException>()
            cancellationSignal.setOnCancelListener { latch.countDown() }

            try {
                manager.executeAppFunction(
                    request,
                    callbackExecutor,
                    cancellationSignal,
                    object : OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException> {
                        override fun onResult(result: ExecuteAppFunctionResponse) {
                            responseRef.set(result)
                            latch.countDown()
                        }

                        override fun onError(error: AppFunctionException) {
                            errorRef.set(error)
                            latch.countDown()
                        }
                    },
                )
            } catch (e: SecurityException) {
                return NativeExecuteOutcome.Unavailable("SecurityException")
            } catch (e: Throwable) {
                return NativeExecuteOutcome.Unavailable(e.javaClass.simpleName)
            }

            // 分发完成后绝不再向上回退 Root shell，避免重复执行有副作用的目标函数。
            val completed = try {
                latch.await(timeoutMs.coerceIn(1_000L, 65_000L), TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                cancellationSignal.cancel()
                Thread.currentThread().interrupt()
                return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_CANCELLED",
                        errorMessage = "AppFunction 执行已取消",
                    ),
                )
            }
            if (cancellationSignal.isCanceled) {
                return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_CANCELLED",
                        errorMessage = "AppFunction 执行已取消",
                    ),
                )
            }
            if (!completed) {
                cancellationSignal.cancel()
                return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_TIMEOUT",
                        errorMessage = "AppFunction 执行超时",
                    ),
                )
            }
            errorRef.get()?.let { ex ->
                val rawMsg = ex.errorMessage.orEmpty().ifBlank { ex.message.orEmpty() }
                val code = AppFunctionMetadataParser.mapFrameworkErrorCode(ex.errorCode, rawMsg)
                return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = code,
                        errorMessage = AppFunctionMetadataParser.sanitizeErrorMessage(
                            rawMsg.ifBlank { "AppFunction 执行失败" },
                        ),
                    ),
                )
            }
            val response = responseRef.get()
                ?: return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_ERROR",
                        errorMessage = "未收到 AppFunction 执行响应",
                    ),
                )
            val normalized = runCatching {
                val rawDocJson = genericDocumentToJson(response.resultDocument)
                val rawValue = if (rawDocJson.has(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE)) {
                    rawDocJson.opt(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE)
                } else {
                    rawDocJson
                }
                AppFunctionMetadataParser.normalizeReturnValue(
                    raw = rawValue,
                    dataType = descriptor?.responseType,
                    dataTypes = dataTypes,
                )
            }.getOrElse {
                return NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = packageName,
                        functionId = functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_RESPONSE_DECODE_ERROR",
                        errorMessage = "AppFunction 已执行，但返回结果解析失败",
                    ),
                )
            }
            val pendingIntentKeys = collectPendingIntentKeys(response.extras)
            return NativeExecuteOutcome.Completed(
                AppFunctionExecutionResult(
                    ok = true,
                    packageName = packageName,
                    functionId = functionId,
                    source = "native",
                    result = normalized,
                    hasPendingIntent = pendingIntentKeys.isNotEmpty(),
                    pendingIntentKeys = pendingIntentKeys,
                ),
            )
        }
    }

    private fun genericDocumentToJson(doc: GenericDocument, depth: Int = 0): JSONObject {
        val result = JSONObject()
        if (depth >= MAX_JSON_DEPTH) return result
        for (name in doc.propertyNames) {
            val value = doc.getProperty(name) ?: continue
            when (value) {
                is Array<*> -> {
                    val arr = JSONArray()
                    for (item in value) {
                        when (item) {
                            is String -> arr.put(item)
                            is GenericDocument -> arr.put(genericDocumentToJson(item, depth + 1))
                            is ByteArray -> arr.put(Base64.encodeToString(item, Base64.NO_WRAP))
                            null -> Unit
                            else -> arr.put(item.toString())
                        }
                    }
                    result.put(name, arr)
                }
                is LongArray -> result.put(name, JSONArray().apply { value.forEach(::put) })
                is DoubleArray -> result.put(
                    name,
                    JSONArray().apply {
                        value.forEach { d -> if (d.isFinite()) put(d) else put(JSONObject.NULL) }
                    },
                )
                is BooleanArray -> result.put(name, JSONArray().apply { value.forEach(::put) })
                else -> result.put(name, value.toString())
            }
        }
        return result
    }

    private fun jsonObjectToGenericDocument(
        json: JSONObject,
        paramTypes: Map<String, AppFunctionDataType>,
        dataTypes: Map<String, AppFunctionDataType>,
        schemaType: String = "",
        depth: Int = 0,
    ): GenericDocument {
        val builder = GenericDocument.Builder<GenericDocument.Builder<*>>("", "", schemaType)
        if (depth >= MAX_JSON_DEPTH) return builder.build()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.isBlank()) throw IllegalArgumentException("参数键名不能为空")
            val value = json.opt(key)
            if (value == null || value === JSONObject.NULL) continue
            val expectedType = paramTypes[key]?.resolve(dataTypes)
            writeProperty(builder, key, value, expectedType, dataTypes, depth)
        }
        return builder.build()
    }

    private fun writeProperty(
        builder: GenericDocument.Builder<*>,
        key: String,
        value: Any,
        expectedType: AppFunctionDataType?,
        dataTypes: Map<String, AppFunctionDataType>,
        depth: Int,
    ) {
        when (expectedType?.typeCode) {
            AppFunctionDataType.TYPE_BOOLEAN -> {
                val boolVal = (value as? Boolean) ?: value.toString().toBooleanStrictOrNull()
                    ?: throw IllegalArgumentException("参数 $key 需要布尔值")
                builder.setPropertyBoolean(key, boolVal)
            }
            AppFunctionDataType.TYPE_INT, AppFunctionDataType.TYPE_LONG -> {
                val longVal = when (value) {
                    is Int -> value.toLong()
                    is Long -> value
                    is Number -> value.toLong()
                    else -> value.toString().toLongOrNull()
                } ?: throw IllegalArgumentException("参数 $key 需要整数")
                builder.setPropertyLong(key, longVal)
            }
            AppFunctionDataType.TYPE_FLOAT, AppFunctionDataType.TYPE_DOUBLE -> {
                val doubleVal = (value as? Number)?.toDouble() ?: value.toString().toDoubleOrNull()
                    ?: throw IllegalArgumentException("参数 $key 需要数值")
                if (!doubleVal.isFinite()) throw IllegalArgumentException("参数 $key 数值无效")
                builder.setPropertyDouble(key, doubleVal)
            }
            AppFunctionDataType.TYPE_STRING -> builder.setPropertyString(key, value.toString())
            AppFunctionDataType.TYPE_BYTES -> {
                val bytes = runCatching { Base64.decode(value.toString(), Base64.DEFAULT) }.getOrNull()
                    ?: throw IllegalArgumentException("参数 $key 需要合法 Base64 字符串")
                builder.setPropertyBytes(key, bytes)
            }
            AppFunctionDataType.TYPE_OBJECT, AppFunctionDataType.TYPE_ALL_OF, AppFunctionDataType.TYPE_ONE_OF -> {
                if (value !is JSONObject) throw IllegalArgumentException("参数 $key 需要 JSON 对象")
                val nestedProps = expectedType.flattenedProperties(dataTypes)
                val nestedSchema = expectedType.objectQualifiedName
                builder.setPropertyDocument(
                    key,
                    jsonObjectToGenericDocument(value, nestedProps, dataTypes, nestedSchema, depth + 1),
                )
            }
            AppFunctionDataType.TYPE_ARRAY -> {
                if (value !is JSONArray) throw IllegalArgumentException("参数 $key 需要 JSON 数组")
                writeArrayProperty(builder, key, value, expectedType.itemType?.resolve(dataTypes), dataTypes, depth)
            }
            else -> writeInferredProperty(builder, key, value, dataTypes, depth)
        }
    }

    private fun writeArrayProperty(
        builder: GenericDocument.Builder<*>,
        key: String,
        array: JSONArray,
        itemType: AppFunctionDataType?,
        dataTypes: Map<String, AppFunctionDataType>,
        depth: Int,
    ) {
        if (array.length() == 0) {
            when (itemType?.typeCode) {
                AppFunctionDataType.TYPE_BOOLEAN -> builder.setPropertyBoolean(key)
                AppFunctionDataType.TYPE_INT, AppFunctionDataType.TYPE_LONG -> builder.setPropertyLong(key)
                AppFunctionDataType.TYPE_FLOAT, AppFunctionDataType.TYPE_DOUBLE -> builder.setPropertyDouble(key)
                AppFunctionDataType.TYPE_BYTES -> builder.setPropertyBytes(key)
                AppFunctionDataType.TYPE_OBJECT, AppFunctionDataType.TYPE_ALL_OF, AppFunctionDataType.TYPE_ONE_OF ->
                    builder.setPropertyDocument(key)
                else -> builder.setPropertyString(key)
            }
            return
        }
        when (itemType?.typeCode) {
            AppFunctionDataType.TYPE_BOOLEAN -> {
                val items = BooleanArray(array.length()) { i ->
                    (array.opt(i) as? Boolean) ?: throw IllegalArgumentException("参数 $key[$i] 需要布尔值")
                }
                builder.setPropertyBoolean(key, *items)
            }
            AppFunctionDataType.TYPE_INT, AppFunctionDataType.TYPE_LONG -> {
                val items = LongArray(array.length()) { i ->
                    (array.opt(i) as? Number)?.toLong() ?: throw IllegalArgumentException("参数 $key[$i] 需要整数")
                }
                builder.setPropertyLong(key, *items)
            }
            AppFunctionDataType.TYPE_FLOAT, AppFunctionDataType.TYPE_DOUBLE -> {
                val items = DoubleArray(array.length()) { i ->
                    val d = (array.opt(i) as? Number)?.toDouble()
                        ?: throw IllegalArgumentException("参数 $key[$i] 需要数值")
                    if (!d.isFinite()) throw IllegalArgumentException("参数 $key[$i] 数值无效")
                    d
                }
                builder.setPropertyDouble(key, *items)
            }
            AppFunctionDataType.TYPE_BYTES -> {
                val items = Array(array.length()) { i ->
                    runCatching { Base64.decode(array.optString(i), Base64.DEFAULT) }.getOrNull()
                        ?: throw IllegalArgumentException("参数 $key[$i] 需要合法 Base64")
                }
                builder.setPropertyBytes(key, *items)
            }
            AppFunctionDataType.TYPE_OBJECT, AppFunctionDataType.TYPE_ALL_OF, AppFunctionDataType.TYPE_ONE_OF -> {
                val nestedProps = itemType.flattenedProperties(dataTypes)
                val nestedSchema = itemType.objectQualifiedName
                val docs = Array(array.length()) { i ->
                    val obj = array.optJSONObject(i) ?: throw IllegalArgumentException("参数 $key[$i] 需要 JSON 对象")
                    jsonObjectToGenericDocument(obj, nestedProps, dataTypes, nestedSchema, depth + 1)
                }
                builder.setPropertyDocument(key, *docs)
            }
            AppFunctionDataType.TYPE_STRING -> {
                val items = Array(array.length()) { i ->
                    val v = array.opt(i)
                    if (v == null || v === JSONObject.NULL) throw IllegalArgumentException("参数 $key[$i] 不能为 null")
                    v.toString()
                }
                builder.setPropertyString(key, *items)
            }
            else -> writeInferredArray(builder, key, array, dataTypes, depth)
        }
    }

    private fun writeInferredProperty(
        builder: GenericDocument.Builder<*>,
        key: String,
        value: Any,
        dataTypes: Map<String, AppFunctionDataType>,
        depth: Int,
    ) {
        when (value) {
            is Boolean -> builder.setPropertyBoolean(key, value)
            is Int -> builder.setPropertyLong(key, value.toLong())
            is Long -> builder.setPropertyLong(key, value)
            is Float -> builder.setPropertyDouble(key, value.toDouble())
            is Double -> builder.setPropertyDouble(key, value)
            is String -> builder.setPropertyString(key, value)
            is JSONObject -> builder.setPropertyDocument(
                key,
                jsonObjectToGenericDocument(value, emptyMap(), dataTypes, "", depth + 1),
            )
            is JSONArray -> writeInferredArray(builder, key, value, dataTypes, depth)
            else -> builder.setPropertyString(key, value.toString())
        }
    }

    private fun writeInferredArray(
        builder: GenericDocument.Builder<*>,
        key: String,
        array: JSONArray,
        dataTypes: Map<String, AppFunctionDataType>,
        depth: Int,
    ) {
        if (array.length() == 0) {
            builder.setPropertyString(key)
            return
        }
        val elements = (0 until array.length()).map { array.opt(it) }
        when {
            elements.all { it is Boolean } ->
                builder.setPropertyBoolean(key, *BooleanArray(elements.size) { elements[it] as Boolean })
            elements.all { it is Int || it is Long } ->
                builder.setPropertyLong(key, *LongArray(elements.size) { (elements[it] as Number).toLong() })
            elements.all { it is Number } ->
                builder.setPropertyDouble(key, *DoubleArray(elements.size) { (elements[it] as Number).toDouble() })
            elements.all { it is JSONObject } -> {
                val docs = Array(elements.size) { i ->
                    jsonObjectToGenericDocument(elements[i] as JSONObject, emptyMap(), dataTypes, "", depth + 1)
                }
                builder.setPropertyDocument(key, *docs)
            }
            else -> builder.setPropertyString(key, *Array(elements.size) { elements[it]?.toString().orEmpty() })
        }
    }

    private fun collectPendingIntentKeys(bundle: Bundle?, prefix: String = "", depth: Int = 0): List<String> {
        if (bundle == null || depth >= 4) return emptyList()
        // BaseBundle.keySet() 会触发整体 unparcel；三方 Parcelable 类不在本进程时可能抛出 BadParcelableException
        return runCatching {
            val found = mutableListOf<String>()
            for (key in bundle.keySet()) {
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                @Suppress("DEPRECATION")
                val value = runCatching { bundle.get(key) }.getOrNull()
                when (value) {
                    is PendingIntent -> found += path
                    is Bundle -> found += collectPendingIntentKeys(value, path, depth + 1)
                }
            }
            found
        }.getOrDefault(emptyList())
    }
}
