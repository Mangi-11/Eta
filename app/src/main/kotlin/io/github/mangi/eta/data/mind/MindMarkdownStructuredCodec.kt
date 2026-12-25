package io.github.mangi.eta.data.mind

/**
 * 面向透明心智卷宗的纯函数 Markdown 结构化编解码器。
 *
 * 严格跳过围栏代码块（``` 与 ~~~），解析 `# / ##` 章节标题与 `- ` 列表条目（保留 1 起始精确行号），
 * 支持按行号与原文校验删除/替换单条、向指定章节受控合入或原位取代条目，绝不破坏用户自定义章节与排版。
 */
internal object MindMarkdownStructuredCodec {
    const val MEMORY_SECTION_CORE = "核心记忆"

    const val FOCUS_DOCUMENT_TITLE = "主动跟进"
    const val FOCUS_SECTION_ACTIVE = "正在跟进"
    const val FOCUS_SECTION_CONTEXT = "近期动态"
    const val FOCUS_SECTION_SEEDS = "待办想法"

    const val RAPPORT_DOCUMENT_TITLE = "提醒偏好"
    const val RAPPORT_SECTION_BOUNDARIES = "打扰时机"
    const val RAPPORT_SECTION_STYLE = "回复风格"
    const val RAPPORT_SECTION_CALIBRATION = "偏好记录"

    private val LEGACY_HEADING_ALIASES: Map<String, String> = mapOf(
        "正在关注" to FOCUS_DOCUMENT_TITLE,
        "活跃课题" to FOCUS_SECTION_ACTIVE,
        "关注事项" to FOCUS_SECTION_ACTIVE,
        "近期脉络" to FOCUS_SECTION_CONTEXT,
        "搁置种子" to FOCUS_SECTION_SEEDS,
        "搁置想法" to FOCUS_SECTION_SEEDS,
        "相处分寸" to RAPPORT_DOCUMENT_TITLE,
        "主动开口与静默边界" to RAPPORT_SECTION_BOUNDARIES,
        "研究与汇报风格" to RAPPORT_SECTION_STYLE,
        "近期反馈校准" to RAPPORT_SECTION_CALIBRATION,
    )

    private val LEGACY_DEFAULT_RAPPORT_LINES: Map<String, String> = mapOf(
        "- 仅在已核实存在实质新进展、现实冲突或高价值解法时主动开口；无增量变化保持静默。" to
            "- 有新进展、时间冲突或实用发现时再主动提醒，平时保持安静。",
        "- 夜间休息与高频专注时段优先将结论沉淀为首页留笺与研究简报，不发普通通知打断。" to
            "- 夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰。",
        "- 结论前置，区分本机已核实事实与外部检索参考，涉及技术或方案对比时附具体依据。" to
            "- 直接先说结论，区分已确认的事实和网上的参考信息，对比方案时附上依据。",
    )

    fun canonicalizeSectionTitle(raw: String): String {
        val normalized = normalizeHeadingTitle(raw)
        return LEGACY_HEADING_ALIASES[normalized] ?: normalized
    }

    val FOCUS_CANONICAL_SECTIONS: List<String> = listOf(
        FOCUS_SECTION_ACTIVE,
        FOCUS_SECTION_CONTEXT,
        FOCUS_SECTION_SEEDS,
    )

    val RAPPORT_CANONICAL_SECTIONS: List<String> = listOf(
        RAPPORT_SECTION_BOUNDARIES,
        RAPPORT_SECTION_STYLE,
        RAPPORT_SECTION_CALIBRATION,
    )

    data class MindSectionItem(
        val sectionTitle: String,
        val headingLevel: Int,
        /** 去掉首行列表前缀并规范化后的单条文本。 */
        val text: String,
        /** 原始文件中的完整行切片（含续行或内嵌代码围栏）。 */
        val rawLines: List<String>,
        /** 1 起始起始行号（含）。 */
        val startLine: Int,
        /** 1 起始结束行号（含）。 */
        val endLine: Int,
    )

    /**
     * 章节内的有序交互单元：既包含 `- ` 列表项（[isBullet] = true），也包含自由段落、代码块、引用或表格（[isBullet] = false），
     * 均保留精确 1 起始行区间以支持逐条点击编辑与逐条删除。
     */
    data class MindSectionEntry(
        val sectionTitle: String,
        val headingLevel: Int,
        val isBullet: Boolean,
        val text: String,
        val rawLines: List<String>,
        val startLine: Int,
        val endLine: Int,
    )

