package io.github.mangi.eta.agent.appfunctions

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 解析 Android AppFunctions 的元数据文档与命令输出。
 *
 * 兼容两类输入：
 * 1. `cmd app_function list-app-functions` / `execute-app-function` 输出的 JSON（字段常以单元素数组包裹）；
 * 2. 原生 `AppFunctionManager` 转换得到的 `JSONObject`。
 */
internal object AppFunctionMetadataParser {
    const val RETURN_VALUE_KEY = "androidAppfunctionsReturnValue"

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$")
    private val ERROR_CODE_REGEX = Regex("\\(code\\s+(\\d+)\\)")
    private const val MAX_FUNCTION_ID_LENGTH = 256
    private const val MAX_NORMALIZE_DEPTH = 10
    private const val MAX_DATA_TYPES_PER_PACKAGE = 128
    private const val APP_FUNCTION_STATE_ENABLED = 1
    private const val APP_FUNCTION_STATE_DISABLED = 2

    fun isValidPackageName(packageName: String): Boolean =
        packageName.length in 3..200 && PACKAGE_NAME_REGEX.matches(packageName)

    fun isValidFunctionId(functionId: String): Boolean =
        functionId.isNotEmpty() &&
            functionId.length <= MAX_FUNCTION_ID_LENGTH &&
            functionId.none { it.isISOControl() || it.isWhitespace() }

    /** POSIX sh 单引号安全转义：单引号内不展开任何变量或命令，仅拆分自身单引号。 */
    fun shellSingleQuote(value: String): String =
        "'${value.replace("'", "'\\''")}'"

    fun parseShellListJson(
        rawJson: String,
        appLabelResolver: (String) -> String = { "" },
    ): Result<List<AppFunctionPackageInfo>> {
        val trimmedAll = rawJson.trim()
        if (trimmedAll.isEmpty() || trimmedAll == "{}") {
            return Result.success(emptyList())
        }
        val jsonSlice = extractTopLevelJsonObject(trimmedAll)
            ?: return Result.failure(IllegalArgumentException("Malformed AppFunctions list output"))
        val root = runCatching { JSONObject(jsonSlice) }.getOrElse {
            return Result.failure(it)
        }
        val packages = mutableListOf<AppFunctionPackageInfo>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val packageName = keys.next()
            if (!isValidPackageName(packageName)) continue
            val entries = root.optJSONArray(packageName) ?: continue
            val functions = mutableListOf<AppFunctionDescriptor>()
            val dataTypes = linkedMapOf<String, AppFunctionDataType>()
            var displayDescription = ""
            var instructions = ""

            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                val staticDoc = findPrefixedDocument(entry, "AppFunctionStaticMetadata-")
                val runtimeDoc = findPrefixedDocument(entry, "AppFunctionRuntimeMetadata-")
                val componentDoc = findPrefixedDocument(entry, "AppFunctionComponentMetadataDocument-")
                val appMetaDoc = findPrefixedDocument(entry, "AppFunctionAppMetadataDocument-")
                    ?: findPrefixedDocument(entry, "AppFunctionPackageMetadata-")

                if (componentDoc != null) {
                    parseDataTypesMap(componentDoc, dataTypes)
                }
                if (appMetaDoc != null) {
                    val desc = firstString(appMetaDoc, "displayDescription")
                    val inst = firstString(appMetaDoc, "instructions")
                    if (desc.isNotEmpty()) displayDescription = desc
                    if (inst.isNotEmpty()) instructions = inst
                }
                if (staticDoc != null) {
                    parseStaticMetadataDocument(packageName, staticDoc, runtimeDoc)?.let(functions::add)
                }
            }

