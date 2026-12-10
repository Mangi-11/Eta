package io.github.mangi.eta.ui.screens.characters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.roleplay.CharacterCardFormat
import io.github.mangi.eta.agent.roleplay.CharacterMacros
import io.github.mangi.eta.agent.roleplay.CharacterProfile
import io.github.mangi.eta.agent.roleplay.RoleplayBinding
import io.github.mangi.eta.ui.app.LocalPlatformDensity
import io.github.mangi.eta.ui.components.CharacterAvatar
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ItemDescriptionDialog
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.monogramGradient
import io.github.mangi.eta.ui.components.rememberCharacterImage
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.state.CharacterLibraryStore
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.TakePhoto
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun greetingTitle(index: Int): String =
    if (index == 0) stringResource(R.string.character_greeting_default)
    else stringResource(R.string.character_greeting_numbered, index + 1)

private sealed interface CharacterPreviewTitle {
    data object Description : CharacterPreviewTitle
    data class Greeting(val index: Int) : CharacterPreviewTitle
}

@Composable
private fun CharacterPreviewTitle.resolve(): String = when (this) {
    CharacterPreviewTitle.Description -> stringResource(R.string.character_section_description)
    is CharacterPreviewTitle.Greeting -> greetingTitle(index)
}

private data class CharacterTextPreview(val title: CharacterPreviewTitle, val text: String)

