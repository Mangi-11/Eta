package io.github.mangi.eta.agent.skill

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

internal data class GitHubSkillRepository(
    val owner: String,
    val repository: String,
    val ref: String? = null,
    val path: String? = null,
) {
    val slug: String = "$owner/$repository"
}

internal data class GitHubSkillCandidate(
    val name: String,
    val path: String,
)

internal data class GitHubSkillInspection(
    val repository: String,
    val ref: String,
    val commitSha: String,
    val prefix: String?,
    val candidates: List<GitHubSkillCandidate>,
)

internal class GitHubSkillSourceException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** 解析用户提供的 GitHub 仓库或 tree/blob URL，不接受镜像站、凭据与自定义端口。 */
internal object GitHubSkillRepositoryParser {
    fun parse(value: String): GitHubSkillRepository {
        val input = value.trim()
        if (input.isBlank()) {
            invalid(AppStrings.get(R.string.skill_i18n_github_repo_empty, "GitHub 仓库不能为空"))
        }
        if (input.length > MAX_SOURCE_LENGTH) {
            invalid(AppStrings.get(R.string.skill_i18n_github_repo_too_long, "GitHub 仓库地址过长"))
        }
        return if (input.contains("://")) parseUrl(input) else parseSlug(input)
    }

    fun resolve(
        repository: String,
        explicitRef: String?,
        explicitPath: String?,
    ): GitHubSkillRepository {
        val parsed = parse(repository)
        val normalizedRef = explicitRef?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeRef)
        val normalizedPath = explicitPath?.let(::normalizeRelativePath)
        if (parsed.ref != null && normalizedRef != null && parsed.ref != normalizedRef) {
            invalid(AppStrings.get(R.string.skill_i18n_github_ref_mismatch, "URL 中的 ref 与 ref 参数不一致"))
        }
        if (parsed.path != null && normalizedPath != null && parsed.path != normalizedPath) {
            invalid(AppStrings.get(R.string.skill_i18n_github_path_mismatch, "URL 中的路径与 path 参数不一致"))
        }
        return parsed.copy(
            ref = normalizedRef ?: parsed.ref,
            path = normalizedPath ?: parsed.path,
        )
    }

    fun normalizeRelativePath(value: String): String {
        val normalized = value.trim()
        if (normalized == ".") return "."
        if (
            normalized.isBlank() ||
            normalized.length > MAX_PATH_LENGTH ||
            normalized.startsWith('/') ||
            '\u0000' in normalized ||
            '\\' in normalized ||
            normalized.any { it.isISOControl() }
        ) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_path_must_be_relative,
                    "Skill 路径必须是仓库内的相对路径",
                ),
            )
        }
        val segments = normalized.trimEnd('/').split('/')
        if (segments.any { it.isBlank() || it == "." || it == ".." }) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_path_invalid_segment,
                    "Skill 路径包含无效片段",
                ),
            )
        }
        return segments.joinToString("/")
    }

    fun normalizeRef(value: String): String {
        val normalized = value.trim()
        val segments = normalized.split('/')
        if (
            !REF_PATTERN.matches(normalized) ||
            normalized.startsWith('/') ||
            normalized.endsWith('/') ||
            "//" in normalized ||
            "@{" in normalized ||
            segments.any { it == "." || it == ".." || it.endsWith(".lock") }
        ) {
            invalid(AppStrings.get(R.string.skill_i18n_github_invalid_ref, "GitHub ref 无效"))
        }
        return normalized
    }

    private fun parseUrl(input: String): GitHubSkillRepository {
        val uri = runCatching { URI(input) }
            .getOrElse {
                invalid(AppStrings.get(R.string.skill_i18n_github_invalid_url, "GitHub URL 无效"))
            }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            invalid(AppStrings.get(R.string.skill_i18n_github_https_only, "仅支持 HTTPS GitHub URL"))
        }
        val host = uri.host?.lowercase(Locale.ROOT)
        if (host !in ALLOWED_GITHUB_HOSTS || uri.rawUserInfo != null || uri.port != -1) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_public_host_only,
                    "仅支持 github.com 公共仓库 URL",
                ),
            )
        }
        if (uri.rawQuery != null || uri.rawFragment != null) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_url_no_query_or_fragment,
                    "GitHub URL 不能包含查询参数或片段",
                ),
            )
        }
        if ("//" in uri.path.orEmpty() || '\\' in uri.path.orEmpty()) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_invalid_url_path,
                    "GitHub URL 路径无效",
                ),
            )
        }
        val segments = uri.path.orEmpty().trim('/').split('/').filter(String::isNotBlank)
        if (segments.size < 2) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_url_missing_owner_repo,
                    "GitHub URL 缺少 owner/repository",
                ),
            )
        }
        val owner = validateOwner(segments[0])
        val repository = validateRepository(segments[1].removeSuffix(".git"))
        if (segments.size == 2) return GitHubSkillRepository(owner, repository)
        if (segments[2] !in setOf("tree", "blob") || segments.size < 4) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_url_type_unsupported,
                    "仅支持 GitHub 仓库、tree 或 blob URL",
                ),
            )
        }
        val ref = normalizeRef(segments[3])
        var path = segments.drop(4).joinToString("/").takeIf { it.isNotBlank() }
            ?.let(::normalizeRelativePath)
        if (segments[2] == "blob" && path?.substringAfterLast('/') == SKILL_FILE_NAME) {
            path = path.substringBeforeLast('/', missingDelimiterValue = ".")
        }
        return GitHubSkillRepository(owner, repository, ref, path)
    }

    private fun parseSlug(input: String): GitHubSkillRepository {
        val segments = input.removeSuffix(".git").split('/')
        if (segments.size != 2) {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_invalid_slug,
                    "仓库应为 owner/repository 或 github.com URL",
                ),
            )
        }
        return GitHubSkillRepository(
            owner = validateOwner(segments[0]),
            repository = validateRepository(segments[1]),
        )
    }

    private fun validateOwner(value: String): String {
        if (!OWNER_PATTERN.matches(value)) {
            invalid(AppStrings.get(R.string.skill_i18n_github_invalid_owner, "GitHub owner 无效"))
        }
        return value
    }

    private fun validateRepository(value: String): String {
        if (!REPOSITORY_PATTERN.matches(value) || value == "." || value == "..") {
            invalid(
                AppStrings.get(
                    R.string.skill_i18n_github_invalid_repository,
                    "GitHub repository 无效",
                ),
            )
        }
        return value
    }

    private fun invalid(message: String): Nothing =
        throw GitHubSkillSourceException("INVALID_GITHUB_SOURCE", message)

    private const val SKILL_FILE_NAME = "SKILL.md"
    private const val MAX_SOURCE_LENGTH = 2_048
    private const val MAX_PATH_LENGTH = 1_000
    private val ALLOWED_GITHUB_HOSTS = setOf("github.com", "www.github.com")
    private val OWNER_PATTERN = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?")
    private val REPOSITORY_PATTERN = Regex("[A-Za-z0-9_.-]{1,100}")
    private val REF_PATTERN = Regex("[A-Za-z0-9._/-]{1,200}")
}

