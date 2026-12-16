package io.github.mangi.eta.agent.skill

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

internal data class ResolvedGitRef(
    val ref: String,
    val commitSha: String,
)

/**
 * 公开 GitHub 仓库的非 REST API 辅助解析器。
 *
 * 用于在 `api.github.com` 匿名配额耗尽时，通过公开 Git Smart HTTP (`info/refs`) 锁定精确
 * commit SHA，并直接从 `codeload.github.com` ZIP 归档的条目目录中发现 `SKILL.md` 候选。
 */
internal object GitHubGitTransport {
    private const val SKILL_FILE_NAME = "SKILL.md"
    private const val HEADS_PREFIX = "refs/heads/"
    private const val TAGS_PREFIX = "refs/tags/"
    private const val SYMREF_HEAD_PREFIX = "symref=HEAD:"
    private const val MAX_ARCHIVE_SCAN_ENTRIES = 20_000
    private val COMMIT_SHA_PATTERN = Regex("[a-fA-F0-9]{40,64}")

    fun parseUploadPackRefs(
        bytes: ByteArray,
        requestedRef: String?,
    ): ResolvedGitRef {
        if (requestedRef != null && COMMIT_SHA_PATTERN.matches(requestedRef)) {
            return ResolvedGitRef(ref = requestedRef, commitSha = requestedRef)
        }
        val refs = linkedMapOf<String, String>()
        var headSymrefBranch: String? = null
        var offset = 0
        var sawPacket = false

        while (offset < bytes.size) {
            if (offset + 4 > bytes.size) invalidRefsResponse()
            val lengthHex = bytes.decodeToString(offset, offset + 4)
            val length = lengthHex.toIntOrNull(16) ?: invalidRefsResponse()
            sawPacket = true
            if (length == 0 || length == 1 || length == 2) {
                offset += 4
                continue
            }
            if (length < 4 || offset + length > bytes.size) invalidRefsResponse()
            val payload = bytes.decodeToString(offset + 4, offset + length).trimEnd('\n', '\r')
            offset += length

            if (payload.isEmpty() || payload.startsWith("#")) continue
            val nulIndex = payload.indexOf('\u0000')
            val refPart = if (nulIndex >= 0) payload.substring(0, nulIndex) else payload
            if (nulIndex >= 0 && headSymrefBranch == null) {
                val capabilities = payload.substring(nulIndex + 1).split(' ')
                headSymrefBranch = capabilities.firstNotNullOfOrNull { cap ->
                    if (!cap.startsWith(SYMREF_HEAD_PREFIX)) return@firstNotNullOfOrNull null
                    val target = cap.removePrefix(SYMREF_HEAD_PREFIX)
                    if (!target.startsWith(HEADS_PREFIX)) return@firstNotNullOfOrNull null
                    runCatching {
                        GitHubSkillRepositoryParser.normalizeRef(target.removePrefix(HEADS_PREFIX))
                    }.getOrNull()
                }
            }
            val spaceIndex = refPart.indexOf(' ')
            if (spaceIndex <= 0 || spaceIndex >= refPart.lastIndex) continue
            val sha = refPart.substring(0, spaceIndex)
            val refName = refPart.substring(spaceIndex + 1)
            if (!COMMIT_SHA_PATTERN.matches(sha) || sha.all { it == '0' }) continue
            refs[refName] = sha
        }

        if (!sawPacket) invalidRefsResponse()

        if (requestedRef == null) {
            val headSha = refs["HEAD"] ?: notFound()
            val resolvedBranch = headSymrefBranch
                ?: refs.entries.firstOrNull { (name, sha) ->
                    name.startsWith(HEADS_PREFIX) && sha.equals(headSha, ignoreCase = true)
                }?.key?.removePrefix(HEADS_PREFIX)?.let { branch ->
                    runCatching { GitHubSkillRepositoryParser.normalizeRef(branch) }.getOrNull()
                }
                ?: headSha
            return ResolvedGitRef(ref = resolvedBranch, commitSha = headSha)
        }

        val resolvedSha = refs["$HEADS_PREFIX$requestedRef"]
            ?: refs["$TAGS_PREFIX$requestedRef^{}"]
            ?: refs["$TAGS_PREFIX$requestedRef"]
            ?: refs[requestedRef]
            ?: notFound()
        return ResolvedGitRef(ref = requestedRef, commitSha = resolvedSha)
    }

