# Eta fork hooks

The fork starts from Eta v4.0.0 (`26e98351c`). The verified v3.4.5 reference is
`backup/fork-v345-20261124` (`e3fe5698b`). The phase sections describe the
upstream files to check after a rebase. Paths in the hook table are relative to
`app/src/main/kotlin/io/github/mangi/eta/` unless shown in full.

## Phase 1 · OpenViking 0.5.4, Room v31 and the Windows test gate

### Fork-owned code

- `agent/memory/openviking/` owns the API client, opening directory and persona
  files, recall and URI limits, context epochs, capture provenance, encrypted
  outbox, and sync job. `OpenVikingMemoryRun` adapts a main run to these services.
  `OpenVikingPrompt` builds the system-prompt suffix.
- `agent/model/AgentRequestContext.kt` is the provider-loop seam.
  `agent/model/catalog/AgentOpenVikingToolCatalog.kt` declares the eight tools.
  `agent/runtime/AgentRuntimeMemoryLifecycle.kt` observes committed compactions.
- `data/db/OpenViking{Dao,Entities,Schema}.kt`,
  `data/model/OpenVikingSettings.kt` and `data/repository/OpenViking*.kt` own
  persistence, settings, Android Keystore and backup policy. The schema and policy
  have no dependency on the agent or UI layers.
- `ui/screens/memory/OpenVikingSettingsScreen.kt`,
  `ui/state/OpenVikingSettingsStore.kt` and `ui/model/OpenVikingSettingsUiState.kt`
  own the Miuix page, off-main I/O and lifecycle-collected state.

### Upstream hook points

| Files | Hook to verify after rebasing |
| --- | --- |
| `app/build.gradle.kts` | Set test heap to 1 GiB. Exclude `PosixIntegrationTest` only with `-Peta.excludePosixTests=true`. |
| `app/src/main/AndroidManifest.xml`, `AppContainer.kt` | Register the permission-protected sync job service with `BIND_JOB_SERVICE` and launch the settings observer on the main-process warmup scope. |
| `data/db/EtaDatabase.kt` | Register six tables and their DAO. Append migration 30→31 to create the tables, add the checkpoint column idempotently and calibrate three built-in DeepSeek windows. |
| `data/db/ConversationDao.kt`, `data/db/ConversationEntities.kt` | Carry `runtime_state_json` through the chunked checkpoint paths. |
| `data/provider/OfficialModelCatalog.kt` | Use 131,072 tokens for the calibrated DeepSeek models, including the Bailian preset. |
| `data/datastore/SettingsDataStore.kt` | Read and publish OpenViking settings. Credentials remain in the dedicated encrypted store. |
| `data/repository/AgentMemoryRepository.kt` | Resolve local memory availability and preserve legacy `.bak` recovery. Use NIO replacement on Windows and Android. |
| `data/repository/backup/EtaBackupRepository.kt`, `ui/state/AgentAppState.kt`, `ui/screens/backup/DataBackupScreen.kt` | Keep OpenViking credentials and operational state outside export. Disable sync and cancel the job before restore, then clear operational rows within the transaction after checking the lease. |
| `agent/runtime/AgentRuntimeRunExecutor.kt` | Create the per-run memory adapter, connect tools and provider hooks, and finish capture only after a committed successful run. Keep roleplay and scheduled runs outside OpenViking. |
| `agent/model/provider/AgentModelClient.kt`, `agent/model/catalog/AgentToolCatalog.kt`, `agent/model/AgentPromptBuilder.kt` | Select the allowed tools, suppress local memory when OpenViking is active, and attach the opening prompt suffix, including any pinned persona files. |
| `agent/model/AgentLoop.kt`, `agent/runtime/ipc/AgentRuntimeWire.kt` | Project remote context before provider calls and forward original text from consumed user steering with its stable message ID. |
| `agent/model/AssistantScreenContextProjection.kt`, `agent/model/provider/openai/OpenAiRequestMessages.kt` | Project remote memory only onto the wire and remove the local epoch field from OpenAI requests. |
| `agent/model/AgentContextCompactor.kt`, `agent/model/AgentContextSession.kt`, `agent/model/AgentConversationCodec.kt`, `agent/runtime/AgentContinuationBuilder.kt` | Preserve the committed compaction epoch across snapshots and continuations. Strip remote sidecars from summary inputs and retain their budget information for the surviving turns. |
| `agent/tool/AgentLocalTools.kt`, `agent/tool/AgentToolRequirements.kt`, `agent/subagent/SubagentExecutor.kt`, `agent/subagent/SubagentProfile.kt` | Dispatch the gated memory tools, prevent writes from subagents, and leave their allowed OpenViking reads subject to profile permissions. |
| `agent/model/format/AgentPersonalResultFormatter.kt`, `agent/model/format/AgentTraceFormatter.kt`, `agent/overlay/AgentOverlayText.kt`, `ui/components/ToolIcons.kt`, `ui/state/AgentToolsCatalogUi.kt` | Render localized labels, tool summaries and icons without exposing raw remote content in traces. |
| `ui/navigation/AppRoute.kt`, `ui/app/AgentAppRoot.kt`, `ui/app/AgentAppShell.kt`, `ui/model/AgentUiActions.kt`, `ui/model/AgentMemoryUiState.kt`, `ui/state/AgentMemoryStore.kt`, `ui/screens/memory/AgentMemoryScreen.kt` | Register the route and expose it only from the Memory settings card. Observe readiness and queue status on the Memory page. |
| `ui/screens/terminal/WorkspaceScreen.kt`, `agent/runtime/ipc/AgentRuntimeConnection.kt` | Treat absent external-storage volumes as access unavailable. Handle nullable framework callback names and tear down a null binder. |
| `app/src/main/res/values*/strings.xml` | Keep English, Simplified Chinese and Traditional Chinese OpenViking strings in sync. |

