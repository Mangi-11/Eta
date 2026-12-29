package io.github.mangi.eta.ui.components.chat

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
import io.github.mangi.eta.agent.media.ToolImageActivityPayload
import io.github.mangi.eta.agent.media.ToolImageStore
import io.github.mangi.eta.ui.components.ChatImagePreviewer
import io.github.mangi.eta.ui.components.LightImageCanvasColor
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.layout.rememberIsWideScreen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AiWriting
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.MoreConnections
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Immutable
internal data class SingleToolImageSpec(
    val width: Dp,
    val height: Dp,
    val isTallCrop: Boolean,
    val isWideCrop: Boolean,
    val isTinyInside: Boolean,
)

/**
 * 双轴包围盒尺寸计算：避免长截图霸屏、超宽图被压扁、小二维码过度放大糊图。
 */
internal fun resolveSingleToolImageSpec(
    widthPx: Int,
    heightPx: Int,
    assistantOverlay: Boolean,
    isWideScreen: Boolean,
): SingleToolImageSpec {
    val hasValidSize = widthPx > 0 && heightPx > 0
    val rawRatio = if (hasValidSize) widthPx.toFloat() / heightPx.toFloat() else 1f
    val isTiny = hasValidSize && widthPx <= TINY_IMAGE_MAX_EDGE_PX && heightPx <= TINY_IMAGE_MAX_EDGE_PX
    if (isTiny) {
        val side = if (assistantOverlay) 132.dp else 164.dp
        return SingleToolImageSpec(
            width = side,
            height = side,
            isTallCrop = false,
            isWideCrop = false,
            isTinyInside = true,
        )
    }

    val isTall = hasValidSize && rawRatio < TALL_IMAGE_RATIO_THRESHOLD
    val isWide = hasValidSize && rawRatio > WIDE_IMAGE_RATIO_THRESHOLD
    val displayRatio = rawRatio.coerceIn(MIN_DISPLAY_ASPECT_RATIO, MAX_DISPLAY_ASPECT_RATIO)
    val isPortrait = displayRatio < 0.85f
    val maxW = when {
        assistantOverlay && isPortrait -> 188.dp
        assistantOverlay -> 264.dp
        isWideScreen && isPortrait -> 256.dp
        isWideScreen -> 360.dp
        isPortrait -> 232.dp
        else -> 312.dp
    }
    val maxH = when {
        assistantOverlay -> 220.dp
        isPortrait -> 308.dp
        else -> 260.dp
    }
    val minH = if (assistantOverlay) 96.dp else 112.dp
    val minW = if (assistantOverlay) 116.dp else 136.dp

    val (cardW, cardH) = if (maxW / displayRatio <= maxH) {
        maxW to (maxW / displayRatio).coerceAtLeast(minH)
    } else {
        (maxH * displayRatio).coerceAtLeast(minW) to maxH
    }
    return SingleToolImageSpec(
        width = cardW,
        height = cardH,
        isTallCrop = isTall,
        isWideCrop = isWide,
        isTinyInside = false,
    )
}

/**
 * 对话流中独立呈现的工具返回图片卡片（如 MCP 工具返回的图表、截图、生成图）：
 * - 独立于工作过程折叠区，工作过程收起后图片仍稳定可见；
 * - 单图双轴自适应，多图采用 2 / 3（无空洞）/ 4 / 5+(+N) 紧凑拼图与平滑圆角；
 * - 点击复用 120Hz 原位全屏查看器，支持长图顶对齐起飞、透明图浅色画布垫底、保存/分享/引用。
 */
