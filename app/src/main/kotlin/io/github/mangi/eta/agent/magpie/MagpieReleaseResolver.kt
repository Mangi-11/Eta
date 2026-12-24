package io.github.mangi.eta.agent.magpie

import io.github.mangi.eta.agent.terminal.linux.VerifiedArtifact
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class MagpieReleaseInfo(
    val version: String,
    val artifact: VerifiedArtifact,
)

/**
 * 解析并校验 Magpie 官方发布清单中的 linux-arm64 无 GUI 静态二进制制品。
 *
 * 仅接受受信任 HTTPS 主机、合理体积边界与完整 SHA-256 摘要，避免硬编码过期版本。
 */
internal object MagpieReleaseResolver {
    const val LATEST_FEED_URL = "https://usemagpie.ai/api/latest"
    const val ASSET_KEY = "magpie-cli-linux-arm64"

    private const val MAX_FEED_BYTES = 512L * 1024L
    private const val MIN_ARTIFACT_BYTES = 10L * 1024L * 1024L
    private const val MAX_ARTIFACT_BYTES = 300L * 1024L * 1024L

    private val VERSION_REGEX = Regex("^[0-9A-Za-z._-]{1,64}$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "usemagpie.ai",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "api.github.com",
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchLatest(
        httpClient: OkHttpClient = defaultHttpClient,
        feedUrl: String = LATEST_FEED_URL,
    ): Result<MagpieReleaseInfo> = withContext(Dispatchers.IO) {
        try {
            val parsedFeedUrl = feedUrl.toHttpUrlOrNull()
            if (parsedFeedUrl == null || !parsedFeedUrl.isHttps || parsedFeedUrl.host !in ALLOWED_DOWNLOAD_HOSTS) {
                return@withContext Result.failure(IllegalArgumentException("invalid_feed_url"))
            }
            coroutineContext.ensureActive()
            val request = Request.Builder()
                .url(parsedFeedUrl)
                .header("Accept", "application/json")
                .get()
                .build()
            val body = httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AndroidAgentLogger.warn(
                        "Magpie release action=fetch_latest outcome=failed httpCode=${response.code}",
                    )
                    return@withContext Result.failure(IllegalStateException("http_${response.code}"))
                }
                val bytes = response.peekBody(MAX_FEED_BYTES + 1).bytes()
                if (bytes.size > MAX_FEED_BYTES) {
                    return@withContext Result.failure(IllegalStateException("feed_too_large"))
                }
                bytes.toString(Charsets.UTF_8)
            }
            coroutineContext.ensureActive()
            val parsed = parseLatestFeed(body)
                ?: return@withContext Result.failure(IllegalStateException("invalid_release_feed"))
            AndroidAgentLogger.info(
                "Magpie release action=fetch_latest outcome=succeeded version=${parsed.version} bytes=${parsed.artifact.sizeBytes}",
            )
            Result.success(parsed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            AndroidAgentLogger.warn(
                "Magpie release action=fetch_latest outcome=failed errorType=${throwable.safeLogType()}",
            )
            Result.failure(throwable)
        }
    }

    internal fun parseLatestFeed(body: String): MagpieReleaseInfo? {
        val root = try {
            json.parseToJsonElement(body) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        val version = root.string("version")?.trim()?.removePrefix("v")?.takeIf {
            VERSION_REGEX.matches(it)
        } ?: return null
        val assets = root["assets"] as? JsonObject ?: return null
        val entry = assets[ASSET_KEY] as? JsonObject ?: return null
        val primaryUrl = entry.string("url")?.trim()?.takeIf(::isAllowedDownloadUrl) ?: return null
        val githubUrl = entry.string("github")?.trim()?.takeIf(::isAllowedDownloadUrl)
        val sha256 = entry.string("sha256")?.trim()?.lowercase()?.takeIf {
            SHA256_REGEX.matches(it)
        } ?: return null
        val sizeBytes = entry.long("size")?.takeIf {
            it in MIN_ARTIFACT_BYTES..MAX_ARTIFACT_BYTES
        } ?: return null
        val fallbacks = listOfNotNull(githubUrl?.takeIf { it != primaryUrl })
        val artifact = VerifiedArtifact(
            id = "magpie",
            version = version,
            fileName = "magpie-$version-linux-arm64",
            url = primaryUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            fallbackUrls = fallbacks,
        )
        return MagpieReleaseInfo(version = version, artifact = artifact)
    }

    internal fun isAllowedDownloadUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host.lowercase() in ALLOWED_DOWNLOAD_HOSTS
    }

    internal fun isNewerVersion(candidate: String, current: String): Boolean {
        val left = parseNumericSegments(candidate)
        val right = parseNumericSegments(current)
        if (left == null || right == null) {
            return candidate.trim().removePrefix("v") != current.trim().removePrefix("v")
        }
        val maxLen = maxOf(left.size, right.size)
        for (i in 0 until maxLen) {
            val l = left.getOrElse(i) { 0L }
            val r = right.getOrElse(i) { 0L }
            if (l != r) return l > r
        }
        return false
    }

    private fun parseNumericSegments(version: String): List<Long>? {
        val cleaned = version.trim().removePrefix("v").substringBefore('-')
        if (cleaned.isBlank()) return null
        val parts = cleaned.split('.')
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        return numbers.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull
}