### Rebase checks

- Keep the upstream app ID, version, Miuix APIs and scheduled-task code. OpenViking
  must stay under Memory, with no top-level Settings entry.
- Keep fork dependencies pointing from agent and UI toward data. The official v4.0.0
  data tree already imports agent code for roleplay and provider integrations.
  Phase 1 adds no reverse dependencies. Backup cancellation is a callback from
  the UI entry point, and the data repository independently enforces the lease.
- The Phase 1 test gate retains the verified POSIX annotations for terminal and
  descriptor tests. The attachment test annotations cover only POSIX path cases.
  Review migration, tool permissions, backup hygiene, locale, routing and Miuix
  tests together with the OpenViking unit tests after rebasing.

### Upstream test files

Paths below are relative to `app/src/test/kotlin/io/github/mangi/eta/`.
New test code is under `agent/memory/openviking/`, `agent/model/catalog/`,
`data/model/`, `data/repository/` and `testing/TestCategories.kt`.

- `agent/device/` · `AgentFileReferenceGatewayTest.kt`
- `agent/media/` · `AgentImageCodecTest.kt`
- `agent/runtime/` · `AgentHistoryRetentionTest.kt`
- `agent/terminal/` · `BackgroundTerminalJobsTest.kt`, `DetachedTaskSupervisorTest.kt`, `OneShotShellTest.kt`, `RootShellTerminalControllerCancellationTest.kt`, `RootShellTerminalControllerTest.kt`, `RootlessTerminalAccessTest.kt`, `ShellProcessSupervisorTest.kt`, `TerminalPrivateStorageTest.kt`, `UserTerminalControllerTest.kt`
- `agent/terminal/files/` · `AgentFileOperationsTest.kt`, `FileToolIntegrationTest.kt`, `ShellFileToolBackendTest.kt`
- `agent/terminal/linux/` · `AlpineEnvironmentInstallerTest.kt`, `DebianAptRecoveryTest.kt`, `DebianEnvironmentInstallerTest.kt`, `ProotCommandBuilderTest.kt`
- `agent/tool/` · `AgentLocalToolsPermissionTest.kt`, `AgentToolRequirementsTest.kt`
- `agent/tool/personal/` · `AgentColorOsMemoryToolsTest.kt`
- `data/db/` · `EtaDatabaseMigrationTest.kt`
- `data/provider/` · `OfficialModelCatalogTest.kt`
- `data/repository/` · `AgentMemoryStoreTest.kt`
- `ui/app/` · `AppThemeAndScreensTest.kt`, `LocaleResourcesTest.kt`
- `ui/navigation/` · `AppRouteSerializationTest.kt`
- `ui/state/` · `ToolCatalogUiTest.kt`

## Phase 2 · Compaction and tool runtime

Context compaction uses the current conversation or subagent model. The
separate model picker and its stored preference were removed.

### Fork-owned code

- `agent/runtime/ConversationRuntimeConfigResolver.kt` resolves the conversation
  model, reasoning effort and runtime permissions.
- `agent/model/AgentTokenEstimator.kt`, `AgentToolOutputFolder.kt`,
  `AgentReadRepeatGuard.kt` and `AgentUserWireReplay.kt` own token budgets, pressure
  folding, repeated-read detection and bounded, in-memory attachment replay.
