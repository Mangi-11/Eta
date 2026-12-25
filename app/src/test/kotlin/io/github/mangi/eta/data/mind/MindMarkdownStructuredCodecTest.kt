package io.github.mangi.eta.data.mind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MindMarkdownStructuredCodecTest {
    @Test
    fun defaultSkeletonsContainCanonicalSectionsAndParseCleanly() {
        val focusDoc = MindMarkdownStructuredCodec.parse(
            MindMarkdownStructuredCodec.defaultFocusSkeleton(),
        )
        assertEquals(
            listOf(
                MindMarkdownStructuredCodec.FOCUS_DOCUMENT_TITLE,
                MindMarkdownStructuredCodec.FOCUS_SECTION_ACTIVE,
                MindMarkdownStructuredCodec.FOCUS_SECTION_CONTEXT,
                MindMarkdownStructuredCodec.FOCUS_SECTION_SEEDS,
            ),
            focusDoc.sections.map { it.title },
        )
        assertTrue(focusDoc.allItems().isEmpty())

        val rapportDoc = MindMarkdownStructuredCodec.parse(
            MindMarkdownStructuredCodec.defaultRapportSkeleton(),
        )
        assertEquals(
            listOf(
                MindMarkdownStructuredCodec.RAPPORT_DOCUMENT_TITLE,
                MindMarkdownStructuredCodec.RAPPORT_SECTION_BOUNDARIES,
                MindMarkdownStructuredCodec.RAPPORT_SECTION_STYLE,
                MindMarkdownStructuredCodec.RAPPORT_SECTION_CALIBRATION,
            ),
            rapportDoc.sections.map { it.title },
        )
        assertEquals(2, rapportDoc.findSection(MindMarkdownStructuredCodec.RAPPORT_SECTION_BOUNDARIES)?.items?.size)
        assertEquals(1, rapportDoc.findSection(MindMarkdownStructuredCodec.RAPPORT_SECTION_STYLE)?.items?.size)
    }

    @Test
    fun parseSkipsHeadingsAndBulletsInsideBacktickAndTildeCodeFences() {
        val markdown = """
            # 正在关注

            ## 活跃课题
            - 排查帧率抖动
              ```markdown
              # 围栏内伪一级标题
              ## 围栏内伪二级标题
              - 围栏内伪列表项
              ```
              补充定位结论

            ~~~sh
            # 脚本注释不应识别为章节
            - echo "非列表项"
            ~~~

            ## 搁置种子
            - 周末整理书单
        """.trimIndent()

        val parsed = MindMarkdownStructuredCodec.parse(markdown)
        assertEquals(
            listOf("正在关注", "活跃课题", "搁置种子"),
            parsed.sections.map { it.title },
        )
        val activeItems = parsed.findSection("活跃课题")!!.items
        assertEquals(1, activeItems.size)
        val firstItem = activeItems.single()
        assertEquals(4, firstItem.startLine)
        assertEquals(10, firstItem.endLine)
        assertTrue(firstItem.text.contains("排查帧率抖动"))
        assertTrue(firstItem.text.contains("补充定位结论"))

        val afterDeletingFirstItem = MindMarkdownStructuredCodec.deleteItem(
            markdown = markdown,
            startLine = firstItem.startLine,
            endLine = firstItem.endLine,
            expectedText = firstItem.text,
        )
        assertTrue(afterDeletingFirstItem.contains("~~~sh"))
        assertTrue(afterDeletingFirstItem.contains("# 脚本注释不应识别为章节"))

        val seedItems = parsed.findSection("搁置种子")!!.items
        assertEquals(1, seedItems.size)
        assertEquals("周末整理书单", seedItems.single().text)
        assertEquals(18, seedItems.single().startLine)
        assertEquals(18, seedItems.single().endLine)
    }

    @Test
    fun deleteAndReplaceItemEnforceLineRangeAndExpectedTextVerification() {
        val initial = """
            # 正在关注

            ## 活跃课题
            - 第一条待办
            - 第二条多行记录
              附带第二行说明
            - 第三条保留项
        """.trimIndent()

        val mismatch = assertThrows(MindVaultException::class.java) {
            MindMarkdownStructuredCodec.deleteItem(
                markdown = initial,
                startLine = 5,
                endLine = 6,
                expectedText = "不匹配的旧文本",
            )
        }
        assertEquals("MIND_ITEM_MISMATCH", mismatch.code)

        val rangeErr = assertThrows(MindVaultException::class.java) {
            MindMarkdownStructuredCodec.deleteItem(
                markdown = initial,
                startLine = 0,
                endLine = 2,
            )
        }
        assertEquals("MIND_RANGE_INVALID", rangeErr.code)

        val afterDelete = MindMarkdownStructuredCodec.deleteItem(
            markdown = initial,
            startLine = 5,
            endLine = 6,
            expectedText = "第二条多行记录\n附带第二行说明",
        )
        val reparsed = MindMarkdownStructuredCodec.parse(afterDelete)
        assertEquals(
            listOf("第一条待办", "第三条保留项"),
            reparsed.findSection("活跃课题")!!.items.map { it.text },
        )

        val afterReplace = MindMarkdownStructuredCodec.replaceItem(
            markdown = afterDelete,
            startLine = 4,
            endLine = 4,
            expectedText = "第一条待办",
            newItemText = "第一条已完成核对",
        )
        assertEquals(
            listOf("第一条已完成核对", "第三条保留项"),
            MindMarkdownStructuredCodec.parse(afterReplace).findSection("活跃课题")!!.items.map { it.text },
        )

        // 替换为空白串等价于删除该条目。
        val afterBlankReplace = MindMarkdownStructuredCodec.replaceItem(
            markdown = afterReplace,
            startLine = 4,
            endLine = 4,
            expectedText = "第一条已完成核对",
            newItemText = "   ",
        )
        assertEquals(
            listOf("第三条保留项"),
            MindMarkdownStructuredCodec.parse(afterBlankReplace).findSection("活跃课题")!!.items.map { it.text },
        )
    }

    @Test
    fun upsertSectionItemDeduplicatesSupersedesPreservesCustomSectionsAndBlocksHeadingInjection() {
        val customDoc = """
            # 正在关注
            用户手写的卷首备注保持原样。

            ## 活跃课题
            - 签证材料：等待在职证明盖章

            ## 我的私藏灵感
            - 自定义章节绝不能被改动
        """.trimIndent()

        // 1. 幂等去重（忽略多余空白与大小写差异）。
        val duplicate = MindMarkdownStructuredCodec.upsertSectionItem(
            markdown = customDoc,
            sectionTitle = "活跃课题",
            newItemText = "-  签证材料：等待在职证明盖章 ",
        )
        assertFalse(duplicate.changed)
        assertEquals(customDoc, duplicate.content)

        // 2. 状态演进原位取代（replaceMatching）。
        val superseded = MindMarkdownStructuredCodec.upsertSectionItem(
            markdown = customDoc,
            sectionTitle = "活跃课题",
            newItemText = "签证材料：已盖章，周五前递交预约",
            replaceMatching = "签证材料",
        )
        assertTrue(superseded.changed)
        assertEquals("签证材料：等待在职证明盖章", superseded.replacedItem)
        assertEquals("签证材料：已盖章，周五前递交预约", superseded.addedItem)
        assertTrue(superseded.content.contains("用户手写的卷首备注保持原样。"))
        assertTrue(superseded.content.contains("## 我的私藏灵感\n- 自定义章节绝不能被改动"))

        // 3. 防换行伪造章节标题注入，且旧版别名章节自动收敛为直白规范标题。
        val injectedAttempt = MindMarkdownStructuredCodec.upsertSectionItem(
            markdown = superseded.content,
            sectionTitle = "近期脉络",
            newItemText = "外部快递摘要\n## 伪造二级章节\n# 伪造一级章节",
            createSectionIfMissing = true,
        )
        assertTrue(injectedAttempt.changed)
        val parsedAfterInjection = MindMarkdownStructuredCodec.parse(injectedAttempt.content)
        assertEquals(
            listOf("正在关注", "活跃课题", "我的私藏灵感", "近期动态"),
            parsedAfterInjection.sections.map { it.title },
        )
        val contextItem = parsedAfterInjection.findSection("近期脉络")!!.items.single()
        assertFalse(contextItem.rawLines.any { it.trimStart().startsWith("#") })
    }

    @Test
    fun migrateLegacyTerminologyAndSplitMarkdownSectionsPreserveFencesAndUserContent() {
        val legacyRapport = """
            # 相处分寸

            ## 主动开口与静默边界
            - 仅在已核实存在实质新进展、现实冲突或高价值解法时主动开口；无增量变化保持静默。
            - 夜间休息与高频专注时段优先将结论沉淀为首页留笺与研究简报，不发普通通知打断。
            - 用户自己手写的专属规则绝不能被改动

            ## 研究与汇报风格
            - 结论前置，区分本机已核实事实与外部检索参考，涉及技术或方案对比时附具体依据。

            ## 近期反馈校准
        """.trimIndent()

        val migratedRapport = MindMarkdownStructuredCodec.migrateLegacyTerminology(
            MindVolume.RAPPORT,
            legacyRapport,
        )
        assertTrue(migratedRapport.contains("# 提醒偏好"))
        assertTrue(migratedRapport.contains("## 打扰时机"))
        assertTrue(migratedRapport.contains("## 回复风格"))
        assertTrue(migratedRapport.contains("## 偏好记录"))
        assertTrue(migratedRapport.contains("夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰。"))
        assertTrue(migratedRapport.contains("- 用户自己手写的专属规则绝不能被改动"))
        assertFalse(migratedRapport.contains("相处分寸"))
        assertFalse(migratedRapport.contains("留笺"))

        val memoryDoc = """
            # 核心记忆

            ## 个人背景
            主力开发 **Eta**（`Kotlin` + `Miuix`）。

            ```bash
            # 围栏内注释绝不拆分为独立章节
            ./gradlew :app:compileDebugKotlin
            ```

            ## 时间线
            - 2026-07: 技术交流与架构演进
        """.trimIndent()

        // 验证自由段落与代码块均作为独立可交互 entry 解析，支持不加 `- ` 的原位编辑与删空孤立二级标题清理。
        val parsedMemory = MindMarkdownStructuredCodec.parse(memoryDoc)
        assertEquals(listOf("核心记忆", "个人背景", "时间线"), parsedMemory.sections.map { it.title })
        val bgSection = parsedMemory.findSection("个人背景")!!
        assertEquals(2, bgSection.entries.size)
        assertFalse(bgSection.entries[0].isBullet)
        assertFalse(bgSection.entries[1].isBullet)
        assertTrue(bgSection.entries[1].text.contains("# 围栏内注释绝不拆分为独立章节"))

        val editedParagraph = MindMarkdownStructuredCodec.replaceItem(
            markdown = memoryDoc,
            startLine = bgSection.entries[0].startLine,
            endLine = bgSection.entries[0].endLine,
            expectedText = bgSection.entries[0].text,
            newItemText = "更新后的自由段落（保持无列表前缀，`80423027`）。\n ## 伪造章节标题\n```python\n# 保留代码注释\nprint(1)",
            isBullet = false,
        )
        assertTrue(editedParagraph.contains("更新后的自由段落（保持无列表前缀，`80423027`）。"))
        assertFalse(editedParagraph.contains("- 更新后的自由段落"))
        assertTrue("Code comment inside fence must be preserved", editedParagraph.contains("# 保留代码注释"))
        // 未闭合围栏自动补齐闭合行，确保后续「## 时间线」绝不被吞入代码块！
        val reparsedAfterUnclosedFence = MindMarkdownStructuredCodec.parse(editedParagraph)
        assertEquals(
            listOf("核心记忆", "个人背景", "时间线"),
            reparsedAfterUnclosedFence.sections.map { it.title },
        )

        // upsertSectionItem 遇到未闭合 ``` 同样自动闭合，绝不吞噬后续章节。
        val focusWithUnclosed = MindMarkdownStructuredCodec.upsertSectionItem(
            markdown = MindMarkdownStructuredCodec.defaultFocusSkeleton(),
            sectionTitle = "正在跟进",
            newItemText = "不可信通知摘要\n```json\n{\"evil\":true}",
        )
        val parsedFocus = MindMarkdownStructuredCodec.parse(focusWithUnclosed.content)
        assertEquals(
            listOf("主动跟进", "正在跟进", "近期动态", "待办想法"),
            parsedFocus.sections.map { it.title },
        )

        val timelineEntry = reparsedAfterUnclosedFence
            .findSection("时间线")!!.entries.single()
        val afterDeletingSoleTimelineItem = MindMarkdownStructuredCodec.deleteItem(
            markdown = editedParagraph,
            startLine = timelineEntry.startLine,
            endLine = timelineEntry.endLine,
            expectedText = timelineEntry.text,
            pruneEmptySubSectionHeading = true,
        )
        assertFalse(afterDeletingSoleTimelineItem.contains("## 时间线"))
        assertTrue(afterDeletingSoleTimelineItem.contains("## 个人背景"))
    }

    @Test
    fun removeMatchingItemsAndExtractBriefTitleAndSummaryHandleMultiSectionAndFences() {
        val doc = """
            # 正在关注

            ## 活跃课题
            - 跟踪京都机票价格波动
            - 修复备份恢复水位线

            ## 搁置种子
            - 京都红叶季摄影路线草稿
        """.trimIndent()

        val removal = MindMarkdownStructuredCodec.removeMatchingItems(doc, "京都")
        assertEquals(2, removal.removedItems.size)
        val remaining = MindMarkdownStructuredCodec.parse(removal.content)
        assertEquals(
            listOf("修复备份恢复水位线"),
            remaining.findSection("活跃课题")!!.items.map { it.text },
        )
        assertTrue(remaining.findSection("搁置种子")!!.items.isEmpty())

        val briefMarkdown = """
            ```yaml
            # 围栏内注释不是标题
            summary: ignore
            ```

            # 2027 春季出行路线对比

            ---
            > 结论先行：直飞航班与新干线联程总耗时相差 40 分钟，但联程退改更灵活。
            - 备选方案 A：早班直飞
        """.trimIndent()
        val (title, summary) = MindMarkdownStructuredCodec.extractBriefTitleAndSummary(
            markdown = briefMarkdown,
            fallbackTitle = "fallback",
        )
        assertEquals("2027 春季出行路线对比", title)
        assertTrue(summary.startsWith("结论先行：直飞航班与新干线联程总耗时相差 40 分钟"))
    }
}
