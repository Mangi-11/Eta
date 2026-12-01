package io.github.mangi.eta.data.db

import io.github.mangi.eta.agent.proactive.ProactiveMainSessionMerger
import io.github.mangi.eta.agent.proactive.ProactiveTurnPostProcessor
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.data.model.PersonalAssistantSession
import io.github.mangi.eta.data.model.FeedBriefCard
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.ProviderAuthModes
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EtaDatabaseMigrationTest {
    @Test
    fun migration6To32PreservesDataAndMovesCompleteConversationContext() {
        val context = RuntimeEnvironment.getApplication() as Context
        val databaseName = "migration-${UUID.randomUUID()}.db"
        createVersion6Database(context, databaseName)

        val migration16To17WithMcpData = Migration(16, 17) { database ->
            EtaDatabase.MIGRATION_16_17.migrate(database)
            database.execSQL(
                "INSERT INTO mcp_servers (id, name, url, enabled, protocol_mode, " +
                    "authorization_type, tools_json, enabled_tool_names_json, created_at, " +
                    "sort_order, last_refreshed_at, last_protocol_version) VALUES " +
                    "('mcp-1', 'MCP', 'http://127.0.0.1:8787/mcp', 1, 'auto', 'none', " +
                    "'[]', '[]', 1, 0, 2, '2026-07-28')"
            )
        }

        val database = Room.databaseBuilder(context, EtaDatabase::class.java, databaseName)
            .addMigrations(
                EtaDatabase.MIGRATION_6_7,
                EtaDatabase.MIGRATION_7_8,
                EtaDatabase.MIGRATION_8_9,
                EtaDatabase.MIGRATION_9_10,
                EtaDatabase.MIGRATION_10_11,
                EtaDatabase.MIGRATION_11_12,
                EtaDatabase.MIGRATION_12_13,
                EtaDatabase.MIGRATION_13_14,
                EtaDatabase.MIGRATION_14_15,
                EtaDatabase.MIGRATION_15_16,
                migration16To17WithMcpData,
                EtaDatabase.MIGRATION_17_18,
                EtaDatabase.MIGRATION_18_19,
                EtaDatabase.MIGRATION_19_20,
                EtaDatabase.MIGRATION_20_21,
                EtaDatabase.MIGRATION_21_22,
                EtaDatabase.MIGRATION_22_23,
                EtaDatabase.MIGRATION_23_24,
                EtaDatabase.MIGRATION_24_25,
                EtaDatabase.MIGRATION_25_26,
                EtaDatabase.MIGRATION_26_27,
                EtaDatabase.MIGRATION_27_28,
                EtaDatabase.MIGRATION_28_29,
                EtaDatabase.MIGRATION_29_30,
                EtaDatabase.MIGRATION_30_31,
                EtaDatabase.MIGRATION_31_32,
            )
            .build()
        try {
            val result = runBlocking(Dispatchers.IO) {
                database.runtimeRunDao().runtimeResults().single()
            }
            assertEquals("", result.contextSnapshotJson)
            assertEquals("chat", result.operation)
            val archive = runBlocking(Dispatchers.IO) {
                database.runtimeRunDao().archivedRuns().single().run
            }
            val conversations = runBlocking(Dispatchers.IO) {
                database.conversationDao().conversations()
            }
            val retainedCheckpoint = runBlocking(Dispatchers.IO) {
                database.conversationDao().contextCheckpoint("conv-1")
            }
            val oversizedCheckpoint = runBlocking(Dispatchers.IO) {
                database.conversationDao().contextCheckpoint("conv-oversized")
            }
            val clearedLegacyHistory = database.openHelper.readableDatabase
                .query("SELECT history_json FROM conversations WHERE id = 'conv-oversized'")
                .use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getString(0)
                }
            val provider = runBlocking(Dispatchers.IO) {
                database.providerDao().providerById("provider-1")!!.toDomain()
            }
            val migratedMessage = runBlocking(Dispatchers.IO) {
                database.conversationDao().messages().single()
            }
            val inFlightRuns = runBlocking(Dispatchers.IO) {
                database.runtimeRunDao().inFlightRuns()
            }
            val mcpServers = runBlocking(Dispatchers.IO) {
                database.mcpServerDao().servers()
            }

            assertEquals("chat", conversations.first { it.id == "conv-1" }.kind)
            assertEquals("human", migratedMessage.origin)
            assertEquals(null, migratedMessage.originLabel)
            assertEquals(null, migratedMessage.proactiveMetaJson)
            runBlocking(Dispatchers.IO) {
                val proactive = database.proactiveDao()
                assertEquals(emptyList<ProactiveGoalEntity>(), proactive.activeGoals())
                proactive.saveGoal(ProactiveGoalEntity("goal", "目标", createdAt = 1, updatedAt = 2))
                assertEquals("目标", proactive.goal("goal")?.title)
                proactive.saveRun(ProactiveRunEntity("check", "goal_check", "goal", "检查",
                    status = "delivered", startedAt = 1, finishedAt = 2))
                assertEquals("goal", proactive.run("check")?.sourceId)
                val assistant = io.github.mangi.eta.data.repository.PersonalAssistantSessionRepository
                val dao = database.conversationDao()
                val id = assistant.ensure(dao, 20L)
                assertEquals(id, assistant.ensure(dao, 30L))
                assertEquals("personal_assistant", dao.conversation(id)?.kind)
                assertEquals(null, dao.conversationIndex().firstOrNull { it.id == id })
                assertEquals("personal_assistant", dao.conversationIndex(includePersonalAssistant = true).first { it.id == id }.kind)
                dao.deleteConversation(id)
                assertEquals(id, dao.conversation(id)?.id)

                val feedRun = ProactiveRunEntity("feed", "feed", "feed", "每日动态简报",
                    status = "running", startedAt = 40L)
                val card = FeedBriefCard(title = "New appointment", type = "brief", body = "Tomorrow at 9")
                val meta = ProactiveMessageMeta(feed = listOf(card))
                val event = checkNotNull(ProactiveMainSessionMerger.append(database, feedRun, "", meta, 50L))
                assertEquals(PersonalAssistantSession.CONVERSATION_ID, event.conversationId)
                assertEquals(event.messageId, proactive.run(feedRun.id)?.mergedMessageId)
                assertEquals("delivered", proactive.run(feedRun.id)?.status)
                assertEquals(50L, dao.conversation(id)?.updatedAt)
                val merged = dao.messagesPage(id, 10, 0)
                assertEquals(listOf("job_notice", "assistant"), merged.map { it.type })
                assertEquals(listOf("feed", "feed"), merged.map { it.origin })
                assertEquals(meta, ProactiveTurnPostProcessor.decode(merged.last().proactiveMetaJson))
                val checkpoint = checkNotNull(dao.contextCheckpoint(id))
                listOf(checkpoint.historyJson, checkpoint.journalJson).forEach {
                    val transcript = AgentConversationCodec.decodeTranscript(it)
                    assertEquals(listOf("job_notice", "assistant"), transcript.map { message -> message.role })
                    assertEquals(event.messageId, transcript.last().messageId)
                    assertEquals(true, transcript.last().content.contains(card.body))
                }
                assertEquals(null, ProactiveMainSessionMerger.append(database, feedRun, "", meta, 51L))
                assertEquals(2, dao.messageCount(id))
            }

            assertEquals("保留的结果", result.content)
            assertEquals("[]", result.transcriptJson)
            assertEquals("保留的归档", archive.content)
            assertEquals("[]", archive.transcriptJson)
            assertEquals("[]", archive.userImagePreviewsJson)
            assertEquals(
                setOf("conv-1", "conv-enabled", "conv-custom-empty", "conv-oversized"),
                conversations.mapTo(mutableSetOf()) { it.id },
            )
            assertEquals(
                "[{\"role\":\"user\",\"content\":\"保留上下文\"}]",
                retainedCheckpoint?.historyJson,
            )
            assertEquals("[\"${"x".repeat(140_000)}\"]", oversizedCheckpoint?.historyJson)
            assertEquals(oversizedCheckpoint?.historyJson, oversizedCheckpoint?.journalJson)
            assertEquals("", retainedCheckpoint?.runtimeStateJson)
            runBlocking(Dispatchers.IO) {
                val dao = database.conversationDao()
                val runtimeState = "{\"state\":\"${"x".repeat(140_000)}\"}"
                dao.updateRuntimeState("conv-1", runtimeState)
                dao.updateContextCheckpoint("conv-1", null, "[]")
                assertEquals(runtimeState, dao.contextCheckpoint("conv-1")?.runtimeStateJson)
                assertEquals(retainedCheckpoint?.historyJson, dao.contextCheckpoint("conv-1")?.historyJson)
                assertEquals(null, dao.conversationMetadataRow("deleted"))
                dao.updateRuntimeState("deleted", runtimeState)
                assertEquals(null, dao.contextCheckpoint("deleted"))
                assertEquals(emptyList<String>(), database.openVikingDao().connectionIds())
            }
            assertEquals("[]", clearedLegacyHistory)
            assertEquals("[]", conversations.first { it.id == "conv-1" }.appliedRuntimeRunIdsJson)
            assertEquals("", conversations.first { it.id == "conv-1" }.roleplayJson)
            assertEquals("", conversations.first { it.id == "conv-1" }.revisionsJson)
            assertEquals(emptyList<CharacterEntity>(), runBlocking(Dispatchers.IO) { database.characterDao().characters() })
            assertEquals("off", conversations.first { it.id == "conv-1" }.reasoningEffort)
            assertEquals(null, conversations.first { it.id == "conv-1" }.modelId)
            assertEquals(false, conversations.first { it.id == "conv-1" }.isPinned)
            assertEquals("default", conversations.first { it.id == "conv-enabled" }.reasoningEffort)
            assertEquals(null, runBlocking(Dispatchers.IO) { database.conversationDao().state() })
            assertEquals(listOf("built-in", "manual"), provider.models.map { it.modelId })
            assertEquals(false, provider.hostedWebSearchEnabled)
            assertEquals(ProviderAuthModes.API_KEY, provider.authMode)
            assertEquals("fixture-existing-api-key", provider.apiKey)
            assertEquals(false, migratedMessage.isEdited)
            assertEquals(emptyList<RuntimeInFlightRunWithEvents>(), inFlightRuns)
            assertEquals(listOf("mcp-1"), mcpServers.map { it.id })
            assertEquals(null, mcpServers.single().toolsExpireAt)
            assertEquals(null, mcpServers.single().toolsTruncationReason)

            // 验证超大 MCP 工具目录通过分块表存储与恢复，且删除服务器后触发器自动清理分块。
            val hugeToolsJson = "[\"${"x".repeat(40_000)}\"]"
            runBlocking(Dispatchers.IO) {
                database.mcpServerDao().insert(
                    mcpServers.single().copy(
                        id = "mcp-oversized",
                        toolsJson = hugeToolsJson,
                        toolsTruncationReason = "tool_limit",
                    ),
                )
                val restored = database.mcpServerDao().serverById("mcp-oversized")!!
                assertEquals(hugeToolsJson, restored.toolsJson)
                assertEquals("tool_limit", restored.toolsTruncationReason)
                assertEquals(1, database.mcpServerDao().delete("mcp-oversized"))
                assertEquals(
                    0,
                    database.mcpServerDao().textChunks("mcp_servers", "mcp-oversized", "tools", 10, 0).size,
                )
            }
            assertEquals(null, provider.models.first().contextWindowOverride)
            assertEquals(null, provider.models.first().reasoningOverride)
            assertEquals(null, provider.models.first().reasoningCapabilitiesOverride)
            assertEquals(
                listOf(ModelSource.CATALOG, ModelSource.MANUAL),
                provider.models.map { it.source },
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migration30To31CalibratesOnlyLegacyBuiltInWindowsAndCanRunTwice() {
        val context = RuntimeEnvironment.getApplication() as Context
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(30) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE conversation_context_checkpoints (conversation_id TEXT PRIMARY KEY, history_json TEXT NOT NULL)")
                    db.execSQL("INSERT INTO conversation_context_checkpoints VALUES ('kept', '[]')")
                    db.execSQL("CREATE TABLE provider_models (id TEXT PRIMARY KEY, is_built_in INTEGER, " +
                        "context_window INTEGER, context_window_override INTEGER)")
                    db.execSQL("INSERT INTO provider_models VALUES " +
                        "('builtin-deepseek-flash', 1, 1048576, 8192), " +
                        "('builtin-deepseek-v4-pro', 1, 524288, NULL), " +
                        "('builtin-bailian-deepseek-v4-1-flash', 1, 1000000, NULL), " +
                        "('added-deepseek', 0, 1048576, NULL), " +
                        "('builtin-gemini-4-neon', 1, 1000000, NULL)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            EtaDatabase.MIGRATION_30_31.migrate(db)
            db.query("SELECT runtime_state_json FROM conversation_context_checkpoints").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("", cursor.getString(0))
            }
            db.execSQL("UPDATE conversation_context_checkpoints SET runtime_state_json = 'kept-state'")
            EtaDatabase.MIGRATION_30_31.migrate(db)
            db.query("SELECT history_json, runtime_state_json FROM conversation_context_checkpoints").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("[]", cursor.getString(0))
                assertEquals("kept-state", cursor.getString(1))
            }
            db.query("SELECT id, context_window FROM provider_models").use { cursor ->
                val windows = buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1)) }
                assertEquals(mapOf(
                    "builtin-deepseek-flash" to 131_072,
                    "builtin-deepseek-v4-pro" to 524_288,
                    "builtin-bailian-deepseek-v4-1-flash" to 131_072,
                    "added-deepseek" to 1_048_576,
                    "builtin-gemini-4-neon" to 1_000_000,
                ), windows)
            }
            db.query("SELECT context_window_override FROM provider_models WHERE id = 'builtin-deepseek-flash'").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(8192, cursor.getInt(0))
            }
        }
    }

    @Test
    fun migration31To32IsIdempotentAndRetainsLegacyAndProactiveRows() {
        val context = RuntimeEnvironment.getApplication() as Context
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(31) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE conversations (id TEXT PRIMARY KEY, title TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE conversation_messages (id TEXT PRIMARY KEY, conversation_id TEXT, content TEXT)")
                    db.execSQL("CREATE TABLE runtime_results (run_id TEXT PRIMARY KEY, content TEXT NOT NULL)")
                    db.execSQL("INSERT INTO runtime_results VALUES ('old-run', 'result')")
                    db.execSQL("INSERT INTO conversations VALUES ('old', 'retained')")
                    db.execSQL("INSERT INTO conversation_messages VALUES ('msg', 'old', 'legacy text')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
            val db = helper.writableDatabase
            EtaDatabase.MIGRATION_31_32.migrate(db)
            db.execSQL("INSERT INTO proactive_goals (id, title, why, category, status, progress, steps_json, " +
                "check_every_hours, check_hour, check_minute, enabled, created_at, updated_at) " +
                "VALUES ('g', 'goal', 'reason', 'work', 'active', 25, '[]', 0, 9, 30, 1, 7, 8)")
            db.execSQL("INSERT INTO proactive_runs (id, origin, source_id, label, model_label, status, summary, started_at) " +
                "VALUES ('r', 'goal_check', 'g', 'check', 'cheap', 'quiet', 'same', 7)")
            EtaDatabase.MIGRATION_31_32.migrate(db)
            db.query("SELECT title, kind FROM conversations WHERE id = 'old'").use {
                check(it.moveToFirst())
                assertEquals("retained", it.getString(0))
                assertEquals("chat", it.getString(1))
            }
            db.query("SELECT content, origin, origin_label, proactive_meta_json FROM conversation_messages WHERE id = 'msg'").use {
                check(it.moveToFirst())
                assertEquals("legacy text", it.getString(0))
                assertEquals("human", it.getString(1))
                assertEquals(true, it.isNull(2) && it.isNull(3))
            }
            db.query("SELECT content, origin, proactive_meta_json FROM runtime_results WHERE run_id = 'old-run'").use {
                check(it.moveToFirst())
                assertEquals("result", it.getString(0))
                assertEquals("human", it.getString(1))
                assertEquals(true, it.isNull(2))
            }
            db.query("SELECT progress, check_minute, due_date FROM proactive_goals WHERE id = 'g'").use {
                check(it.moveToFirst())
                assertEquals(25, it.getInt(0))
                assertEquals(30, it.getInt(1))
                assertEquals(true, it.isNull(2))
            }
            db.query("SELECT origin, status, summary, merged_message_id FROM proactive_runs WHERE id = 'r'").use {
                check(it.moveToFirst())
                assertEquals("goal_check", it.getString(0))
                assertEquals("quiet", it.getString(1))
                assertEquals("same", it.getString(2))
                assertEquals(true, it.isNull(3))
            }
        }
    }

    private fun createVersion6Database(
        context: Context,
        databaseName: String,
    ) {
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(databaseName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        VERSION_6_SCHEMA.forEach(db::execSQL)
                        db.execSQL(
                            "INSERT INTO conversations " +
                                "(id, title, thinking_enabled, history_json, created_at, updated_at) " +
                                "VALUES ('conv-enabled', '启用推理', 1, '[]', 4, 4)"
                        )
                        db.execSQL(
                            "INSERT INTO conversations " +
                                "(id, title, thinking_enabled, history_json, created_at, updated_at) " +
                                "VALUES ('conv-1', '保留的对话', 0, " +
                                "'[{\"role\":\"user\",\"content\":\"保留上下文\"}]', 1, 1)"
                        )
                        db.execSQL(
                            "INSERT INTO conversations " +
                                "(id, title, thinking_enabled, history_json, created_at, updated_at) " +
                                "VALUES ('conv-bug-empty', '新对话', 0, '[]', 2, 2)"
                        )
                        db.execSQL(
                            "INSERT INTO conversations " +
                                "(id, title, thinking_enabled, history_json, created_at, updated_at) " +
                                "VALUES ('conv-custom-empty', '用户命名', 0, '[]', 3, 3)"
                        )
                        db.execSQL(
                            "INSERT INTO conversations " +
                                "(id, title, thinking_enabled, history_json, created_at, updated_at) " +
                                "VALUES (?, ?, ?, ?, ?, ?)",
                            arrayOf<Any>(
                                "conv-oversized",
                                "超长上下文",
                                0,
                                "[\"${"x".repeat(140_000)}\"]",
                                5,
                                5,
                            ),
                        )
                        db.execSQL(
                            "INSERT INTO conversation_state (id, selected_conversation_id) " +
                                "VALUES ('main', 'conv-bug-empty')"
                        )
                        db.execSQL(
                            "INSERT INTO conversation_messages " +
                                "(id, conversation_id, sort_index, type, content, images_json, " +
                                "image_count, tools_json) VALUES " +
                                "('message-1', 'conv-1', 0, 'user', '旧消息', '[]', 0, '[]')"
                        )
                        db.execSQL(
                            "INSERT INTO model_providers " +
                                "(id, type, name, base_url, api_key, is_enabled, is_built_in, sort_order, " +
                                "system_prompt, custom_headers_json, custom_body_json, created_at, endpoint_mode, anthropic_version) " +
                                "VALUES ('provider-1', 'openai_compatible', 'Provider', 'https://example.com/v1', 'fixture-existing-api-key', 1, 0, 0, " +
                                "NULL, '[]', '[]', 1, 'chat_completions', '2023-06-01')"
                        )
                        db.execSQL(providerModelInsert("built-in-id", "built-in", 1, 0))
                        db.execSQL(providerModelInsert("manual-id", "manual", 0, 1))
                        db.execSQL(providerModelInsert("blank-id", "", 0, 2))
                        db.execSQL(
                            "INSERT INTO runtime_results " +
                                "(run_id, handoff_id, handoff_source, handoff_payload, " +
                                "dismiss_entry_surface, ok, content, error, reasoning_content, created_at) " +
                                "VALUES ('run-1', 'handoff-1', 'test', '{}', 0, 1, '保留的结果', NULL, '', 1)"
                        )
                        db.execSQL(
                            "INSERT INTO runtime_archive_runs " +
                                "(archive_run_id, run_id, handoff_id, handoff_source, handoff_payload, " +
                                "dismiss_entry_surface, ok, content, error, reasoning_content, created_at) " +
                                "VALUES ('archive-1', 'run-1', 'handoff-1', 'test', '{}', 0, 1, " +
                                "'保留的归档', NULL, '', 1)"
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                }
            )
            .build()
        FrameworkSQLiteOpenHelperFactory()
            .create(configuration)
            .also { helper ->
                helper.writableDatabase
                helper.close()
            }
    }

    private companion object {
        fun providerModelInsert(id: String, modelId: String, builtIn: Int, sortOrder: Int): String =
            "INSERT INTO provider_models " +
                "(id, provider_id, model_id, display_name, is_enabled, is_built_in, sort_order, owned_by, " +
                "context_window, input_modalities_json, output_modalities_json, attachment, tool_call, reasoning, " +
                "structured_output, supports_temperature, custom_headers_json, custom_body_json, created_at) " +
                "VALUES ('$id', 'provider-1', '$modelId', 'Model', 1, $builtIn, $sortOrder, NULL, NULL, " +
                "'[\"text\"]', '[\"text\"]', NULL, NULL, NULL, NULL, NULL, '[]', '[]', 1)"

        val VERSION_6_SCHEMA = listOf(
            "CREATE TABLE conversations (id TEXT NOT NULL, title TEXT NOT NULL, thinking_enabled INTEGER NOT NULL, history_json TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY(id))",
            "CREATE TABLE conversation_messages (id TEXT NOT NULL, conversation_id TEXT NOT NULL, sort_index INTEGER NOT NULL, type TEXT NOT NULL, content TEXT NOT NULL, images_json TEXT NOT NULL, render_markdown INTEGER, context_tokens INTEGER, input_tokens INTEGER, output_tokens INTEGER, reasoning_tokens INTEGER, cached_tokens INTEGER, elapsed_seconds INTEGER, tool_name TEXT, tool_status TEXT, arguments_summary TEXT, result_summary TEXT, image_count INTEGER NOT NULL, tools_json TEXT NOT NULL, PRIMARY KEY(id), FOREIGN KEY(conversation_id) REFERENCES conversations(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX index_conversation_messages_conversation_id ON conversation_messages(conversation_id)",
            "CREATE UNIQUE INDEX index_conversation_messages_conversation_id_sort_index ON conversation_messages(conversation_id, sort_index)",
            "CREATE TABLE conversation_state (id TEXT NOT NULL, selected_conversation_id TEXT NOT NULL, PRIMARY KEY(id))",
            "CREATE TABLE model_providers (id TEXT NOT NULL, type TEXT NOT NULL, name TEXT NOT NULL, base_url TEXT NOT NULL, api_key TEXT NOT NULL, is_enabled INTEGER NOT NULL, is_built_in INTEGER NOT NULL, sort_order INTEGER NOT NULL, system_prompt TEXT, custom_headers_json TEXT NOT NULL, custom_body_json TEXT NOT NULL, created_at INTEGER NOT NULL, endpoint_mode TEXT NOT NULL, anthropic_version TEXT NOT NULL, PRIMARY KEY(id))",
            "CREATE TABLE provider_models (id TEXT NOT NULL, provider_id TEXT NOT NULL, model_id TEXT NOT NULL, display_name TEXT NOT NULL, is_enabled INTEGER NOT NULL, is_built_in INTEGER NOT NULL, sort_order INTEGER NOT NULL, owned_by TEXT, context_window INTEGER, input_modalities_json TEXT NOT NULL, output_modalities_json TEXT NOT NULL, attachment INTEGER, tool_call INTEGER, reasoning INTEGER, structured_output INTEGER, supports_temperature INTEGER, custom_headers_json TEXT NOT NULL, custom_body_json TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(provider_id) REFERENCES model_providers(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX index_provider_models_provider_id ON provider_models(provider_id)",
            "CREATE INDEX index_provider_models_provider_id_sort_order ON provider_models(provider_id, sort_order)",
            "CREATE TABLE runtime_results (run_id TEXT NOT NULL, handoff_id TEXT NOT NULL, handoff_source TEXT NOT NULL, handoff_payload TEXT NOT NULL, dismiss_entry_surface INTEGER NOT NULL, ok INTEGER NOT NULL, content TEXT NOT NULL, error TEXT, reasoning_content TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(run_id))",
            "CREATE TABLE runtime_archive_runs (archive_run_id TEXT NOT NULL, run_id TEXT NOT NULL, handoff_id TEXT NOT NULL, handoff_source TEXT NOT NULL, handoff_payload TEXT NOT NULL, dismiss_entry_surface INTEGER NOT NULL, ok INTEGER NOT NULL, content TEXT NOT NULL, error TEXT, reasoning_content TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(archive_run_id))",
            "CREATE TABLE runtime_archive_events (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, archive_run_id TEXT NOT NULL, sort_index INTEGER NOT NULL, event_json TEXT NOT NULL, FOREIGN KEY(archive_run_id) REFERENCES runtime_archive_runs(archive_run_id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX index_runtime_archive_events_archive_run_id ON runtime_archive_events(archive_run_id)",
            "CREATE UNIQUE INDEX index_runtime_archive_events_archive_run_id_sort_index ON runtime_archive_events(archive_run_id, sort_index)",
            "CREATE TABLE skill_registry (skill_id TEXT NOT NULL, enabled INTEGER NOT NULL, source TEXT NOT NULL, install_state TEXT NOT NULL, PRIMARY KEY(skill_id))",
            "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES (42, 'bd87dd0053b011246cba304c35316f07')",
        )
    }
}