- `agent/model/provider/ModelFeatureCompletion.kt` and `ModelFeatureJson.kt` own
  bounded tool-free auxiliary completion and response parsing.
- `agent/runtime/AgentConversationRuntimeState.kt` owns provider prefix, token
  baseline and resumable subagent state. `AgentRunToolActivityState.kt` tracks
  unfinished calls for the checkpoint recorder.
- `agent/terminal/TerminalCommandDiagnostics.kt` classifies command exit and
  timeout results and adds localized recovery guidance.

### Upstream hook points

| Files | Hook to verify after rebasing |
| --- | --- |
| `agent/runtime/AgentRuntimePolicy.kt`, `ui/state/AgentAppState.kt` | Share model and permission resolution without losing the official thinking fallback, roleplay setup or default reasoning preference. Clear warm replay on conversation deletion. |
| `agent/model/AgentContextCompactor.kt`, `AgentContextSession.kt`, `AgentContextSnapshot.kt`, `AgentContextSummarizer.kt`, `AgentPromptBuilder.kt` | Summarize with the current model and provider. Preserve cache reuse, closed tool exchanges and OpenViking epochs. Trigger auto-compaction at 80% of the known window, target 60%, and apply cooldown after repeated no-progress attempts. |
| `agent/model/AgentLoop.kt`, `AgentConversationCodec.kt`, `AssistantScreenContextProjection.kt`, `SignedToolContext.kt` | Keep stable content across retries, fold older tool bodies under pressure and reject repeated reads. Preserve complete signed tool exchanges, steering, generated image observations and image-free durable screenshot history. |
| `agent/model/provider/AgentModelClient.kt`, `AgentModelFailure.kt`, `AgentModelRetry.kt`, `AgentProvider.kt` | Restore the frozen prefix by model/configuration/compaction epoch, scope wire replay to that epoch and advance on committed compaction. Keep pinned OpenViking data in its encrypted cache. |
| `agent/model/provider/AnthropicMessagesProvider.kt`, `provider/openai/{OpenAiChatCompletionsProvider,OpenAiResponsesProvider,ResponsesEphemeralState}.kt`, `provider/gemini/{GeminiInteractionsProvider,GeminiInteractionsRequest,VertexGenerateContentProvider}.kt` | Apply summary output limits and context-overflow handling with each provider's own request and ephemeral state. |
| `agent/memory/openviking/OpenVikingContextProjection.kt`, `agent/runtime/AgentRuntimeRunExecutor.kt`, `agent/runtime/archive/AgentRunCheckpointRecorder.kt` | Carry OpenViking sidecars through candidate projection. Checkpoint per-conversation state from the worker and finalize interrupted tool entries without altering the run routing. |
| `data/repository/ConversationBranchBoundary.kt`, `ConversationBranchRepository.kt`, `ui/state/{AgentConversationPersistence,AgentConversationRevisionReducer,AgentConversationStore}.kt`, `data/repository/backup/EtaBackupRepository.kt` | Keep valid summary prefixes on retry and branch. Inherit only a matching token baseline through the branch callback. Keep local runtime metadata out of backups. |
| `agent/terminal/files/{AgentFileOperations,FileToolBackend,FileToolDispatcher,FileToolSearch,FileToolTextReader,LocalFileToolBackend,ShellFileToolBackend}.kt`, `agent/model/catalog/AgentFileToolCatalog.kt` | Share the 50 KiB read and scan limit, preserve complete UTF-8 byte cursor advancement and splice exact edits without re-encoding adjacent bytes. |
| `agent/accessibility/AccessibilityProtectionClient.kt`, `agent/terminal/{RootShellTerminalController,ShellProcessSupervisor}.kt`, `agent/tool/{AgentLocalTools,AgentToolCapabilities,AgentToolRequirements}.kt` | Keep capability probes short-lived, report terminal failures with actionable diagnostics and retain the official privilege gates. |
| `agent/terminal/TerminalPrivateStorage.kt`, `agent/terminal/linux/ProotCommandBuilder.kt`, `agent/terminal/RootShellTerminalController.kt` | Normalize host separators for PRoot detection and canonical storage-grant checks. Accept host-absolute working directories for ordinary Android user file operations. |
| `agent/browser/{AgentBrowserSession,BrowserDomScripts}.kt`, `agent/model/catalog/{AgentBrowserToolCatalog,AgentWebToolCatalog}.kt`, `agent/web/AgentWebTools.kt` | Require visible and hittable click targets and keep scrolling and web data handling bounded. |
| `agent/subagent/{AgentSubagentToolCatalog,SubagentActivitySnapshot,SubagentExecutor,SubagentProfile,SubagentSessionStore}.kt` | Persist and resume child tool sessions with safe wrap-up. Retain IPC snapshot truncation, concurrent archive locking and read-only enforcement. |
| `agent/tool/chat/{AgentImageTools,ChatImageSearchTools}.kt`, `agent/tool/device/AgentStructuredDeviceTools.kt`, `agent/tool/personal/{AgentColorOsMemoryTools,AgentPersonalContextTools,AgentPrivateDatabaseTools}.kt` | Keep live tool results stable in transcripts. Existing sensitivity flags still govern presentation where applicable. |
| `ui/screens/settings/SettingsScreen.kt` | Keep Automatic Compaction in Conversation and Memory settings. |
| `app/src/main/res/values*/strings.xml` | Keep three-locale settings, compaction and terminal diagnostics in sync. |