    data class MindMarkdownSection(
        val level: Int,
        val title: String,
        /** 标题所在行号（1 起始；文件头无标题引导段为 0）。 */
        val headingLine: Int,
        val startLine: Int,
        val endLine: Int,
        val items: List<MindSectionItem>,
        val entries: List<MindSectionEntry> = emptyList(),
    )

    data class StructuredMindDocument(
        val rawContent: String,
        val lines: List<String>,
        val sections: List<MindMarkdownSection>,
    ) {
        fun findSection(title: String, level: Int? = null): MindMarkdownSection? {
            val normalizedTarget = canonicalizeSectionTitle(title)
            return sections.firstOrNull { section ->
                (level == null || section.level == level) &&
                    canonicalizeSectionTitle(section.title).equals(normalizedTarget, ignoreCase = true)
            }
        }

        fun allItems(): List<MindSectionItem> = sections.flatMap { it.items }
    }

    data class SectionPatchResult(
        val content: String,
        val changed: Boolean,
        val addedItem: String? = null,
        val replacedItem: String? = null,
    )

    data class BulkRemoveResult(
        val content: String,
        val removedItems: List<MindSectionItem>,
    )

    /**
     * 剥离条目首尾结构装饰（前导 `- ` / `* ` 与末尾 `[至 MM-dd]` / `【至 YYYY-MM-DD】` 过期标签），
     * 用于级联遗忘跨卷匹配与抑制墓碑归一化。
     */
    fun stripItemDecorations(raw: String): String {
        val withoutBullet = stripLeadingBullet(raw.trim())
        return withoutBullet.replace(TRAILING_FADE_TAG_REGEX, "").trim()
    }

    fun defaultFocusSkeleton(): String = buildString {
        appendLine("# $FOCUS_DOCUMENT_TITLE")
        appendLine()
        appendLine("## $FOCUS_SECTION_ACTIVE")
        appendLine()
        appendLine("## $FOCUS_SECTION_CONTEXT")
        appendLine()
        append("## $FOCUS_SECTION_SEEDS")
    }

    fun defaultRapportSkeleton(): String = buildString {
        appendLine("# $RAPPORT_DOCUMENT_TITLE")
        appendLine()
        appendLine("## $RAPPORT_SECTION_BOUNDARIES")
        appendLine("- 有新进展、时间冲突或实用发现时再主动提醒，平时保持安静。")
        appendLine("- 夜间休息或忙碌时先放在首页卡片里，不发系统通知打扰。")
        appendLine()
        appendLine("## $RAPPORT_SECTION_STYLE")
        appendLine("- 直接先说结论，区分已确认的事实和网上的参考信息，对比方案时附上依据。")
        appendLine()
        append("## $RAPPORT_SECTION_CALIBRATION")
    }

    /**
     * 无感升级已落盘的早期章节标题与未修改过的默认偏好文案，跳过代码块围栏，绝不触碰用户自定义正文。
     */
    fun migrateLegacyTerminology(volume: MindVolume, markdown: String): String {
        if (volume == MindVolume.MEMORY || markdown.isEmpty()) return markdown
        val normalized = normalizeLineEndings(markdown)
        val lines = normalized.split('\n')
        var fence: FenceState? = null
        var changed = false
        val migratedLines = lines.map { line ->
            val currentFence = fence
            if (currentFence != null) {
                if (isClosingFence(line, currentFence)) fence = null
                return@map line
            }
            val opening = detectOpeningFence(line)
            if (opening != null) {
                fence = opening
                return@map line
            }
            val heading = parseHeading(line)
            if (heading != null) {
                val mappedTitle = LEGACY_HEADING_ALIASES[heading.second]
                if (mappedTitle != null && mappedTitle != heading.second) {
                    changed = true
                    return@map "${"#".repeat(heading.first)} $mappedTitle"
                }
            }
            if (volume == MindVolume.RAPPORT) {
                val replacedBullet = LEGACY_DEFAULT_RAPPORT_LINES[line.trim()]
                if (replacedBullet != null) {
                    changed = true
                    return@map replacedBullet
                }
            }
            line
        }
        return if (changed) migratedLines.joinToString("\n") else markdown
    }

    fun defaultSkeleton(volume: MindVolume): String = when (volume) {
        MindVolume.MEMORY -> ""
        MindVolume.FOCUS -> defaultFocusSkeleton()
        MindVolume.RAPPORT -> defaultRapportSkeleton()
    }