/**
 * 有界内存缓存：为轻量元数据保存 ETag（命中 304 不消耗 GitHub REST 配额），并为不可变
 * `treeSha` 缓存已提取的 `SKILL.md` 根目录路径。
 */
internal class GitHubSkillSourceCache(
    private val maxEntries: Int = 32,
) {
    internal data class CachedJson(
        val etag: String,
        val body: String,
    )

    private val lock = Any()
    private val jsonByUrl = object : LinkedHashMap<String, CachedJson>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedJson>?): Boolean =
            size > maxEntries
    }
    private val skillRootsByTree = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean =
            size > maxEntries
    }

    fun getJson(url: String): CachedJson? = synchronized(lock) { jsonByUrl[url] }

    fun putJson(url: String, etag: String, body: String) {
        synchronized(lock) { jsonByUrl[url] = CachedJson(etag = etag, body = body) }
    }

    fun getTreeSkillRoots(key: String): List<String>? = synchronized(lock) { skillRootsByTree[key] }

    fun putTreeSkillRoots(key: String, roots: List<String>) {
        synchronized(lock) { skillRootsByTree[key] = roots }
    }
}

/**
 * 公共 GitHub Skill 来源。
 *
 * 候选优先通过无 Token 公开 GitHub REST API tree 发现（复用 ETag 与不可变树缓存）；当匿名
 * API 触发限流时，自动降级为公开 Git Smart HTTP (`info/refs`) 锁定 commit SHA 并扫描
 * `codeload` 归档，且在同轮安装时直接复用该归档。客户端不带 Token、不跟随重定向，并对响应与
 * ZIP 归档设置硬上限。
 */