            if (functions.isNotEmpty()) {
                packages += AppFunctionPackageInfo(
                    packageName = packageName,
                    appLabel = appLabelResolver(packageName),
                    displayDescription = displayDescription,
                    instructions = instructions,
                    functions = functions.sortedBy { it.functionId.lowercase(Locale.ROOT) },
                    dataTypes = dataTypes,
                )
            }
        }
        return Result.success(packages.sortedBy { it.packageName.lowercase(Locale.ROOT) })
    }

    fun parseStaticMetadataDocument(
        packageName: String,
        staticDoc: JSONObject,
        runtimeDoc: JSONObject? = null,
        runtimeEnabledOverride: Boolean? = null,
    ): AppFunctionDescriptor? {
        val functionId = firstString(staticDoc, "functionId")
            .ifEmpty { firstString(staticDoc, "id") }
        if (!isValidFunctionId(functionId)) return null
        val enabledByDefault = firstBoolean(staticDoc, "enabledByDefault") ?: true
        val runtimeEnabled = runtimeEnabledOverride ?: runtimeDoc?.let(::parseRuntimeEnabledState)
        val enabled = runtimeEnabled ?: enabledByDefault

        val parameters = mutableListOf<AppFunctionParameterSpec>()
        val paramsArray = staticDoc.optJSONArray("parameters")
        if (paramsArray != null) {
            for (i in 0 until paramsArray.length()) {
                val paramDoc = paramsArray.optJSONObject(i) ?: continue
                val name = firstString(paramDoc, "name")
                if (name.isEmpty()) continue
                val dataTypeDoc = firstObject(paramDoc, "dataTypeMetadata")
                parameters += AppFunctionParameterSpec(
                    name = name,
                    description = firstString(paramDoc, "description"),
                    isRequired = firstBoolean(paramDoc, "isRequired") ?: false,
                    dataType = dataTypeDoc?.let(::parseDataTypeDocument)
                        ?: AppFunctionDataType(AppFunctionDataType.TYPE_STRING),
                )
            }
        }

        val responseDoc = firstObject(staticDoc, "response")
        val responseType = responseDoc?.let { firstObject(it, "valueType") }?.let(::parseDataTypeDocument)
        val responseDescription = responseDoc?.let { firstString(it, "description") }.orEmpty()

        return AppFunctionDescriptor(
            packageName = packageName,
            functionId = functionId,
            serviceName = firstString(staticDoc, "serviceName"),
            description = firstString(staticDoc, "description"),
            enabled = enabled,
            scope = firstString(staticDoc, "scope").ifEmpty { "global" },
            schemaCategory = firstString(staticDoc, "schemaCategory"),
            schemaName = firstString(staticDoc, "schemaName"),
            schemaVersion = firstLong(staticDoc, "schemaVersion") ?: 0L,
            parameters = parameters,
            responseType = responseType,
            responseDescription = responseDescription,
        )
    }

    fun parseDataTypesMap(
        componentDoc: JSONObject,
        destination: MutableMap<String, AppFunctionDataType>,
    ) {
        val dataTypesArray = componentDoc.optJSONArray("dataTypes") ?: return
        for (i in 0 until dataTypesArray.length()) {
            if (destination.size >= MAX_DATA_TYPES_PER_PACKAGE) break
            val item = dataTypesArray.optJSONObject(i) ?: continue
            val name = firstString(item, "name")
            val meta = firstObject(item, "dataTypeMetadata") ?: continue
            val parsed = parseDataTypeDocument(meta)
            val resolvedName = name.ifEmpty { parsed.objectQualifiedName }
            if (resolvedName.isNotEmpty()) {
                destination[resolvedName] = parsed
            }
        }
    }

    fun parseDataTypeDocument(doc: JSONObject): AppFunctionDataType {
        val typeCode = firstLong(doc, "type")?.toInt() ?: AppFunctionDataType.TYPE_OBJECT
        val isNullable = firstBoolean(doc, "isNullable") ?: false
        val description = firstString(doc, "description")
        val qualifiedName = firstString(doc, "objectQualifiedName")
        val referenceName = firstString(doc, "dataTypeReference")
        val itemType = firstObject(doc, "itemType")?.let(::parseDataTypeDocument)

        val properties = mutableListOf<AppFunctionNamedType>()
        val propsArray = doc.optJSONArray("properties")
        if (propsArray != null) {
            for (i in 0 until propsArray.length()) {
                val propDoc = propsArray.optJSONObject(i) ?: continue
                val propName = firstString(propDoc, "name")
                val propTypeDoc = firstObject(propDoc, "dataTypeMetadata") ?: continue
                if (propName.isNotEmpty()) {
                    properties += AppFunctionNamedType(propName, parseDataTypeDocument(propTypeDoc))
                }
            }
        }

        val required = stringList(doc, "required").toSet()
        val allOf = objectList(doc, "allOf").map(::parseDataTypeDocument)
        val oneOf = objectList(doc, "oneOf").map(::parseDataTypeDocument)
        val enumValues = buildList {
            doc.optJSONArray("enumValues")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.opt(i)?.takeIf { it !== JSONObject.NULL }?.let(::add)
                }
            }
        }

        return AppFunctionDataType(
            typeCode = typeCode,
            isNullable = isNullable,
            description = description,
            objectQualifiedName = qualifiedName,
            properties = properties,
            required = required,
            itemType = itemType,
            referenceName = referenceName,
            matchAllOf = allOf,
            matchOneOf = oneOf,
            enumValues = enumValues,
        )
    }

    fun parseShellExecuteOutput(
        stdout: String,
        stderr: String,
        exitCode: Int,
        packageName: String,
        functionId: String,
        responseType: AppFunctionDataType? = null,
        dataTypes: Map<String, AppFunctionDataType> = emptyMap(),
    ): AppFunctionExecutionResult {
        val trimmedStdout = stdout.trim()
        val trimmedStderr = stderr.trim()
        val combinedError = listOf(trimmedStderr, trimmedStdout)
            .filter(String::isNotEmpty)
            .joinToString("\n")
        val looksLikeCliError = exitCode != 0 ||
            trimmedStdout.startsWith("Error executing app function", ignoreCase = true) ||
            trimmedStdout.startsWith("Unknown command", ignoreCase = true) ||
            trimmedStdout.startsWith("Unknown option", ignoreCase = true) ||
            trimmedStdout.startsWith("Exception occurred", ignoreCase = true) ||
            (trimmedStdout.isEmpty() && trimmedStderr.isNotEmpty())
        if (looksLikeCliError) {
            val numericCode = ERROR_CODE_REGEX.find(combinedError)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val mappedCode = mapFrameworkErrorCode(numericCode, combinedError)
            return AppFunctionExecutionResult(
                ok = false,
                packageName = packageName,
                functionId = functionId,
                source = "shell",
                errorCode = mappedCode,
                errorMessage = sanitizeErrorMessage(combinedError.ifEmpty { "AppFunction 执行失败（exit=$exitCode）" }),
            )
        }

        if (trimmedStdout.isEmpty()) {
            return AppFunctionExecutionResult(
                ok = true,
                packageName = packageName,
                functionId = functionId,
                source = "shell",
                result = JSONObject.NULL,
            )
        }

        val parsed = parseJsonWithLeadingNoise(trimmedStdout)
        return when (parsed) {
            is JSONObject -> {
                val rawValue = if (parsed.has(RETURN_VALUE_KEY)) parsed.opt(RETURN_VALUE_KEY) else parsed
                AppFunctionExecutionResult(
                    ok = true,
                    packageName = packageName,
                    functionId = functionId,
                    source = "shell",
                    result = normalizeReturnValue(rawValue, responseType, dataTypes),
                )
            }
            is JSONArray -> AppFunctionExecutionResult(
                ok = true,
                packageName = packageName,
                functionId = functionId,
                source = "shell",
                result = normalizeReturnValue(parsed, responseType, dataTypes),
            )
            null -> AppFunctionExecutionResult(
                ok = true,
                packageName = packageName,
                functionId = functionId,
                source = "shell",
                result = trimmedStdout,
            )
            else -> AppFunctionExecutionResult(
                ok = true,
                packageName = packageName,
                functionId = functionId,
                source = "shell",
                result = parsed,
            )
        }
    }

    /**
     * 按返回类型 Schema 归一化 GenericDocument 序列化值：
     * - 标量/对象字段若被单元素数组包裹则解包；
     * - 数组字段即便仅含 0 或 1 项也保持为 JSONArray。
     */
    fun normalizeReturnValue(
        raw: Any?,
        dataType: AppFunctionDataType?,
        dataTypes: Map<String, AppFunctionDataType>,
        depth: Int = 0,
    ): Any? {
        if (raw == null || raw === JSONObject.NULL || depth >= MAX_NORMALIZE_DEPTH) return raw
        val resolved = dataType?.resolve(dataTypes)

        if (resolved?.typeCode == AppFunctionDataType.TYPE_ARRAY) {
            val array = if (raw is JSONArray) raw else JSONArray().put(raw)
            return JSONArray().apply {
                for (i in 0 until array.length()) {
                    put(normalizeReturnValue(array.opt(i), resolved.itemType, dataTypes, depth + 1))
                }
            }
        }

        if (raw is JSONArray) {
            if (raw.length() == 1) {
                return normalizeReturnValue(raw.opt(0), resolved, dataTypes, depth + 1)
            }
            return JSONArray().apply {
                for (i in 0 until raw.length()) {
                    put(normalizeReturnValue(raw.opt(i), null, dataTypes, depth + 1))
                }
            }
        }

        if (raw is JSONObject) {
            val propMap = resolved?.flattenedProperties(dataTypes).orEmpty()
            return JSONObject().apply {
                val keys = raw.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val childValue = raw.opt(key)
                    val childType = propMap[key]
                    put(key, normalizeReturnValue(childValue, childType, dataTypes, depth + 1) ?: JSONObject.NULL)
                }
            }
        }
        return raw
    }

    fun mapFrameworkErrorCode(errorCode: Int?, rawMessage: String = ""): String = when (errorCode) {
        1000 -> "APP_FUNCTION_DENIED"
        1001 -> "APP_FUNCTION_INVALID_ARGUMENT"
        1002 -> "APP_FUNCTION_DISABLED"
        1003 -> "APP_FUNCTION_NOT_FOUND"
        2000 -> "APP_FUNCTION_SYSTEM_ERROR"
        2001 -> "APP_FUNCTION_CANCELLED"
        2002 -> "APP_FUNCTION_ENTERPRISE_DISALLOWED"
        3000 -> "APP_FUNCTION_APP_ERROR"
        else -> when {
            rawMessage.contains("not found", ignoreCase = true) -> "APP_FUNCTION_NOT_FOUND"
            rawMessage.contains("disabled", ignoreCase = true) -> "APP_FUNCTION_DISABLED"
            rawMessage.contains("denied", ignoreCase = true) ||
                rawMessage.contains("permission", ignoreCase = true) -> "APP_FUNCTION_DENIED"
            rawMessage.contains("timeout", ignoreCase = true) -> "APP_FUNCTION_TIMEOUT"
            else -> "APP_FUNCTION_ERROR"
        }
    }

    internal fun firstString(obj: JSONObject, key: String): String {
        val value = obj.opt(key) ?: return ""
        return when (value) {
            is String -> value.trim()
            is JSONArray -> (0 until value.length())
                .asSequence()
                .mapNotNull { index ->
                    val item = value.opt(index)
                    if (item == null || item === JSONObject.NULL) null
                    else item.toString().trim().takeIf(String::isNotEmpty)
                }
                .firstOrNull()
                .orEmpty()
            else -> ""
        }
    }

    internal fun sanitizeErrorMessage(raw: String): String =
        raw.replace(Regex("[\\r\\n\\t]+"), " ")
            .replace("See logcat for more details.", "")
            .trim()
            .take(400)

    private fun parseJsonWithLeadingNoise(raw: String): Any? {
        runCatching { JSONTokener(raw).nextValue() }.getOrNull()?.let { direct ->
            if (direct is JSONObject || direct is JSONArray || raw.startsWith("\"") || raw == "true" || raw == "false" || raw.toDoubleOrNull() != null) {
                return direct
            }
        }
        val objSlice = extractTopLevelJsonObject(raw)
        if (objSlice != null) {
            runCatching { JSONObject(objSlice) }.getOrNull()?.let { return it }
        }
        val arrStart = raw.indexOf('[')
        val arrEnd = raw.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            runCatching { JSONArray(raw.substring(arrStart, arrEnd + 1)) }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun findPrefixedDocument(entry: JSONObject, prefix: String): JSONObject? {
        val keys = entry.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.startsWith(prefix)) continue
            val candidate = entry.optJSONObject(key) ?: continue
            // 兼容 cmd app_function 将 RuntimeMetadata 再包一层同名键的格式
            return candidate.optJSONObject(key) ?: candidate
        }
        return null
    }

    private fun extractTopLevelJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return raw.substring(start, end + 1)
    }

    private fun firstBoolean(obj: JSONObject, key: String): Boolean? {
        val value = obj.opt(key) ?: return null
        return when (value) {
            is Boolean -> value
            is JSONArray -> if (value.length() > 0) value.opt(0) as? Boolean else null
            else -> null
        }
    }

    /**
     * 解析 `AppFunctionRuntimeMetadata.enabled`：
     * Android 框架按 `AppFunctionManager.APP_FUNCTION_STATE_*` 整数编码（`0`=DEFAULT 沿用 `enabledByDefault`，
     * `1`=ENABLED，`2`=DISABLED），同时兼容布尔值表示。
     */
    private fun parseRuntimeEnabledState(runtimeDoc: JSONObject): Boolean? {
        firstBoolean(runtimeDoc, "enabled")?.let { return it }
        return when (firstLong(runtimeDoc, "enabled")?.toInt()) {
            APP_FUNCTION_STATE_ENABLED -> true
            APP_FUNCTION_STATE_DISABLED -> false
            else -> null
        }
    }

    private fun firstLong(obj: JSONObject, key: String): Long? {
        val value = obj.opt(key) ?: return null
        return when (value) {
            is Number -> value.toLong()
            is JSONArray -> if (value.length() > 0) (value.opt(0) as? Number)?.toLong() else null
            else -> null
        }
    }

    private fun firstObject(obj: JSONObject, key: String): JSONObject? {
        val value = obj.opt(key) ?: return null
        return when (value) {
            is JSONObject -> value
            is JSONArray -> if (value.length() > 0) value.optJSONObject(0) else null
            else -> null
        }
    }

    private fun stringList(obj: JSONObject, key: String): List<String> {
        val value = obj.opt(key) ?: return emptyList()
        return when (value) {
            is String -> listOf(value)
            is JSONArray -> buildList {
                for (i in 0 until value.length()) {
                    val item = value.opt(i)
                    if (item is String && item.isNotEmpty()) add(item)
                }
            }
            else -> emptyList()
        }
    }

    private fun objectList(obj: JSONObject, key: String): List<JSONObject> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(::add)
            }
        }
    }
}
