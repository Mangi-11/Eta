package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AgentConversationLoadState(
    isLoading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (isLoading || !failed) {
                CircularProgressIndicator()
                Text(
                    text = stringResource(R.string.conversation_loading),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                Text(text = stringResource(R.string.conversation_load_failed))
                TextButton(
                    text = stringResource(R.string.action_retry),
                    onClick = onRetry,
                )
            }
        }
    }
}

@Composable
internal fun AgentHistoryLoadStatus(
    state: ConversationHistoryLoadState,
    enabled: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var displayState by remember { mutableStateOf(state) }
    if (state != ConversationHistoryLoadState.Idle) {
        displayState = state
    }
    if (displayState == ConversationHistoryLoadState.Idle) return

    val capsuleModifier = modifier
        .clip(CircleShape)
        .background(MiuixTheme.colorScheme.surfaceContainer)
        .border(
            width = 0.5.dp,
            color = MiuixTheme.colorScheme.outline.copy(alpha = 0.5f),
            shape = CircleShape,
        )

    when (displayState) {
        ConversationHistoryLoadState.Loading -> Box(
            modifier = capsuleModifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(size = 16.dp)
        }

        ConversationHistoryLoadState.Failed -> Box(
            modifier = capsuleModifier
                .clickable(enabled = enabled, onClick = onRetry)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.conversation_retry_earlier_messages),
                style = MiuixTheme.textStyles.footnote1,
                color = if (enabled) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.disabledOnSurface
                },
            )
        }

        ConversationHistoryLoadState.Idle -> Unit
    }
}
