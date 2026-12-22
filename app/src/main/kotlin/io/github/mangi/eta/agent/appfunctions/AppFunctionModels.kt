package io.github.mangi.eta.agent.appfunctions

import org.json.JSONArray
import org.json.JSONObject

/** Android AppFunctions 数据类型元数据（对应系统 AppFunctionDataTypeMetadata.type 编码）。 */
internal data class AppFunctionDataType(
    val typeCode: Int,
    val isNullable: Boolean = false,
    val description: String = "",
    val objectQualifiedName: String = "",
    val properties: List<AppFunctionNamedType> = emptyList(),
    val required: Set<String> = emptySet(),
    val itemType: AppFunctionDataType? = null,
    val referenceName: String = "",
    val matchAllOf: List<AppFunctionDataType> = emptyList(),
    val matchOneOf: List<AppFunctionDataType> = emptyList(),
    val enumValues: List<Any> = emptyList(),
) {
    fun resolve(dataTypes: Map<String, AppFunctionDataType>, visited: Set<String> = emptySet()): AppFunctionDataType {
        if (typeCode != TYPE_REFERENCE || referenceName.isEmpty() || referenceName in visited) return this
        val target = dataTypes[referenceName] ?: return this
        val merged = if (description.isNotEmpty() && target.description.isEmpty()) {
            target.copy(isNullable = isNullable || target.isNullable, description = description)
        } else {
            target.copy(isNullable = isNullable || target.isNullable)
        }
        return merged.resolve(dataTypes, visited + referenceName)
    }

    /** 合并对象本体与 `allOf`/`oneOf` 分支的属性表，供编解码器按字段名查类型。 */
    fun flattenedProperties(
        dataTypes: Map<String, AppFunctionDataType>,
        visited: Set<String> = emptySet(),
        depth: Int = 0,
    ): Map<String, AppFunctionDataType> {
        if (depth >= MAX_SCHEMA_DEPTH) return emptyMap()
        val resolved = resolve(dataTypes, visited)
        val result = linkedMapOf<String, AppFunctionDataType>()
        resolved.properties.forEach { result[it.name] = it.dataType }
        if (resolved.typeCode == TYPE_ALL_OF) {
            resolved.matchAllOf.forEach { branch ->
                result.putAll(branch.flattenedProperties(dataTypes, visited, depth + 1))
            }
        } else if (resolved.typeCode == TYPE_ONE_OF) {
            resolved.matchOneOf.forEach { branch ->
                branch.flattenedProperties(dataTypes, visited, depth + 1).forEach { (k, v) ->
                    result.putIfAbsent(k, v)
                }
            }
        }
        return result
    }

    fun toJsonSchema(
        dataTypes: Map<String, AppFunctionDataType>,
        visited: Set<String> = emptySet(),
        depth: Int = 0,
    ): JSONObject {
        if (depth >= MAX_SCHEMA_DEPTH) {
            return JSONObject().put("type", "object").apply {
                description.boundedDesc()?.let { put("description", it) }
            }
        }
        val schema = when (typeCode) {
            TYPE_BOOLEAN -> JSONObject().put("type", "boolean")
            TYPE_INT, TYPE_LONG -> JSONObject().put("type", "integer")
            TYPE_DOUBLE, TYPE_FLOAT -> JSONObject().put("type", "number")
            TYPE_STRING -> JSONObject().put("type", "string")
            TYPE_BYTES -> JSONObject().put("type", "string").put("contentEncoding", "base64")
            TYPE_UNIT -> JSONObject().put("type", "null")
            TYPE_PARCELABLE -> JSONObject().put("type", "object")
            TYPE_ARRAY -> JSONObject()
                .put("type", "array")
                .put(
                    "items",
                    itemType?.toJsonSchema(dataTypes, visited, depth + 1) ?: JSONObject(),
                )
            TYPE_REFERENCE -> {
                val target = dataTypes[referenceName]
                if (target != null && referenceName !in visited) {
                    target.toJsonSchema(dataTypes, visited + referenceName, depth + 1)
                } else {
                    JSONObject().put("type", "object").apply {
                        if (referenceName.isNotEmpty()) put("x_ref", referenceName)
                    }
                }
            }
            TYPE_OBJECT -> buildObjectSchema(dataTypes, visited, depth)
            TYPE_ALL_OF -> JSONObject().put(
                "allOf",
                JSONArray().apply {
                    matchAllOf.take(MAX_BRANCHES).forEach { put(it.toJsonSchema(dataTypes, visited, depth + 1)) }
                },
            )
            TYPE_ONE_OF -> JSONObject().put(
                "oneOf",
                JSONArray().apply {
                    matchOneOf.take(MAX_BRANCHES).forEach { put(it.toJsonSchema(dataTypes, visited, depth + 1)) }
                },
            )
            else -> JSONObject()
        }
        if (schema.optString("description").isEmpty()) {
            description.boundedDesc()?.let { schema.put("description", it) }
        }
        if (isNullable && !schema.has("nullable")) {
            schema.put("nullable", true)
        }
        if (enumValues.isNotEmpty() && !schema.has("enum")) {
            schema.put("enum", normalizedEnumArray())
        }
        return schema
    }

    private fun normalizedEnumArray(): JSONArray = JSONArray().apply {
        val isInt = typeCode == TYPE_INT || typeCode == TYPE_LONG
        enumValues.take(MAX_ENUM_VALUES).forEach { raw ->
            if (isInt) {
                val parsed = (raw as? Number)?.toLong() ?: raw.toString().toLongOrNull()
                if (parsed != null) put(parsed) else put(raw)
            } else {
                put(raw)
            }
        }
    }

    private fun buildObjectSchema(
        dataTypes: Map<String, AppFunctionDataType>,
        visited: Set<String>,
        depth: Int,
    ): JSONObject {
        val props = JSONObject()
        properties.take(MAX_PROPERTIES).forEach { prop ->
            props.put(prop.name, prop.dataType.toJsonSchema(dataTypes, visited, depth + 1))
        }
        return JSONObject()
            .put("type", "object")
            .put("properties", props)
            .apply {
                if (required.isNotEmpty()) {
                    put("required", JSONArray(required.take(MAX_PROPERTIES).sorted()))
                }
            }
    }

    private fun String.boundedDesc(): String? =
        trim().takeIf(String::isNotEmpty)?.take(MAX_TYPE_DESC_CHARS)

    companion object {
        const val TYPE_UNIT = 0
        const val TYPE_BOOLEAN = 1
        const val TYPE_BYTES = 2
        const val TYPE_OBJECT = 3
        const val TYPE_DOUBLE = 4
        const val TYPE_FLOAT = 5
        const val TYPE_LONG = 6
        const val TYPE_INT = 7
        const val TYPE_STRING = 8
        const val TYPE_ARRAY = 10
        const val TYPE_REFERENCE = 11
        const val TYPE_ALL_OF = 12
        const val TYPE_PARCELABLE = 13
        const val TYPE_ONE_OF = 14

        private const val MAX_SCHEMA_DEPTH = 6
        private const val MAX_PROPERTIES = 48
        private const val MAX_BRANCHES = 16
        private const val MAX_ENUM_VALUES = 32
        private const val MAX_TYPE_DESC_CHARS = 256
    }
}