    /**
     * 解析 Markdown 的一级/二级章节与 `- ` 条目，严格忽略围栏代码块内的伪标题与伪列表。
     */
    fun parse(markdown: String): StructuredMindDocument {
        if (markdown.isEmpty()) {
            return StructuredMindDocument(rawContent = "", lines = emptyList(), sections = emptyList())
        }
        val normalized = normalizeLineEndings(markdown)
        val lines = normalized.split('\n')
        val sections = mutableListOf<MutableSection>()
        var currentSection: MutableSection? = null
        var activeItem: MutableItem? = null
        var activeFreeform: MutableItem? = null
        var fence: FenceState? = null

        fun flushFreeform() {
            val block = activeFreeform ?: return
            activeFreeform = null
            while (block.rawLines.isNotEmpty() && block.rawLines.last().isBlank()) {
                block.rawLines.removeAt(block.rawLines.lastIndex)
                block.endLine -= 1
            }
            if (block.rawLines.none { it.isNotBlank() }) return
            val sec = currentSection ?: MutableSection(
                level = 0,
                title = "",
                headingLine = 0,
                startLine = block.startLine,
                endLine = block.endLine,
            ).also(sections::add).also { currentSection = it }
            val rawCopy = block.rawLines.toList()
            sec.entries += MindSectionEntry(
                sectionTitle = sec.title,
                headingLevel = sec.level,
                isBullet = false,
                text = rawCopy.joinToString("\n").trim(),
                rawLines = rawCopy,
                startLine = block.startLine,
                endLine = block.endLine,
            )
        }

        fun flushItem() {
            val item = activeItem ?: return
            activeItem = null
            // 回退条目尾部吞入的纯空行，避免删除单条时连带吞掉章节之间的留白。
            while (item.rawLines.size > 1 && item.rawLines.last().isBlank()) {
                item.rawLines.removeAt(item.rawLines.lastIndex)
                item.endLine -= 1
            }
            val sec = currentSection ?: MutableSection(
                level = 0,
                title = "",
                headingLine = 0,
                startLine = item.startLine,
                endLine = item.endLine,
            ).also(sections::add).also { currentSection = it }
            val itemText = extractItemText(item.rawLines)
            val rawCopy = item.rawLines.toList()
            sec.items += MindSectionItem(
                sectionTitle = sec.title,
                headingLevel = sec.level,
                text = itemText,
                rawLines = rawCopy,
                startLine = item.startLine,
                endLine = item.endLine,
            )
            sec.entries += MindSectionEntry(
                sectionTitle = sec.title,
                headingLevel = sec.level,
                isBullet = true,
                text = itemText,
                rawLines = rawCopy,
                startLine = item.startLine,
                endLine = item.endLine,
            )
        }

        lines.forEachIndexed { idx, line ->
            val lineNumber = idx + 1
            val currentFence = fence
            if (currentFence != null) {
                if (isClosingFence(line, currentFence)) {
                    fence = null
                }
                if (activeItem != null) {
                    activeItem!!.rawLines += line
                    activeItem!!.endLine = lineNumber
                } else {
                    val block = activeFreeform ?: MutableItem(
                        startLine = lineNumber,
                        endLine = lineNumber,
                        rawLines = mutableListOf(),
                    ).also { activeFreeform = it }
                    block.rawLines += line
                    block.endLine = lineNumber
                }
                currentSection?.endLine = lineNumber
                return@forEachIndexed
            }

            val openingFence = detectOpeningFence(line)
            if (openingFence != null) {
                if (activeItem != null && !line.startsWith("  ") && !line.startsWith("\t")) {
                    flushItem()
                }
                fence = openingFence
                ensureSectionForLine(currentSection, sections, lineNumber).also { currentSection = it }
                if (activeItem != null) {
                    activeItem!!.rawLines += line
                    activeItem!!.endLine = lineNumber
                } else {
                    val block = activeFreeform ?: MutableItem(
                        startLine = lineNumber,
                        endLine = lineNumber,
                        rawLines = mutableListOf(),
                    ).also { activeFreeform = it }
                    block.rawLines += line
                    block.endLine = lineNumber
                }
                return@forEachIndexed
            }

            val heading = parseHeading(line)
            if (heading != null) {
                flushItem()
                flushFreeform()
                currentSection?.endLine = (lineNumber - 1).coerceAtLeast(currentSection!!.startLine)
                currentSection = MutableSection(
                    level = heading.first,
                    title = heading.second,
                    headingLine = lineNumber,
                    startLine = lineNumber,
                    endLine = lineNumber,
                ).also(sections::add)
                return@forEachIndexed
            }

            val bulletMatch = TOP_LEVEL_BULLET_REGEX.matchEntire(line)
            if (bulletMatch != null) {
                flushItem()
                flushFreeform()
                val sec = ensureSectionForLine(currentSection, sections, lineNumber).also { currentSection = it }
                activeItem = MutableItem(
                    startLine = lineNumber,
                    endLine = lineNumber,
                    rawLines = mutableListOf(line),
                )
                sec.endLine = lineNumber
                return@forEachIndexed
            }

            val item = activeItem
            if (item != null) {
                if (SUB_HEADING_REGEX.matches(line)) {
                    flushItem()
                } else if (line.isBlank() || line.startsWith("  ") || line.startsWith("\t")) {
                    item.rawLines += line
                    item.endLine = lineNumber
                    ensureSectionForLine(currentSection, sections, lineNumber).also { currentSection = it }
                    return@forEachIndexed
                } else {
                    flushItem()
                }
            }

            ensureSectionForLine(currentSection, sections, lineNumber).also { currentSection = it }
            if (line.isBlank()) {
                val block = activeFreeform
                if (block != null) {
                    if (block.rawLines.all { it.isBlank() || SUB_HEADING_REGEX.matches(it) }) {
                        block.rawLines += line
                        block.endLine = lineNumber
                    } else {
                        flushFreeform()
                    }
                }
            } else {
                if (SUB_HEADING_REGEX.matches(line) &&
                    activeFreeform != null &&
                    activeFreeform!!.rawLines.any { it.isNotBlank() && !SUB_HEADING_REGEX.matches(it) }
                ) {
                    flushFreeform()
                }
                val block = activeFreeform
                if (block == null) {
                    activeFreeform = MutableItem(
                        startLine = lineNumber,
                        endLine = lineNumber,
                        rawLines = mutableListOf(line),
                    )
                } else {
                    block.rawLines += line
                    block.endLine = lineNumber
                }
            }
        }

        flushItem()
        flushFreeform()
        if (sections.isNotEmpty()) {
            sections.last().endLine = lines.size
        }

        return StructuredMindDocument(
            rawContent = normalized,
            lines = lines,
            sections = sections.map { sec ->
                MindMarkdownSection(
                    level = sec.level,
                    title = sec.title,
                    headingLine = sec.headingLine,
                    startLine = sec.startLine,
                    endLine = sec.endLine,
                    items = sec.items.toList(),
                    entries = sec.entries.toList(),
                )
            },
        )
    }