### Rebase checks

- Keep the Room version at 31. Reuse the existing chunked `runtime_state_json`
  field. The branch repository accepts an inheritance callback so it adds no
  dependency on agent-side estimation or runtime serialization.
- Check current-model compaction, summary validation, bounded retries, cooldown,
  token budgeting, frozen prefixes, repeat and parallel reads, and pressure folding together.
  The old transcript-rewriting policy and its old test are removed.
- Check file cursor splits and raw-byte edits, browser interaction guards,
  terminal diagnostics, subagent resume, checkpoint and branch persistence, and
  native settings navigation on the Windows build.

### Updated upstream tests

Paths below are relative to `app/src/test/kotlin/io/github/mangi/eta/`.

- `agent/browser/` · `BrowserDomScriptsTest.kt`
- `agent/model/` · `AgentContextCompactionTest.kt`, `AgentContextRecoveryTest.kt`, `AgentConversationCodecTest.kt`, `AgentModelClientLoopTest.kt`, `AgentRoleplayRuntimeTest.kt`
- `agent/model/catalog/` · `AgentOpenVikingToolCatalogTest.kt`
- `agent/model/provider/` · `AnthropicMessagesProviderTest.kt`
- `agent/model/provider/gemini/` · `GeminiInteractionsTest.kt`, `GeminiRuntimeIntegrationTest.kt`
- `agent/subagent/` · `SubagentTest.kt`
- `agent/terminal/` · `RootlessTerminalAccessTest.kt`, `TerminalPrivateStorageTest.kt`
- `agent/terminal/files/` · `AgentFileOperationsTest.kt`, `FileToolSearchTest.kt`
- `agent/web/` · `AgentWebToolsTest.kt`
- `data/repository/` · `ConversationBranchBoundaryTest.kt`
- `ui/app/` · `AppThemeAndScreensTest.kt`, `LocaleResourcesTest.kt`
- `ui/navigation/` · `AppRouteSerializationTest.kt`
- `ui/state/` · `AgentConversationBranchPersistenceTest.kt`, `AgentConversationPersistenceTest.kt`, `AgentConversationRevisionReducerTest.kt`, `AgentConversationStoreTest.kt`

## Phase 3 · Terminal background jobs and wakeup

### Fork-owned code

- `agent/terminal/JobOutputRing.kt` keeps a bounded UTF-8 tail while preserving
  output offsets. `JobCompletionSink.kt` carries delivery outcomes and fallback
  reasons from the runtime to the terminal host.
- `agent/runtime/AgentContinuationBaseStore.kt` dual-reads Gzip and legacy JSON.
  It saves at most 4 MiB compressed and reads at most 32 MiB decoded. Snapshot
  slices are deduplicated and oversized tool bodies are trimmed in the stored
  copy. Pending invalidation is checked by identity so a queued removal cannot
  delete a newer save. Wake admission uses a separate in-memory fence.
- `agent/runtime/AgentJobNotice.kt`, `AgentJobWakeCoordinator.kt` and
  `AgentJobWakePolicy.kt` build bounded notices, validate the latest human turn
  and retry transient failures after 1, 3 and 5 seconds. Each job consumes at
  most one slot in the eight-wake budget. A human turn or accepted Steer resets
  the counter.
- `ui/state/AgentToolActivityTermination.kt` closes projected tool states during
  interrupted result recovery.

### Upstream hook points

