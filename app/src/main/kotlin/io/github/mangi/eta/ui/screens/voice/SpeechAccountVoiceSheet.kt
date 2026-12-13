package io.github.mangi.eta.ui.screens.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.provider.AccountVoice
import io.github.mangi.eta.data.provider.AccountVoiceCategory
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Error2
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SpeechAccountVoiceSheet(store: SpeechSettingsStore) {
    val currentVoice = SpeechModelCatalog.voiceFor(store.settings, store.settings.tts)
    GlassBottomSheet(
        show = store.showAccountVoiceSheet,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = false,
        title = stringResource(R.string.speech_account_voices_title),
        onDismissRequest = store::dismissAccountVoices,
        insideMargin = DpSize(0.dp, 0.dp),
    ) { _ ->
        SpeechAccountVoiceSheetContent(
            voices = store.accountVoices,
            loading = store.accountVoicesLoading,
            error = store.accountVoicesError,
            selectedVoiceId = currentVoice,
            onRefresh = store::refreshAccountVoices,
            onSelect = { voice -> store.selectAccountVoice(voice.id) },
        )
    }
}

@Composable
private fun SpeechAccountVoiceSheetContent(
    voices: List<AccountVoice>,
    loading: Boolean,
    error: String?,
    selectedVoiceId: String,
    onRefresh: () -> Unit,
    onSelect: (AccountVoice) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<AccountVoiceCategory?>(null) }

    val availableCategories = remember(voices) {
        voices.mapTo(LinkedHashSet()) { it.category }.toList()
    }
    val activeCategory = selectedCategory?.takeIf { it in availableCategories }
    val filtered = remember(voices, query, activeCategory) {
        val needle = query.trim().lowercase()
        voices.filter { voice ->
            val matchesCategory = activeCategory == null || voice.category == activeCategory
            val matchesQuery = needle.isEmpty() ||
                voice.name.lowercase().contains(needle) ||
                voice.id.lowercase().contains(needle) ||
                voice.description.lowercase().contains(needle) ||
                voice.language.lowercase().contains(needle)
            matchesCategory && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
    ) {
        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator(size = 24.dp)
                }
            }
            error != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListEmptyState(title = error, icon = MiuixIcons.Symbol.Error2)
                    TextButton(
                        text = stringResource(R.string.speech_account_voices_retry),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = onRefresh,
                    )
                }
            }
            voices.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListEmptyState(
                        title = stringResource(R.string.speech_account_voices_empty),
                        icon = MiuixIcons.Symbol.Search,
                    )
                    TextButton(
                        text = stringResource(R.string.speech_account_voices_refresh),
                        onClick = onRefresh,
                    )
                }
            }
            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SettingsTextField(
                            label = stringResource(R.string.speech_account_voices_search_hint),
                            value = query,
                            inputTransformation = null,
                            onChange = { query = it },
                        )
                    }
                    TextButton(
                        text = stringResource(R.string.speech_account_voices_refresh),
                        onClick = onRefresh,
                        minWidth = 0.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                if (availableCategories.size > 1) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "all") {
                            ChoiceChip(
                                text = stringResource(R.string.speech_account_voice_cat_all),
                                selected = activeCategory == null,
                                onClick = { selectedCategory = null },
                            )
                        }
                        items(availableCategories, key = { it.name }) { category ->
                            ChoiceChip(
                                text = category.label(),
                                selected = activeCategory == category,
                                onClick = { selectedCategory = category },
                            )
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ListEmptyState(
                            title = stringResource(R.string.speech_account_voices_no_match),
                            icon = MiuixIcons.Symbol.Search,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                    ) {
                        items(filtered, key = { it.id }) { voice ->
                            val selected = voice.id == selectedVoiceId
                            val categoryTag = voice.category.label()
                            val summary = buildString {
                                append(categoryTag)
                                if (voice.language.isNotEmpty()) {
                                    append(" · ")
                                    append(voice.language)
                                }
                                if (voice.name != voice.id) {
                                    append(" · ")
                                    append(voice.id)
                                }
                                if (voice.description.isNotEmpty()) {
                                    append("\n")
                                    append(voice.description)
                                }
                            }
                            BasicComponent(
                                title = voice.name,
                                summary = summary,
                                endActions = if (selected) {
                                    {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                            contentDescription = stringResource(R.string.speech_account_voice_selected),
                                            tint = MiuixTheme.colorScheme.primary,
                                        )
                                    }
                                } else null,
                                onClick = { onSelect(voice) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountVoiceCategory.label(): String = stringResource(
    when (this) {
        AccountVoiceCategory.CLONED -> R.string.speech_account_voice_cat_cloned
        AccountVoiceCategory.DESIGNED -> R.string.speech_account_voice_cat_designed
        AccountVoiceCategory.SYSTEM -> R.string.speech_account_voice_cat_system
        AccountVoiceCategory.OTHER -> R.string.speech_account_voice_cat_other
    },
)