    /**
     * 按精确行区间与可选原文校验删除单个条目或段落块，自动收敛删除处多余的连续空行。
     * 当 [pruneEmptySubSectionHeading] 为 true 且该二级章节内唯一条目被删空时，同步清理孤立的空二级标题。
     */
    fun deleteItem(
        markdown: String,
        startLine: Int,
        endLine: Int = startLine,
        expectedText: String? = null,
        pruneEmptySubSectionHeading: Boolean = false,
    ): String {
        val doc = parse(markdown)
        validateLineRange(doc.lines, startLine, endLine)
        verifyExpectedSlice(doc, startLine, endLine, expectedText)
        val owningSection = if (pruneEmptySubSectionHeading) {
            doc.sections.firstOrNull { sec ->
                sec.level >= 2 &&
                    sec.headingLine > 0 &&
                    startLine > sec.headingLine &&
                    endLine <= sec.endLine &&
                    sec.entries.size == 1 &&
                    sec.entries.single().let { it.startLine == startLine && it.endLine == endLine }
            }
        } else {
            null
        }
        val deleteFromIndex = (owningSection?.headingLine ?: startLine) - 1
        val updated = doc.lines.toMutableList()
        updated.subList(deleteFromIndex, endLine).clear()
        return collapseExcessBlankLinesAround(updated, (deleteFromIndex - 1).coerceAtLeast(0))
    }

    /**
     * 按精确行区间与可选原文校验替换单个条目或自由段落；`newItemText` 为空白时等价于删除。
     */
    fun replaceItem(
        markdown: String,
        startLine: Int,
        endLine: Int = startLine,
        expectedText: String? = null,
        newItemText: String,
        isBullet: Boolean = true,
    ): String {
        val trimmedNew = newItemText.trim()
        if (trimmedNew.isEmpty()) {
            return deleteItem(markdown, startLine, endLine, expectedText)
        }
        val doc = parse(markdown)
        validateLineRange(doc.lines, startLine, endLine)
        verifyExpectedSlice(doc, startLine, endLine, expectedText)
        val formattedLines = if (isBullet) {
            formatBulletLines(trimmedNew)
        } else {
            formatFreeformLines(trimmedNew)
        }
        val updated = doc.lines.toMutableList()
        updated.subList(startLine - 1, endLine).clear()
        updated.addAll(startLine - 1, formattedLines)
        return updated.joinToString("\n")
    }

