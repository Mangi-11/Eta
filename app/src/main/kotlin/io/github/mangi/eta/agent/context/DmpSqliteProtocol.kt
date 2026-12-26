package io.github.mangi.eta.agent.context

import io.github.mangi.eta.BuildConfig
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * ColorOS DMP 只读 SQLite 快照传输协议与纯 JVM 校验逻辑；
 * 客户端 [RootSqliteDmpQueryTransport] 与 Root 入口 [DmpSqliteQueryMain] 共用。
 */
internal object DmpSqliteProtocol {
    const val PROTOCOL_VERSION = 1
    const val MARKER = "ETA_DMP_SQLITE_RESULT:"
    const val APP_PACKAGE = BuildConfig.APPLICATION_ID
    const val DATABASE_PACKAGE = "com.oplus.dmp"
    const val DATABASE_SUFFIX = "-mini-search.db"
    const val TABLE_NAME = "metainfo"
    const val SNAPSHOT_PREFIX = "eta-dmp-snap-"
    const val MAX_INPUT_BYTES = 128 * 1024
    const val MAX_OUTPUT_BYTES = 2 * 1024 * 1024
    const val MAX_DATABASE_BYTES = 128L * 1024 * 1024
    const val MAX_SIDECAR_BYTES = 128L * 1024 * 1024
    const val MAX_ROWS = 1001
    const val MAX_COLUMNS = 16
    const val MAX_CELLS = 8192
    const val MAX_FIELD_CHARS = 2048
    const val MAX_EXPRESSION_CHARS = 512
    const val MAX_SELECTION_CHARS = 8192
    const val MAX_SORT_CHARS = 1024
    const val MAX_OFFSET = 1_000_000

    val SIDECARS = listOf("-wal", "-shm", "-journal")
    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    private val RESOURCE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.#-]{0,200}")
    private val FIELD = Regex("[A-Za-z_][A-Za-z0-9_]{0,127}")
    private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val SQL_STRING = Regex("'(?:''|[^'])*'")
    private val SQL_KEYWORDS = setOf(
        "CASE", "WHEN", "THEN", "ELSE", "END", "AS", "TEXT", "INTEGER", "REAL", "NULL",
        "IS", "NOT", "AND", "OR", "CAST", "COUNT", "SUM", "MAX", "MIN", "COALESCE",
        "LENGTH", "HEX", "SUBSTR", "ASC", "DESC",
    )
    private val MISSING_COLUMN = Regex(
        "(?:no such column\\s*:|invalid column\\s*:?)[ \\t]*([^\\s,();]+)",
        RegexOption.IGNORE_CASE,
    )
    private val MISSING_TABLE = Regex("no such table", RegexOption.IGNORE_CASE)

    data class Request(val userId: Int, val query: DmpQuery)

    fun isValidResource(resource: String): Boolean =
        RESOURCE_NAME.matches(resource) && resource != "." && resource != ".." &&
            resource.count { it == '#' } <= 1 && !resource.contains("..")

    fun validQuery(userId: Int, query: DmpQuery): Boolean =
        userId in 0..21474 &&
            isValidResource(query.resource) &&
            query.limit in 1..MAX_ROWS &&
            query.offset in 0..MAX_OFFSET &&
            query.projection.size in 1..MAX_COLUMNS &&
            query.projection.size.toLong() * query.limit <= MAX_CELLS &&
            query.projection.map { it.name }.toSet().size == query.projection.size &&
            query.projection.all {
                FIELD.matches(it.name) &&
                    it.maxChars in 1..MAX_FIELD_CHARS &&
                    it.expression.isNotBlank() &&
                    it.expression.length <= MAX_EXPRESSION_CHARS &&
                    it.expression.none { ch -> ch == ':' || ch == '\u0000' }
            } &&
            validClause(query.selection, MAX_SELECTION_CHARS) &&
            validClause(query.sortOrder, MAX_SORT_CHARS)

    private fun validClause(value: String?, limit: Int): Boolean =
        value == null || (value.length <= limit && '\u0000' !in value)

    fun resolveDatabasePath(userId: Int, resource: String): String? {
        if (userId !in 0..21474 || !isValidResource(resource)) return null
        return "/data/user/$userId/$DATABASE_PACKAGE/databases/$resource$DATABASE_SUFFIX"
    }

    fun isPlaintextSqliteHeader(header: ByteArray): Boolean {
        if (header.size < SQLITE_HEADER.size) return false
        for (index in SQLITE_HEADER.indices) {
            if (header[index] != SQLITE_HEADER[index]) return false
        }
        return true
    }

    fun buildSql(query: DmpQuery): String = buildString {
        append("SELECT ")
        query.projection.forEachIndexed { index, projection ->
            if (index > 0) append(", ")
            append('(').append(projection.expression).append(") AS eta_c").append(index)
        }
        append(" FROM ").append(TABLE_NAME)
        query.selection?.takeIf(String::isNotBlank)?.let { selection ->
            append(" WHERE (").append(selection).append(')')
        }
        query.sortOrder?.takeIf(String::isNotBlank)?.let { sortOrder ->
            append(" ORDER BY ").append(sortOrder)
        }
        append(" LIMIT ").append(query.limit).append(" OFFSET ").append(query.offset)
    }

