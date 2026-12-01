package io.github.mangi.eta.ui.screens.assistant

import top.yukonga.miuix.kmp.basic.SmallTitle
import io.github.mangi.eta.ui.components.chat.AssistantBadge
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.model.ProactiveGoalStep
import io.github.mangi.eta.data.model.TaskModelBinding
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.time.LocalDate
import java.util.UUID
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun ProactiveGoalEditorScreen(goalId: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = assistantSettings()
    var initialized by remember(goalId) { mutableStateOf(goalId == null) }
    var failed by remember(goalId) { mutableStateOf(false) }
    var saving by remember(goalId) { mutableStateOf(false) }
    var title by remember(goalId) { mutableStateOf("") }
    var why by remember(goalId) { mutableStateOf("") }
    var category by remember(goalId) { mutableStateOf("") }
    var due by remember(goalId) { mutableStateOf("") }
    var interval by remember(goalId) { mutableStateOf(false) }
    var intervalHours by remember(goalId) { mutableStateOf("24") }
    var hour by remember(goalId) { mutableStateOf(9) }
    var minute by remember(goalId) { mutableStateOf(0) }
    var steps by remember(goalId) { mutableStateOf(emptyList<ProactiveGoalStep>()) }
    var model by remember(goalId) { mutableStateOf(TaskModelBinding()) }

    LaunchedEffect(goalId) {
        if (goalId != null) {
            val goal = assistantIo { runCatching { ProactiveGoalRepository.get(goalId, context) }.getOrNull() }
            if (goal == null) {
                failed = true
            } else {
                title = goal.title
                why = goal.why
                category = goal.category
                due = goal.dueDate.orEmpty()
                interval = goal.checkEveryHours > 0
                intervalHours = goal.checkEveryHours.takeIf { it > 0 }?.toString() ?: "24"
                hour = goal.checkHour
                minute = goal.checkMinute
                steps = ProactiveGoalRepository.steps(goal)
                model = TaskModelBinding(goal.modelId, goal.reasoningEffort)
                initialized = true
            }
        }
    }

    val hours = if (interval) intervalHours.toIntOrNull()?.takeIf { it > 0 } else 0
    val parsedDue = due.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it).toString() }.getOrNull() }
    val valid = title.isNotBlank() && hours != null && (due.isBlank() || parsedDue == due)
    fun save() {
        if (!initialized || saving || hours == null || !valid) return
        saving = true
        val savedTitle = title.trim()
        val savedWhy = why.trim()
        val savedCategory = category.trim()
        val savedHour = hour
        val savedMinute = minute
        val savedSteps = steps.filter { it.title.isNotBlank() }.map { it.copy(title = it.title.trim()) }
        val savedModel = model
        val now = System.currentTimeMillis()
        fun populate(goal: ProactiveGoalEntity): ProactiveGoalEntity {
            val completed = ProactiveGoalRepository.steps(goal).filter { it.completed }.mapTo(hashSetOf()) { it.title }
            return goal.copy(title = savedTitle, why = savedWhy, category = savedCategory, dueDate = parsedDue,
                stepsJson = ProactiveGoalRepository.encodeSteps(savedSteps.map { it.copy(completed = it.completed || it.title in completed) }),
                checkEveryHours = hours, checkHour = savedHour, checkMinute = savedMinute,
                modelId = savedModel.modelId, reasoningEffort = savedModel.reasoningEffort, updatedAt = now)
        }
        scope.assistantOperation(context) {
            try {
                val saved = assistantIo {
                    if (goalId == null) {
                        ProactiveGoalRepository.save(populate(ProactiveGoalEntity(UUID.randomUUID().toString(), savedTitle,
                            createdAt = now, updatedAt = now)), context)
                        true
                    } else ProactiveGoalRepository.update(goalId, context, ::populate) != null
                }
                if (saved) onBack() else Toast.makeText(context, R.string.assistant_load_error, Toast.LENGTH_SHORT).show()
            } finally { saving = false }
        }
    }

    ScaffoldPage(title = stringResource(if (goalId == null) R.string.assistant_goal_new else R.string.route_proactive_goal_editor),
        onBack = onBack) {
        if (!initialized) {
            if (failed) item { FooterHint(text = stringResource(R.string.assistant_load_error)) }
        } else {
            item(key = "details") {
                AssistantCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingsTextField(stringResource(R.string.assistant_goal_title), title, enabled = !saving) { title = it.take(160) }
                        SettingsTextField(stringResource(R.string.assistant_goal_why), why, singleLine = false, enabled = !saving) { why = it.take(2000) }
                        SettingsTextField(stringResource(R.string.assistant_goal_category), category, enabled = !saving) { category = it.take(80) }
                        SettingsTextField(stringResource(R.string.assistant_goal_due), due, enabled = !saving) { due = it.take(10) }
                    }
                    GlassDropdownPreference(title = stringResource(R.string.assistant_goal_cadence),
                        items = listOf(stringResource(R.string.assistant_goal_daily_mode), stringResource(R.string.assistant_goal_interval_mode)),
                        selectedIndex = if (interval) 1 else 0, backdrop = currentGlassOverlayBackdrop(),
                        enabled = !saving, onSelectedIndexChange = { interval = it == 1 })
                    if (interval) Column(Modifier.padding(16.dp)) {
                        SettingsTextField(stringResource(R.string.assistant_goal_interval_hours), intervalHours, enabled = !saving) {
                            intervalHours = it.filter(Char::isDigit).take(9)
                        }
                    } else AssistantTimePreference(stringResource(R.string.assistant_goal_daily_time), hour, minute, !saving) { h, m ->
                        hour = h
                        minute = m
                    }
                }
            }
            item(key = "steps") {
                SmallTitle(stringResource(R.string.assistant_goal_steps))
                AssistantCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        steps.forEachIndexed { index, step ->
                            SettingsTextField(stringResource(R.string.assistant_goal_step, index + 1), step.title, enabled = !saving) { text ->
                                steps = steps.mapIndexed { idx, old -> if (idx == index) old.copy(title = text.take(240)) else old }
                            }
                            if (step.completed) AssistantBadge(stringResource(R.string.assistant_goal_step_done))
                            TextButton(text = stringResource(R.string.assistant_goal_remove_step, index + 1), enabled = !saving,
                                onClick = { steps = steps.filterIndexed { idx, _ -> idx != index } })
                        }
                        TextButton(text = stringResource(R.string.assistant_goal_add_step), enabled = steps.size < 30 && !saving,
                            onClick = { steps = steps + ProactiveGoalStep("") })
                    }
                }
            }
            item(key = "model") {
                AssistantCard {
                    TaskModelBindingPreferences(model, { model = it }, settings.heartbeatCheckModel,
                        stringResource(R.string.assistant_goal_follow_model), enabled = !saving)
                }
            }
            item(key = "save") {
                if (!valid) FooterHint(text = stringResource(R.string.assistant_goal_invalid))
                AssistantCard {
                    ArrowPreference(title = stringResource(R.string.action_save), enabled = valid && !saving, onClick = ::save)
                }
            }
        }
    }
}
