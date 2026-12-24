package io.github.mangi.eta.ui.screens.imagegen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.ImageGenModelCapability
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.ImageGenAspectRatio
import io.github.mangi.eta.data.model.ImageGenBackend
import io.github.mangi.eta.data.model.ImageGenModelPresets
import io.github.mangi.eta.data.model.ImageGenResolution
import io.github.mangi.eta.data.model.ImageGenSettings
import io.github.mangi.eta.data.model.SpeechRegion
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.components.chat.rememberChatImageBitmap
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ImageGenSettingsScreen(
    onBack: () -> Unit,
    onOpenGallery: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ImageGenSettingsStore(context, scope) }
    val previewer = LocalChatImagePreviewer.current

    LaunchedEffect(Unit) {
        store.refreshGalleryStats()
    }
    DisposableEffect(store) {
        onDispose {
            store.cancelActiveTest()
            store.flushPendingSave()
        }
    }

    val settings = store.settings
    val backend = settings.backend
    var apiKeyVisible by remember(backend) { mutableStateOf(false) }
    val backendList = ImageGenBackend.entries
    val ratioList = ImageGenAspectRatio.entries
    val presets = ImageGenModelPresets.forBackend(backend)
    val linkedOptions = store.linkedProviders[backend].orEmpty()
    val resolvedLink = store.resolvedLinkedProvider(backend)

    val currentLinkId = store.currentLinkId(backend)
    val currentApiKey = store.currentApiKey(backend)
    val usingLinkedProvider = resolvedLink != null && resolvedLink.hasApiKey && currentApiKey.isBlank()

    val linkChoiceIds = remember(linkedOptions, backend) {
        buildList {
            if (backend != ImageGenBackend.DOUBAO) add("")
            linkedOptions.forEach { add(it.id) }
            add(ImageGenSettings.STANDALONE_LINK_ID)
        }
    }
    val linkChoiceLabels = buildList {
        if (backend != ImageGenBackend.DOUBAO) add(stringResource(R.string.imagegen_link_auto_match))
        linkedOptions.forEach { opt ->
            add(
                if (opt.hasApiKey) {
                    opt.name
                } else {
                    stringResource(R.string.imagegen_link_provider_no_key, opt.name)
                },
            )
        }
        add(stringResource(R.string.imagegen_link_standalone))
    }
    val selectedLinkIndex = linkChoiceIds.indexOf(currentLinkId).let { if (it >= 0) it else 0 }

    val onSelectLink: (Int) -> Unit = { idx ->
        val id = linkChoiceIds.getOrElse(idx) { ImageGenSettings.STANDALONE_LINK_ID }
        // 切换回关联服务商时清掉独立 Key 避免覆盖关联状态；切到独立模式保留已填 Key。
        if (id != ImageGenSettings.STANDALONE_LINK_ID) {
            val c = store.credentials
            store.editCredentials(
                when (backend) {
                    ImageGenBackend.GEMINI -> c.copy(geminiApiKey = "")
                    ImageGenBackend.OPENAI_COMPATIBLE -> c.copy(openAiApiKey = "")
                    ImageGenBackend.XAI -> c.copy(xaiApiKey = "")
                    ImageGenBackend.DOUBAO -> c.copy(doubaoApiKey = "")
                    ImageGenBackend.QWEN -> c.copy(qwenApiKey = "")
                    ImageGenBackend.SILICONFLOW -> c.copy(siliconFlowApiKey = "")
                },
                saveImmediately = true,
            )
        }
        val nextSettings = when (backend) {
            ImageGenBackend.GEMINI -> settings.copy(gemini = settings.gemini.copy(linkedProviderId = id))
            ImageGenBackend.OPENAI_COMPATIBLE -> settings.copy(openAi = settings.openAi.copy(linkedProviderId = id))
            ImageGenBackend.XAI -> settings.copy(xai = settings.xai.copy(linkedProviderId = id))
            ImageGenBackend.DOUBAO -> settings.copy(doubao = settings.doubao.copy(linkedProviderId = id))
            ImageGenBackend.QWEN -> settings.copy(qwen = settings.qwen.copy(linkedProviderId = id))
            ImageGenBackend.SILICONFLOW -> settings.copy(siliconFlow = settings.siliconFlow.copy(linkedProviderId = id))
        }
        store.edit(nextSettings, saveImmediately = true)
    }

    val currentModel = when (backend) {
        ImageGenBackend.GEMINI -> settings.gemini.model
        ImageGenBackend.OPENAI_COMPATIBLE -> settings.openAi.model
        ImageGenBackend.XAI -> settings.xai.model
        ImageGenBackend.DOUBAO -> settings.doubao.model
        ImageGenBackend.QWEN -> settings.qwen.model
        ImageGenBackend.SILICONFLOW -> settings.siliconFlow.model
    }
    val effectiveBaseUrlForCapability = when {
        usingLinkedProvider -> resolvedLink.baseUrl
        backend == ImageGenBackend.OPENAI_COMPATIBLE -> settings.openAi.baseUrl
        else -> ""
    }
    val capability = remember(backend, currentModel, effectiveBaseUrlForCapability) {
        ImageGenModelCapability.resolve(backend, currentModel, effectiveBaseUrlForCapability)
    }
    val supportedResolutions = capability.supportedResolutions
    val effectiveResolution = capability.clampResolution(settings.defaultResolution)
    val resolutionOptionLabels = if (capability.resolutionIsQualityTier) {
        supportedResolutions.map { res ->
            when (res) {
                ImageGenResolution.R_1K -> stringResource(R.string.imagegen_quality_standard_auto)
                else -> stringResource(R.string.imagegen_quality_high)
            }
        }
    } else {
        supportedResolutions.map { stringResource(it.displayLabelRes) }
    }

    val onModelChange: (String, Boolean) -> Unit = { value, immediate ->
        val nextCap = ImageGenModelCapability.resolve(backend, value, effectiveBaseUrlForCapability)
        val clampedRes = nextCap.clampResolution(settings.defaultResolution)
        val updated = when (backend) {
            ImageGenBackend.GEMINI -> settings.copy(gemini = settings.gemini.copy(model = value))
            ImageGenBackend.OPENAI_COMPATIBLE -> settings.copy(openAi = settings.openAi.copy(model = value))
            ImageGenBackend.XAI -> settings.copy(xai = settings.xai.copy(model = value))
            ImageGenBackend.DOUBAO -> settings.copy(doubao = settings.doubao.copy(model = value))
            ImageGenBackend.QWEN -> settings.copy(qwen = settings.qwen.copy(model = value))
            ImageGenBackend.SILICONFLOW -> settings.copy(siliconFlow = settings.siliconFlow.copy(model = value))
        }.copy(defaultResolution = clampedRes)
        store.edit(updated, saveImmediately = immediate)
    }

    val onApiKeyChange: (String) -> Unit = { value ->
        val c = store.credentials
        store.editCredentials(
            when (backend) {
                ImageGenBackend.GEMINI -> c.copy(geminiApiKey = value)
                ImageGenBackend.OPENAI_COMPATIBLE -> c.copy(openAiApiKey = value)
                ImageGenBackend.XAI -> c.copy(xaiApiKey = value)
                ImageGenBackend.DOUBAO -> c.copy(doubaoApiKey = value)
                ImageGenBackend.QWEN -> c.copy(qwenApiKey = value)
                ImageGenBackend.SILICONFLOW -> c.copy(siliconFlowApiKey = value)
            },
        )
    }

    val modelField = key(backend) { rememberDraftTextFieldState(currentModel) { onModelChange(it, false) } }
    val apiKeyField = key(backend) { rememberDraftTextFieldState(currentApiKey, onApiKeyChange) }

    val presetLabels = presets.map { preset ->
        preset.labelRes?.let { stringResource(it) } ?: preset.rawLabel
    } + stringResource(R.string.imagegen_preset_custom_model)
    var customModelSelected by remember(backend) {
        mutableStateOf(presets.none { it.id == currentModel.trim() })
    }
    LaunchedEffect(currentModel, presets) {
        if (presets.any { it.id == currentModel.trim() }) {
            customModelSelected = false
        }
    }
    val selectedPresetIndex = if (customModelSelected) {
        presets.size
    } else {
        presets.indexOfFirst { it.id == currentModel.trim() }.let { if (it >= 0) it else presets.size }
    }
    val onSelectPreset: (Int) -> Unit = { idx ->
        val preset = presets.getOrNull(idx)
        if (preset != null) {
            customModelSelected = false
            onModelChange(preset.id, true)
        } else {
            customModelSelected = true
        }
    }
    val showConnectionCard = !usingLinkedProvider || customModelSelected || selectedPresetIndex == presets.size

    val gallerySummary = if (store.galleryCount > 0) {
        pluralStringResource(
            R.plurals.imagegen_gallery_summary_count,
            store.galleryCount,
            store.galleryCount,
            formatImageStorageSize(store.galleryBytes),
        )
    } else {
        stringResource(R.string.imagegen_gallery_summary_empty)
    }

    ScaffoldPage(
        title = stringResource(R.string.image_gen_settings_title),
        onBack = onBack,
        modifier = Modifier.imePadding(),
    ) {
        if (store.loading) {
            item(key = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator()
                }
            }
            return@ScaffoldPage
        }

        item(key = "enable_card") {
            Column {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(top = 6.dp, bottom = if (settings.enabled) 12.dp else 8.dp),
                ) {
                    SwitchPreference(
                        title = stringResource(R.string.imagegen_enable_title),
                        checked = settings.enabled,
                        onCheckedChange = { enabled ->
                            store.edit(settings.copy(enabled = enabled), saveImmediately = true)
                        },
                    )
                }
                if (!settings.enabled) {
                    FooterHint(
                        text = stringResource(R.string.imagegen_disabled_footer),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }

        if (settings.enabled) {
            item(key = "backend_section") {
                SmallTitle(text = stringResource(R.string.imagegen_section_service))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = if (usingLinkedProvider || capability.deprecationNotice != null) 8.dp else 12.dp),
                ) {
                    GlassDropdownPreference(
                        title = stringResource(R.string.imagegen_provider_channel),
                        items = backendList.map { it.shortName() },
                        selectedIndex = backendList.indexOf(backend).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val nextBackend = backendList[idx]
                            val nextModel = when (nextBackend) {
                                ImageGenBackend.GEMINI -> settings.gemini.model
                                ImageGenBackend.OPENAI_COMPATIBLE -> settings.openAi.model
                                ImageGenBackend.XAI -> settings.xai.model
                                ImageGenBackend.DOUBAO -> settings.doubao.model
                                ImageGenBackend.QWEN -> settings.qwen.model
                                ImageGenBackend.SILICONFLOW -> settings.siliconFlow.model
                            }
                            val nextCap = ImageGenModelCapability.resolve(nextBackend, nextModel)
                            store.edit(
                                settings.copy(
                                    backend = nextBackend,
                                    defaultResolution = nextCap.clampResolution(settings.defaultResolution),
                                ),
                                saveImmediately = true,
                            )
                        },
                        backdrop = currentGlassOverlayBackdrop(),
                    )
                    GlassDropdownPreference(
                        title = stringResource(R.string.imagegen_credential_source),
                        items = linkChoiceLabels,
                        selectedIndex = selectedLinkIndex,
                        onSelectedIndexChange = onSelectLink,
                        backdrop = currentGlassOverlayBackdrop(),
                    )
                    GlassDropdownPreference(
                        title = stringResource(R.string.imagegen_model_presets),
                        items = presetLabels,
                        selectedIndex = selectedPresetIndex,
                        onSelectedIndexChange = onSelectPreset,
                        backdrop = currentGlassOverlayBackdrop(),
                    )
                }
                if (usingLinkedProvider) {
                    FooterHint(
                        text = stringResource(R.string.imagegen_linked_provider_footer, resolvedLink.name),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                capability.deprecationNotice?.let { notice ->
                    Text(
                        text = notice,
                        fontSize = 12.sp,
                        color = StatusWarning,
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 12.dp),
                    )
                }
            }

            if (showConnectionCard) {
                item(key = "connection_section") {
                    SmallTitle(text = stringResource(R.string.imagegen_section_connection))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextField(
                                state = modelField,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = stringResource(
                                    if (backend == ImageGenBackend.DOUBAO) {
                                        R.string.imagegen_field_model_or_endpoint_id
                                    } else {
                                        R.string.imagegen_field_model_id
                                    },
                                ),
                            )

                            if (!usingLinkedProvider) {
                                when (backend) {
                                    ImageGenBackend.GEMINI -> {
                                        val endpointModes = listOf(GeminiEndpointMode.AI_STUDIO, GeminiEndpointMode.VERTEX_AI)
                                        val endpointLabels = listOf(
                                            stringResource(R.string.imagegen_gemini_endpoint_ai_studio),
                                            stringResource(R.string.imagegen_gemini_endpoint_vertex),
                                        )
                                        GlassDropdownPreference(
                                            title = stringResource(R.string.imagegen_gemini_platform),
                                            items = endpointLabels,
                                            selectedIndex = endpointModes.indexOf(
                                                GeminiEndpointMode.normalize(settings.gemini.endpointMode),
                                            ).coerceAtLeast(0),
                                            onSelectedIndexChange = { idx ->
                                                store.edit(
                                                    settings.copy(gemini = settings.gemini.copy(endpointMode = endpointModes[idx])),
                                                    saveImmediately = true,
                                                )
                                            },
                                            backdrop = currentGlassOverlayBackdrop(),
                                        )
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.gemini.baseUrl) {
                                                store.edit(settings.copy(gemini = settings.gemini.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_base_url_optional),
                                        )
                                        if (GeminiEndpointMode.normalize(settings.gemini.endpointMode) == GeminiEndpointMode.VERTEX_AI) {
                                            TextField(
                                                state = rememberDraftTextFieldState(settings.gemini.vertexProject) {
                                                    store.edit(settings.copy(gemini = settings.gemini.copy(vertexProject = it)))
                                                },
                                                lineLimits = TextFieldLineLimits.SingleLine,
                                                label = stringResource(R.string.imagegen_field_vertex_project),
                                            )
                                            TextField(
                                                state = rememberDraftTextFieldState(settings.gemini.vertexLocation) {
                                                    store.edit(settings.copy(gemini = settings.gemini.copy(vertexLocation = it)))
                                                },
                                                lineLimits = TextFieldLineLimits.SingleLine,
                                                label = stringResource(R.string.imagegen_field_vertex_location_default),
                                            )
                                        }
                                    }

                                    ImageGenBackend.OPENAI_COMPATIBLE -> {
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.openAi.baseUrl) {
                                                store.edit(settings.copy(openAi = settings.openAi.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_openai_base_url),
                                        )
                                    }

                                    ImageGenBackend.XAI -> {
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.xai.baseUrl) {
                                                store.edit(settings.copy(xai = settings.xai.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_xai_base_url),
                                        )
                                    }

                                    ImageGenBackend.DOUBAO -> {
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.doubao.baseUrl) {
                                                store.edit(settings.copy(doubao = settings.doubao.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_doubao_base_url),
                                        )
                                    }

                                    ImageGenBackend.QWEN -> {
                                        val regions = listOf(SpeechRegion.BEIJING, SpeechRegion.SINGAPORE)
                                        val regionLabels = listOf(
                                            stringResource(R.string.imagegen_qwen_region_beijing),
                                            stringResource(R.string.imagegen_qwen_region_singapore),
                                        )
                                        GlassDropdownPreference(
                                            title = stringResource(R.string.imagegen_qwen_region),
                                            items = regionLabels,
                                            selectedIndex = regions.indexOf(settings.qwen.region).coerceAtLeast(0),
                                            onSelectedIndexChange = { idx ->
                                                store.edit(
                                                    settings.copy(qwen = settings.qwen.copy(region = regions[idx])),
                                                    saveImmediately = true,
                                                )
                                            },
                                            backdrop = currentGlassOverlayBackdrop(),
                                        )
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.qwen.baseUrl) {
                                                store.edit(settings.copy(qwen = settings.qwen.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_qwen_base_url),
                                        )
                                    }

                                    ImageGenBackend.SILICONFLOW -> {
                                        TextField(
                                            state = rememberDraftTextFieldState(settings.siliconFlow.baseUrl) {
                                                store.edit(settings.copy(siliconFlow = settings.siliconFlow.copy(baseUrl = it)))
                                            },
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            label = stringResource(R.string.imagegen_field_siliconflow_base_url),
                                        )
                                    }
                                }

                                SecureTextField(
                                    state = apiKeyField,
                                    label = stringResource(R.string.imagegen_field_api_key),
                                    visible = apiKeyVisible,
                                    trailingIcon = {
                                        IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                                            Icon(
                                                painter = rememberSymbolPainter(
                                                    if (apiKeyVisible) MiuixIcons.Symbol.Hide else MiuixIcons.Symbol.Show,
                                                ),
                                                contentDescription = stringResource(R.string.imagegen_toggle_api_key_visibility),
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "defaults_section") {
                SmallTitle(text = stringResource(R.string.imagegen_section_defaults))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    GlassDropdownPreference(
                        title = stringResource(R.string.imagegen_default_aspect_ratio),
                        items = ratioList.map { stringResource(it.displayLabelRes) },
                        selectedIndex = ratioList.indexOf(settings.defaultAspectRatio).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            store.edit(settings.copy(defaultAspectRatio = ratioList[idx]), saveImmediately = true)
                        },
                        backdrop = currentGlassOverlayBackdrop(),
                    )
                    if (supportedResolutions.size > 1) {
                        GlassDropdownPreference(
                            title = stringResource(
                                if (capability.resolutionIsQualityTier) {
                                    R.string.imagegen_default_quality_tier
                                } else {
                                    R.string.imagegen_default_resolution
                                },
                            ),
                            items = resolutionOptionLabels,
                            selectedIndex = supportedResolutions.indexOf(effectiveResolution).coerceAtLeast(0),
                            onSelectedIndexChange = { idx ->
                                store.edit(settings.copy(defaultResolution = supportedResolutions[idx]), saveImmediately = true)
                            },
                            backdrop = currentGlassOverlayBackdrop(),
                        )
                    }
                    if (backend == ImageGenBackend.DOUBAO) {
                        SwitchPreference(
                            title = stringResource(R.string.imagegen_doubao_watermark_title),
                            summary = stringResource(R.string.imagegen_doubao_watermark_summary),
                            checked = settings.doubao.watermark,
                            onCheckedChange = {
                                store.edit(settings.copy(doubao = settings.doubao.copy(watermark = it)), saveImmediately = true)
                            },
                        )
                    }
                    if (backend == ImageGenBackend.QWEN) {
                        SwitchPreference(
                            title = stringResource(R.string.imagegen_qwen_prompt_extend_title),
                            summary = stringResource(R.string.imagegen_qwen_prompt_extend_summary),
                            checked = settings.qwen.promptExtend,
                            onCheckedChange = {
                                store.edit(settings.copy(qwen = settings.qwen.copy(promptExtend = it)), saveImmediately = true)
                            },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.imagegen_qwen_watermark_title),
                            checked = settings.qwen.watermark,
                            onCheckedChange = {
                                store.edit(settings.copy(qwen = settings.qwen.copy(watermark = it)), saveImmediately = true)
                            },
                        )
                    }
                }
            }

            item(key = "test_section") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                ) {
                    BasicComponent(
                        title = stringResource(
                            if (store.testing) R.string.imagegen_action_testing else R.string.imagegen_action_test,
                        ),
                        enabled = !store.testing,
                        onClick = store::testGenerate,
                        endActions = {
                            if (store.testing) {
                                InfiniteProgressIndicator(modifier = Modifier.size(18.dp))
                            }
                        },
                    )
                }
                ImageGenFeedbackBlock(
                    store = store,
                    onPreviewTestImage = { path -> previewer?.open(listOf(path)) },
                )
            }
        }

        item(key = "gallery_section") {
            SmallTitle(text = stringResource(R.string.imagegen_section_local_images))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.imagegen_open_gallery),
                    summary = gallerySummary,
                    onClick = onOpenGallery,
                )
            }
        }
    }
}

@Composable
private fun ImageGenFeedbackBlock(
    store: ImageGenSettingsStore,
    onPreviewTestImage: (String) -> Unit,
) {
    val error = store.errorMessage
    val status = store.statusMessage
    val previewRecord = store.testPreviewRecord
    if (error == null && status == null && previewRecord == null) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!error.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(StatusError.copy(alpha = 0.10f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(text = error, fontSize = 13.sp, color = StatusError)
            }
        }
        if (!status.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(StatusSuccess.copy(alpha = 0.10f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(text = status, fontSize = 13.sp, color = StatusSuccess)
            }
        }
        if (previewRecord != null) {
            val bitmap = rememberChatImageBitmap(previewRecord.filePath, maxDimensionPx = 800)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .clickable { onPreviewTestImage(previewRecord.filePath) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = stringResource(R.string.imagegen_test_preview_desc),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Ai),
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.imagegen_test_preview_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${previewRecord.model} · ${previewRecord.width}×${previewRecord.height}",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}
