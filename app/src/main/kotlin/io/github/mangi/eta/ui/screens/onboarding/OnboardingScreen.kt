package io.github.mangi.eta.ui.screens.onboarding

import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.ui.app.AUTOSTART_PERMISSION_ITEM_ID
import io.github.mangi.eta.ui.components.EtaMascotLogo
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.TrimWhitespace
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.providerBrandLogoRes
import io.github.mangi.eta.ui.model.LOCAL_NETWORK_PERMISSION_ITEM_ID
import io.github.mangi.eta.ui.model.PermissionHealthItemUi
import io.github.mangi.eta.ui.model.PermissionStatusUi
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Alarm
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Date
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.Location
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Notifications
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Paste
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.SecurityCheck
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.VolumeOff
import top.yukonga.miuix.kmp.icon.symbol.Wlan
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun OnboardingScreen(
    permissionItems: List<PermissionHealthItemUi>,
    onRefreshPermissions: () -> Unit,
    onRequestPermission: (String) -> Unit,
    onOpenAppSettings: () -> Unit,
    onComplete: (installDistribution: LinuxDistribution?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var step by rememberSaveable { mutableStateOf(OnboardingStep.MODEL) }
    var selectedPreset by rememberSaveable { mutableStateOf(OnboardingProviderPreset.DEEPSEEK) }
    var customProtocol by rememberSaveable { mutableStateOf(ApiProtocol.OPENAI_CHAT_COMPLETIONS) }
    val apiKeyState = rememberTextFieldState()
    val customBaseUrlState = rememberTextFieldState()
    val customModelIdState = rememberTextFieldState()
    var apiKeyVisible by rememberSaveable { mutableStateOf(false) }
    var modelErrorMessage by remember { mutableStateOf<String?>(null) }
    var savingModel by remember { mutableStateOf(false) }
    var autostartVisited by rememberSaveable { mutableStateOf(false) }
    var rootCheckRequested by rememberSaveable { mutableStateOf(false) }

    var selectedDistribution by rememberSaveable {
        mutableStateOf(LinuxEnvironmentSettingsRepository.current(context))
    }
    var installedDistributions by remember { mutableStateOf<Set<LinuxDistribution>>(emptySet()) }
    val rootState by RootAccess.state.collectAsStateWithLifecycle()
    val rootGranted = rootState.isGranted
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, step, rootCheckRequested, rootGranted) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                step == OnboardingStep.PERMISSIONS &&
                rootCheckRequested &&
                !rootGranted
            ) {
                RootAccess.request(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        onRefreshPermissions()
        installedDistributions = detectInstalledLinuxDistributions(context)
    }

    LaunchedEffect(step) {
        if (step == OnboardingStep.PERMISSIONS) {
            onRefreshPermissions()
        }
    }

    val autostartTitle = stringResource(R.string.onboarding_permission_autostart_title)
    val autostartSummary = stringResource(R.string.onboarding_permission_autostart_summary)
    val corePermissions = remember(permissionItems, autostartVisited, autostartTitle, autostartSummary) {
        selectOnboardingCorePermissions(
            items = permissionItems,
            autostartVisited = autostartVisited,
            autostartTitle = autostartTitle,
            autostartSummary = autostartSummary,
        )
    }
    val extraPermissions = remember(permissionItems) {
        selectOnboardingExtraPermissions(permissionItems)
    }
    val nextPermissionId = remember(corePermissions) { nextPendingPermissionId(corePermissions) }
    val pendingPermissionCount = remember(corePermissions) {
        corePermissions.count { it.status != PermissionStatusUi.Available }
    }

    val rootManagerHint = stringResource(R.string.onboarding_toast_root_manager_hint)
    val triggerPermission: (String) -> Unit = { id ->
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        when (id) {
            AUTOSTART_PERMISSION_ITEM_ID -> {
                autostartVisited = true
                onRequestPermission(id)
            }

            "root" -> {
                if (!rootState.isChecking) {
                    rootCheckRequested = true
                    scope.launch {
                        RootAccess.request(context).join()
                        if (RootAccess.isGranted) {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        } else {
                            Toast.makeText(context, rootManagerHint, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }

            else -> onRequestPermission(id)
        }
    }

    val goBack: () -> Unit = {
        focusManager.clearFocus()
        modelErrorMessage = null
        step = when (step) {
            OnboardingStep.MODEL -> OnboardingStep.MODEL
            OnboardingStep.PERMISSIONS -> OnboardingStep.MODEL
            OnboardingStep.LINUX -> OnboardingStep.PERMISSIONS
        }
    }

    BackHandler(enabled = step != OnboardingStep.MODEL) {
        goBack()
    }

    val customFallbackName = stringResource(R.string.onboarding_provider_custom)
    val invalidBaseUrlMessage = stringResource(R.string.onboarding_error_invalid_base_url)
    val saveFailedMessage = stringResource(R.string.onboarding_error_save_failed)

    val handleModelContinue: () -> Unit = {
        if (!savingModel) {
            focusManager.clearFocus()
            modelErrorMessage = null
            val rawKey = apiKeyState.text.toString()
            if (rawKey.isBlank()) {
                step = OnboardingStep.PERMISSIONS
            } else {
                savingModel = true
                scope.launch {
                    val result = saveOnboardingProvider(
                        preset = selectedPreset,
                        apiKey = rawKey,
                        customProtocol = customProtocol,
                        customBaseUrl = customBaseUrlState.text.toString(),
                        customModelId = customModelIdState.text.toString(),
                        customFallbackName = customFallbackName,
                    )
                    savingModel = false
                    when (result) {
                        OnboardingModelSaveResult.Saved,
                        OnboardingModelSaveResult.Skipped -> {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            step = OnboardingStep.PERMISSIONS
                        }

                        OnboardingModelSaveResult.InvalidBaseUrl -> {
                            modelErrorMessage = invalidBaseUrlMessage
                        }

                        OnboardingModelSaveResult.Failed -> {
                            modelErrorMessage = saveFailedMessage
                        }
                    }
                }
            }
        }
    }

    val colors = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 520.dp)
                .fillMaxSize(),
        ) {
            OnboardingTopBar(
                step = step,
                onBack = goBack,
                onSkip = {
                    focusManager.clearFocus()
                    onComplete(null)
                },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
            ) {
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        val forward = targetState.ordinal >= initialState.ordinal
                        val direction = if (forward) 1 else -1
                        val enterOffset: (Int) -> Int = { (it * 0.14f).toInt().coerceAtLeast(36) * direction }
                        val exitOffset: (Int) -> Int = { -(it * 0.10f).toInt().coerceAtLeast(24) * direction }
                        (fadeIn(tween(durationMillis = 200, delayMillis = 70)) + slideInHorizontally(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            initialOffsetX = enterOffset,
                        )) togetherWith (fadeOut(tween(durationMillis = 100)) + slideOutHorizontally(
                            animationSpec = tween(durationMillis = 120),
                            targetOffsetX = exitOffset,
                        ))
                    },
                    label = "onboarding_step_content",
                ) { activeStep ->
                    when (activeStep) {
                        OnboardingStep.MODEL -> ModelSetupStep(
                            selectedPreset = selectedPreset,
                            customProtocol = customProtocol,
                            apiKeyState = apiKeyState,
                            apiKeyVisible = apiKeyVisible,
                            customBaseUrlState = customBaseUrlState,
                            customModelIdState = customModelIdState,
                            errorMessage = modelErrorMessage,
                            enabled = !savingModel,
                            onPresetSelected = { preset ->
                                if (selectedPreset != preset) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedPreset = preset
                                    modelErrorMessage = null
                                }
                            },
                            onCustomProtocolSelected = { protocol ->
                                if (customProtocol != protocol) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    customProtocol = protocol
                                }
                            },
                            onToggleVisibility = { apiKeyVisible = !apiKeyVisible },
                            onPasteApiKey = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                val pasted = clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                    ?.trim()
                                    .orEmpty()
                                if (pasted.isNotEmpty()) {
                                    apiKeyState.setTextAndPlaceCursorAtEnd(pasted)
                                    modelErrorMessage = null
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        )

                        OnboardingStep.PERMISSIONS -> PermissionsSetupStep(
                            coreItems = corePermissions,
                            extraItems = extraPermissions,
                            focusedPermissionId = nextPermissionId,
                            rootChecking = rootState.isChecking,
                            rootCheckRequested = rootCheckRequested,
                            onRequestPermission = triggerPermission,
                            onOpenAppSettings = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenAppSettings()
                            },
                        )

                        OnboardingStep.LINUX -> LinuxSetupStep(
                            selectedDistribution = selectedDistribution,
                            installedDistributions = installedDistributions,
                            rootGranted = rootGranted,
                            onSelectDistribution = { distribution ->
                                if (selectedDistribution != distribution) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedDistribution = distribution
                                }
                            },
                        )
                    }
                }
            }

            OnboardingBottomActions(
                step = step,
                hasApiKey = apiKeyState.text.isNotBlank(),
                savingModel = savingModel,
                pendingPermissionCount = pendingPermissionCount,
                nextPermissionId = nextPermissionId,
                selectedLinuxInstalled = selectedDistribution in installedDistributions,
                onPrimaryClick = {
                    when (step) {
                        OnboardingStep.MODEL -> handleModelContinue()
                        OnboardingStep.PERMISSIONS -> {
                            val nextId = nextPermissionId
                            if (nextId != null) {
                                triggerPermission(nextId)
                            } else {
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                step = OnboardingStep.LINUX
                            }
                        }

                        OnboardingStep.LINUX -> {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            val target = if (selectedDistribution in installedDistributions) {
                                null
                            } else {
                                selectedDistribution
                            }
                            onComplete(target)
                        }
                    }
                },
                onSecondaryClick = {
                    when (step) {
                        OnboardingStep.MODEL -> Unit
                        OnboardingStep.PERMISSIONS -> {
                            step = OnboardingStep.LINUX
                        }

                        OnboardingStep.LINUX -> {
                            onComplete(null)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun OnboardingTopBar(
    step: OnboardingStep,
    onBack: () -> Unit,
    onSkip: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(64.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = step != OnboardingStep.MODEL,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(140)),
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                        contentDescription = stringResource(R.string.onboarding_back),
                        tint = colors.onSurface,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OnboardingStep.entries.forEach { entry ->
                val isActive = entry == step
                val isPassed = entry.ordinal < step.ordinal
                val width by animateDpAsState(
                    targetValue = if (isActive) 24.dp else 6.dp,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "step_pill_width",
                )
                val dotColor by animateColorAsState(
                    targetValue = when {
                        isActive -> colors.primary
                        isPassed -> colors.primary.copy(alpha = 0.36f)
                        else -> colors.onSurface.copy(alpha = 0.14f)
                    },
                    animationSpec = tween(220),
                    label = "step_pill_color",
                )
                Box(
                    modifier = Modifier
                        .width(width)
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }

        Box(
            modifier = Modifier.width(64.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = stringResource(R.string.onboarding_skip),
                style = MiuixTheme.textStyles.body2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onSkip)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ModelSetupStep(
    selectedPreset: OnboardingProviderPreset,
    customProtocol: ApiProtocol,
    apiKeyState: androidx.compose.foundation.text.input.TextFieldState,
    apiKeyVisible: Boolean,
    customBaseUrlState: androidx.compose.foundation.text.input.TextFieldState,
    customModelIdState: androidx.compose.foundation.text.input.TextFieldState,
    errorMessage: String?,
    enabled: Boolean,
    onPresetSelected: (OnboardingProviderPreset) -> Unit,
    onCustomProtocolSelected: (ApiProtocol) -> Unit,
    onToggleVisibility: () -> Unit,
    onPasteApiKey: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Spacer(modifier = Modifier.height(20.dp))
            EtaMascotLogo(logoWidth = 60.dp)
            Spacer(modifier = Modifier.height(24.dp))
            StepHeader(
                title = stringResource(R.string.onboarding_step_model_title),
                subtitle = stringResource(R.string.onboarding_step_model_subtitle),
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OnboardingProviderPreset.entries.forEach { preset ->
                ProviderPresetChip(
                    preset = preset,
                    selected = preset == selectedPreset,
                    enabled = enabled,
                    onClick = { onPresetSelected(preset) },
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            val hasKeyText = apiKeyState.text.isNotEmpty()
            SecureTextField(
                state = apiKeyState,
                label = stringResource(R.string.onboarding_api_key_label),
                visible = apiKeyVisible,
                enabled = enabled,
                inputTransformation = TrimWhitespace,
                trailingIcon = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        if (!hasKeyText) {
                            IconButton(onClick = onPasteApiKey, enabled = enabled) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Paste),
                                    contentDescription = stringResource(R.string.onboarding_api_key_paste),
                                    tint = colors.onSurfaceVariantActions,
                                )
                            }
                        } else {
                            IconButton(onClick = onToggleVisibility, enabled = enabled) {
                                Icon(
                                    painter = rememberSymbolPainter(
                                        if (apiKeyVisible) MiuixIcons.Symbol.Show else MiuixIcons.Symbol.Hide,
                                    ),
                                    contentDescription = stringResource(
                                        if (apiKeyVisible) R.string.page_hide_bb0e7e else R.string.page_show_71b677,
                                    ),
                                    tint = colors.onSurfaceVariantActions,
                                )
                            }
                        }
                    }
                },
            )

            AnimatedVisibility(
                visible = selectedPreset == OnboardingProviderPreset.CUSTOM,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
            ) {
                val fieldColors = TextFieldDefaults.textFieldColors()
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleSurface(
                                color = fieldColors.backgroundColor,
                                cornerRadius = TextFieldDefaults.CornerRadius,
                            ),
                    ) {
                        GlassDropdownPreference(
                            title = stringResource(R.string.provider_i18n_api_protocol),
                            backdrop = currentGlassOverlayBackdrop(),
                            enabled = enabled,
                            entry = DropdownEntry(
                                ONBOARDING_CUSTOM_PROTOCOLS.map { protocol ->
                                    DropdownItem(
                                        text = protocol.displayName,
                                        selected = protocol == customProtocol,
                                        onClick = { onCustomProtocolSelected(protocol) },
                                    )
                                },
                            ),
                        )
                    }
                    TextField(
                        state = customBaseUrlState,
                        label = stringResource(R.string.onboarding_custom_base_url_label),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        inputTransformation = TrimWhitespace,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Uri,
                        ),
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = customModelIdState,
                        label = stringResource(R.string.onboarding_custom_model_id_label),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        inputTransformation = TrimWhitespace,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii,
                        ),
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            AnimatedVisibility(
                visible = !errorMessage.isNullOrBlank(),
                enter = fadeIn(tween(150)) + expandVertically(tween(150)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
            ) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.error,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ProviderPresetChip(
    preset: OnboardingProviderPreset,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val container by animateColorAsState(
        targetValue = if (selected) {
            colors.primary.copy(alpha = if (isDark) 0.18f else 0.10f)
        } else {
            colors.onSurface.copy(alpha = if (isDark) 0.07f else 0.05f)
        },
        animationSpec = tween(160),
        label = "preset_chip_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) colors.primary.copy(alpha = 0.72f) else Color.Transparent,
        animationSpec = tween(160),
        label = "preset_chip_border",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.onSurface,
        animationSpec = tween(160),
        label = "preset_chip_text",
    )
    val label = preset.displayName.ifEmpty { stringResource(R.string.onboarding_provider_custom) }
    val logoRes = providerBrandLogoRes(preset.sourceType)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .semantics { this.selected = selected }
            .squircleSurface(color = container, cornerRadius = 14.dp)
            .squircleBorder(
                width = { if (selected) 1.5.dp else 0.dp },
                color = { borderColor },
                cornerRadius = 14.dp,
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
    ) {
        if (logoRes != null) {
            Image(
                painter = painterResource(logoRes),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape),
            )
        } else {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Tune),
                contentDescription = null,
                tint = labelColor,
                modifier = Modifier.size(17.dp),
            )
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = labelColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun PermissionsSetupStep(
    coreItems: List<PermissionHealthItemUi>,
    extraItems: List<PermissionHealthItemUi>,
    focusedPermissionId: String?,
    rootChecking: Boolean,
    rootCheckRequested: Boolean,
    onRequestPermission: (String) -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(modifier = Modifier.height(20.dp))
        StepHeader(
            title = stringResource(R.string.onboarding_step_permissions_title),
            subtitle = stringResource(R.string.onboarding_step_permissions_subtitle),
        )
        Spacer(modifier = Modifier.height(22.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            coreItems.forEach { item ->
                OnboardingPermissionRow(
                    item = item,
                    focused = item.id == focusedPermissionId,
                    rootChecking = false,
                    rootCheckRequested = false,
                    onClick = { onRequestPermission(item.id) },
                )
            }
        }

        if (extraItems.isNotEmpty()) {
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.onboarding_permissions_more_section),
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 6.dp, bottom = 10.dp),
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                extraItems.forEach { item ->
                    OnboardingPermissionRow(
                        item = item,
                        focused = false,
                        rootChecking = item.id == "root" && rootChecking,
                        rootCheckRequested = item.id == "root" && rootCheckRequested,
                        onClick = { onRequestPermission(item.id) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onOpenAppSettings)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Settings),
                    contentDescription = null,
                    tint = colors.onSurfaceVariantSummary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.onboarding_open_app_settings),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun OnboardingPermissionRow(
    item: PermissionHealthItemUi,
    focused: Boolean,
    rootChecking: Boolean,
    rootCheckRequested: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val granted = item.status == PermissionStatusUi.Available
    val contentAlpha by animateFloatAsState(
        targetValue = if (granted) 0.62f else 1f,
        animationSpec = tween(220),
        label = "perm_row_alpha",
    )
    val iconBg by animateColorAsState(
        targetValue = when {
            granted -> StatusSuccess.copy(alpha = if (isDark) 0.20f else 0.12f)
            focused -> colors.primary.copy(alpha = if (isDark) 0.20f else 0.12f)
            else -> colors.onSurface.copy(alpha = if (isDark) 0.08f else 0.05f)
        },
        animationSpec = tween(220),
        label = "perm_icon_bg",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            granted -> StatusSuccess
            focused -> colors.primary
            else -> colors.onSurfaceSecondary
        },
        animationSpec = tween(220),
        label = "perm_icon_tint",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .squircleSurface(color = iconBg, cornerRadius = 10.dp),
        ) {
            Icon(
                painter = rememberSymbolPainter(permissionSymbolFor(item.id)),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp),
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(contentAlpha),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = permissionDisplayTitle(item),
                style = MiuixTheme.textStyles.headline2,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = permissionShortSummary(item),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        AnimatedContent(
            targetState = granted,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            label = "perm_status_badge",
        ) { isGranted ->
            if (isGranted) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(StatusSuccess.copy(alpha = if (isDark) 0.22f else 0.14f)),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                        contentDescription = stringResource(R.string.onboarding_permission_granted),
                        tint = StatusSuccess,
                        modifier = Modifier.size(15.dp),
                    )
                }
            } else {
                val pillBg = if (focused) {
                    colors.primary
                } else {
                    colors.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)
                }
                val pillText = if (focused) colors.onPrimary else colors.onSurfaceSecondary
                Text(
                    text = stringResource(
                        when {
                            rootChecking -> R.string.onboarding_permission_action_checking
                            item.id == "root" && rootCheckRequested -> R.string.onboarding_permission_action_recheck
                            item.id == AUTOSTART_PERMISSION_ITEM_ID || item.id == "background" ->
                                R.string.onboarding_permission_action_configure
                            else -> R.string.onboarding_permission_action_grant
                        },
                    ),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = pillText,
                    modifier = Modifier
                        .squircleSurface(color = pillBg, cornerRadius = 12.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun LinuxSetupStep(
    selectedDistribution: LinuxDistribution,
    installedDistributions: Set<LinuxDistribution>,
    rootGranted: Boolean,
    onSelectDistribution: (LinuxDistribution) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(modifier = Modifier.height(20.dp))
        StepHeader(
            title = stringResource(R.string.onboarding_step_linux_title),
            subtitle = stringResource(R.string.onboarding_step_linux_subtitle),
        )
        Spacer(modifier = Modifier.height(28.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LinuxOptionCard(
                title = stringResource(R.string.linux_distribution_alpine),
                description = stringResource(R.string.onboarding_linux_alpine_desc),
                badge = if (LinuxDistribution.ALPINE in installedDistributions) {
                    stringResource(R.string.onboarding_linux_badge_ready)
                } else {
                    stringResource(R.string.onboarding_linux_badge_recommended)
                },
                badgePositive = LinuxDistribution.ALPINE in installedDistributions,
                selected = selectedDistribution == LinuxDistribution.ALPINE,
                onClick = { onSelectDistribution(LinuxDistribution.ALPINE) },
                modifier = Modifier.weight(1f),
            )
            LinuxOptionCard(
                title = stringResource(R.string.linux_distribution_debian),
                description = stringResource(R.string.onboarding_linux_debian_desc),
                badge = if (LinuxDistribution.DEBIAN in installedDistributions) {
                    stringResource(R.string.onboarding_linux_badge_ready)
                } else {
                    null
                },
                badgePositive = LinuxDistribution.DEBIAN in installedDistributions,
                selected = selectedDistribution == LinuxDistribution.DEBIAN,
                onClick = { onSelectDistribution(LinuxDistribution.DEBIAN) },
                modifier = Modifier.weight(1f),
            )
        }

        if (rootGranted) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.onboarding_linux_root_chroot_hint),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun LinuxOptionCard(
    title: String,
    description: String,
    badge: String?,
    badgePositive: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val container by animateColorAsState(
        targetValue = if (selected) {
            colors.primary.copy(alpha = if (isDark) 0.16f else 0.08f)
        } else {
            colors.surfaceContainer
        },
        animationSpec = tween(180),
        label = "linux_card_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) colors.primary.copy(alpha = 0.78f) else Color.Transparent,
        animationSpec = tween(180),
        label = "linux_card_border",
    )

    Column(
        modifier = modifier
            .semantics { this.selected = selected }
            .squircleSurface(color = container, cornerRadius = 20.dp)
            .squircleBorder(
                width = { if (selected) 1.5.dp else 0.dp },
                color = { borderColor },
                cornerRadius = 20.dp,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.headline1,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) colors.primary else colors.onSurface,
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) colors.primary else colors.onSurface.copy(alpha = 0.10f),
                    ),
            ) {
                if (selected) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }

        Text(
            text = description,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            lineHeight = 18.sp,
            minLines = 2,
        )

        if (badge != null) {
            val badgeBg = when {
                badgePositive -> StatusSuccess.copy(alpha = if (isDark) 0.20f else 0.12f)
                selected -> colors.primary.copy(alpha = if (isDark) 0.22f else 0.14f)
                else -> colors.onSurface.copy(alpha = if (isDark) 0.08f else 0.06f)
            }
            val badgeFg = when {
                badgePositive -> StatusSuccess
                selected -> colors.primary
                else -> colors.onSurfaceSecondary
            }
            Text(
                text = badge,
                style = MiuixTheme.textStyles.footnote2,
                fontWeight = FontWeight.Medium,
                color = badgeFg,
                modifier = Modifier
                    .squircleSurface(color = badgeBg, cornerRadius = 8.dp)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        } else {
            Spacer(modifier = Modifier.height(22.dp))
        }
    }
}

@Composable
private fun StepHeader(
    title: String,
    subtitle: String,
) {
    val colors = MiuixTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontSize = 28.sp,
            lineHeight = 34.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
        )
        Text(
            text = subtitle,
            style = MiuixTheme.textStyles.body2,
            color = colors.onSurfaceVariantSummary,
            lineHeight = 20.sp,
        )
    }
}

@Composable
private fun OnboardingBottomActions(
    step: OnboardingStep,
    hasApiKey: Boolean,
    savingModel: Boolean,
    pendingPermissionCount: Int,
    nextPermissionId: String?,
    selectedLinuxInstalled: Boolean,
    onPrimaryClick: () -> Unit,
    onSecondaryClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val primaryLabel = when (step) {
        OnboardingStep.MODEL -> stringResource(
            if (hasApiKey) R.string.onboarding_action_save_and_continue else R.string.onboarding_action_continue,
        )

        OnboardingStep.PERMISSIONS -> if (nextPermissionId != null) {
            stringResource(R.string.onboarding_action_grant_next, pendingPermissionCount)
        } else {
            stringResource(R.string.onboarding_action_all_permissions_ready)
        }

        OnboardingStep.LINUX -> stringResource(
            if (selectedLinuxInstalled) R.string.onboarding_action_start_eta else R.string.onboarding_action_install_and_start,
        )
    }
    val secondaryLabel = when (step) {
        OnboardingStep.MODEL -> null
        OnboardingStep.PERMISSIONS -> if (nextPermissionId != null) {
            stringResource(R.string.onboarding_action_skip_for_now)
        } else {
            null
        }

        OnboardingStep.LINUX -> if (selectedLinuxInstalled) {
            null
        } else {
            stringResource(R.string.onboarding_action_skip_linux)
        }
    }

    // 固定底部次要操作槽高度，保证三页切换时主按钮位置纹丝不动、零高度跳变。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp)
            .padding(top = 8.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TextButton(
            text = primaryLabel,
            onClick = onPrimaryClick,
            enabled = !savingModel,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = secondaryLabel != null,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(120)),
            ) {
                Text(
                    text = secondaryLabel.orEmpty(),
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(
                            enabled = secondaryLabel != null,
                            role = Role.Button,
                            onClick = onSecondaryClick,
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

private fun permissionSymbolFor(id: String): VariableSymbol = when (id) {
    "notifications" -> MiuixIcons.Symbol.Notifications
    "background" -> MiuixIcons.Symbol.Processor
    AUTOSTART_PERMISSION_ITEM_ID -> MiuixIcons.Symbol.Play
    "overlay" -> MiuixIcons.Symbol.SmallWindow
    "accessibility" -> MiuixIcons.Symbol.SecurityCheck
    "exact_alarm" -> MiuixIcons.Symbol.Alarm
    "root" -> MiuixIcons.Symbol.Key
    "all_files" -> MiuixIcons.Symbol.Folder
    "app_list" -> MiuixIcons.Symbol.GridView
    "microphone" -> MiuixIcons.Symbol.Mic
    "calendar" -> MiuixIcons.Symbol.Date
    "location" -> MiuixIcons.Symbol.Location
    "notification_history" -> MiuixIcons.Symbol.Notes
    "usage_access" -> MiuixIcons.Symbol.DigitalStatistics
    "notification_policy" -> MiuixIcons.Symbol.VolumeOff
    LOCAL_NETWORK_PERMISSION_ITEM_ID -> MiuixIcons.Symbol.Wlan
    else -> MiuixIcons.Symbol.Settings
}

@Composable
private fun permissionDisplayTitle(item: PermissionHealthItemUi): String = when (item.id) {
    "background" -> stringResource(R.string.onboarding_permission_background_title)
    "root" -> stringResource(R.string.onboarding_permission_root_title)
    else -> item.title
}

@Composable
private fun permissionShortSummary(item: PermissionHealthItemUi): String = when (item.id) {
    "notifications" -> stringResource(R.string.onboarding_permission_notifications_summary)
    "background" -> stringResource(R.string.onboarding_permission_background_summary)
    "overlay" -> stringResource(R.string.onboarding_permission_overlay_summary)
    "accessibility" -> stringResource(R.string.onboarding_permission_accessibility_summary)
    "exact_alarm" -> stringResource(R.string.onboarding_permission_exact_alarm_summary)
    "root" -> stringResource(R.string.onboarding_permission_root_summary)
    "all_files" -> stringResource(R.string.onboarding_permission_all_files_summary)
    "app_list" -> stringResource(R.string.onboarding_permission_app_list_summary)
    "microphone" -> stringResource(R.string.onboarding_permission_microphone_summary)
    "calendar" -> stringResource(R.string.onboarding_permission_calendar_summary)
    "location" -> stringResource(R.string.onboarding_permission_location_summary)
    "notification_history" -> stringResource(R.string.onboarding_permission_notification_history_summary)
    "usage_access" -> stringResource(R.string.onboarding_permission_usage_access_summary)
    "notification_policy" -> stringResource(R.string.onboarding_permission_dnd_summary)
    else -> item.summary
}