    /**
     * 向指定章节（默认 `## <sectionTitle>`）受控合入或原位取代条目，保留全部其他用户章节与排版。
     *
     * - 若同章节内已存在语义一致的完全相同条目，保持幂等不重复追加；
     * - 若指定 [replaceMatching] 且该章节命中匹配条目，则在原行区间直接替换（状态演进 Supersede）；
     * - 若章节不存在且 [createSectionIfMissing] 为 true，则在文档末尾干净补齐该章节。
     */
    fun upsertSectionItem(
        markdown: String,
        sectionTitle: String,
        newItemText: String,
        replaceMatching: String? = null,
        headingLevel: Int = 2,
        createSectionIfMissing: Boolean = true,
    ): SectionPatchResult {
        require(headingLevel in 1..2) { "headingLevel 仅支持 1 或 2" }
        val cleanTitle = normalizeHeadingTitle(sectionTitle)
        require(cleanTitle.isNotEmpty()) { "sectionTitle 不能为空" }
        val cleanItem = stripLeadingBullet(newItemText.trim())
        if (cleanItem.isEmpty()) {
            return SectionPatchResult(content = normalizeLineEndings(markdown), changed = false)
        }

        val doc = parse(markdown)
        val formattedLines = formatBulletLines(cleanItem)
        val normalizedNewText = extractItemText(formattedLines)
        val section = doc.findSection(cleanTitle, level = headingLevel) ?: doc.findSection(cleanTitle)

        if (section != null) {
            // 1. 若提供了状态演进匹配键，优先在同一章节内原位取代旧条目。
            val matchNeedle = replaceMatching?.trim()?.takeIf { it.isNotEmpty() }
            if (matchNeedle != null) {
                val target = section.items.firstOrNull { candidate ->
                    candidate.text.contains(matchNeedle, ignoreCase = true)
                }
                if (target != null) {
                    if (normalizeForDedup(target.text) == normalizeForDedup(normalizedNewText)) {
                        return SectionPatchResult(content = doc.rawContent, changed = false)
                    }
                    val updated = doc.lines.toMutableList()
                    updated.subList(target.startLine - 1, target.endLine).clear()
                    updated.addAll(target.startLine - 1, formattedLines)
                    return SectionPatchResult(
                        content = updated.joinToString("\n"),
                        changed = true,
                        addedItem = normalizedNewText,
                        replacedItem = target.text,
                    )
                }
            }

            // 2. 幂等去重：同一章节内已有相同条目则跳过。
            val duplicate = section.items.any { candidate ->
                normalizeForDedup(candidate.text) == normalizeForDedup(normalizedNewText)
            }
            if (duplicate) {
                return SectionPatchResult(content = doc.rawContent, changed = false)
            }

            // 3. 插入到该章节最后一个条目或段落之后；若章节为空则紧随标题之后插入。
            val updated = doc.lines.toMutableList()
            val insertIndex: Int
            val linesToInsert: List<String>
            when {
                section.items.isNotEmpty() -> {
                    insertIndex = section.items.last().endLine
                    linesToInsert = formattedLines
                }
                section.entries.isNotEmpty() -> {
                    insertIndex = section.entries.last().endLine
                    linesToInsert = listOf("") + formattedLines
                }
                else -> {
                    insertIndex = section.headingLine
                    linesToInsert = formattedLines
                }
            }
            updated.addAll(insertIndex, linesToInsert)
            return SectionPatchResult(
                content = collapseExcessBlankLinesAround(updated, (insertIndex - 1).coerceAtLeast(0)),
                changed = true,
                addedItem = normalizedNewText,
            )
        }

        if (!createSectionIfMissing) {
            return SectionPatchResult(content = doc.rawContent, changed = false)
        }

        val prefixHashes = "#".repeat(headingLevel)
        val resolvedHeadingTitle = canonicalizeSectionTitle(cleanTitle)
        val appended = buildString {
            val base = doc.rawContent.trimEnd('\n')
            if (base.isNotEmpty()) {
                append(base)
                append("\n\n")
            }
            append(prefixHashes).append(' ').append(resolvedHeadingTitle).append('\n')
            append(formattedLines.joinToString("\n"))
        }
        return SectionPatchResult(
            content = appended,
            changed = true,
            addedItem = normalizedNewText,
        )
    }