internal data class AppFunctionNamedType(
    val name: String,
    val dataType: AppFunctionDataType,
)

internal data class AppFunctionParameterSpec(
    val name: String,
    val description: String = "",
    val isRequired: Boolean = false,
    val dataType: AppFunctionDataType = AppFunctionDataType(AppFunctionDataType.TYPE_STRING),
)

internal data class AppFunctionDescriptor(
    val packageName: String,
    val functionId: String,
    val serviceName: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val scope: String = "global",
    val schemaCategory: String = "",
    val schemaName: String = "",
    val schemaVersion: Long = 0L,
    val parameters: List<AppFunctionParameterSpec> = emptyList(),
    val responseType: AppFunctionDataType? = null,
    val responseDescription: String = "",
) {
    val shortName: String
        get() = functionId.substringAfterLast('#').substringAfterLast('/').substringAfterLast('.')
            .ifBlank { functionId }

    fun toParameterJsonSchema(dataTypes: Map<String, AppFunctionDataType>): JSONObject {
        val props = JSONObject()
        val required = JSONArray()
        parameters.take(MAX_PARAMETERS).forEach { param ->
            val propSchema = param.dataType.toJsonSchema(dataTypes)
            val desc = param.description.trim().take(MAX_PARAM_DESC_CHARS)
            if (desc.isNotEmpty()) {
                propSchema.put("description", desc)
            }
            props.put(param.name, propSchema)
            if (param.isRequired) {
                required.put(param.name)
            }
        }
        return JSONObject()
            .put("type", "object")
            .put("properties", props)
            .apply {
                if (required.length() > 0) put("required", required)
            }
    }

    fun toResponseJsonSchema(dataTypes: Map<String, AppFunctionDataType>): JSONObject? {
        val type = responseType ?: return null
        if (type.typeCode == AppFunctionDataType.TYPE_UNIT) return null
        return type.toJsonSchema(dataTypes).apply {
            val desc = responseDescription.trim().take(MAX_PARAM_DESC_CHARS)
            if (desc.isNotEmpty() && optString("description").isEmpty()) {
                put("description", desc)
            }
        }
    }

    private companion object {
        const val MAX_PARAMETERS = 32
        const val MAX_PARAM_DESC_CHARS = 256
    }
}

internal data class AppFunctionPackageInfo(
    val packageName: String,
    val appLabel: String = "",
    val displayDescription: String = "",
    val instructions: String = "",
    val functions: List<AppFunctionDescriptor> = emptyList(),
    val dataTypes: Map<String, AppFunctionDataType> = emptyMap(),
)

internal data class AppFunctionExecutionResult(
    val ok: Boolean,
    val packageName: String,
    val functionId: String,
    val source: String,
    val result: Any? = null,
    val hasPendingIntent: Boolean = false,
    val pendingIntentKeys: List<String> = emptyList(),
    val errorCode: String = "",
    val errorMessage: String = "",
)
