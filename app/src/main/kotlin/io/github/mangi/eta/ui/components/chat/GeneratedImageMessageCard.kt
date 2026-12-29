package io.github.mangi.eta.ui.components.chat

import androidx.compose.ui.draw.drawBehind
import io.github.mangi.eta.ui.components.rememberDrawPhasePulse
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.GeneratedImageActivityPayload
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.AiWriting
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Error2
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.ChatImagePreviewer
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.label
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 聊天流中的原生 AI 生图卡片（脱离工作过程折叠条，直接展示在对话正文）。
 *
 * - Running: 按比例自适应的呼吸加载占位卡片 + 实时计时与提示词预览；
 * - Success: 单图自适应比例 / 多图 2 列紧凑画廊 + 点击 120Hz 原位全屏预览 + 保存/分享/继续编辑；
 * - Failed: 清晰可读的错误卡片。
 */
@Composable
internal fun GeneratedImageMessageCard(
    message: ToolActivityMessageUi,
    assistantOverlay: Boolean = false,
    onEditImage: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val payload = remember(message.command) { GeneratedImageActivityPayload.decode(message.command) }
    val horizontalPad = if (assistantOverlay) 14.dp else 20.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 6.dp),
    ) {
        when (message.status) {
            ToolActivityStatusUi.Running -> {
                GeneratingPlaceholderCard(
                    messageId = message.id,
                    payload = payload,
                    assistantOverlay = assistantOverlay,
                )
            }

            ToolActivityStatusUi.Success -> {
                val images = payload?.images.orEmpty()
                if (images.isNotEmpty()) {
                    GeneratedImagesGalleryCard(
                        messageId = message.id,
                        payload = payload!!,
                        assistantOverlay = assistantOverlay,
                        onEditImage = onEditImage,
                    )
                } else {
                    GeneratedImageStatusNotice(
                        isError = false,
                        title = message.resultSummary ?: stringResource(R.string.imagegen_card_completed),
                        detail = payload?.prompt,
                        assistantOverlay = assistantOverlay,
                    )
                }
            }

            ToolActivityStatusUi.Failed, ToolActivityStatusUi.Unknown -> {
                val failedTitle = stringResource(R.string.imagegen_card_failed)
                val detail = payload?.errorMessage
                    ?: message.outcomeLine()
                    ?: message.resultSummary
                    ?: failedTitle
                GeneratedImageStatusNotice(
                    isError = true,
                    title = failedTitle,
                    detail = detail,
                    assistantOverlay = assistantOverlay,
                )
            }
        }
    }
}