    /**
     * 批量移除所有命中 [query] 的列表条目与自由段落块（自动跳过代码块围栏，保留无关章节与条目）。
     */
    fun removeMatchingItems(
        markdown: String,
        query: String,
        pruneEmptySubSections: Boolean = false,
    ): BulkRemoveResult {
        val needle = query.trim()
        if (needle.isEmpty() || markdown.isBlank()) {
            return BulkRemoveResult(content = normalizeLineEndings(markdown), removedItems = emptyList())
        }
        val strippedNeedle = stripItemDecorations(needle)
        val doc = parse(markdown)
        val matchedRanges = mutableListOf<IntRange>()
        val removedItems = mutableListOf<MindSectionItem>()

        for (section in doc.sections) {
            val matchedInSection = section.entries.filter { entry ->
                entry.text.contains(needle, ignoreCase = true) ||
                    (strippedNeedle.isNotEmpty() &&
                        stripItemDecorations(entry.text).contains(strippedNeedle, ignoreCase = true))
            }
            if (matchedInSection.isEmpty()) continue
            matchedInSection.forEach { entry ->
                matchedRanges += entry.startLine..entry.endLine
                removedItems += MindSectionItem(
                    sectionTitle = entry.sectionTitle,
                    headingLevel = entry.headingLevel,
                    text = entry.text,
                    rawLines = entry.rawLines,
                    startLine = entry.startLine,
                    endLine = entry.endLine,
                )
            }
            if (pruneEmptySubSections &&
                section.level >= 2 &&
                section.headingLine > 0 &&
                matchedInSection.size == section.entries.size
            ) {
                matchedRanges += section.headingLine..section.headingLine
            }
        }

        if (removedItems.isEmpty()) {
            return BulkRemoveResult(content = doc.rawContent, removedItems = emptyList())
        }
        val updated = doc.lines.toMutableList()
        // 自底向上删除，确保前序条目的 1 起始行号不发生偏移。
        matchedRanges.sortedByDescending { it.first }.forEach { range ->
            updated.subList(range.first - 1, range.last).clear()
        }
        return BulkRemoveResult(
            content = normalizeBlankLineRuns(updated),
            removedItems = removedItems,
        )
    }

