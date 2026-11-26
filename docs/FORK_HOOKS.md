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
| `agent/model/AssistantScreenContextProjection.kt`, `agent/model/AgentSensitiveToolPolicy.kt`, `agent/model/provider/openai/OpenAiRequestMessages.kt` | Project remote memory only onto the wire, keep tool data in the upstream sensitive transcript policy, and remove the local epoch field from OpenAI requests. |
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

Hook list pending the Phase 2 port.

## Phase 3 · Terminal background jobs and wakeup

Hook list pending the Phase 3 port.

## Phase 4 · Tool loading and recipes

Hook list pending the Phase 4 port.

## Phase 5 · PromptStudio

Hook list pending the Phase 5 port.