    fun truncateCellText(value: String, maxChars: Int): Pair<String, Boolean> {
        val codePoints = value.codePointCount(0, value.length)
        if (codePoints <= maxChars) return value to false
        val endIndex = value.offsetByCodePoints(0, maxChars)
        return value.substring(0, endIndex) to true
    }

    fun hasMissingColumn(diagnostic: String?): Boolean =
        diagnostic != null && MISSING_COLUMN.containsMatchIn(diagnostic)

    fun hasMissingTable(diagnostic: String?): Boolean =
        diagnostic != null && MISSING_TABLE.containsMatchIn(diagnostic)

    fun classifyMissingColumn(query: DmpQuery, diagnostic: String): String? {
        val match = MISSING_COLUMN.find(diagnostic) ?: return null
        val raw = match.groupValues[1].trimEnd(':').trim('"', '\'', '`')
        val column = raw.substringAfterLast('.')
        val referenced = (query.projection.map { it.expression } + listOfNotNull(query.selection, query.sortOrder))
            .flatMap { IDENTIFIER.findAll(SQL_STRING.replace(it, "")).map { token -> token.value }.toList() }
            .filterNot { it.uppercase(Locale.ROOT) in SQL_KEYWORDS }
            .toSet()
        return column.takeIf { FIELD.matches(it) && it in referenced }
    }

    fun buildAppProcessCommand(apkPath: String): String {
        val quotedApk = "'" + apkPath.replace("'", "'\\''") + "'"
        return "CLASSPATH=$quotedApk exec app_process /system/bin io.github.mangi.eta.agent.context.DmpSqliteQueryMain"
    }

    fun encodeRequest(userId: Int, query: DmpQuery): JSONObject = JSONObject()
        .put("version", PROTOCOL_VERSION)
        .put("user_id", userId)
        .put("resource", query.resource)
        .put("projection", JSONArray().also { array ->
            query.projection.forEach { item ->
                array.put(
                    JSONObject()
                        .put("name", item.name)
                        .put("expression", item.expression)
                        .put("max_chars", item.maxChars),
                )
            }
        })
        .put("selection", query.selection ?: JSONObject.NULL)
        .put("sort_order", query.sortOrder ?: JSONObject.NULL)
        .put("limit", query.limit)
        .put("offset", query.offset)

    fun decodeRequest(json: JSONObject): Request? {
        if (json.optInt("version") != PROTOCOL_VERSION) return null
        val userId = json.optInt("user_id", -1)
        val resource = json.opt("resource") as? String ?: return null
        val projectionArray = json.optJSONArray("projection") ?: return null
        val projection = ArrayList<DmpProjection>(projectionArray.length())
        for (index in 0 until projectionArray.length()) {
            val item = projectionArray.optJSONObject(index) ?: return null
            val name = item.opt("name") as? String ?: return null
            val expression = item.opt("expression") as? String ?: return null
            val maxChars = item.optInt("max_chars", -1)
            projection += DmpProjection(name, expression, maxChars)
        }
        val selection = if (json.isNull("selection")) null else json.opt("selection") as? String ?: return null
        val sortOrder = if (json.isNull("sort_order")) null else json.opt("sort_order") as? String ?: return null
        val limit = json.optInt("limit", -1)
        val offset = json.optInt("offset", -1)
        val query = DmpQuery(resource, projection, selection, sortOrder, limit, offset)
        return if (validQuery(userId, query)) Request(userId, query) else null
    }

    fun encodeResult(result: DmpQueryResult): JSONObject = when (result) {
        is DmpQueryResult.Success -> JSONObject()
            .put("ok", true)
            .put("rows", JSONArray().also { rowsArray ->
                result.rows.forEach { row ->
                    val obj = JSONObject()
                    row.forEach { (key, value) -> obj.put(key, value ?: JSONObject.NULL) }
                    rowsArray.put(obj)
                }
            })
            .put("truncated_fields", JSONArray(result.truncatedFields.toList()))
        is DmpQueryResult.Failure -> JSONObject()
            .put("ok", false)
            .put("code", result.code)
            .also { obj -> result.missingColumn?.let { obj.put("missing_column", it) } }
    }

    fun decodeResult(json: JSONObject): DmpQueryResult {
        if (!json.optBoolean("ok")) {
            val code = json.optString("code").takeIf(String::isNotBlank) ?: "DMP_PROVIDER_ERROR"
            val missingColumn = json.opt("missing_column") as? String
            return DmpQueryResult.Failure(code, missingColumn?.takeIf(FIELD::matches))
        }
        val rowsArray = json.optJSONArray("rows") ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
        val rows = ArrayList<Map<String, String?>>(rowsArray.length())
        for (index in 0 until rowsArray.length()) {
            val obj = rowsArray.optJSONObject(index) ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
            val row = linkedMapOf<String, String?>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                row[key] = if (obj.isNull(key)) null else obj.opt(key) as? String
                    ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
            }
            rows += row
        }
        val truncatedArray = json.optJSONArray("truncated_fields") ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
        val truncated = linkedSetOf<String>()
        for (index in 0 until truncatedArray.length()) {
            val field = truncatedArray.opt(index) as? String ?: return DmpQueryResult.Failure("DMP_OUTPUT_INVALID")
            truncated += field
        }
        return DmpQueryResult.Success(rows, truncated)
    }

    fun extractResponseLine(stdout: String): String? =
        stdout.lineSequence()
            .singleOrNull { it.startsWith(MARKER) }
            ?.removePrefix(MARKER)
}