    /**
     * 从研究简报 Markdown 中提取主标题与首段摘要（跳过代码块围栏）。
     */
    fun extractBriefTitleAndSummary(
        markdown: String,
        fallbackTitle: String,
    ): Pair<String, String> {
        val normalized = normalizeLineEndings(markdown)
        val lines = normalized.split('\n')
        var fence: FenceState? = null
        var title: String? = null
        val summaryParts = mutableListOf<String>()

        for (line in lines) {
            val activeFence = fence
            if (activeFence != null) {
                if (isClosingFence(line, activeFence)) fence = null
                continue
            }
            val opening = detectOpeningFence(line)
            if (opening != null) {
                fence = opening
                continue
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed == "---") continue
            val heading = ANY_HEADING_REGEX.matchEntire(trimmed)
            if (heading != null) {
                if (title == null && heading.groupValues[1].length <= 2) {
                    title = heading.groupValues[2].trim().takeIf { it.isNotEmpty() }
                }
                continue
            }
            val cleanLine = stripLeadingBullet(trimmed.removePrefix(">").trim())
            if (cleanLine.isNotEmpty()) {
                summaryParts += cleanLine
                if (summaryParts.sumOf { it.length } >= MAX_BRIEF_SUMMARY_CHARS) break
            }
        }
        val resolvedTitle = (title ?: fallbackTitle).take(120)
        val resolvedSummary = summaryParts.joinToString(" ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .let { if (it.length <= MAX_BRIEF_SUMMARY_CHARS) it else it.take(MAX_BRIEF_SUMMARY_CHARS - 1) + "…" }
        return resolvedTitle to resolvedSummary
    }

    private fun validateLineRange(lines: List<String>, startLine: Int, endLine: Int) {
        if (lines.isEmpty() || startLine < 1 || endLine < startLine || endLine > lines.size) {
            throw MindVaultException(
                code = "MIND_RANGE_INVALID",
                message = "心智文档行范围无效，请刷新后重试",
            )
        }
    }

    private fun verifyExpectedSlice(
        doc: StructuredMindDocument,
        startLine: Int,
        endLine: Int,
        expectedText: String?,
    ) {
        val expected = expectedText?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val rawSlice = doc.lines.subList(startLine - 1, endLine)
        val sliceNormalized = extractItemText(rawSlice)
        val rawJoined = rawSlice.joinToString("\n").trim()
        val expectedNormalized = stripLeadingBullet(expected)
        val matches = sliceNormalized == expectedNormalized ||
            rawJoined == expected ||
            normalizeForDedup(sliceNormalized) == normalizeForDedup(expectedNormalized)
        if (!matches) {
            throw MindVaultException(
                code = "MIND_ITEM_MISMATCH",
                message = "目标条目内容已发生变化，请刷新后重试",
            )
        }
    }

    private fun formatBulletLines(rawItemText: String): List<String> {
        val clean = normalizeLineEndings(rawItemText).trim()
        val split = clean.split('\n')
        var fence: FenceState? = null
        val firstRaw = stripLeadingBullet(split.first().trim())
        val firstOpening = detectOpeningFence(firstRaw)
        val first = if (firstOpening != null) {
            fence = firstOpening
            firstRaw
        } else {
            sanitizeHeadingInjection(firstRaw, stripSubHeadings = true)
        }
        return buildList {
            add("- $first")
            for (index in 1 until split.size) {
                val continuation = split[index].trimEnd()
                val currentFence = fence
                if (currentFence != null) {
                    if (isClosingFence(continuation.trimStart(), currentFence)) {
                        fence = null
                    }
                    if (continuation.isEmpty()) {
                        add("")
                    } else {
                        add("  $continuation")
                    }
                } else if (continuation.isBlank()) {
                    add("")
                } else {
                    val trimmedStart = continuation.trimStart()
                    val opening = detectOpeningFence(trimmedStart)
                    if (opening != null) {
                        fence = opening
                        add("  $trimmedStart")
                    } else {
                        val safeContinuation = sanitizeHeadingInjection(trimmedStart, stripSubHeadings = true)
                        add("  $safeContinuation")
                    }
                }
            }
            val unclosedFence = fence
            if (unclosedFence != null) {
                add("  ${unclosedFence.char.toString().repeat(unclosedFence.length)}")
            }
        }
    }

    private fun formatFreeformLines(rawText: String): List<String> {
        val split = normalizeLineEndings(rawText).split('\n')
        var fence: FenceState? = null
        return buildList(split.size + 1) {
            for (line in split) {
                val currentFence = fence
                if (currentFence != null) {
                    if (isClosingFence(line, currentFence)) {
                        fence = null
                    }
                    add(line)
                } else {
                    val opening = detectOpeningFence(line)
                    if (opening != null) {
                        fence = opening
                        add(line)
                    } else {
                        add(sanitizeHeadingInjection(line, stripSubHeadings = false))
                    }
                }
            }
            val unclosedFence = fence
            if (unclosedFence != null) {
                add(unclosedFence.char.toString().repeat(unclosedFence.length))
            }
        }
    }

    /** 防止不可信摘要或单块编辑通过换行夹带 `# / ##` 伪造顶层新章节，同时保留代码块内注释。 */
    private fun sanitizeHeadingInjection(line: String, stripSubHeadings: Boolean = true): String {
        val regex = if (stripSubHeadings) LEADING_ANY_HEADING_REGEX else LEADING_TOP_HEADING_REGEX
        val match = regex.matchEntire(line) ?: return line
        return match.groupValues[1].trimStart()
    }

    private fun extractItemText(rawLines: List<String>): String {
        if (rawLines.isEmpty()) return ""
        val first = stripLeadingBullet(rawLines.first().trim())
        if (rawLines.size == 1) return first
        val rest = rawLines.drop(1).map { line ->
            when {
                line.startsWith("  ") -> line.removePrefix("  ")
                line.startsWith("\t") -> line.removePrefix("\t")
                else -> line.trimStart()
            }
        }
        return (listOf(first) + rest).joinToString("\n").trim()
    }

    private fun stripLeadingBullet(text: String): String {
        val match = TOP_LEVEL_BULLET_REGEX.matchEntire(text)
        return if (match != null) match.groupValues[1].trim() else text
    }

    private fun normalizeHeadingTitle(raw: String): String =
        raw.trim().trimStart('#').trim()

    private fun normalizeForDedup(text: String): String =
        text.trim().replace(WHITESPACE_REGEX, " ").lowercase()

    private fun normalizeLineEndings(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')

    private fun collapseExcessBlankLinesAround(lines: MutableList<String>, anchorIndex: Int): String {
        return normalizeBlankLineRuns(lines, anchorIndex)
    }

    private fun normalizeBlankLineRuns(lines: List<String>, @Suppress("UNUSED_PARAMETER") anchor: Int = 0): String {
        val output = ArrayList<String>(lines.size)
        var blankRun = 0
        var fence: FenceState? = null
        for (line in lines) {
            val currentFence = fence
            if (currentFence != null) {
                if (isClosingFence(line, currentFence)) {
                    fence = null
                }
                output += line
                blankRun = 0
                continue
            }
            val opening = detectOpeningFence(line)
            if (opening != null) {
                fence = opening
                output += line
                blankRun = 0
                continue
            }
            if (line.isBlank()) {
                blankRun++
                if (blankRun <= 1 && output.isNotEmpty()) {
                    output += ""
                }
            } else {
                blankRun = 0
                output += line
            }
        }
        while (output.isNotEmpty() && output.last().isBlank()) {
            output.removeAt(output.lastIndex)
        }
        return output.joinToString("\n")
    }

    private fun ensureSectionForLine(
        current: MutableSection?,
        sections: MutableList<MutableSection>,
        lineNumber: Int,
    ): MutableSection {
        if (current != null) {
            current.endLine = lineNumber
            return current
        }
        return MutableSection(
            level = 0,
            title = "",
            headingLine = 0,
            startLine = lineNumber,
            endLine = lineNumber,
        ).also(sections::add)
    }

    private fun parseHeading(line: String): Pair<Int, String>? {
        val match = H1_H2_HEADING_REGEX.matchEntire(line) ?: return null
        val level = match.groupValues[1].length
        val title = match.groupValues[2].trim().trimEnd('#').trim()
        if (title.isEmpty()) return null
        return level to title
    }

    private fun detectOpeningFence(line: String): FenceState? {
        val match = OPENING_FENCE_REGEX.matchEntire(line) ?: return null
        val fenceToken = match.groupValues[1]
        val info = match.groupValues[2]
        val ch = fenceToken[0]
        if (ch == '`' && '`' in info) return null
        return FenceState(char = ch, length = fenceToken.length)
    }

    private fun isClosingFence(line: String, fence: FenceState): Boolean {
        val trimmedStart = line.dropWhile { it == ' ' }.takeIf { line.length - it.length <= 3 } ?: return false
        var count = 0
        while (count < trimmedStart.length && trimmedStart[count] == fence.char) {
            count++
        }
        if (count < fence.length) return false
        return trimmedStart.substring(count).all { it == ' ' || it == '\t' }
    }

    private data class FenceState(
        val char: Char,
        val length: Int,
    )

    private class MutableSection(
        val level: Int,
        val title: String,
        val headingLine: Int,
        val startLine: Int,
        var endLine: Int,
        val items: MutableList<MindSectionItem> = mutableListOf(),
        val entries: MutableList<MindSectionEntry> = mutableListOf(),
    )

    private class MutableItem(
        val startLine: Int,
        var endLine: Int,
        val rawLines: MutableList<String>,
    )

    private const val MAX_BRIEF_SUMMARY_CHARS = 180
    private val H1_H2_HEADING_REGEX = Regex("^\\s{0,3}(#{1,2})\\s+(.+?)\\s*$")
    private val SUB_HEADING_REGEX = Regex("^\\s{0,3}#{3,6}\\s+.+$")
    private val ANY_HEADING_REGEX = Regex("^(#{1,6})\\s+(.+)$")
    private val LEADING_ANY_HEADING_REGEX = Regex("^\\s{0,3}#{1,6}\\s+(.+)$")
    private val LEADING_TOP_HEADING_REGEX = Regex("^\\s{0,3}#{1,2}\\s+(.+)$")
    private val TOP_LEVEL_BULLET_REGEX = Regex("^\\s{0,3}[-*]\\s+(.+)$")
    private val OPENING_FENCE_REGEX = Regex("^\\s{0,3}(`{3,}|~{3,})(.*)$")
    private val TRAILING_FADE_TAG_REGEX =
        Regex("\\s*[\\[【]至\\s*\\d{2,4}-\\d{1,2}(?:-\\d{1,2})?[\\]】]\\s*$")
    private val WHITESPACE_REGEX = Regex("\\s+")
}
