package io.github.mangi.eta.ui.screens.providers

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.CustomBodyFilter
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val CUSTOM_BODY_PLACEHOLDER = "{\"temperature\": 0.7}"

internal fun customBodyValidationMessage(
    context: Context,
    rawJson: String,
): String? = when (val parsed = CustomBodyFilter.parseJsonObject(rawJson)) {
    is CustomBodyFilter.ParseResult.Valid -> null
    is CustomBodyFilter.ParseResult.Invalid -> customBodyErrorMessage(context, parsed.error)
}

internal fun customBodyErrorMessage(
    context: Context,
    error: CustomBodyFilter.CustomBodyValidationError,
): String = when (error) {
    CustomBodyFilter.CustomBodyValidationError.TooLarge ->
        context.getString(R.string.provider_i18n_custom_body_err_too_large)
    CustomBodyFilter.CustomBodyValidationError.InvalidJson ->
        context.getString(R.string.provider_i18n_custom_body_err_invalid_json)
    CustomBodyFilter.CustomBodyValidationError.NotJsonObject ->
        context.getString(R.string.provider_i18n_custom_body_err_not_object)
    CustomBodyFilter.CustomBodyValidationError.BlankKey ->
        context.getString(R.string.provider_i18n_custom_body_err_blank_key)
    is CustomBodyFilter.CustomBodyValidationError.ProtectedKey ->
        context.getString(R.string.provider_i18n_custom_body_err_protected_key, error.key)
}

internal fun LazyListScope.providerCustomBodyEditor(
    customBodyJson: String,
    onCustomBodyJsonChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    @StringRes summaryRes: Int = R.string.provider_i18n_custom_body_summary,
    thinkingEnabled: Boolean = true,
    enabled: Boolean = true,
) {
    item(key = "custom_body") {
        ProviderCustomBodySection(
            customBodyJson = customBodyJson,
            onCustomBodyJsonChange = onCustomBodyJsonChange,
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            summary = stringResource(summaryRes),
            thinkingEnabled = thinkingEnabled,
            enabled = enabled,
        )
    }
}

@Composable
internal fun ProviderCustomBodySection(
    customBodyJson: String,
    onCustomBodyJsonChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    summary: String = stringResource(R.string.provider_i18n_custom_body_summary),
    thinkingEnabled: Boolean = true,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val parsed = remember(customBodyJson) { CustomBodyFilter.parseJsonObject(customBodyJson) }
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f)
    val countTitle = when (parsed) {
        is CustomBodyFilter.ParseResult.Valid -> if (parsed.entries.isEmpty()) {
            stringResource(R.string.provider_i18n_custom_body_unset)
        } else {
            pluralStringResource(
                R.plurals.provider_i18n_custom_body_count,
                parsed.entries.size,
                parsed.entries.size,
            )
        }
        is CustomBodyFilter.ParseResult.Invalid ->
            stringResource(R.string.provider_i18n_custom_body_invalid_title)
    }
    val titleColor = if (parsed is CustomBodyFilter.ParseResult.Invalid) {
        BasicComponentDefaults.titleColor(color = StatusError)
    } else {
        BasicComponentDefaults.titleColor()
    }
    val toggleDescription = stringResource(if (expanded) R.string.speech_collapse else R.string.speech_expand)

    ProviderSection(title = stringResource(R.string.provider_i18n_custom_body)) {
        BasicComponent(
            title = countTitle,
            titleColor = titleColor,
            summary = summary,
            enabled = enabled,
            endActions = {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                    contentDescription = toggleDescription,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    modifier = Modifier.rotate(chevronRotation),
                )
            },
            onClick = { onExpandedChange(!expanded) },
        )
        if (expanded) {
            val textState = rememberDraftTextFieldState(customBodyJson, onCustomBodyJsonChange)
            val formatted = remember(parsed) {
                (parsed as? CustomBodyFilter.ParseResult.Valid)
                    ?.entries
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(CustomBodyFilter::formatJsonObject)
            }
            val errorMessage = (parsed as? CustomBodyFilter.ParseResult.Invalid)?.let {
                customBodyErrorMessage(context, it.error)
            }
            val hasThinkingKeys = (parsed as? CustomBodyFilter.ParseResult.Valid)?.hasThinkingKeys == true
            val helperText = when {
                errorMessage != null -> errorMessage
                hasThinkingKeys && !thinkingEnabled ->
                    stringResource(R.string.provider_i18n_custom_body_thinking_disabled_hint)
                hasThinkingKeys ->
                    stringResource(R.string.provider_i18n_custom_body_thinking_hint)
                else ->
                    stringResource(R.string.provider_i18n_custom_body_hint)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp),
            ) {
                TextField(
                    state = textState,
                    enabled = enabled,
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 12),
                    textStyle = MiuixTheme.textStyles.body2.copy(fontFamily = FontFamily.Monospace),
                    label = CUSTOM_BODY_PLACEHOLDER,
                    useLabelAsPlaceholder = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = helperText,
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (errorMessage != null) StatusError else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
                if (formatted != null && formatted != customBodyJson.trim()) {
                    Text(
                        text = stringResource(R.string.provider_i18n_custom_body_format),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = enabled) { onCustomBodyJsonChange(formatted) }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