@Composable
internal fun CharacterDetailScreen(
    id: String,
    store: CharacterLibraryStore,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    onStart: (RoleplayBinding, String) -> Unit,
) {
    var showCompatibility by rememberSaveable(id) { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(id) { mutableStateOf(false) }
    var preview by remember(id) { mutableStateOf<CharacterTextPreview?>(null) }
    var retainedPreview by remember(id) { mutableStateOf<CharacterTextPreview?>(null) }
    if (preview != null) retainedPreview = preview
    val pngExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) {
        if (it != null) store.export(id, CharacterCardFormat.PNG, it)
    }
    val jsonExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) store.export(id, CharacterCardFormat.JSON, it)
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) store.changeAvatar(id, uri)
    }
    val profile = store.profileFor(id)
    val defaultUserName = stringResource(R.string.character_default_user_name)
    val userName = if (store.usePersona) store.persona.name.ifBlank { defaultUserName } else defaultUserName
    val exportFallbackName = stringResource(R.string.character_export_default_basename)
    val loadStateText = stringResource(
        if (store.isLoadingDetail) R.string.character_detail_loading else R.string.character_detail_load_failed,
    )
    val usePersonaTitle = stringResource(R.string.character_detail_use_persona)
    val personaNameSummary = store.persona.name.ifBlank { stringResource(R.string.character_persona_name_unset) }
    val editPersonaTitle = stringResource(R.string.character_detail_edit_persona)
    val greetingsSectionTitle = stringResource(R.string.character_section_greetings)
    val manageSectionTitle = stringResource(R.string.character_detail_section_manage)
    val editCharacterTitle = stringResource(R.string.character_action_edit)
    val memoryTitle = stringResource(R.string.character_memory_title)
    val memorySummary = stringResource(R.string.character_detail_memory_summary)
    val duplicateTitle = stringResource(R.string.character_action_duplicate)
    val exportPngTitle = stringResource(R.string.character_action_export_png)
    val exportJsonTitle = stringResource(R.string.character_action_export_json)
    val compatibilityTitle = stringResource(R.string.character_detail_compatibility_title)
    val compatibilitySummary = if (store.compatibilityWarnings.isNotEmpty()) {
        pluralStringResource(
            R.plurals.character_detail_compatibility_summary,
            store.compatibilityWarnings.size,
            store.compatibilityWarnings.size,
        )
    } else ""
    val deleteCharacterTitle = stringResource(R.string.character_action_delete)
    val deleteConfirmText = stringResource(R.string.action_delete)
    val deleteMessage = profile?.let {
        stringResource(R.string.character_delete_confirm_message, it.card.name)
    }.orEmpty()
    val activePreview = preview ?: retainedPreview
    val activePreviewTitle = activePreview?.title?.resolve().orEmpty()

    ScaffoldPage(
        title = "",
        onBack = onBack,
        compactTitle = true,
        overlay = {
            GlassDialog(
                show = showDeleteConfirm && profile != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = deleteCharacterTitle,
                summary = deleteMessage,
                onDismissRequest = { showDeleteConfirm = false },
            ) {
                DialogActions(
                    confirmText = deleteConfirmText,
                    destructive = true,
                    confirmEnabled = !store.busy && profile != null,
                    onCancel = { showDeleteConfirm = false },
                    onConfirm = {
                        showDeleteConfirm = false
                        store.delete(id) { onBack() }
                    },
                )
            }
            ItemDescriptionDialog(
                show = preview != null,
                title = activePreviewTitle,
                description = activePreview?.text.orEmpty(),
                onDismiss = { preview = null },
            )
        },
    ) {
        if (profile == null) {
            item { CharacterPageMessage(loadStateText) }
            return@ScaffoldPage
        }
        item(key = "hero") {
            val openDescriptionPreview = {
                preview = CharacterTextPreview(
                    CharacterPreviewTitle.Description,
                    CharacterMacros.expand(profile.card.description, profile.card, userName),
                )
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val containerSize = LocalWindowInfo.current.containerSize
                val platformDensity = LocalPlatformDensity.current ?: LocalDensity.current
                val windowHeightDp = with(platformDensity) { containerSize.height.toDp() }
                val compactLandscape = windowHeightDp in 1.dp..CompactLandscapeMaxHeight
                val useHorizontalHero = maxWidth >= HeroHorizontalMinWidth ||
                    (compactLandscape && maxWidth >= HeroCompactLandscapeMinWidth)
                if (useHorizontalHero) {
                    WideCharacterHero(
                        profile = profile,
                        busy = store.busy,
                        compactHeight = compactLandscape,
                        onChangeAvatar = { avatarPicker.launch("image/*") },
                        onToggleFavorite = { store.toggleFavorite(id) },
                        onStart = { store.startConversation(id, onStart) },
                        onReadDescription = openDescriptionPreview,
                        userName = userName,
                    )
                } else {
                    CharacterHero(
                        profile = profile,
                        busy = store.busy,
                        onChangeAvatar = { avatarPicker.launch("image/*") },
                        onToggleFavorite = { store.toggleFavorite(id) },
                        onStart = { store.startConversation(id, onStart) },
                        onReadDescription = openDescriptionPreview,
                        userName = userName,
                    )
                }
            }
        }
        item(key = "persona") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = usePersonaTitle,
                    summary = personaNameSummary,
                    checked = store.usePersona,
                    onCheckedChange = { store.usePersona = it },
                )
                ArrowPreference(title = editPersonaTitle, onClick = { onNavigate(AppRoute.CharacterPersona) })
            }
        }
        item(key = "greetings") {
            SmallTitle(greetingsSectionTitle)
            val greetings = remember(profile.card, userName) {
                (listOf(profile.card.firstMessage) + profile.card.alternateGreetings)
                    .map { CharacterMacros.expand(it, profile.card, userName) }
            }
            GreetingPager(
                greetings = greetings,
                selected = store.greetingIndex,
                onSelect = { store.greetingIndex = it },
                onRead = { index -> preview = CharacterTextPreview(CharacterPreviewTitle.Greeting(index), greetings[index]) },
            )
        }
        item(key = "management") {
            SmallTitle(manageSectionTitle)
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(title = editCharacterTitle, enabled = !store.busy, onClick = {
                    store.prepareEditor(id)
                    onNavigate(AppRoute.CharacterEditor(id))
                })
                ArrowPreference(title = memoryTitle, summary = memorySummary, onClick = {
                    onNavigate(AppRoute.CharacterMemory(id))
                })
                ArrowPreference(title = duplicateTitle, enabled = !store.busy, onClick = {
                    store.duplicate(id) { onNavigate(AppRoute.CharacterDetail(it)) }
                })
                ArrowPreference(
                    title = exportPngTitle,
                    enabled = !store.busy,
                    onClick = { pngExporter.launch(characterExportName(profile.card.name, "png", exportFallbackName)) },
                )
                ArrowPreference(
                    title = exportJsonTitle,
                    enabled = !store.busy,
                    onClick = { jsonExporter.launch(characterExportName(profile.card.name, "json", exportFallbackName)) },
                )
            }
        }
        if (store.compatibilityWarnings.isNotEmpty()) {
            item(key = "compatibility") {
                Card(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    ArrowPreference(
                        title = compatibilityTitle,
                        summary = compatibilitySummary,
                        onClick = { showCompatibility = !showCompatibility },
                    )
                    if (showCompatibility) {
                        store.compatibilityWarnings.forEach { warning ->
                            Text(
                                text = warning,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
        item(key = "danger") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = deleteCharacterTitle,
                    titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
                    enabled = !store.busy,
                    onClick = { showDeleteConfirm = true },
                )
            }
        }
    }
}

private val HeroHorizontalMinWidth = 520.dp
private val HeroCompactLandscapeMinWidth = 440.dp
private val CompactLandscapeMaxHeight = 480.dp
private val WideHeroMaxContentWidth = 680.dp

/**
 * 宽屏与短高横屏下的双列头图：将竖版头像与简介、开始对话按钮并排收拢在可读宽度内，
 * 避免手机横屏首屏被纵向高头图占满导致主按钮落入屏外，同时抑制平板上的超宽拉伸按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WideCharacterHero(
    profile: CharacterProfile,
    busy: Boolean,
    compactHeight: Boolean,
    onChangeAvatar: () -> Unit,
    onToggleFavorite: () -> Unit,
    onStart: () -> Unit,
    onReadDescription: () -> Unit,
    userName: String,
) {
    val card = profile.card
    val description = remember(card, userName) { CharacterMacros.expand(card.description, card, userName) }
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val avatarWidth = if (compactHeight) 108.dp else 128.dp
    val avatarHeight = avatarWidth / CharacterPortraitAspect
    val image = rememberCharacterImage(profile.avatarPath, avatarHeight)
    val glowColor = remember(card.name) { monogramGradient(card.name).first() }
    val topPadding = if (compactHeight) 8.dp else 14.dp
    val bottomPadding = if (compactHeight) 14.dp else 20.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds()
            .then(
                if (image == null) {
                    Modifier.drawBehind {
                        val centerX = size.width * 0.28f
                        val centerY = topPadding.toPx() + avatarHeight.toPx() * 0.5f
                        val radius = minOf(size.width * 0.48f, size.height.coerceAtLeast(1f))
                        drawRect(
                            brush = Brush.radialGradient(
                                0f to glowColor.copy(alpha = if (isDark) 0.20f else 0.13f),
                                0.55f to glowColor.copy(alpha = if (isDark) 0.06f else 0.04f),
                                1f to Color.Transparent,
                                center = Offset(centerX, centerY),
                                radius = radius,
                            ),
                        )
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to colors.surface,
                                0.22f to Color.Transparent,
                            ),
                        )
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            CharacterAvatar(
                name = card.name,
                avatarPath = profile.avatarPath,
                size = avatarHeight,
                shape = RectangleShape,
                image = image,
                modifier = Modifier
                    .matchParentSize()
                    .blur(56.dp)
                    .alpha(0.34f),
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to colors.surface,
                            0.20f to colors.surface.copy(alpha = 0f),
                            0.68f to colors.surface.copy(alpha = 0.25f),
                            1f to colors.surface,
                        ),
                    ),
            )
        }
        Row(
            modifier = Modifier
                .widthIn(max = WideHeroMaxContentWidth)
                .fillMaxWidth()
                .padding(horizontal = CharacterCardPadding)
                .padding(top = topPadding, bottom = bottomPadding),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                CharacterAvatar(
                    name = card.name,
                    avatarPath = profile.avatarPath,
                    size = avatarHeight,
                    shape = RectangleShape,
                    image = image,
                    modifier = Modifier
                        .width(avatarWidth)
                        .height(avatarHeight)
                        .squircleClip(CharacterPortraitCorner),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 8.dp, y = 8.dp)
                        .size(36.dp)
                        .squircleSurface(colors.surface, 18.dp)
                        .squircleBorder(0.5.dp, colors.outline.copy(alpha = 0.5f), 18.dp)
                        .clickable(enabled = !busy, onClick = onChangeAvatar),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.TakePhoto),
                        contentDescription = stringResource(R.string.character_action_change_avatar),
                        modifier = Modifier.size(18.dp),
                        tint = colors.onSurface,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = card.name,
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = if (compactHeight) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    IconButton(onClick = onToggleFavorite, enabled = !busy, minWidth = 36.dp, minHeight = 36.dp) {
                        Icon(
                            painter = rememberSymbolPainter(
                                if (card.favorite) MiuixIcons.Symbol.FavoritesFill else MiuixIcons.Symbol.Favorites,
                            ),
                            contentDescription = stringResource(
                                if (card.favorite) R.string.character_action_unfavorite else R.string.character_action_favorite,
                            ),
                            modifier = Modifier.size(20.dp),
                            tint = if (card.favorite) FavoriteColor else colors.onSurfaceVariantSummary,
                        )
                    }
                }
                val creatorByline = card.creator.takeIf(String::isNotBlank)?.let {
                    stringResource(R.string.character_detail_creator_byline, it)
                }
                val byline = listOfNotNull(
                    creatorByline,
                    card.version.takeIf(String::isNotBlank)?.let { "v$it" },
                ).joinToString(" · ")
                if (byline.isNotEmpty()) {
                    Text(
                        text = byline,
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (card.tags.isNotEmpty()) {
                    Spacer(Modifier.height(if (compactHeight) 6.dp else 10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        maxLines = if (compactHeight) 1 else 2,
                    ) {
                        card.tags.forEach { tag ->
                            Text(
                                text = tag,
                                style = MiuixTheme.textStyles.footnote2,
                                color = colors.onSurfaceVariantSummary,
                                maxLines = 1,
                                modifier = Modifier
                                    .squircleSurface(colors.surfaceContainerHigh, 10.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                if (description.isNotBlank()) {
                    Spacer(Modifier.height(if (compactHeight) 8.dp else 12.dp))
                    Text(
                        text = description,
                        style = MiuixTheme.textStyles.body2,
                        color = colors.onSurface.copy(alpha = 0.86f),
                        maxLines = if (compactHeight) 2 else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .squircleClip(12.dp)
                            .clickable(onClick = onReadDescription)
                            .padding(vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(if (compactHeight) 12.dp else 16.dp))
                TextButton(
                    text = stringResource(R.string.character_action_start_chat),
                    enabled = !busy,
                    onClick = onStart,
                    minWidth = 196.dp,
                    modifier = Modifier.widthIn(max = 260.dp),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

private fun characterExportName(name: String, extension: String, fallbackBaseName: String): String {
    val basename = name.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }
        .joinToString("").trim().trimEnd('.').take(64).ifBlank { fallbackBaseName }
    return "$basename.$extension"
}
