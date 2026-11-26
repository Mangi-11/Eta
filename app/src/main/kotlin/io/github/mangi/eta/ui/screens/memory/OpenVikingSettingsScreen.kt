package io.github.mangi.eta.ui.screens.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.OpenVikingPeerScope
import io.github.mangi.eta.data.model.OpenVikingPurpose
import io.github.mangi.eta.data.model.OpenVikingQueryExpansion
import io.github.mangi.eta.data.model.OpenVikingRewriteMode
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.model.openVikingNumericFields
import io.github.mangi.eta.ui.model.openVikingSummaryText
import io.github.mangi.eta.ui.state.OpenVikingSettingsStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog

@Composable
internal fun OpenVikingSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context, scope) { OpenVikingSettingsStore(context, scope) }
    DisposableEffect(store) {
        store.start()
        onDispose { store.close() }
    }
    OpenVikingSettingsPage(store, onBack)
}

@Composable
internal fun OpenVikingSettingsPage(store: OpenVikingSettingsStore, onBack: () -> Unit) {
    val state by store.uiState.collectAsStateWithLifecycle()
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<ClearAction?>(null) }
    val title = stringResource(R.string.openviking_settings_title)
    val dialog: @Composable () -> Unit = {
        val action = confirm
        val dialogTitle = stringResource(if (action == ClearAction.Key) R.string.openviking_clear_key else R.string.openviking_clear_local)
        val message = stringResource(if (action == ClearAction.Key) R.string.openviking_clear_key_confirm else R.string.openviking_clear_local_confirm)
        val onDismiss = { confirm = null }
        val onConfirm: () -> Unit = {
            confirm = null
            if (action == ClearAction.Key) store.clearKey() else store.clearLocalCache()
        }
        GlassDialog(
            show = action != null, backdrop = currentGlassOverlayBackdrop(), title = dialogTitle,
            summary = message, onDismissRequest = onDismiss,
        ) {
            DialogActions(
                confirmText = dialogTitle, destructive = true, confirmEnabled = !state.busy,
                onCancel = onDismiss, onConfirm = onConfirm,
            )
        }
    }
    ScaffoldPage(title = title, onBack = onBack, modifier = Modifier.imePadding(), overlay = dialog) {
        if (!state.loaded) {
            item(key = "loading") {
                OVNote(state.message ?: stringResource(R.string.openviking_loading))
            }
        } else {
            item(key = "enabled") {
                Card(Modifier.padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 12.dp)) {
                    OVSwitch(
                        R.string.openviking_enabled, state.settings.enabled, !state.busy,
                        R.string.openviking_enabled_summary, store::setEnabled,
                    )
                }
            }
            if (state.settings.enabled) {
                item(key = "capability") {
                    Column {
                        OVNote(stringResource(R.string.openviking_capability_notice))
                        if (!state.parentMemoryEnabled) OVNote(stringResource(R.string.openviking_status_parent_disabled))
                        if (state.credentialUnavailable) OVNote(stringResource(R.string.openviking_credentials_unavailable))
                    }
                }
                item(key = "connection") {
                    val s = state.settings
                    OVSection(stringResource(R.string.openviking_basic)) {
                        OVFields {
                            OVField(stringResource(R.string.openviking_base_url), s.baseUrl) { store.edit { current -> current.copy(baseUrl = it) } }
                            OVField(stringResource(R.string.openviking_api_key), state.apiKey, secret = true) { store.editKey(it) }
                            OVField(stringResource(R.string.openviking_actor_peer), s.actorPeer) { store.edit { current -> current.copy(actorPeer = it) } }
                        }
                    }
                }
                item(key = "identity-notice") { OVNote(stringResource(R.string.openviking_identity_notice)) }
                item(key = "features") {
                    val s = state.settings
                    OVSection(stringResource(R.string.openviking_features)) {
                        OVSwitch(R.string.openviking_auto_recall, s.autoRecall, !state.busy) { store.edit { current -> current.copy(autoRecall = it) } }
                        OVSwitch(R.string.openviking_profile_injection, s.profileInjection, !state.busy) { store.edit { current -> current.copy(profileInjection = it) } }
                        OVSwitch(R.string.openviking_persona_prompt, s.soulPromptEnabled, !state.busy,
                            R.string.openviking_persona_prompt_summary, store::setSoulPromptEnabled)
                        OVSwitch(R.string.openviking_auto_capture, s.autoCapture, !state.busy,
                            R.string.openviking_capture_notice) { store.edit { current -> current.copy(autoCapture = it) } }
                        OVSwitch(R.string.openviking_tools_enabled, s.toolsEnabled, !state.busy) { store.edit { current -> current.copy(toolsEnabled = it) } }
                        OVSwitch(R.string.openviking_allow_store, s.allowExplicitStore, !state.busy) { store.edit { current -> current.copy(allowExplicitStore = it) } }
                        OVSwitch(R.string.openviking_allow_forget, s.allowForget, !state.busy) { store.edit { current -> current.copy(allowForget = it) } }
                    }
                }
                item(key = "sync") {
                    val s = state.settings
                    OVSection(stringResource(R.string.openviking_connection_sync)) {
                        OVSwitch(R.string.openviking_allow_metered_sync, s.allowMeteredSync, !state.busy) {
                            store.edit { current -> current.copy(allowMeteredSync = it) }
                        }
                        val summary = openVikingSummaryText(
                            LocalContext.current, s, state.status,
                            state.apiKey.isNotBlank() && !state.credentialUnavailable, state.parentMemoryEnabled,
                        )
                        BasicComponent(
                            title = summary,
                            summary = stringResource(
                                R.string.openviking_sync_counts, state.status.queued, state.status.uncertain, state.status.evictedCount,
                            ),
                        )
                        Column {
                            if (state.status.lastSuccessAt > 0) {
                                val timestamp = state.status.lastSuccessAt
                                val configuration = LocalConfiguration.current
                                val formatted = remember(timestamp, configuration) {
                                    java.text.DateFormat.getDateTimeInstance().format(java.util.Date(timestamp))
                                }
                                OVNote(stringResource(R.string.openviking_last_sync, formatted))
                            }
                            if (state.status.uncertain > 0) OVNote(stringResource(R.string.openviking_uncertain_help))
                        }
                        OVFields {
                            OVButton(stringResource(R.string.openviking_test_connection), !state.busy, store::testConnection)
                            OVButton(stringResource(R.string.openviking_sync_now), !state.busy, store::syncNow)
                            OVButton(stringResource(R.string.openviking_refresh_status), !state.busy, store::refreshStatus)
                            OVButton(stringResource(R.string.openviking_clear_key), !state.busy, { confirm = ClearAction.Key })
                            OVButton(stringResource(R.string.openviking_clear_local), !state.busy, { confirm = ClearAction.Local })
                        }
                    }
                }
                item(key = "advanced") {
                    OVSection(stringResource(R.string.openviking_advanced)) {
                        ArrowPreference(
                            title = stringResource(if (advanced) R.string.openviking_collapse else R.string.openviking_expand),
                            onClick = { advanced = !advanced },
                        )
                        if (advanced) {
                            val s = state.settings
                            OVChoice(R.string.openviking_peer_scope,
                                listOf(R.string.openviking_scope_actor, R.string.openviking_scope_all), s.peerScope.ordinal) {
                                store.edit { current -> current.copy(peerScope = OpenVikingPeerScope.entries[it]) }
                            }
                            OVChoice(R.string.openviking_query_expansion,
                                listOf(R.string.openviking_off, R.string.openviking_auto), s.queryExpansion.ordinal) {
                                store.edit { current -> current.copy(queryExpansion = OpenVikingQueryExpansion.entries[it]) }
                            }
                            OVChoice(R.string.openviking_rewrite,
                                listOf(R.string.openviking_off, R.string.openviking_auto, R.string.openviking_on), s.rewrite.ordinal) {
                                store.edit { current -> current.copy(rewrite = OpenVikingRewriteMode.entries[it]) }
                            }
                            if (s.rewrite != OpenVikingRewriteMode.OFF) {
                                OVNote(stringResource(R.string.openviking_rewrite_deadline_hint))
                            }
                            OVChoice(R.string.openviking_purpose,
                                listOf(R.string.openviking_purpose_chat, R.string.openviking_purpose_coding), s.purpose.ordinal) {
                                store.edit { current -> current.copy(purpose = OpenVikingPurpose.entries[it]) }
                            }
                            OVSwitch(R.string.openviking_capture_assistant, s.captureAssistantReplies, !state.busy,
                                R.string.openviking_capture_assistant_summary) { store.edit { current -> current.copy(captureAssistantReplies = it) } }
                        }
                    }
                }
                if (advanced) {
                    items(openVikingNumericFields, key = { it.first }) { (field, resource) ->
                        OVFields {
                            OVField(stringResource(resource), state.numericDrafts[field].orEmpty()) {
                                store.editNumber(field, it)
                            }
                        }
                    }
                }
            }
            item(key = "save") {
                OVFields {
                    OVButton(
                        stringResource(if (state.busy) R.string.openviking_working else R.string.openviking_save),
                        !state.busy, store::save, primary = true,
                    )
                    state.message?.let { OVNote(it) }
                }
            }
        }
    }
}

private enum class ClearAction { Key, Local }

@Composable
private fun OVSection(title: String, content: @Composable () -> Unit) {
    SmallTitle(title)
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) { content() }
}

@Composable
private fun OVSwitch(
    title: Int,
    checked: Boolean,
    enabled: Boolean,
    summary: Int? = null,
    onChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        title = stringResource(title),
        checked = checked,
        enabled = enabled,
        summary = if (summary == null) null else stringResource(summary),
        onCheckedChange = onChange,
    )
}

@Composable
private fun OVChoice(title: Int, items: List<Int>, selected: Int, onChange: (Int) -> Unit) {
    GlassDropdownPreference(
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(title),
        items = items.map { stringResource(it) },
        selectedIndex = selected,
        onSelectedIndexChange = onChange,
    )
}

@Composable
private fun OVFields(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        content()
    }
}

@Composable
private fun OVField(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    SettingsTextField(label = label, value = value, secret = secret, onChange = onChange)
}

@Composable
private fun OVButton(text: String, enabled: Boolean, onClick: () -> Unit, primary: Boolean = false) {
    TextButton(
        text = text,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = if (primary) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
        onClick = onClick,
    )
}

@Composable
private fun OVNote(text: String) {
    Text(text = text, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
}
