package io.github.mangi.eta.ui.screens.characters

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.roleplay.CharacterBookEntryDraft
import io.github.mangi.eta.agent.roleplay.CharacterWorldbook
import io.github.mangi.eta.ui.components.DecimalDigits
import io.github.mangi.eta.ui.state.CharacterLibraryStore
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val EntryCardInsidePadding = 16.dp
private val NumberKeyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)

/** 为无持久 ID 的世界书条目维护稳定的组合槽位键，避免删除条目后相邻条目复用退场动画或输入框状态。 */
private class WorldbookEntryKeyPool {
    private var nextId = 0
    private val ids = ArrayList<Int>()

    fun sync(size: Int) {
        while (ids.size < size) ids.add(nextId++)
        while (ids.size > size) ids.removeAt(ids.lastIndex)
    }

    fun keyAt(index: Int): Int = ids[index]

    fun append() {
        ids.add(nextId++)
    }

    fun removeAt(index: Int) {
        if (index in ids.indices) ids.removeAt(index)
    }
}

@Composable
private fun CharacterWorldbookEntryEditor(
    entry: CharacterBookEntryDraft,
    enabled: Boolean,
    unsupported: List<String>,
    onChange: ((CharacterBookEntryDraft) -> CharacterBookEntryDraft) -> Unit,
    onDelete: () -> Unit,
) {
    // AnimatedVisibility 内容区不提供 ColumnScope，必须显式包裹 Column 防止子项在 (0, 0) 堆叠。
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = EntryCardInsidePadding))
        if (unsupported.isNotEmpty()) {
            val semicolonSep = stringResource(R.string.character_list_separator_semicolon)
            Text(
                text = stringResource(
                    R.string.character_worldbook_entry_unsupported_notice,
                    unsupported.joinToString(semicolonSep),
                ),
                style = MiuixTheme.textStyles.body2,
                modifier = Modifier.padding(start = EntryCardInsidePadding, end = EntryCardInsidePadding, top = 12.dp),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        val contentLabel = stringResource(R.string.character_worldbook_field_content)
        CharacterFieldGroupLabel(
            text = contentLabel,
            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
        )
        CharacterTextField(
            label = stringResource(R.string.character_worldbook_entry_title_label),
            value = entry.name,
            onChange = { value -> onChange { it.copy(name = value) } },
            enabled = enabled,
            singleLine = true,
            horizontalPadding = EntryCardInsidePadding,
        )
        CharacterTextField(
            label = contentLabel,
            value = entry.content,
            onChange = { value -> onChange { it.copy(content = value) } },
            enabled = enabled,
            minLines = 4,
            horizontalPadding = EntryCardInsidePadding,
            bottomPadding = 4.dp,
        )
        CharacterFieldGroupLabel(
            text = stringResource(R.string.character_worldbook_group_trigger),
            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
        )
        CharacterTextField(
            label = stringResource(R.string.character_worldbook_primary_keys_label),
            value = entry.keys.joinToString("\n"),
            onChange = { value -> onChange { it.copy(keys = value.lines()) } },
            enabled = enabled,
            horizontalPadding = EntryCardInsidePadding,
        )
        CharacterTextField(
            label = stringResource(R.string.character_worldbook_secondary_keys_label),
            value = entry.secondaryKeys.joinToString("\n"),
            onChange = { value -> onChange { it.copy(secondaryKeys = value.lines()) } },
            enabled = enabled,
            horizontalPadding = EntryCardInsidePadding,
            bottomPadding = 4.dp,
        )
        SwitchPreference(
            title = stringResource(R.string.character_worldbook_selective_title),
            checked = entry.selective,
            enabled = enabled,
            onCheckedChange = { checked -> onChange { it.copy(selective = checked) } },
        )
        CharacterFieldGroupLabel(
            text = stringResource(R.string.character_worldbook_group_insertion),
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
        SwitchPreference(
            title = stringResource(R.string.character_worldbook_constant_title),
            checked = entry.constant,
            enabled = enabled,
            onCheckedChange = { checked -> onChange { it.copy(constant = checked) } },
        )
        SwitchPreference(
            title = stringResource(R.string.character_worldbook_before_char_title),
            summary = stringResource(R.string.character_worldbook_before_char_summary),
            checked = entry.position == "before_char",
            enabled = enabled,
            onCheckedChange = { checked ->
                onChange { it.copy(position = if (checked) "before_char" else "after_char") }
            },
        )
        Spacer(Modifier.height(4.dp))
        CharacterTextField(
            label = stringResource(R.string.character_worldbook_insertion_order_label),
            value = entry.insertionOrder.toString(),
            onChange = { value ->
                value.toIntOrNull()?.takeIf { it >= 0 }?.let { order ->
                    onChange { it.copy(insertionOrder = order) }
                }
            },
            enabled = enabled,
            singleLine = true,
            horizontalPadding = EntryCardInsidePadding,
            bottomPadding = EntryCardInsidePadding,
            inputTransformation = DecimalDigits,
            keyboardOptions = NumberKeyboardOptions,
        )
        TextButton(
            text = stringResource(R.string.character_worldbook_remove_entry),
            enabled = enabled,
            onClick = onDelete,
            colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = EntryCardInsidePadding)
                .padding(bottom = EntryCardInsidePadding),
        )
    }
}