@Composable
private fun GeneratingPlaceholderCard(
    messageId: String,
    payload: GeneratedImageActivityPayload?,
    assistantOverlay: Boolean,
) {
    var elapsedSeconds by remember(messageId) { mutableIntStateOf(0) }
    LaunchedEffect(messageId) {
        while (true) {
            delay(1_000L)
            elapsedSeconds += 1
        }
    }
    val pulse = requireNotNull(rememberDrawPhasePulse(active = true, minAlpha = 0.36f, maxAlpha = 0.85f, periodMs = 2_400))

    val aspectRatio = remember(payload?.aspectRatio) { parsePlaceholderRatio(payload?.aspectRatio) }
    val surfaceBg = if (assistantOverlay) {
        MiuixTheme.colorScheme.surfaceContainerHigh
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val accent = MiuixTheme.colorScheme.primary
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val maxCardWidth = if (assistantOverlay) 260.dp else 300.dp

    Column(
        modifier = Modifier
            .widthIn(max = maxCardWidth)
            .fillMaxWidth()
            .squircleSurface(color = surfaceBg, cornerRadius = 18.dp)
            .squircleBorder(0.75.dp, accent.copy(alpha = 0.16f), 18.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .drawBehind {
                    val alpha = pulse.value
                    drawRect(
                        Brush.linearGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.08f * alpha),
                                accent.copy(alpha = 0.18f * alpha),
                                accent.copy(alpha = 0.06f * alpha),
                            ),
                        ),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(20.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Ai),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier
                            .size(22.dp)
                            .graphicsLayer { alpha = pulse.value },
                    )
                }
                val requestedCount = payload?.requestedCount ?: 1
                val isEditing = (payload?.referenceCount ?: 0) > 0
                val actionLabel = when {
                    isEditing && requestedCount > 1 -> stringResource(R.string.imagegen_card_editing_multiple, requestedCount)
                    isEditing -> stringResource(R.string.imagegen_card_editing)
                    requestedCount > 1 -> stringResource(R.string.imagegen_card_generating_multiple, requestedCount)
                    else -> stringResource(R.string.imagegen_card_generating)
                }
                Text(
                    text = actionLabel,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = titleColor,
                )
                Text(
                    text = if (elapsedSeconds > 0) {
                        stringResource(R.string.imagegen_card_elapsed_seconds, elapsedSeconds)
                    } else {
                        stringResource(R.string.imagegen_card_please_wait)
                    },
                    fontSize = 12.sp,
                    color = summaryColor,
                )
            }
        }
        val promptPreview = payload?.prompt?.trim().orEmpty()
        if (promptPreview.isNotEmpty()) {
            Text(
                text = promptPreview,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = summaryColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun GeneratedImagesGalleryCard(
    messageId: String,
    payload: GeneratedImageActivityPayload,
    assistantOverlay: Boolean,
    onEditImage: ((String) -> Unit)?,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val previewer = LocalChatImagePreviewer.current.takeUnless { assistantOverlay }
    // 普通 HashMap 只在点击瞬间或飞行绘制时读取，列表滚动更新坐标不触发重组。
    val imageBounds = remember(messageId) { HashMap<Int, Rect>() }
    val imageBitmaps = remember(messageId) { HashMap<Int, ImageBitmap>() }
    val imagePaths = remember(payload.images) { payload.images.map { it.filePath } }
    var promptExpanded by rememberSaveable(messageId) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val surfaceBg = if (assistantOverlay) {
        MiuixTheme.colorScheme.surfaceContainerHigh
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val borderColor = MiuixTheme.colorScheme.outline.copy(alpha = 0.14f)
    val maxWidth = if (assistantOverlay) 276.dp else 324.dp

    val openPreviewAt: (Int) -> Unit = { idx ->
        previewer?.open(
            images = imagePaths,
            initialIndex = idx,
            groupKey = messageId,
            sourceBoundsProvider = { page -> imageBounds[page] },
            placeholderBitmapProvider = { page -> imageBitmaps[page] },
            sourceCornerRadius = 16.dp,
            onEditImage = onEditImage?.let { editCb ->
                { path -> editCb(toAttachableUri(path)) }
            },
        )
    }

    Column(
        modifier = Modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (payload.images.size == 1) {
            val item = payload.images.first()
            val ratio = if (item.width > 0 && item.height > 0) {
                (item.width.toFloat() / item.height.toFloat()).coerceIn(0.62f, 1.85f)
            } else {
                parsePlaceholderRatio(payload.aspectRatio)
            }
            GeneratedImageTile(
                filePath = item.filePath,
                groupKey = messageId,
                index = 0,
                previewer = previewer,
                surfaceBg = surfaceBg,
                borderColor = borderColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(ratio),
                onBoundsChanged = { rect -> imageBounds[0] = rect },
                onBitmapReady = { bmp -> imageBitmaps[0] = bmp },
                onClick = { openPreviewAt(0) },
            )
        } else {
            val rows = payload.images.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEachIndexed { rowIdx, rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowItems.forEachIndexed { colIdx, item ->
                            val globalIdx = rowIdx * 2 + colIdx
                            GeneratedImageTile(
                                filePath = item.filePath,
                                groupKey = messageId,
                                index = globalIdx,
                                previewer = previewer,
                                surfaceBg = surfaceBg,
                                borderColor = borderColor,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                onBoundsChanged = { rect -> imageBounds[globalIdx] = rect },
                                onBitmapReady = { bmp -> imageBitmaps[globalIdx] = bmp },
                                onClick = { openPreviewAt(globalIdx) },
                            )
                        }
                        if (rowItems.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // 图片下方轻巧操作栏（单图或多图首图快捷保存/分享/继续编辑 + 提示词折叠）
        if (!assistantOverlay) {
            val firstPath = payload.images.first().filePath
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ImageCardChipButton(
                    icon = MiuixIcons.Symbol.Download,
                    label = when {
                        saving -> stringResource(R.string.imagegen_card_saving)
                        payload.images.size > 1 -> stringResource(R.string.imagegen_card_save_all)
                        else -> stringResource(R.string.action_save)
                    },
                    enabled = !saving,
                    surfaceBg = surfaceBg,
                    contentColor = titleColor,
                    onClick = {
                        if (saving) return@ImageCardChipButton
                        saving = true
                        scope.launch {
                            val okCount = withContext(Dispatchers.IO) {
                                payload.images.count { img ->
                                    GeneratedImageStore.saveToSystemGallery(context, img.filePath).isSuccess
                                }
                            }
                            saving = false
                            if (okCount > 0) {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                val msg = if (okCount == 1) {
                                    resources.getString(R.string.imagegen_card_saved_single)
                                } else {
                                    resources.getString(R.string.imagegen_card_saved_multiple, okCount)
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.imagegen_card_save_failed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                )
                ImageCardChipButton(
                    icon = MiuixIcons.Symbol.Share,
                    label = stringResource(R.string.imagegen_card_action_share),
                    surfaceBg = surfaceBg,
                    contentColor = titleColor,
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                GeneratedImageStore.shareImage(context, firstPath)
                            }
                            if (res.isFailure) {
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.imagegen_card_share_failed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                )
                if (onEditImage != null) {
                    ImageCardChipButton(
                        icon = MiuixIcons.Symbol.AiWriting,
                        label = stringResource(R.string.imagegen_card_action_edit),
                        surfaceBg = surfaceBg,
                        contentColor = titleColor,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onEditImage(toAttachableUri(firstPath))
                            Toast.makeText(
                                context,
                                resources.getString(R.string.imagegen_card_edit_loaded_hint),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (payload.prompt.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { promptExpanded = !promptExpanded }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.imagegen_card_prompt_label),
                            fontSize = 11.sp,
                            color = summaryColor,
                        )
                        Icon(
                            painter = rememberSymbolPainter(
                                if (promptExpanded) MiuixIcons.Symbol.CollapseList else MiuixIcons.Symbol.ExpandList,
                            ),
                            contentDescription = null,
                            tint = summaryColor,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(visible = promptExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(surfaceBg)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (payload.model.isNotBlank()) {
                        val meta = buildString {
                            append(payload.model)
                            payload.images.firstOrNull()?.takeIf { it.width > 0 && it.height > 0 }?.let {
                                append(" · ${it.width}×${it.height}")
                            }
                        }
                        Text(
                            text = meta,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = summaryColor,
                        )
                    }
                    Text(
                        text = payload.prompt,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = titleColor.copy(alpha = 0.88f),
                    )
                }
            }
        }
    }
}

@Composable
private fun GeneratedImageTile(
    filePath: String,
    groupKey: Any,
    index: Int,
    previewer: ChatImagePreviewer?,
    surfaceBg: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    onBoundsChanged: (Rect) -> Unit,
    onBitmapReady: (ImageBitmap) -> Unit,
    onClick: () -> Unit,
) {
    val bitmap = rememberChatImageBitmap(source = filePath, maxDimensionPx = 1600)
    if (bitmap != null) {
        onBitmapReady(bitmap)
    }
    val fileMissing = remember(filePath, bitmap) { bitmap == null && !File(filePath.removePrefix("file://")).isFile }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                if (coords.isAttached) onBoundsChanged(coords.boundsInWindow())
            }
            .graphicsLayer {
                alpha = if (previewer?.isPresenting(groupKey, index) == true) 0f else 1f
            }
            .squircleSurface(color = surfaceBg, cornerRadius = 16.dp)
            .squircleBorder(0.75.dp, borderColor, 16.dp)
            .clickable(enabled = bitmap != null && previewer != null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            bitmap != null -> {
                Image(
                    bitmap = bitmap,
                    contentDescription = stringResource(R.string.imagegen_generated_image_desc),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            fileMissing -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(12.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Image),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.imagegen_card_image_missing),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(surfaceBg),
                )
            }
        }
    }
}

@Composable
internal fun ImageCardChipButton(
    icon: VariableSymbol,
    label: String,
    surfaceBg: Color,
    contentColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(surfaceBg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = label,
            tint = contentColor.copy(alpha = if (enabled) 0.85f else 0.4f),
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = contentColor.copy(alpha = if (enabled) 0.88f else 0.4f),
        )
    }
}

@Composable
private fun GeneratedImageStatusNotice(
    isError: Boolean,
    title: String,
    detail: String?,
    assistantOverlay: Boolean,
) {
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val bg = if (isError) {
        StatusError.copy(alpha = if (dark) 0.16f else 0.09f)
    } else if (assistantOverlay) {
        MiuixTheme.colorScheme.surfaceContainerHigh
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val tint = if (isError) StatusError else MiuixTheme.colorScheme.primary
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Row(
        modifier = Modifier
            .widthIn(max = 324.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            painter = rememberSymbolPainter(if (isError) MiuixIcons.Symbol.Error2 else MiuixIcons.Symbol.Ai),
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = titleColor,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = summaryColor,
                )
            }
        }
    }
}

internal fun toAttachableUri(path: String): String =
    if (path.startsWith("data:", ignoreCase = true) || path.startsWith("file://", ignoreCase = true) || path.startsWith("content://", ignoreCase = true)) {
        path
    } else {
        File(path).toURI().toString()
    }

private fun parsePlaceholderRatio(ratio: String?): Float = when (ratio?.trim()) {
    "16:9" -> 16f / 9f
    "9:16" -> 9f / 16f
    "4:3" -> 4f / 3f
    "3:4" -> 3f / 4f
    "3:2" -> 3f / 2f
    "2:3" -> 2f / 3f
    else -> 1f
}
