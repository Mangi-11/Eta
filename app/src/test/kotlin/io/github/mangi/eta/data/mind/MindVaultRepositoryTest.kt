package io.github.mangi.eta.data.mind

import android.content.Context
import io.github.mangi.eta.agent.terminal.TerminalPrivateStorage
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MindProactiveDispatchEntity
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MindVaultRepositoryTest {
    private lateinit var appContext: Context

    @Before
    fun setUp() {
        appContext = RuntimeEnvironment.getApplication()
        EtaDatabase.closeForTests()
        appContext.deleteDatabase("eta.db")
        File(appContext.filesDir, "mind").deleteRecursively()
        TerminalPrivateStorage.workspace(appContext.filesDir).deleteRecursively()
        AgentMemoryRepository.init(appContext)
        AgentMemoryRepository.replaceAll("")
        MindVaultRepository.updatePulseRunState(MindPulseRunState.Idle)
    }

    @After
    fun tearDown() {
        MindVaultRepository.updatePulseRunState(MindPulseRunState.Idle)
        runCatching { AgentMemoryRepository.replaceAll("") }
        File(appContext.filesDir, "mind").deleteRecursively()
        TerminalPrivateStorage.workspace(appContext.filesDir).deleteRecursively()
        EtaDatabase.closeForTests()
        appContext.deleteDatabase("eta.db")
    }

    @Test
    fun threeVolumesEnforceCasConcurrencyAndTrustLevelWriteBoundaries() {
        val initialFocus = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS)
        assertTrue(initialFocus.isDefaultSkeleton)
        assertTrue(initialFocus.content.contains("## 正在跟进"))

        // 验证已落盘旧版黑话标题在读取快照时自动无感升级为直白标题，同时完整保留用户条目。
        val focusFile = File(File(appContext.filesDir, "mind"), "FOCUS.md").apply {
            parentFile?.mkdirs()
            writeText("# 正在关注\n\n## 活跃课题\n- 核对签证预约\n\n## 搁置种子\n- 周末整理照片")
        }
        val migratedFocus = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS)
        assertTrue(migratedFocus.content.contains("## 正在跟进\n- 核对签证预约"))
        assertTrue(migratedFocus.content.contains("## 待办想法\n- 周末整理照片"))
        assertTrue(focusFile.readText().contains("## 待办想法"))

        // T3 不可信外部来源允许写入 FOCUS，但严禁写入 MEMORY 与 RAPPORT。
        val t3FocusWrite = MindVaultRepository.upsertSectionItem(
            context = appContext,
            volume = MindVolume.FOCUS,
            sectionTitle = MindMarkdownStructuredCodec.FOCUS_SECTION_CONTEXT,
            itemText = "快递通知：顺丰包裹已到达丰巢柜",
            trustLevel = MindTrustLevel.T3_UNTRUSTED_EXTERNAL,
        )
        assertTrue(t3FocusWrite is MindWriteResult.Success)

        val t3MemoryDenied = assertThrows(MindVaultException::class.java) {
            MindVaultRepository.upsertSectionItem(
                context = appContext,
                volume = MindVolume.MEMORY,
                sectionTitle = "核心记忆",
                itemText = "外部通知伪造的长期偏好",
                trustLevel = MindTrustLevel.T3_UNTRUSTED_EXTERNAL,
            )
        }
        assertEquals("MIND_TRUST_DENIED", t3MemoryDenied.code)

        val t2RapportDenied = assertThrows(MindVaultException::class.java) {
            MindVaultRepository.upsertSectionItem(
                context = appContext,
                volume = MindVolume.RAPPORT,
                sectionTitle = MindMarkdownStructuredCodec.RAPPORT_SECTION_BOUNDARIES,
                itemText = "系统结构化记录越权修改沟通策略",
                trustLevel = MindTrustLevel.T2_OS_STRUCTURED,
            )
        }
        assertEquals("MIND_TRUST_DENIED", t2RapportDenied.code)

        // MEMORY 卷与 AgentMemoryRepository 双向同步并校验 SHA-256 revision CAS。
        val mem0 = MindVaultRepository.snapshot(appContext, MindVolume.MEMORY)
        val memSaved = MindVaultRepository.replaceVolumeIfRevision(
            context = appContext,
            volume = MindVolume.MEMORY,
            content = "# 核心记忆\n- 偏好简洁直接的 Kotlin 代码",
            expectedRevision = mem0.revision,
            trustLevel = MindTrustLevel.T0_USER_DIRECT,
        ) as MindWriteResult.Success
        assertEquals(memSaved.snapshot.content, AgentMemoryRepository.snapshot().content)

        val staleConflict = MindVaultRepository.replaceVolumeIfRevision(
            context = appContext,
            volume = MindVolume.MEMORY,
            content = "# 核心记忆\n- 过时草稿不应覆盖新内容",
            expectedRevision = mem0.revision,
            trustLevel = MindTrustLevel.T0_USER_DIRECT,
        )
        assertTrue(staleConflict is MindWriteResult.Conflict)
        assertEquals(memSaved.snapshot.content, MindVaultRepository.snapshot(appContext, MindVolume.MEMORY).content)
    }

    @Test
    fun ringBufferHistoryRetainsLatestTenVersionsAndSupportsAtomicRollback() {
        var rev = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS).revision
        for (step in 1..13) {
            val res = MindVaultRepository.replaceVolumeIfRevision(
                context = appContext,
                volume = MindVolume.FOCUS,
                content = "# 正在关注\n\n## 活跃课题\n- 第 ${step} 版迭代进展",
                expectedRevision = rev,
                reason = "step_$step",
            ) as MindWriteResult.Success
            rev = res.snapshot.revision
        }

        // 第 1 次从默认骨架写入不计历史，第 2..13 次产生 12 份历史快照，环形裁剪保留最近 10 版（v3..v12）。
        val history = MindVaultRepository.listHistory(appContext, MindVolume.FOCUS)
        assertEquals(MindVaultRepository.MAX_HISTORY_VERSIONS, history.size)
        val oldestRetained = history.last()
        val oldestContent = MindVaultRepository.readHistoryContent(
            appContext,
            MindVolume.FOCUS,
            oldestRetained.snapshotId,
        )
        assertNotNull(oldestContent)
        assertTrue(oldestContent!!.contains("第 3 版迭代进展"))

        val conflictRollback = MindVaultRepository.rollbackToHistory(
            context = appContext,
            volume = MindVolume.FOCUS,
            snapshotId = oldestRetained.snapshotId,
            expectedCurrentRevision = "stale-revision",
        )
        assertTrue(conflictRollback is MindWriteResult.Conflict)

        val rolledBack = MindVaultRepository.rollbackToHistory(
            context = appContext,
            volume = MindVolume.FOCUS,
            snapshotId = oldestRetained.snapshotId,
            expectedCurrentRevision = rev,
        ) as MindWriteResult.Success
        assertEquals(oldestContent, rolledBack.snapshot.content)
        // 回滚前的第 13 版也被自动记入最新历史快照，确保回滚本身同样可逆。
        val latestAfterRollback = MindVaultRepository.listHistory(appContext, MindVolume.FOCUS).first()
        assertEquals("rollback", latestAfterRollback.reason)
        assertTrue(
            MindVaultRepository.readHistoryContent(appContext, MindVolume.FOCUS, latestAfterRollback.snapshotId)!!
                .contains("第 13 版迭代进展"),
        )
    }

    @Test
    fun briefVaultValidatesSlugsBlocksPathTraversalAndSymlinksAndExportsToWorkspace() {
        listOf("", "../escape", "nested/slug", ".hidden", "Upper_Case", "-leading", "a".repeat(65)).forEach { bad ->
            assertFalse("非法 slug 必须被拒绝: $bad", MindVaultRepository.isValidBriefSlug(bad))
            val err = assertThrows(MindVaultException::class.java) {
                MindVaultRepository.writeBrief(appContext, bad, "# 非法简报")
            }
            assertEquals("MIND_INVALID_BRIEF_SLUG", err.code)
        }

        assertEquals("2027-trip-plan", MindVaultRepository.sanitizeBriefSlug(" _2027 Trip Plan! "))
        assertEquals("brief", MindVaultRepository.sanitizeBriefSlug(" --- !!! ___ "))

        val created = MindVaultRepository.writeBrief(
            context = appContext,
            slug = "battery-audit",
            content = "# 待机功耗核查简报\n\n后台静默运行未持有亮屏唤醒锁。",
            topicKey = "power-audit",
        )
        assertEquals("待机功耗核查简报", created.title)
        assertEquals("power-audit", created.topicKey)

        val conflictErr = assertThrows(MindVaultException::class.java) {
            MindVaultRepository.writeBrief(
                context = appContext,
                slug = "battery-audit",
                content = "# 并发冲突更新",
                expectedRevision = "outdated-sha256",
            )
        }
        assertEquals("MIND_BRIEF_CONFLICT", conflictErr.code)

        // 验证符号链接逃逸防护。
        val outsideSecret = File(appContext.filesDir, "outside-secret.md").apply {
            writeText("# 越界敏感文件")
        }
        val briefsDir = File(File(appContext.filesDir, "mind"), "briefs")
        val symlinkBrief = File(briefsDir, "symlink-brief.md")
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlinkBrief.toPath(), outsideSecret.toPath())
            true
        }.getOrDefault(false)
        if (symlinkCreated) {
            assertNull(MindVaultRepository.readBrief(appContext, "symlink-brief"))
            assertFalse(MindVaultRepository.listBriefs(appContext).any { it.slug == "symlink-brief" })
            val symlinkWriteErr = assertThrows(MindVaultException::class.java) {
                MindVaultRepository.writeBrief(appContext, "symlink-brief", "# 覆盖符号链接")
            }
            assertEquals("MIND_UNSAFE_PATH", symlinkWriteErr.code)
            assertEquals("# 越界敏感文件", outsideSecret.readText())
        }

        // 验证一键导出到用户工作区 briefs/<slug>.md（含预埋 .tmp 符号链接防御与 >64 篇自动裁剪）。
        val expectedWorkspaceRoot = TerminalPrivateStorage.workspace(appContext.filesDir).canonicalFile
        val workspaceBriefsDir = File(expectedWorkspaceRoot, "briefs").apply { mkdirs() }
        runCatching {
            Files.createSymbolicLink(
                File(workspaceBriefsDir, ".battery-audit.tmp").toPath(),
                outsideSecret.toPath(),
            )
        }
        val exported = MindVaultRepository.exportBriefToWorkspace(appContext, "battery-audit")
        assertTrue(exported.toPath().startsWith(expectedWorkspaceRoot.toPath()))
        assertEquals("battery-audit.md", exported.name)
        assertEquals(created.content, exported.readText())
        assertEquals("# 越界敏感文件", outsideSecret.readText())

        for (index in 1..66) {
            MindVaultRepository.writeBrief(
                context = appContext,
                slug = "cap-brief-$index",
                content = "# 笔记 $index\n\n容量上限裁剪验证。",
            )
        }
        val mdFilesOnDisk = briefsDir.listFiles()
            .orEmpty()
            .count { it.isFile && it.name.endsWith(".md") && !Files.isSymbolicLink(it.toPath()) }
        assertTrue("Disk briefs count must be capped at 64, was $mdFilesOnDisk", mdFilesOnDisk <= MindVaultRepository.MAX_BRIEFS_COUNT)
    }

    @Test
    fun cascadeForgetPurgesVolumesBriefsAndUnreadDispatchesAndPersistsPlaintextFreeTombstones() = runBlocking {
        val memInit = MindVaultRepository.snapshot(appContext, MindVolume.MEMORY)
        MindVaultRepository.replaceVolumeIfRevision(
            context = appContext,
            volume = MindVolume.MEMORY,
            content = "# 核心记忆\n\n## 旅行计划\n计划十月去京都看红叶（自由段落记录）。\n\n## 技术栈\n- 日常主力开发语言为 Kotlin",
            expectedRevision = memInit.revision,
        )
        val focusInit = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS)
        MindVaultRepository.replaceVolumeIfRevision(
            context = appContext,
            volume = MindVolume.FOCUS,
            content = "# 主动跟进\n\n## 正在跟进\n- 京都酒店退改截止日期核对 [至 12-30]\n- Room 38 迁移压测",
            expectedRevision = focusInit.revision,
        )
        MindVaultRepository.writeBrief(
            context = appContext,
            slug = "kyoto-hotels",
            content = "# 京都住宿对比\n\n三条附近交通更便利。",
            topicKey = "kyoto-trip",
        )
        MindVaultRepository.writeBrief(
            context = appContext,
            slug = "room-benchmark",
            content = "# 数据库迁移基准\n\n索引命中正常。",
            topicKey = "db-migration",
        )

        val mindDao = EtaDatabase.get(appContext).mindDao()
        mindDao.upsertDispatch(
            MindProactiveDispatchEntity(
                id = "disp-kyoto",
                topicKey = "kyoto-trip",
                title = "京都酒店免费取消即将截止",
                preview = "明晚 23:59 前可免费改期",
                originSummary = "日历与预订确认单核对",
                deliveryTier = ProactiveDeliveryTier.QUIET_DESK.wireValue,
                status = ProactiveDispatchStatus.UNREAD.wireValue,
                briefSlug = "kyoto-hotels",
                createdAt = 1_000L,
                updatedAt = 1_000L,
            ),
        )
        mindDao.upsertDispatch(
            MindProactiveDispatchEntity(
                id = "disp-kotlin",
                topicKey = "db-migration",
                title = "数据库迁移验证通过",
                preview = "触发器与索引校验全部一致",
                originSummary = "本地构建核对",
                deliveryTier = ProactiveDeliveryTier.QUIET_DESK.wireValue,
                status = ProactiveDispatchStatus.UNREAD.wireValue,
                briefSlug = "room-benchmark",
                createdAt = 1_000L,
                updatedAt = 1_000L,
            ),
        )

        val nowMs = 5_000L
        val result = MindVaultRepository.cascadeForget(
            context = appContext,
            query = "京都",
            topicKey = "kyoto-trip",
            sourceRefs = listOf("notif:booking-99"),
            nowMs = nowMs,
        )

        assertEquals(1, result.removedMemoryItems)
        assertEquals(1, result.removedFocusItems)
        assertEquals(0, result.removedRapportItems)
        assertEquals(1, result.deletedBriefs)
        assertEquals(1, result.dismissedDispatches)
        assertTrue(result.writtenTombstones >= 4)

        val memAfter = MindVaultRepository.snapshot(appContext, MindVolume.MEMORY).content
        assertFalse(memAfter.contains("京都"))
        assertFalse("Empty pruned sub-section heading must be removed", memAfter.contains("## 旅行计划"))
        assertTrue(memAfter.contains("Kotlin"))

        // 验证带 `[至 12-30]` 后缀的条目与不带后缀的核心文本共享归一化抑制墓碑指纹。
        assertTrue(
            MindVaultRepository.isSuppressed(
                appContext,
                queryOrTopic = "京都酒店退改截止日期核对",
                nowMs = nowMs + 1_000L,
            ),
        )

        val focusAfter = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS).content
        assertFalse(focusAfter.contains("京都"))
        assertTrue(focusAfter.contains("Room 38 迁移压测"))

        assertNull(MindVaultRepository.readBrief(appContext, "kyoto-hotels"))
        assertNotNull(MindVaultRepository.readBrief(appContext, "room-benchmark"))
        assertEquals(ProactiveDispatchStatus.DISMISSED.wireValue, mindDao.getDispatch("disp-kyoto")?.status)
        assertEquals(ProactiveDispatchStatus.UNREAD.wireValue, mindDao.getDispatch("disp-kotlin")?.status)

        // 验证 30 天 TTL 墓碑命中与到期自动失效。
        assertTrue(MindVaultRepository.isSuppressed(appContext, queryOrTopic = "京都", nowMs = nowMs + 1_000L))
        assertTrue(MindVaultRepository.isSuppressed(appContext, topicKey = "kyoto-trip", nowMs = nowMs + 1_000L))
        assertTrue(MindVaultRepository.isSuppressed(appContext, sourceRef = "notif:booking-99", nowMs = nowMs + 1_000L))
        assertFalse(
            MindVaultRepository.isSuppressed(
                appContext,
                queryOrTopic = "京都",
                topicKey = "kyoto-trip",
                sourceRef = "notif:booking-99",
                nowMs = nowMs + MindVaultRepository.TOMBSTONE_TTL_MS + 1L,
            ),
        )

        // 验证数据库墓碑表零明文落盘（仅存 64 位十六进制 SHA-256 摘要与固定枚举作用域）。
        EtaDatabase.get(appContext).openHelper.readableDatabase
            .query("SELECT fingerprint_sha256, scope FROM mind_suppression_tombstones")
            .use { cursor ->
                assertTrue(cursor.count >= 4)
                val sha256Hex = Regex("^[0-9a-f]{64}$")
                while (cursor.moveToNext()) {
                    val hash = cursor.getString(0)
                    val scope = cursor.getString(1)
                    assertTrue(sha256Hex.matches(hash))
                    assertFalse(hash.contains("京都"))
                    assertFalse(hash.contains("kyoto", ignoreCase = true))
                    assertFalse(scope.contains("京都"))
                    assertFalse(scope.contains("kyoto", ignoreCase = true))
                }
            }
    }
}
