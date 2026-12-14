package io.github.mangi.eta.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextFieldColors
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 与 Miuix TextField 内部指标保持一致（TextFieldDefaults 中以下常量为 internal）。
private val SecureTextFieldBorderWidth = 2.dp
private const val SecureLabelNormalSp = 17f
private const val SecureLabelFloatingSp = 10f

/**
 * Miuix 风格的敏感文本输入框（用于 API Key、Bearer Token、OAuth Client Secret 等密钥）。
 *
 * 默认使用 [KeyboardType.Ascii] 并关闭自动纠错，避免 `KeyboardType.Password` 触发系统密码安全键盘
 * （如 ColorOS 安全键盘），导致相邻输入框切换焦点时软键盘切出切入或无法粘贴密钥；
 * 密文遮罩、禁复制/剪切及密码语义仍由 [BasicSecureTextField] 负责。
 */
@Composable
internal fun SecureTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    visible: Boolean = false,
    enabled: Boolean = true,
    colors: TextFieldColors = TextFieldDefaults.textFieldColors(),
    keyboardOptions: KeyboardOptions = KeyboardOptions(
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Ascii,
    ),
    inputTransformation: InputTransformation? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hasText by remember(state) { derivedStateOf { state.text.isNotEmpty() } }
    val labelFloating = label.isNotEmpty() && hasText
    val insideMargin = TextFieldDefaults.InsideMargin
    val borderWidthState = animateDpAsState(if (focused) SecureTextFieldBorderWidth else 0.dp)
    val borderColorState = animateColorAsState(if (focused) colors.borderColor else colors.backgroundColor)
    val labelOffsetState = animateDpAsState(if (labelFloating) -insideMargin.height / 2 else 0.dp)
    val labelScaleState = animateFloatAsState(
        if (labelFloating) SecureLabelFloatingSp / SecureLabelNormalSp else 1f,
    )
    val hasTrailingIcon = trailingIcon != null
    val paddingModifier = remember(hasTrailingIcon, insideMargin) {
        if (hasTrailingIcon) {
            Modifier.padding(start = insideMargin.width, top = insideMargin.height, bottom = insideMargin.height)
        } else {
            Modifier.padding(horizontal = insideMargin.width, vertical = insideMargin.height)
        }
    }
    val cursorBrush = remember(colors.borderColor) { SolidColor(colors.borderColor) }
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

    BasicSecureTextField(
        state = state,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        enabled = enabled,
        interactionSource = interaction,
        keyboardOptions = keyboardOptions,
        inputTransformation = inputTransformation,
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        textStyle = MiuixTheme.textStyles.main.copy(color = MiuixTheme.colorScheme.onSurface),
        cursorBrush = cursorBrush,
        decorator = { inner ->
            Box(
                modifier = Modifier
                    .squircleBackground(color = colors.backgroundColor, cornerRadius = TextFieldDefaults.CornerRadius)
                    .squircleBorder(
                        width = { borderWidthState.value },
                        color = { borderColorState.value },
                        cornerRadius = TextFieldDefaults.CornerRadius,
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.weight(1f).then(paddingModifier),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        if (label.isNotEmpty()) {
                            Text(
                                text = label,
                                fontSize = SecureLabelNormalSp.sp,
                                color = colors.labelColor,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .offset { IntOffset(0, labelOffsetState.value.roundToPx()) }
                                    .graphicsLayer {
                                        val s = labelScaleState.value
                                        scaleX = s
                                        scaleY = s
                                        transformOrigin = TransformOrigin(if (isLtr) 0f else 1f, 0f)
                                    },
                                textAlign = TextAlign.Start,
                            )
                        }
                        Box(
                            modifier = Modifier.offset(y = if (labelFloating) insideMargin.height / 2 else 0.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            inner()
                        }
                    }
                    trailingIcon?.let { icon ->
                        Box(modifier = Modifier.padding(end = 6.dp)) {
                            icon()
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun SecretVisibilityToggleButton(
    visible: Boolean,
    enabled: Boolean = true,
    onToggle: () -> Unit,
) {
    IconButton(
        onClick = onToggle,
        enabled = enabled,
    ) {
        Icon(
            painter = rememberSymbolPainter(
                if (visible) MiuixIcons.Symbol.Show else MiuixIcons.Symbol.Hide,
            ),
            contentDescription = stringResource(
                if (visible) R.string.page_hide_bb0e7e else R.string.page_show_71b677,
            ),
            tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
        )
    }
}