private fun optionalNonNegativeInt(value: String, onValue: (Int?) -> Unit) {
    if (value.isBlank()) onValue(null)
    else value.toIntOrNull()?.takeIf { it >= 0 }?.let(onValue)
}

@Composable
internal fun CharacterWorldbookSection(
    store: CharacterLibraryStore,
    expanded: Boolean,
    expandedEntry: Int?,
    onToggleExpanded: () -> Unit,
    onExpandEntry: (Int?) -> Unit,
) {
    val card = store.draft ?: return
    val book = remember(card) { card.worldbookDraft() }
    val enabled = !store.busy
    val haptic = LocalHapticFeedback.current
    val entryKeys = remember { WorldbookEntryKeyPool() }
    entryKeys.sync(book.entries.size)

    CharacterSectionHeader(stringResource(R.string.character_worldbook_section))
    val countText = pluralStringResource(R.plurals.character_worldbook_entry_count, book.entries.size, book.entries.size)
    val toggleText = stringResource(if (expanded) R.string.character_worldbook_collapse else R.string.character_worldbook_expand_edit)
    ExpandableSectionCard(
        title = stringResource(R.string.character_worldbook_embedded),
        summary = stringResource(R.string.character_worldbook_summary_format, countText, toggleText),
        expanded = expanded,
        onToggle = onToggleExpanded,
    )
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(300)) + fadeIn(tween(300)),
        exit = shrinkVertically(tween(300)) + fadeOut(tween(300)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            CharacterTextField(
                label = stringResource(R.string.character_worldbook_name_label),
                value = book.name,
                onChange = { value -> store.updateWorldbook { it.copy(name = value) } },
                enabled = enabled,
                singleLine = true,
            )
            CharacterTextField(
                label = stringResource(R.string.character_worldbook_scan_depth_label),
                value = book.scanDepth?.toString().orEmpty(),
                onChange = { value ->
                    optionalNonNegativeInt(value) { number -> store.updateWorldbook { it.copy(scanDepth = number) } }
                },
                enabled = enabled,
                singleLine = true,
                inputTransformation = DecimalDigits,
                keyboardOptions = NumberKeyboardOptions,
            )
            CharacterTextField(
                label = stringResource(R.string.character_worldbook_token_budget_label),
                value = book.tokenBudget?.toString().orEmpty(),
                onChange = { value ->
                    optionalNonNegativeInt(value) { number -> store.updateWorldbook { it.copy(tokenBudget = number) } }
                },
                enabled = enabled,
                singleLine = true,
                inputTransformation = DecimalDigits,
                keyboardOptions = NumberKeyboardOptions,
            )
            Card(
                modifier = Modifier
                    .padding(horizontal = CharacterCardPadding)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.character_worldbook_recursive_title),
                    summary = stringResource(R.string.character_worldbook_recursive_summary),
                    checked = book.recursiveScanning == true,
                    enabled = enabled,
                    onCheckedChange = { value -> store.updateWorldbook { it.copy(recursiveScanning = value) } },
                )
            }
            CharacterSectionHeader(stringResource(R.string.character_worldbook_entries_section))
            val unsupported = remember(card) {
                CharacterWorldbook.unsupportedEntries(card).associate { it.index to it.reasons }
            }
            book.entries.forEachIndexed { index, entry ->
                key(entryKeys.keyAt(index)) {
                    val isExpanded = expandedEntry == index
                    val semicolonSep = stringResource(R.string.character_list_separator_semicolon)
                    val commaSep = stringResource(R.string.character_list_separator_comma)
                    val entryTitle = entry.name.take(120).ifBlank {
                        stringResource(R.string.character_worldbook_entry_default_title, index + 1)
                    }
                    val entrySummary = when {
                        !entry.enabled -> stringResource(R.string.character_worldbook_entry_disabled)
                        !unsupported[index].isNullOrEmpty() -> stringResource(
                            R.string.character_worldbook_entry_skipped,
                            unsupported[index].orEmpty().joinToString(semicolonSep),
                        )
                        entry.constant -> stringResource(R.string.character_worldbook_entry_always_in_context)
                        else -> entry.keys.take(4).joinToString(commaSep).take(160)
                            .ifBlank { stringResource(R.string.character_worldbook_entry_no_keys) }
                    }
                    val onToggleEntry: (Boolean) -> Unit = { value ->
                        store.updateWorldbook { current ->
                            if (index !in current.entries.indices) return@updateWorldbook current
                            current.copy(
                                entries = current.entries.toMutableList().apply {
                                    this[index] = this[index].copy(enabled = value)
                                },
                            )
                        }
                    }
                    Card(
                        modifier = Modifier
                            .padding(horizontal = CharacterCardPadding)
                            .padding(bottom = 12.dp),
                    ) {
                        BasicComponent(
                            title = entryTitle,
                            summary = entrySummary,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onExpandEntry(if (isExpanded) null else index)
                            },
                            onClickLabel = stringResource(
                                if (isExpanded) R.string.character_worldbook_collapse else R.string.character_worldbook_expand_edit,
                            ),
                            endActions = {
                                Switch(
                                    checked = entry.enabled,
                                    enabled = enabled,
                                    onCheckedChange = onToggleEntry,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                                Spacer(Modifier.width(8.dp))
                                ExpandableChevron(
                                    expanded = isExpanded,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                            },
                        )
                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically(tween(300)) + fadeIn(tween(300)),
                            exit = shrinkVertically(tween(300)) + fadeOut(tween(300)),
                        ) {
                            CharacterWorldbookEntryEditor(
                                entry = entry,
                                enabled = enabled,
                                unsupported = unsupported[index].orEmpty(),
                                onChange = { transform ->
                                    store.updateWorldbook { current ->
                                        if (index !in current.entries.indices) return@updateWorldbook current
                                        current.copy(
                                            entries = current.entries.toMutableList().apply {
                                                this[index] = transform(this[index])
                                            },
                                        )
                                    }
                                },
                                onDelete = {
                                    if (!enabled) return@CharacterWorldbookEntryEditor
                                    val previousCount = book.entries.size
                                    store.updateWorldbook { current ->
                                        if (index !in current.entries.indices) return@updateWorldbook current
                                        current.copy(entries = current.entries.filterIndexed { i, _ -> i != index })
                                    }
                                    if ((store.draft?.worldbookDraft()?.entries?.size ?: previousCount) < previousCount) {
                                        entryKeys.removeAt(index)
                                        val nextExpanded = when {
                                            expandedEntry == null || expandedEntry == index -> null
                                            expandedEntry > index -> expandedEntry - 1
                                            else -> expandedEntry
                                        }
                                        onExpandEntry(nextExpanded)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            TextButton(
                text = stringResource(R.string.character_worldbook_add_entry),
                onClick = {
                    if (!enabled) return@TextButton
                    val previousCount = book.entries.size
                    store.updateWorldbook { it.copy(entries = it.entries + CharacterBookEntryDraft()) }
                    val updatedCount = store.draft?.worldbookDraft()?.entries?.size ?: previousCount
                    if (updatedCount > previousCount) {
                        entryKeys.append()
                        onExpandEntry(updatedCount - 1)
                    }
                },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CharacterCardPadding)
                    .padding(bottom = 12.dp),
            )
        }
    }
}