| Files | Hook to verify after rebasing |
| --- | --- |
| `AppContainer.kt` | Install the completion sink before resuming job monitoring. Pass the host output lookup and recheck delivery eligibility during retries. |
| `agent/terminal/{BackgroundTerminalJobs,BackgroundCommandNotification,DetachedTask,DetachedTaskSupervisor}.kt` | Own the timeout monitor, spill file, delivery state and foreground lease. Deliver from a separate worker, keep the lease through handoff and show the full fallback reason in an expanded notification. |
| `agent/terminal/{RootShellTerminalController,ShellProcessSupervisor,SessionStatusProtocol,TerminalExecutionContext,TerminalRuntime}.kt`, `agent/model/catalog/AgentTerminalToolCatalog.kt`, `agent/tool/AgentLocalTools.kt` | Attach the source conversation to a background job, promote opted-in timeouts, retain output offsets, propagate Root loss and default explicit background starts to 30 minutes. Zero remains unlimited. |
| `agent/runtime/{AgentRuntimeService,AgentRuntimeRunExecutor,AgentContinuationBuilder,AgentConversationRuntimeState,ConversationRuntimeConfigResolver,AgentRuntimePolicy}.kt` | Save completed continuations against the latest human message. Resolve current model and permissions off Main, then fence and admit a prepared wake on Main. Lease ownership transfers only upon acceptance. |
| `agent/runtime/{AgentRuntimeSession,AgentRunController,RuntimeRunRegistry}.kt`, `agent/runtime/ipc/{AgentEvent,AgentRuntimeWire,AgentUiHandoffPayload}.kt` | Preserve supplement index and source during live delivery, steering and replay. Legacy messages default to human supplements. |
| `agent/runtime/ipc/AgentRuntimeConnection.kt`, `ui/state/AgentAppState.kt` | Scope each bind and its callbacks to the application context and current main looper. Retire timed-out waits and abandoned binds, keep recovery IPC interruptible, and acknowledge only results with a runtime ID. |
| `agent/runtime/archive/AgentRunCheckpointStore.kt`, `data/db/{ConversationDao,RuntimeRunDao}.kt` | Checkpoint accepted job supplements on the delivery worker. Query the latest human message separately from job notices. No schema change. |
| `agent/model/{AgentLoop,AgentContextSession,AgentContextCompactor,AgentConversationCodec,AgentPromptBuilder}.kt`, `agent/model/provider/AgentModelClient.kt`, `agent/model/provider/openai/OpenAiRequestMessages.kt` | Project notices onto the provider wire as user-role payloads with distinct internal provenance. Keep notices out of human turn counters and strip their internal metadata before sending. |
| `agent/memory/openviking/{OpenVikingMemoryRun,OpenVikingRuntimeContext}.kt` | Keep initial and live job notices out of human-input recall and capture while leaving normal turns eligible. |
| `ui/state/{AgentAppState,AgentConversationStore,AgentConversationRevisionReducer,AgentPendingResultRecovery,AgentRunMessageProjector,AgentRuntimeHistoryReducer}.kt`, `ui/model/AgentChatUiState.kt` | Fence continuation invalidation before saving or deleting human history, observe runtime publications, and persist and recover job notices without changing title generation or human branching semantics. |
| `ui/components/chat/{AgentChatBody,ChatMessageItem}.kt`, `ui/screens/terminal/DaemonTasksDialog.kt`, `ui/state/UserTerminalStore.kt` | Render background notices as native Miuix blocks and display terminal Root loss. Load task logs from an effect scoped to the expanded row. |
| `app/src/main/res/values*/strings.xml` | Match wake rejection reasons, background notices and terminal status strings across English, Simplified Chinese and Traditional Chinese. |

### Rebase checks

- Retain the existing execution service lease, same-UID runtime boundary, official
  scheduling and keep-screen-on logic. A completion may inject into an active
  turn or start a prepared continuation. Quiet jobs and permanent rejections
  take the notification path.
- Verify large and legacy continuation files, the invalidate/save race, retries
  against a replacement base, the single-slot budget, spill cursors and
  independent timeout monitoring. Use the Windows POSIX selection for tests
  that require real shell or filesystem semantics.
- Run `AgentRuntimeConnectionTest` with the conversation loading, title, and
  default reasoning suites to cover timeout, interruption, and null callbacks.

### Updated upstream tests

Paths below are relative to `app/src/test/kotlin/io/github/mangi/eta/`.

- `agent/model/` · `AgentContextRecoveryTest.kt`
- `agent/model/catalog/` · `AgentToolCatalogTest.kt`
- `agent/runtime/` · `AgentContinuationBuilderTest.kt`, `AgentRunControllerTest.kt`, `AgentRuntimeSessionTest.kt`, `RuntimeRunRegistryTest.kt`
- `agent/runtime/ipc/` · `AgentRuntimeWireTest.kt`
- `agent/terminal/` · `BackgroundCommandNotificationTest.kt`, `BackgroundTerminalJobsTest.kt`, `DetachedTaskSupervisorTest.kt`, `RootShellTerminalControllerCancellationTest.kt`, `RootShellTerminalControllerTest.kt`, `TerminalExecutionContextTest.kt`
- `agent/terminal/linux/` · `ProotCommandBuilderTest.kt`
- `ui/state/` · `AgentAppStateConversationLoadingTest.kt`, `AgentConversationRevisionReducerTest.kt`, `AgentPendingResultRecoveryTest.kt`, `AgentRunMessageProjectorTest.kt`