    fun scanSkillRootsFromZip(
        archiveFile: File,
        ensureOpen: () -> Unit,
    ): List<String> {
        val topLevelKinds = linkedMapOf<String, Boolean>()
        val skillEntrySegments = mutableListOf<List<String>>()
        var entryCount = 0

        try {
            ZipInputStream(archiveFile.inputStream().buffered()).use { zip ->
                while (true) {
                    ensureOpen()
                    val entry = zip.nextEntry ?: break
                    entryCount += 1
                    if (entryCount > MAX_ARCHIVE_SCAN_ENTRIES) {
                        throw GitHubSkillSourceException(
                            "GITHUB_RESPONSE_TOO_LARGE",
                            AppStrings.get(
                                R.string.skill_i18n_github_response_too_large,
                                "GitHub 响应超过安全上限",
                            ),
                        )
                    }
                    val rawName = entry.name
                    val isDirectory = entry.isDirectory || rawName.endsWith('/')
                    val normalized = rawName.trimEnd('/')
                    if (
                        normalized.isEmpty() ||
                        normalized.startsWith('/') ||
                        '\\' in normalized ||
                        '\u0000' in normalized ||
                        normalized.any { it.isISOControl() }
                    ) {
                        continue
                    }
                    val segments = normalized.split('/')
                    if (segments.any { it.isBlank() || it == "." || it == ".." }) continue
                    val top = segments[0]
                    val topIsDir = isDirectory || segments.size > 1
                    topLevelKinds[top] = (topLevelKinds[top] == true) || topIsDir
                    if (!isDirectory && segments.last() == SKILL_FILE_NAME) {
                        skillEntrySegments += segments
                    }
                }
            }
        } catch (failure: GitHubSkillSourceException) {
            throw failure
        } catch (failure: IOException) {
            throw GitHubSkillSourceException(
                "INVALID_GITHUB_RESPONSE",
                AppStrings.get(
                    R.string.skill_i18n_zip_corrupted,
                    "ZIP 格式无效或内容已损坏",
                ),
                failure,
            )
        }

        // 与 SkillPackageInstaller.repositoryContentRoot 对齐：仅当归档仅包含单一顶层目录时剥离该前缀。
        val stripTopLevel = topLevelKinds.size == 1 && topLevelKinds.values.single()
        val roots = linkedSetOf<String>()
        for (segments in skillEntrySegments) {
            val relativeSegments = if (stripTopLevel) segments.drop(1) else segments
            if (relativeSegments.isEmpty() || relativeSegments.last() != SKILL_FILE_NAME) continue
            val rootPath = if (relativeSegments.size == 1) {
                "."
            } else {
                runCatching {
                    GitHubSkillRepositoryParser.normalizeRelativePath(
                        relativeSegments.dropLast(1).joinToString("/"),
                    )
                }.getOrNull() ?: continue
            }
            roots += rootPath
        }
        return roots.sorted()
    }

    fun buildCandidates(
        skillRoots: List<String>,
        repositoryName: String,
        prefix: String?,
        maxCandidates: Int,
    ): List<GitHubSkillCandidate> = buildList {
        for (root in skillRoots) {
            if (prefix != null && root != prefix && !root.startsWith("$prefix/")) continue
            add(
                GitHubSkillCandidate(
                    name = root.substringAfterLast('/').takeUnless { root == "." }
                        ?: repositoryName,
                    path = root,
                ),
            )
            if (size > maxCandidates) {
                throw GitHubSkillSourceException(
                    "TOO_MANY_SKILL_CANDIDATES",
                    AppStrings.get(
                        R.string.skill_i18n_github_too_many_candidates,
                        "候选 Skill 超过 %1\$d 个，请缩小仓库路径",
                        maxCandidates,
                    ),
                )
            }
        }
    }.sortedBy { it.path }

    private fun invalidRefsResponse(): Nothing = throw GitHubSkillSourceException(
        "INVALID_GITHUB_RESPONSE",
        AppStrings.get(
            R.string.skill_i18n_github_invalid_commit_sha,
            "GitHub 未返回有效 commit/tree SHA",
        ),
    )

    private fun notFound(): Nothing = throw GitHubSkillSourceException(
        "GITHUB_NOT_FOUND",
        AppStrings.get(
            R.string.skill_i18n_github_not_found,
            "未找到公开 GitHub 仓库、ref 或路径",
        ),
    )
}