internal class PublicGitHubSkillSource(
    cacheRoot: File,
    baseClient: OkHttpClient,
    private val sharedCache: GitHubSkillSourceCache = GitHubSkillSourceCache(),
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
) : Closeable {
    private val client = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val cacheDirectory = File(cacheRoot, "skill-github")
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val stagedArchives = ConcurrentHashMap<String, File>()
    private val closed = AtomicBoolean(false)

    fun listCurated(): GitHubSkillInspection = inspect(
        GitHubSkillRepository(
            owner = CURATED_OWNER,
            repository = CURATED_REPOSITORY,
            ref = CURATED_REF,
            path = CURATED_PATH,
        ),
    )

    fun inspect(repository: GitHubSkillRepository): GitHubSkillInspection {
        ensureOpen()
        var resolvedRef = repository.ref
        var resolvedCommitSha = repository.ref?.takeIf(COMMIT_SHA_PATTERN::matches)
        return try {
            val ref = resolvedRef ?: resolveDefaultBranch(repository).also { resolvedRef = it }
            val commit = resolveCommit(repository, ref).also { resolvedCommitSha = it.sha }
            val skillRoots = resolveTreeSkillRoots(repository, commit.treeSha)
            val prefix = repository.path?.takeUnless { it == "." }?.trimEnd('/')
            GitHubSkillInspection(
                repository = repository.slug,
                ref = ref,
                commitSha = commit.sha,
                prefix = prefix,
                candidates = GitHubGitTransport.buildCandidates(
                    skillRoots = skillRoots,
                    repositoryName = repository.repository,
                    prefix = prefix,
                    maxCandidates = MAX_CANDIDATES,
                ),
            )
        } catch (failure: GitHubSkillSourceException) {
            if (failure.code != "GITHUB_RATE_LIMITED") throw failure
            inspectViaGitFallback(
                repository = repository,
                knownRef = resolvedRef,
                knownCommitSha = resolvedCommitSha,
            )
        }
    }

    fun downloadArchive(repository: GitHubSkillRepository): DownloadedGitHubArchive {
        ensureOpen()
        val resolved = resolveDownloadTarget(repository)
        val archiveKey = archiveKey(repository.slug, resolved.commitSha)
        val staged = stagedArchives.remove(archiveKey)?.takeIf { it.isFile }
        if (staged != null) {
            return DownloadedGitHubArchive(
                file = staged,
                repository = repository.slug,
                ref = resolved.ref,
                commitSha = resolved.commitSha,
            )
        }
        val target = downloadArchiveFile(repository, resolved.commitSha)
        return DownloadedGitHubArchive(
            file = target,
            repository = repository.slug,
            ref = resolved.ref,
            commitSha = resolved.commitSha,
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activeCalls.forEach(Call::cancel)
        activeCalls.clear()
        val iterator = stagedArchives.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (stagedArchives.remove(entry.key, entry.value)) {
                entry.value.delete()
            }
        }
    }

    private fun resolveDownloadTarget(repository: GitHubSkillRepository): ResolvedGitRef {
        val requestedRef = repository.ref
        if (requestedRef != null && COMMIT_SHA_PATTERN.matches(requestedRef)) {
            return ResolvedGitRef(ref = requestedRef, commitSha = requestedRef)
        }
        return try {
            val ref = requestedRef ?: resolveDefaultBranch(repository)
            val commitSha = resolveCommit(repository, ref).sha
            ResolvedGitRef(ref = ref, commitSha = commitSha)
        } catch (failure: GitHubSkillSourceException) {
            if (failure.code != "GITHUB_RATE_LIMITED") throw failure
            resolveRefViaGitHttp(repository)
        }
    }

    private fun inspectViaGitFallback(
        repository: GitHubSkillRepository,
        knownRef: String?,
        knownCommitSha: String?,
    ): GitHubSkillInspection {
        ensureOpen()
        val resolved = if (knownCommitSha != null) {
            ResolvedGitRef(ref = knownRef ?: knownCommitSha, commitSha = knownCommitSha)
        } else {
            resolveRefViaGitHttp(repository)
        }
        val key = archiveKey(repository.slug, resolved.commitSha)
        val existingArchive = stagedArchives[key]?.takeIf { it.isFile }
        val archiveFile = existingArchive ?: downloadArchiveFile(repository, resolved.commitSha)
        val ownsArchive = existingArchive == null
        return try {
            val skillRoots = GitHubGitTransport.scanSkillRootsFromZip(archiveFile, ::ensureOpen)
            val prefix = repository.path?.takeUnless { it == "." }?.trimEnd('/')
            val candidates = GitHubGitTransport.buildCandidates(
                skillRoots = skillRoots,
                repositoryName = repository.repository,
                prefix = prefix,
                maxCandidates = MAX_CANDIDATES,
            )
            if (ownsArchive) stageArchive(key, archiveFile)
            GitHubSkillInspection(
                repository = repository.slug,
                ref = resolved.ref,
                commitSha = resolved.commitSha,
                prefix = prefix,
                candidates = candidates,
            )
        } catch (throwable: Throwable) {
            if (ownsArchive) archiveFile.delete()
            throw throwable
        }
    }

    private fun stageArchive(key: String, file: File) {
        val previous = stagedArchives.put(key, file)
        if (previous != null && previous != file) {
            previous.delete()
        }
        if (closed.get() && stagedArchives.remove(key, file)) {
            file.delete()
        }
    }

    private fun resolveRefViaGitHttp(repository: GitHubSkillRepository): ResolvedGitRef {
        val bytes = execute(
            url = gitInfoRefsUrl(repository),
            accept = "application/x-git-upload-pack-advertisement",
            includeGitHubApiVersion = false,
            treatUnauthorizedAsNotFound = true,
        ) { response ->
            readBoundedBytes(response, MAX_GIT_REFS_RESPONSE_BYTES)
        }
        return GitHubGitTransport.parseUploadPackRefs(bytes, repository.ref)
    }

    private fun resolveDefaultBranch(repository: GitHubSkillRepository): String {
        val metadata = getJson(
            url = apiUrl("repos", repository.owner, repository.repository),
            maxBytes = MAX_METADATA_RESPONSE_BYTES,
            useEtagCache = true,
        )
        return metadata.optString("default_branch").trim()
            .takeIf { it.isNotBlank() }
            ?.let(GitHubSkillRepositoryParser::normalizeRef)
            ?: throw GitHubSkillSourceException(
                "INVALID_GITHUB_RESPONSE",
                AppStrings.get(
                    R.string.skill_i18n_github_missing_default_branch,
                    "GitHub 未返回默认分支",
                ),
            )
    }

    private fun resolveCommit(repository: GitHubSkillRepository, ref: String): CommitPointer {
        val commit = getJson(
            url = apiUrl("repos", repository.owner, repository.repository, "commits", ref),
            maxBytes = MAX_METADATA_RESPONSE_BYTES,
            useEtagCache = true,
        )
        val sha = commit.optString("sha").takeIf { COMMIT_SHA_PATTERN.matches(it) }
        val treeSha = commit.optJSONObject("commit")
            ?.optJSONObject("tree")
            ?.optString("sha")
            ?.takeIf { COMMIT_SHA_PATTERN.matches(it) }
        if (sha == null || treeSha == null) {
            throw GitHubSkillSourceException(
                "INVALID_GITHUB_RESPONSE",
                AppStrings.get(
                    R.string.skill_i18n_github_invalid_commit_sha,
                    "GitHub 未返回有效 commit/tree SHA",
                ),
            )
        }
        return CommitPointer(sha = sha, treeSha = treeSha)
    }

    private fun resolveTreeSkillRoots(
        repository: GitHubSkillRepository,
        treeSha: String,
    ): List<String> {
        val cacheKey = "${repository.slug.lowercase(Locale.ROOT)}@${treeSha.lowercase(Locale.ROOT)}"
        sharedCache.getTreeSkillRoots(cacheKey)?.let { return it }
        val tree = getJson(
            url = apiUrl(
                "repos",
                repository.owner,
                repository.repository,
                "git",
                "trees",
                treeSha,
                query = "recursive" to "1",
            ),
            maxBytes = MAX_TREE_RESPONSE_BYTES,
        )
        if (tree.optBoolean("truncated", false)) {
            throw GitHubSkillSourceException(
                "REPOSITORY_TREE_TOO_LARGE",
                AppStrings.get(
                    R.string.skill_i18n_github_tree_too_large,
                    "仓库目录过大，GitHub 未返回完整结果；请提供明确的 Skill 路径",
                ),
            )
        }
        val roots = linkedSetOf<String>()
        val entries = tree.optJSONArray("tree")
        if (entries != null) {
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                if (entry.optString("type") != "blob") continue
                val skillFilePath = entry.optString("path")
                if (skillFilePath.substringAfterLast('/') != SKILL_FILE_NAME) continue
                val root = runCatching {
                    GitHubSkillRepositoryParser.normalizeRelativePath(
                        skillFilePath.substringBeforeLast('/', missingDelimiterValue = "."),
                    )
                }.getOrNull() ?: continue
                roots += root
            }
        }
        return roots.sorted().also { sharedCache.putTreeSkillRoots(cacheKey, it) }
    }

    private fun getJson(
        url: HttpUrl,
        maxBytes: Long,
        useEtagCache: Boolean = false,
    ): JSONObject {
        val cached = if (useEtagCache) sharedCache.getJson(url.toString()) else null
        val body = execute(
            url = url,
            ifNoneMatch = cached?.etag,
            allowNotModified = cached != null,
        ) { response ->
            if (response.code == 304 && cached != null) {
                return@execute cached.body
            }
            val text = readBoundedBytes(response, maxBytes).toString(Charsets.UTF_8)
            if (useEtagCache) {
                val etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                if (etag != null) sharedCache.putJson(url.toString(), etag, text)
            }
            text
        }
        return runCatching { JSONObject(body) }
            .getOrElse { throwable ->
                throw GitHubSkillSourceException(
                    "INVALID_GITHUB_RESPONSE",
                    AppStrings.get(
                        R.string.skill_i18n_github_invalid_json,
                        "GitHub 返回了无效 JSON",
                    ),
                    throwable,
                )
            }
    }

    private fun downloadArchiveFile(repository: GitHubSkillRepository, commitSha: String): File {
        ensureSafeCacheDirectory()
        cleanupStaleArchives()
        val target = File.createTempFile("eta-skill-github-", ".zip", cacheDirectory)
        return try {
            downloadTo(codeloadUrl(repository, commitSha), target, MAX_ARCHIVE_BYTES)
            target
        } catch (throwable: Throwable) {
            target.delete()
            throw throwable
        }
    }

    private fun downloadTo(url: HttpUrl, target: File, maxBytes: Long) {
        execute(
            url = url,
            accept = "application/zip",
            includeGitHubApiVersion = false,
        ) { response ->
            val contentLength = response.body.contentLength()
            if (contentLength > maxBytes) archiveTooLarge()
            response.body.byteStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) archiveTooLarge()
                        output.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    private fun readBoundedBytes(response: Response, maxBytes: Long): ByteArray {
        val contentLength = response.body.contentLength()
        if (contentLength > maxBytes) responseTooLarge()
        return response.body.byteStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val output = ByteArrayOutputStream()
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) responseTooLarge()
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
    }

    private fun <T> execute(
        url: HttpUrl,
        accept: String = "application/vnd.github+json",
        includeGitHubApiVersion: Boolean = true,
        ifNoneMatch: String? = null,
        allowNotModified: Boolean = false,
        treatUnauthorizedAsNotFound: Boolean = false,
        block: (Response) -> T,
    ): T {
        ensureOpen()
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", USER_AGENT)
        if (includeGitHubApiVersion) {
            requestBuilder.header("X-GitHub-Api-Version", GITHUB_API_VERSION)
        }
        if (ifNoneMatch != null) {
            requestBuilder.header("If-None-Match", ifNoneMatch)
        }
        val call = client.newCall(requestBuilder.build())
        activeCalls += call
        if (closed.get()) call.cancel()
        return try {
            call.execute().use { response ->
                if (response.isRedirect) {
                    throw GitHubSkillSourceException(
                        "GITHUB_REDIRECT_REJECTED",
                        AppStrings.get(
                            R.string.skill_i18n_github_redirect_rejected,
                            "GitHub 下载发生重定向，已拒绝访问其他主机",
                        ),
                    )
                }
                val acceptedNotModified = allowNotModified && response.code == 304
                if (!response.isSuccessful && !acceptedNotModified) {
                    throw mapHttpFailure(response, treatUnauthorizedAsNotFound)
                }
                block(response)
            }
        } catch (failure: GitHubSkillSourceException) {
            throw failure
        } catch (failure: IOException) {
            val isCancelled = closed.get()
            throw GitHubSkillSourceException(
                code = if (isCancelled) "GITHUB_REQUEST_CANCELLED" else "GITHUB_NETWORK_ERROR",
                message = if (isCancelled) {
                    AppStrings.get(
                        R.string.skill_i18n_github_request_cancelled,
                        "GitHub 请求已取消",
                    )
                } else {
                    AppStrings.get(
                        R.string.skill_i18n_github_network_error,
                        "无法访问 GitHub 公共仓库",
                    )
                },
                cause = failure,
            )
        } finally {
            activeCalls -= call
        }
    }

    private fun mapHttpFailure(
        response: Response,
        treatUnauthorizedAsNotFound: Boolean,
    ): GitHubSkillSourceException {
        if (response.code == 404 || (treatUnauthorizedAsNotFound && response.code == 401)) {
            return GitHubSkillSourceException(
                "GITHUB_NOT_FOUND",
                AppStrings.get(
                    R.string.skill_i18n_github_not_found,
                    "未找到公开 GitHub 仓库、ref 或路径",
                ),
            )
        }
        if (isRateLimitedResponse(response)) {
            return GitHubSkillSourceException(
                "GITHUB_RATE_LIMITED",
                formatRateLimitMessage(response),
            )
        }
        return GitHubSkillSourceException(
            "GITHUB_REQUEST_FAILED",
            AppStrings.get(
                R.string.skill_i18n_github_request_failed,
                "GitHub 请求失败（HTTP %1\$d）",
                response.code,
            ),
        )
    }

    private fun isRateLimitedResponse(response: Response): Boolean {
        if (response.code == 429) return true
        if (response.code != 403) return false
        if (response.header("X-RateLimit-Remaining")?.trim() == "0") return true
        if (!response.header("Retry-After").isNullOrBlank()) return true
        val preview = readErrorBodyPreview(response)
        return preview.contains("rate limit", ignoreCase = true)
    }

    private fun readErrorBodyPreview(response: Response): String = runCatching {
        response.body.byteStream().use { input ->
            val buffer = ByteArray(ERROR_PREVIEW_BYTES)
            var total = 0
            while (total < buffer.size) {
                val read = input.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            buffer.decodeToString(0, total)
        }
    }.getOrDefault("")

    private fun formatRateLimitMessage(response: Response): String {
        val waitSeconds = retryAfterSeconds(response)
        return when {
            waitSeconds == null -> AppStrings.get(
                R.string.skill_i18n_github_rate_limited,
                "GitHub 请求受限，请稍后重试",
            )
            waitSeconds >= 60L -> AppStrings.get(
                R.string.skill_i18n_github_rate_limited_minutes,
                "GitHub 请求受限，请约 %1\$d 分钟后重试，或直接通过 ZIP 导入",
                (waitSeconds + 59L) / 60L,
            )
            else -> AppStrings.get(
                R.string.skill_i18n_github_rate_limited_seconds,
                "GitHub 请求受限，请约 %1\$d 秒后重试，或直接通过 ZIP 导入",
                waitSeconds,
            )
        }
    }

    private fun retryAfterSeconds(response: Response): Long? {
        response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        val resetEpoch = response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull() ?: return null
        return (resetEpoch - nowEpochSeconds()).takeIf { it > 0L }
    }

    private fun apiUrl(
        vararg segments: String,
        query: Pair<String, String>? = null,
    ): HttpUrl = HttpUrl.Builder()
        .scheme("https")
        .host(API_HOST)
        .apply { segments.forEach(::addPathSegment) }
        .apply { query?.let { addQueryParameter(it.first, it.second) } }
        .build()

    private fun gitInfoRefsUrl(repository: GitHubSkillRepository): HttpUrl =
        HttpUrl.Builder()
            .scheme("https")
            .host(GITHUB_HOST)
            .addPathSegment(repository.owner)
            .addPathSegment("${repository.repository}.git")
            .addPathSegment("info")
            .addPathSegment("refs")
            .addQueryParameter("service", "git-upload-pack")
            .build()

    private fun codeloadUrl(repository: GitHubSkillRepository, commitSha: String): HttpUrl =
        HttpUrl.Builder()
            .scheme("https")
            .host(CODELOAD_HOST)
            .addPathSegment(repository.owner)
            .addPathSegment(repository.repository)
            .addPathSegment("zip")
            .addPathSegment(commitSha)
            .build()

    private fun archiveKey(slug: String, commitSha: String): String =
        "${slug.lowercase(Locale.ROOT)}@${commitSha.lowercase(Locale.ROOT)}"

    private fun ensureOpen() {
        if (closed.get()) {
            throw GitHubSkillSourceException(
                "GITHUB_REQUEST_CANCELLED",
                AppStrings.get(
                    R.string.skill_i18n_github_request_cancelled,
                    "GitHub 请求已取消",
                ),
            )
        }
    }

    private fun ensureSafeCacheDirectory() {
        val path = cacheDirectory.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw GitHubSkillSourceException(
                    "CACHE_UNAVAILABLE",
                    AppStrings.get(
                        R.string.skill_i18n_cache_dir_unsafe,
                        "Skill 下载缓存目录不安全",
                    ),
                )
            }
            return
        }
        if (!cacheDirectory.mkdirs() || Files.isSymbolicLink(path)) {
            throw GitHubSkillSourceException(
                "CACHE_UNAVAILABLE",
                AppStrings.get(
                    R.string.skill_i18n_cache_dir_create_failed,
                    "无法创建 Skill 下载缓存",
                ),
            )
        }
    }

    private fun cleanupStaleArchives(nowMillis: Long = System.currentTimeMillis()) {
        cacheDirectory.listFiles()
            .orEmpty()
            .asSequence()
            .filter { file ->
                file.isFile &&
                    file.name.startsWith("eta-skill-github-") &&
                    file.name.endsWith(".zip") &&
                    nowMillis - file.lastModified() > STALE_ARCHIVE_AGE_MILLIS
            }
            .forEach { it.delete() }
    }

    private fun responseTooLarge(): Nothing =
        throw GitHubSkillSourceException(
            "GITHUB_RESPONSE_TOO_LARGE",
            AppStrings.get(
                R.string.skill_i18n_github_response_too_large,
                "GitHub 响应超过安全上限",
            ),
        )

    private fun archiveTooLarge(): Nothing =
        throw GitHubSkillSourceException(
            "GITHUB_ARCHIVE_TOO_LARGE",
            AppStrings.get(
                R.string.skill_i18n_github_archive_too_large,
                "GitHub 仓库归档超过 %1\$d MiB 上限",
                MAX_ARCHIVE_BYTES / 1024 / 1024,
            ),
        )

    internal data class DownloadedGitHubArchive(
        val file: File,
        val repository: String,
        val ref: String,
        val commitSha: String,
    ) : Closeable {
        override fun close() {
            file.delete()
        }
    }

    private data class CommitPointer(
        val sha: String,
        val treeSha: String,
    )

    internal companion object {
        val processCache = GitHubSkillSourceCache()

        private const val CURATED_OWNER = "openai"
        private const val CURATED_REPOSITORY = "skills"
        private const val CURATED_REF = "main"
        private const val CURATED_PATH = "skills/.curated"
        private const val SKILL_FILE_NAME = "SKILL.md"
        const val API_HOST = "api.github.com"
        const val GITHUB_HOST = "github.com"
        const val CODELOAD_HOST = "codeload.github.com"
        private const val USER_AGENT = "Eta-Skill-Installer"
        private const val GITHUB_API_VERSION = "2022-11-28"
        private const val MAX_CANDIDATES = 200
        private const val MAX_METADATA_RESPONSE_BYTES = 1L * 1024 * 1024
        private const val MAX_GIT_REFS_RESPONSE_BYTES = 4L * 1024 * 1024
        private const val MAX_TREE_RESPONSE_BYTES = 8L * 1024 * 1024
        private const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
        private const val ERROR_PREVIEW_BYTES = 2_048
        private const val STALE_ARCHIVE_AGE_MILLIS = 24L * 60 * 60 * 1_000
        private val COMMIT_SHA_PATTERN = Regex("[a-fA-F0-9]{40,64}")
    }
}