## Phase 4 · Tool loading and recipes

### Fork-owned code

- `agent/model/AgentProgressiveTools.kt` projects a frozen provider catalog
  and dispatches group discovery, search and wrapped calls.
  `agent/model/catalog/{AgentToolDirectory,AgentToolGroupCatalog,AgentToolGroups,AgentToolSearch,AgentRecipeToolCatalog}.kt`
  build and describe the per-run directory.
- `agent/tool/{AgentToolNaming,AgentSelfAuthorTools,AgentToolRecipeExecutor,RecipeRunSnapshot}.kt`
  handle tool labels, grouped recipe projection, and execution. `data/model/{AgentToolRecipe,ToolRecipeShare}.kt`
  and `data/repository/AgentToolRecipeRepository.kt` own validation, storage
  and encoding. Recipe storage uses the existing app files directory.
- `ui/state/LocalAgentPreferenceState.kt` observes local tool settings off
  Main. `ui/screens/tools/{ToolRecipesScreen,ToolRecipeEditScreen}.kt` use
  share the built-in tool category filters and switch rows. Recipe groups are
  stored on their members and share or back up with those recipes. Recipe I/O
  runs off Main.

### Upstream hook points

| Files | Hook to verify after rebasing |
| --- | --- |
| `config/Prefs.kt` | Read MCP exposure, progressive mode and recipe authoring preferences. Freeze built-in and recipe group selection until a new conversation or compaction. Recipes use the global loading mode. |
| `agent/mcp/{McpRunContext,McpServerManager}.kt`, `data/repository/McpServerRepository.kt` | Build the full enabled MCP snapshot and derive per-server groups and aliases. Use cached discovery for the current run and persist refresh results alongside concurrent user selection changes. Preserve discovery truncation in the cache and UI. |
| `agent/runtime/{AgentRuntimeRunExecutor,AgentConversationRuntimeState}.kt`, `agent/model/provider/AgentModelClient.kt`, `agent/model/AgentPromptBuilder.kt` | Hand the run snapshot and loading mode to the model. Freeze the deferred index and provider declarations with the request prefix. Let successful in-run authoring refresh a single recipe through `tool_call` on the next turn. Publish and reuse the existing conversation runtime metadata. |
| `agent/model/{AgentLoop,AgentContextSession,AgentContextCompactor,AgentToolOutputFolder}.kt` | Track the effective tool for tracing, parallel reads and repeat-read handling. Preserve opened groups through compaction and folded discovery output. |
| `agent/subagent/{SubagentExecutor,SubagentSessionStore}.kt` | Project the same MCP snapshot through the subagent profile and retain the child frozen prefix on resume. |
| `agent/tool/{AgentLocalTools,AgentToolRequirements}.kt` | Expose recipe schemas and gate authoring and each recipe step using the existing tool, capability and Root checks. |
| `agent/scheduler/ScheduledTaskRunContext.kt`, `data/model/ScheduledTaskModels.kt` | Carry the default-on recipe capability into scheduled runs. Apply GUI filtering to projected tools and preserve the scheduled capability checks for each recipe step. |
| `ui/screens/prompts/PromptEditorSegments.kt` | Include the same deferred recipe groups and native declarations in the prompt preview. |
| `agent/{overlay/AgentOverlayText,model/format/AgentTraceFormatter}.kt`, `ui/components/ToolIcons.kt`, `ui/state/AgentToolsCatalogUi.kt` | Show labels, icons, traces and capability metadata for discovery and recipe actions. |
| `ui/screens/settings/SettingsScreen.kt`, `ui/screens/mcp/McpServersScreen.kt`, `ui/screens/tools/AgentToolsScreen.kt` | Present loading mode and recipe controls in Settings → Tools. Place the MCP exposure switch in MCP Servers and observe tool enablement off Main. |
| `ui/navigation/AppRoute.kt`, `ui/app/{AgentAppRoot,AgentAppShell}.kt` | Register recipe list and edit destinations and their titles. |
| `data/repository/backup/EtaBackupRepository.kt` | Stream recipe entries in the optional backup field. Validate before restore and retain local recipes when an older backup omits the field. |
| `app/src/main/res/values*/strings.xml` | Match tool-loading and recipe text across English, Simplified Chinese and Traditional Chinese. |