@Composable
internal fun ToolImageMessageCard(
    messageId: String,
    payload: ToolImageActivityPayload,
    assistantOverlay: Boolean = false,
    onAttachImage: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val isWideScreen = rememberIsWideScreen()
    val windowHeightPx = LocalWindowInfo.current.containerSize.height.toFloat()
    val previewer = LocalChatImagePreviewer.current.takeUnless { assistantOverlay }
    val images = payload.images
    if (images.isEmpty()) return

    // 校验所有路径归属受管目录，防止备份篡改载荷读取应用私有文件。
    val managedFlags = remember(images) {
        images.map { item -> ToolImageStore.isManagedToolImageFile(context, File(item.filePath)) }
    }
    val validImages = remember(images, managedFlags) {
        images.filterIndexed { index, _ -> managedFlags[index] }
    }
    val imagePaths = remember(images, managedFlags) {
        images.mapIndexed { index, item -> if (managedFlags[index]) item.filePath else "" }
    }
    // 普通 HashMap 只在点击瞬间或飞行绘制时读取，列表滚动更新坐标不触发任何组合状态写入。
    val tileBounds = remember(messageId) { HashMap<Int, Rect>() }
    val tileBitmaps = remember(messageId) { HashMap<Int, ImageBitmap>() }
    val topAlignedSlots = remember(messageId) { HashMap<Int, Boolean>() }
    var saving by remember { mutableStateOf(false) }

    val surfaceBg = if (assistantOverlay) {
        MiuixTheme.colorScheme.surfaceContainerHigh
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val borderColor = MiuixTheme.colorScheme.outline.copy(alpha = 0.14f)
    val horizontalPad = if (assistantOverlay) 14.dp else 20.dp
    val maxCollageWidth = when {
        assistantOverlay -> 264.dp
        isWideScreen -> 360.dp
        else -> 312.dp
    }
    val viewerAttachLabel = stringResource(R.string.tool_image_card_attach_viewer_label)

    val openPreviewAt: (Int) -> Unit = { idx ->
        if (previewer != null && managedFlags.getOrNull(idx) == true) {
            previewer.open(
                images = imagePaths,
                initialIndex = idx,
                groupKey = messageId,
                sourceBoundsProvider = { page ->
                    val slot = if (images.size > 4) page.coerceAtMost(3) else page
                    tileBounds[slot]?.takeIf { rect ->
                        rect.width > 1f && rect.height > 1f &&
                            rect.bottom > 0f && rect.top < windowHeightPx
                    }
                },
                placeholderBitmapProvider = { page ->
                    val slot = if (images.size > 4) page.coerceAtMost(3) else page
                    tileBitmaps[slot]
                },
                sourceTopAlignedProvider = { page ->
                    val slot = if (images.size > 4) page.coerceAtMost(3) else page
                    topAlignedSlots[slot] == true
                },
                preferLightCanvasProvider = { page ->
                    images.getOrNull(page)?.preferLightCanvas == true
                },
                sourceCornerRadius = OUTER_CORNER_RADIUS,
                editActionLabel = viewerAttachLabel,
                onEditImage = onAttachImage?.let { attachCb ->
                    { path ->
                        if (path.isNotBlank() && ToolImageStore.isManagedToolImageFile(context, File(path))) {
                            attachCb(toAttachableUri(path))
                        }
                    }
                },
            )
        }
    }

    val sourceLabel = remember(payload.sourceKind, payload.serverName, payload.toolName, payload.toolTitle) {
        payload.displaySourceLabel()
    }
    val sourceIcon = if (payload.sourceKind == ToolImageActivityPayload.SOURCE_LOCAL) {
        MiuixIcons.Symbol.Image
    } else {
        MiuixIcons.Symbol.MoreConnections
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (images.size) {
            1 -> {
                val item = images[0]
                val spec = remember(item.width, item.height, assistantOverlay, isWideScreen) {
                    resolveSingleToolImageSpec(
                        widthPx = item.width,
                        heightPx = item.height,
                        assistantOverlay = assistantOverlay,
                        isWideScreen = isWideScreen,
                    )
                }
                topAlignedSlots[0] = spec.isTallCrop
                ToolImageTile(
                    item = item,
                    managed = managedFlags[0],
                    hiddenInViewer = previewer?.isPresenting(messageId, 0) == true,
                    previewerAvailable = previewer != null,
                    surfaceBg = surfaceBg,
                    borderColor = borderColor,
                    corners = TileCorners.Uniform(OUTER_CORNER_RADIUS),
                    contentScale = if (spec.isTinyInside) ContentScale.Inside else ContentScale.Crop,
                    alignment = if (spec.isTallCrop) Alignment.TopCenter else Alignment.Center,
                    innerPadding = if (spec.isTinyInside) 12.dp else 0.dp,
                    cropBadge = when {
                        spec.isTallCrop -> stringResource(R.string.tool_image_card_badge_tall)
                        spec.isWideCrop -> stringResource(R.string.tool_image_card_badge_wide)
                        else -> null
                    },
                    overflowCount = 0,
                    modifier = Modifier.size(width = spec.width, height = spec.height),
                    onBoundsChanged = { tileBounds[0] = it },
                    onBitmapReady = { tileBitmaps[0] = it },
                    onClick = { openPreviewAt(0) },
                )
            }

            2 -> {
                val rowHeight = if (assistantOverlay) 132.dp else 168.dp
                Row(
                    modifier = Modifier
                        .widthIn(max = maxCollageWidth)
                        .fillMaxWidth()
                        .height(rowHeight),
                    horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                ) {
                    images.forEachIndexed { idx, item ->
                        val isTall = item.isTallCandidate()
                        topAlignedSlots[idx] = isTall
                        ToolImageTile(
                            item = item,
                            managed = managedFlags[idx],
                            hiddenInViewer = previewer?.isPresenting(messageId, idx) == true,
                            previewerAvailable = previewer != null,
                            surfaceBg = surfaceBg,
                            borderColor = borderColor,
                            corners = if (idx == 0) {
                                TileCorners(OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS)
                            } else {
                                TileCorners(INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                            },
                            contentScale = ContentScale.Crop,
                            alignment = if (isTall) Alignment.TopCenter else Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onBoundsChanged = { tileBounds[idx] = it },
                            onBitmapReady = { tileBitmaps[idx] = it },
                            onClick = { openPreviewAt(idx) },
                        )
                    }
                }
            }

            3 -> {
                val first = images[0]
                val firstIsLandscape = first.width > 0 && first.height > 0 && first.width > first.height * 1.15f
                if (firstIsLandscape) {
                    val topH = if (assistantOverlay) 118.dp else 152.dp
                    val bottomH = if (assistantOverlay) 94.dp else 118.dp
                    Column(
                        modifier = Modifier
                            .widthIn(max = maxCollageWidth)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                    ) {
                        topAlignedSlots[0] = false
                        ToolImageTile(
                            item = first,
                            managed = managedFlags[0],
                            hiddenInViewer = previewer?.isPresenting(messageId, 0) == true,
                            previewerAvailable = previewer != null,
                            surfaceBg = surfaceBg,
                            borderColor = borderColor,
                            corners = TileCorners(OUTER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(topH),
                            onBoundsChanged = { tileBounds[0] = it },
                            onBitmapReady = { tileBitmaps[0] = it },
                            onClick = { openPreviewAt(0) },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(bottomH),
                            horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                        ) {
                            for (idx in 1..2) {
                                val item = images[idx]
                                val isTall = item.isTallCandidate()
                                topAlignedSlots[idx] = isTall
                                ToolImageTile(
                                    item = item,
                                    managed = managedFlags[idx],
                                    hiddenInViewer = previewer?.isPresenting(messageId, idx) == true,
                                    previewerAvailable = previewer != null,
                                    surfaceBg = surfaceBg,
                                    borderColor = borderColor,
                                    corners = if (idx == 1) {
                                        TileCorners(INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS)
                                    } else {
                                        TileCorners(INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                    },
                                    contentScale = ContentScale.Crop,
                                    alignment = if (isTall) Alignment.TopCenter else Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                    onBoundsChanged = { tileBounds[idx] = it },
                                    onBitmapReady = { tileBitmaps[idx] = it },
                                    onClick = { openPreviewAt(idx) },
                                )
                            }
                        }
                    }
                } else {
                    val totalH = if (assistantOverlay) 184.dp else 232.dp
                    Row(
                        modifier = Modifier
                            .widthIn(max = maxCollageWidth)
                            .fillMaxWidth()
                            .height(totalH),
                        horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                    ) {
                        val firstTall = first.isTallCandidate()
                        topAlignedSlots[0] = firstTall
                        ToolImageTile(
                            item = first,
                            managed = managedFlags[0],
                            hiddenInViewer = previewer?.isPresenting(messageId, 0) == true,
                            previewerAvailable = previewer != null,
                            surfaceBg = surfaceBg,
                            borderColor = borderColor,
                            corners = TileCorners(OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS),
                            contentScale = ContentScale.Crop,
                            alignment = if (firstTall) Alignment.TopCenter else Alignment.Center,
                            modifier = Modifier
                                .weight(1.18f)
                                .fillMaxHeight(),
                            onBoundsChanged = { tileBounds[0] = it },
                            onBitmapReady = { tileBitmaps[0] = it },
                            onClick = { openPreviewAt(0) },
                        )
                        Column(
                            modifier = Modifier
                                .weight(0.82f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                        ) {
                            for (idx in 1..2) {
                                val item = images[idx]
                                val isTall = item.isTallCandidate()
                                topAlignedSlots[idx] = isTall
                                ToolImageTile(
                                    item = item,
                                    managed = managedFlags[idx],
                                    hiddenInViewer = previewer?.isPresenting(messageId, idx) == true,
                                    previewerAvailable = previewer != null,
                                    surfaceBg = surfaceBg,
                                    borderColor = borderColor,
                                    corners = if (idx == 1) {
                                        TileCorners(INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                    } else {
                                        TileCorners(INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                    },
                                    contentScale = ContentScale.Crop,
                                    alignment = if (isTall) Alignment.TopCenter else Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    onBoundsChanged = { tileBounds[idx] = it },
                                    onBitmapReady = { tileBitmaps[idx] = it },
                                    onClick = { openPreviewAt(idx) },
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                val cellHeight = if (assistantOverlay) 104.dp else 132.dp
                val overflow = (images.size - 4).coerceAtLeast(0)
                Column(
                    modifier = Modifier
                        .widthIn(max = maxCollageWidth)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                ) {
                    for (row in 0..1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(cellHeight),
                            horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                        ) {
                            for (col in 0..1) {
                                val idx = row * 2 + col
                                val item = images[idx]
                                val isTall = item.isTallCandidate()
                                topAlignedSlots[idx] = isTall
                                val isHidden = if (idx == 3 && overflow > 0) {
                                    previewer?.isPresentingInRange(messageId, 3..images.lastIndex) == true
                                } else {
                                    previewer?.isPresenting(messageId, idx) == true
                                }
                                val corners = when (idx) {
                                    0 -> TileCorners(OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                    1 -> TileCorners(INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                    2 -> TileCorners(INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS)
                                    else -> TileCorners(INNER_CORNER_RADIUS, INNER_CORNER_RADIUS, OUTER_CORNER_RADIUS, INNER_CORNER_RADIUS)
                                }
                                ToolImageTile(
                                    item = item,
                                    managed = managedFlags[idx],
                                    hiddenInViewer = isHidden,
                                    previewerAvailable = previewer != null,
                                    surfaceBg = surfaceBg,
                                    borderColor = borderColor,
                                    corners = corners,
                                    contentScale = ContentScale.Crop,
                                    alignment = if (isTall) Alignment.TopCenter else Alignment.Center,
                                    overflowCount = if (idx == 3) overflow else 0,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                    onBoundsChanged = { tileBounds[idx] = it },
                                    onBitmapReady = { tileBitmaps[idx] = it },
                                    onClick = { openPreviewAt(idx) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 操作栏与来源标注：与 GeneratedImageMessageCard 保持一致的轻量风格
        if (!assistantOverlay && validImages.isNotEmpty()) {
            val firstValidPath = validImages.first().filePath
            Row(
                modifier = Modifier
                    .widthIn(max = maxCollageWidth)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ImageCardChipButton(
                    icon = MiuixIcons.Symbol.Download,
                    label = when {
                        saving -> stringResource(R.string.imagegen_card_saving)
                        validImages.size > 1 -> stringResource(R.string.imagegen_card_save_all)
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
                                validImages.count { img ->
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
                                GeneratedImageStore.shareImage(context, firstValidPath)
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
                if (onAttachImage != null) {
                    ImageCardChipButton(
                        icon = MiuixIcons.Symbol.AiWriting,
                        label = stringResource(R.string.tool_image_card_action_attach),
                        surfaceBg = surfaceBg,
                        contentColor = titleColor,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAttachImage(toAttachableUri(firstValidPath))
                            Toast.makeText(
                                context,
                                resources.getString(R.string.tool_image_card_attach_loaded_hint),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
                if (sourceLabel.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(sourceIcon),
                            contentDescription = null,
                            tint = summaryColor.copy(alpha = 0.78f),
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = sourceLabel,
                            fontSize = 11.5.sp,
                            color = summaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else if (assistantOverlay && sourceLabel.isNotBlank()) {
            Row(
                modifier = Modifier.widthIn(max = maxCollageWidth),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = rememberSymbolPainter(sourceIcon),
                    contentDescription = null,
                    tint = summaryColor.copy(alpha = 0.78f),
                    modifier = Modifier.size(11.dp),
                )
                Text(
                    text = sourceLabel,
                    fontSize = 11.sp,
                    color = summaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Immutable
private data class TileCorners(
    val topStart: Dp,
    val topEnd: Dp,
    val bottomEnd: Dp,
    val bottomStart: Dp,
) {
    val isUniform: Boolean
        get() = topStart == topEnd && topEnd == bottomEnd && bottomEnd == bottomStart

    companion object {
        fun Uniform(radius: Dp) = TileCorners(radius, radius, radius, radius)
    }
}

@Composable
private fun ToolImageTile(
    item: ToolImageActivityPayload.ToolImageItem,
    managed: Boolean,
    hiddenInViewer: Boolean,
    previewerAvailable: Boolean,
    surfaceBg: Color,
    borderColor: Color,
    corners: TileCorners,
    contentScale: ContentScale,
    alignment: Alignment,
    modifier: Modifier = Modifier,
    innerPadding: Dp = 0.dp,
    cropBadge: String? = null,
    overflowCount: Int = 0,
    onBoundsChanged: (Rect) -> Unit,
    onBitmapReady: (ImageBitmap) -> Unit,
    onClick: () -> Unit,
) {
    val bitmap = if (managed) {
        rememberChatImageBitmap(source = item.filePath, maxDimensionPx = 1600)
    } else {
        null
    }
    if (bitmap != null) {
        onBitmapReady(bitmap)
    }
    // 命中同步 LRU 缓存时直接 1f 零延迟显示；异步 IO 首解码完成后在绘制阶段 140ms 柔和落位。
    val initiallyAvailable = remember(item.filePath) { bitmap != null }
    val revealAlpha = remember(item.filePath) { Animatable(if (initiallyAvailable) 1f else 0f) }
    LaunchedEffect(item.filePath, bitmap != null) {
        if (bitmap != null && revealAlpha.value < 1f) {
            revealAlpha.animateTo(1f, tween(durationMillis = IMAGE_REVEAL_MS))
        }
    }
    val tileBg = if (managed && item.preferLightCanvas && bitmap != null) {
        LightImageCanvasColor
    } else {
        surfaceBg
    }
    val borderModifier = if (corners.isUniform) {
        Modifier.squircleBorder(0.75.dp, borderColor, corners.topStart)
    } else {
        Modifier.border(
            width = 0.5.dp,
            color = borderColor,
            shape = RoundedCornerShape(corners.topStart, corners.topEnd, corners.bottomEnd, corners.bottomStart),
        )
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                if (coords.isAttached) onBoundsChanged(coords.boundsInWindow())
            }
            .graphicsLayer {
                alpha = if (hiddenInViewer) 0f else 1f
            }
            .squircleSurface(
                color = tileBg,
                topStart = corners.topStart,
                topEnd = corners.topEnd,
                bottomEnd = corners.bottomEnd,
                bottomStart = corners.bottomStart,
            )
            .then(borderModifier)
            .clickable(enabled = managed && bitmap != null && previewerAvailable, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            bitmap != null -> {
                Image(
                    bitmap = bitmap,
                    contentDescription = stringResource(R.string.tool_image_card_desc),
                    contentScale = contentScale,
                    alignment = alignment,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .graphicsLayer { alpha = revealAlpha.value },
                )
                if (!cropBadge.isNullOrBlank() && overflowCount == 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.52f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = cropBadge,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.94f),
                        )
                    }
                }
                if (overflowCount > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "+$overflowCount",
                            style = MiuixTheme.textStyles.title3.copy(
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = Color.White.copy(alpha = 0.96f),
                        )
                    }
                }
            }

            !managed -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(12.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Image),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.imagegen_card_image_missing),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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

private fun ToolImageActivityPayload.ToolImageItem.isTallCandidate(): Boolean =
    width > 0 && height > 0 && (width.toFloat() / height.toFloat()) < TALL_IMAGE_RATIO_THRESHOLD

private const val TALL_IMAGE_RATIO_THRESHOLD = 0.48f
private const val WIDE_IMAGE_RATIO_THRESHOLD = 2.35f
private const val MIN_DISPLAY_ASPECT_RATIO = 0.62f
private const val MAX_DISPLAY_ASPECT_RATIO = 2.15f
private const val TINY_IMAGE_MAX_EDGE_PX = 320
private const val IMAGE_REVEAL_MS = 140
private val OUTER_CORNER_RADIUS = 16.dp
private val INNER_CORNER_RADIUS = 4.dp
private val COLLAGE_GAP = 3.dp