### Rebase checks

- Verify the 2,048-tool and 64-page MCP discovery limits and the truncated
  catalog notice. Check group lookup by readable name and legacy server ID.
- Verify that `scheduled_tasks` belongs to `extensions` and that
  `scheduled_task_update_memo`, `scheduled_task_report` and `generate_image`
  retain native declarations. Keep the tool catalog used for manual compaction
  consistent with chat and preserve Steer, OpenViking and Vertex behavior.
- Run the MCP snapshot, tool group and search, frozen prefix, recipe,
  backup, navigation, screen and locale suites.

## Phase 5 · PromptStudio

### Fork-owned code

- `agent/prompt/` owns the segment IDs, editable profile and five-entry history,
  preset import and export, conflict analysis, opt-in provider snapshots,
  snapshot diffs, and the read-only integrity report. The seven bundled presets
  live in `app/src/main/assets/prompt_presets/`.
- `data/repository/PromptCustomizationRepository.kt` owns the serialized profile
  in private agent preferences. The typed agent store and backup repository use
  the same storage and update signal.
- `ui/screens/prompts/` owns the overview, editor (including preset editing),
  versions, presets, snapshots and snapshot details, effective prompt and its
  inspector, and integrity page. The list pages use the v4 Miuix scaffold,
  keyed rows, lifecycle-aware loading and debounced editor analysis.

### Upstream hook points

| Files | Hook to verify after rebasing |
| --- | --- |
| `AppContainer.kt` | Initialize local snapshot storage on the background warmup scope. |
| `agent/model/AgentPromptBuilder.kt`, `agent/memory/openviking/OpenVikingPrompt.kt` | Expose default segments and apply enabled overrides at assembly time. Keep roleplay projection, preserve the disabled profile’s provider message grouping, and attach the OpenViking suffix separately. |
| `agent/runtime/{AgentRuntimeRunExecutor,AgentConversationRuntimeState}.kt`, `agent/model/provider/AgentModelClient.kt` | Load one profile per run, include its active revision in frozen-prefix identity, and preserve local segment metadata in checkpoint state. Older checkpoints decode without segment metadata. OpenViking persona files stay outside the frozen local prefix. |
| `agent/roleplay/RoleplayRunContext.kt`, `agent/model/AgentLoop.kt`, `agent/model/provider/AgentProvider.kt` | Carry segment metadata through roleplay projection and into snapshot capture without serializing it onto the provider wire. |
| `agent/model/provider/AnthropicMessagesProvider.kt`, `agent/model/provider/gemini/{GeminiInteractionsProvider,VertexGenerateContentProvider}.kt`, `agent/model/provider/openai/{OpenAiChatCompletionsProvider,OpenAiResponsesProvider}.kt` | Capture the system segments and active tool descriptions at each supported provider entry point. Snapshots omit credentials and non-system message content. |
| `agent/skill/SkillRuntime.kt` | Build the preview skill index without writing management metadata. |
| `data/repository/backup/EtaBackupRepository.kt` | Stream the optional `promptCustomization` object in schema v4, including history. Validate it during inspection and before import, preserve the local profile when absent, and restore the previous value if the database transaction fails. Saved preset collections, request snapshots and integrity logs stay local. |
| `ui/screens/settings/SettingsScreen.kt`, `ui/navigation/AppRoute.kt`, `ui/app/{AgentAppRoot,AgentAppShell}.kt` | Expose the native Settings entry and register all ten destinations and pane titles. Route editor Back through the unsaved-changes dialog. |
| `ui/components/ScaffoldPage.kt` | Allow the editor’s single-row bottom action bar to reserve space below its scrolling content. |
| `app/src/main/res/values*/strings.xml` | Keep PromptStudio labels, formatted statistics and backup validation messages aligned in English, Simplified Chinese and Traditional Chinese. |

### Rebase checks

- Keep the official application ID, release version and Miuix version. Keep
  OpenViking under Memory and the MCP exposure switch under MCP Servers.
- Exercise a disabled profile, a blank segment override, full prompt mode,
  roleplay projection, OpenViking persona refresh and frozen-prefix restore.
- Cover all routes and screen titles, profile backup and older backup imports,
  preset round trips, request snapshot privacy and diff classification in the
  Windows test gate.

### Tests

- `agent/prompt/` · `PromptConflictAnalyzerTest.kt`, `PromptCustomizationTest.kt`,
  `PromptPresetCodecTest.kt`, `PromptStudioIntegrationTest.kt`
- `agent/model/` · `AgentFrozenPrefixTest.kt`, `AgentPromptBuilderTest.kt`
- `data/repository/backup/` · `EtaBackupRepositoryTest.kt`
- `ui/app/` · `AppThemeAndScreensTest.kt`, `LocaleResourcesTest.kt`
- `ui/navigation/` · `AppRouteSerializationTest.kt`

## Phase 6 · Personal Assistant

| Files | Hook to verify after rebasing |
| --- | --- |
| `data/db/{EtaDatabase,ConversationDao,ProactiveDao}.kt`, `data/repository/PersonalAssistantSessionRepository.kt` | Room v32 preserves ordinary chat rows and adds proactive message metadata, goals and run history. Keep the fixed assistant conversation out of drawer history and preserve its identity when clearing messages. Keep active and attention goals eligible for checks and retain the newest 200 run records. |
| `data/repository/AgentStateFilesRepository.kt`, `agent/model/AgentPromptBuilder.kt`, `agent/memory/openviking/` | Keep revision-checked Markdown edits and the live schedule separate. Reuse the existing MEMORY.md store. Assistant and proactive prompts use all four local files with remote memory search available and remote persona omitted. Keep ordinary chat persona assembly and frozen-prefix validation compatible. |
| `agent/proactive/`, `agent/scheduler/`, `AppContainer.kt` | Reconcile heartbeat, feed and goal alarms after startup and system time changes. The heartbeat uses the inspection model and honors quiet hours and busy deferral. It reads a bounded tail of the assistant conversation and records standalone acknowledgements as quiet. Personal Assistant routines share the proactive execution limit. Surface routine failure and automatic suspension in the assistant conversation. |
| `data/repository/{AssistantScheduleRepository,PersonalAssistantUnreadStore}.kt`, `agent/proactive/ProactiveMainSessionMerger.kt`, `ui/state/AgentAppState.kt` | Publish scheduler wake and notification diagnostics to Settings and the assistant prompt. Commit the message and conversation checkpoint before publishing unread state. Clear unread on foreground chat view and reset, and project the persisted count into the drawer and top bar. |
| `agent/approval/`, `agent/runtime/AgentRuntimeRunExecutor.kt`, `agent/runtime/ipc/` | Resolve approvals before dispatch, including wrapped calls. Preserve cancellation, FIFO ordering, redacted previews, and single-use confirmation for SOUL.md writes. Proactive runs omit conversation grants. Keep the global approval overlay and notification handoff synchronized with runtime state. |
| `data/datastore/SettingsDataStore.kt`, `data/repository/RuntimeConfigRepository.kt` | Store proactive settings and the four independent model and reasoning bindings. Resolve task overrides, role bindings and the primary fallback against enabled models. |
| `ui/app/`, `ui/screens/{assistant,scheduled}/`, `ui/components/chat/`, `app/src/main/res/values*/strings.xml` | Keep the Personal Assistant drawer entry between Skills and Scheduled Tasks. Expose result destination in the main task editor section and use native Scheduled Tasks screens for routine management. Keep the hub controls, chat cards, approval overlay, and English, Simplified Chinese and Traditional Chinese resources aligned. |

Exercise OpenViking persona isolation and reads, heartbeat cadence, model
fallback, acknowledgement handling and unread persistence alongside goal
scoping and retry. Exercise routine failure delivery, approval withdrawal and
grant eligibility, Room migration, notification links, and the assistant
routes, screens and locale resources in the Windows test gate.

Heartbeat, Feed and Goal Check keep the terminal execution capability off.
The assistant's background inspection switch and the global terminal permission
enable the separate file and image read tools. Sensitive device queries retain
their user permission and root requirements. Recipe publication and execution
both check all steps, including composed recipes. The root step allowlist
accepts fixed Android queries such as `getprop`. A custom absolute-path
shell wrapper with a fixed `query` subcommand, such as `cxseat_query`, still
requires single-use user approval with a redacted command preview. Automatic
patrols also require single-use approval for MCP calls and browser click or type
actions. Routine tools continue to follow the scheduled task's permissions and approval
policy.

`AgentPatrolToolCatalog` and `agent/tool/personal/` join Obsidian Markdown,
Folo JSON, Weave and Moon+ reading progress, Chromium history and bookmarks,
and per-UID battery estimates. Private snapshots stay in app cache and try the
init mount namespace when the normal source path is hidden. Raw patrol data
uses the existing sensitive tool result contract. The Hub and live prompt
report notification listener, battery and alarm health, and startup/boot/update
request a rebind for an authorized disconnected listener.
