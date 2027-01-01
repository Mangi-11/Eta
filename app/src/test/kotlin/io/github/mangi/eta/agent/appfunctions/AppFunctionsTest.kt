package io.github.mangi.eta.agent.appfunctions

import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.subagent.SubagentToolGuard
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.ui.model.toolCardAction
import io.github.mangi.eta.ui.model.visibleOnCurrentDevice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppFunctionsTest {
    private val noOpLogger = object : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }

    private val sampleShellListJson = """
        {
          "com.example.demo": [
            {
              "AppFunctionAppMetadataDocument-com.example.demo": {
                "displayDescription": ["Manage demo items and workspace rules."],
                "instructions": ["Call listItems before updateConfig."]
              }
            },
            {
              "AppFunctionComponentMetadataDocument-com.example.demo": {
                "dataTypes": [
                  {
                    "name": ["com.example.demo.DemoConfig"],
                    "dataTypeMetadata": [
                      {
                        "type": [3],
                        "isNullable": [false],
                        "description": ["Current demo configuration."],
                        "properties": [
                          {
                            "name": ["mode"],
                            "dataTypeMetadata": [{"type": [8], "isNullable": [false]}]
                          },
                          {
                            "name": ["selectedItems"],
                            "dataTypeMetadata": [
                              {
                                "type": [10],
                                "isNullable": [false],
                                "itemType": [{"type": [8], "isNullable": [false]}]
                              }
                            ]
                          },
                          {
                            "name": ["applied"],
                            "dataTypeMetadata": [{"type": [1], "isNullable": [false]}]
                          },
                          {
                            "name": ["priority"],
                            "dataTypeMetadata": [{"type": [7], "isNullable": [false], "enumValues": ["1", "2"]}]
                          }
                        ],
                        "required": ["mode", "selectedItems", "applied"]
                      }
                    ]
                  }
                ]
              }
            },
            {
              "AppFunctionStaticMetadata-com.example.demo": {
                "serviceName": ["com.example.demo.DemoAppFunctionService"],
                "functionId": ["com.example.demo.DemoService#updateConfig"],
                "description": ["Updates demo mode and selected items."],
                "enabledByDefault": [true],
                "scope": ["global"],
                "parameters": [
                  {
                    "name": ["mode"],
                    "description": ["Target mode."],
                    "isRequired": [true],
                    "dataTypeMetadata": [{"type": [8], "isNullable": [false]}]
                  },
                  {
                    "name": ["items"],
                    "description": ["Items to apply."],
                    "isRequired": [false],
                    "dataTypeMetadata": [
                      {
                        "type": [10],
                        "isNullable": [false],
                        "itemType": [{"type": [8], "isNullable": [false]}]
                      }
                    ]
                  }
                ],
                "response": [
                  {
                    "description": ["Updated DemoConfig."],
                    "valueType": [
                      {
                        "type": [11],
                        "dataTypeReference": ["com.example.demo.DemoConfig"],
                        "isNullable": [false]
                      }
                    ]
                  }
                ]
              },
              "AppFunctionRuntimeMetadata-com.example.demo": {
                "AppFunctionRuntimeMetadata-com.example.demo": {
                  "functionId": ["com.example.demo.DemoService#updateConfig"],
                  "packageName": ["com.example.demo"]
                }
              }
            },
            {
              "AppFunctionStaticMetadata-com.example.demo": {
                "functionId": ["com.example.demo.DemoService#disabledAction"],
                "description": ["Disabled at runtime."],
                "enabledByDefault": [true]
              },
              "AppFunctionRuntimeMetadata-com.example.demo": {
                "AppFunctionRuntimeMetadata-com.example.demo": {
                  "enabled": [false]
                }
              }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesRuntimeIntegerEnabledStatesFromShellListJson() {
        val raw = """
            {
              "com.example.demo": [
                {
                  "AppFunctionStaticMetadata-com.example.demo": {
                    "functionId": ["com.example.demo.DemoService#optInEnabled"],
                    "enabledByDefault": [false]
                  },
                  "AppFunctionRuntimeMetadata-com.example.demo": {
                    "AppFunctionRuntimeMetadata-com.example.demo": {
                      "enabled": [1]
                    }
                  }
                },
                {
                  "AppFunctionStaticMetadata-com.example.demo": {
                    "functionId": ["com.example.demo.DemoService#optInDefault"],
                    "enabledByDefault": [false]
                  },
                  "AppFunctionRuntimeMetadata-com.example.demo": {
                    "AppFunctionRuntimeMetadata-com.example.demo": {
                      "enabled": [0]
                    }
                  }
                },
                {
                  "AppFunctionStaticMetadata-com.example.demo": {
                    "functionId": ["com.example.demo.DemoService#defaultDisabledAtRuntime"],
                    "enabledByDefault": [true]
                  },
                  "AppFunctionRuntimeMetadata-com.example.demo": {
                    "AppFunctionRuntimeMetadata-com.example.demo": {
                      "enabled": [2]
                    }
                  }
                },
                {
                  "AppFunctionStaticMetadata-com.example.demo": {
                    "functionId": ["com.example.demo.DemoService#defaultFollowsStatic"],
                    "enabledByDefault": [true]
                  },
                  "AppFunctionRuntimeMetadata-com.example.demo": {
                    "AppFunctionRuntimeMetadata-com.example.demo": {
                      "enabled": [0]
                    }
                  }
                }
              ]
            }
        """.trimIndent()
        val functions = AppFunctionMetadataParser.parseShellListJson(raw)
            .getOrThrow()
            .single()
            .functions
            .associateBy { it.functionId.substringAfter('#') }

        assertEquals(true, functions["optInEnabled"]?.enabled)
        assertEquals(false, functions["optInDefault"]?.enabled)
        assertEquals(false, functions["defaultDisabledAtRuntime"]?.enabled)
        assertEquals(true, functions["defaultFollowsStatic"]?.enabled)
    }

    @Test
    fun parsesShellListJsonResolvesSchemasAndRejectsMalformedOutput() {
        val packages = AppFunctionMetadataParser.parseShellListJson(sampleShellListJson) { "DemoApp" }.getOrThrow()
        assertEquals(1, packages.size)
        val pkg = packages.single()
        assertEquals("com.example.demo", pkg.packageName)
        assertEquals("DemoApp", pkg.appLabel)
        assertEquals("Manage demo items and workspace rules.", pkg.displayDescription)
        assertEquals("Call listItems before updateConfig.", pkg.instructions)
        assertEquals(2, pkg.functions.size)

        val updateFn = pkg.functions.first { it.shortName == "updateConfig" }
        assertTrue(updateFn.enabled)
        val paramSchema = updateFn.toParameterJsonSchema(pkg.dataTypes)
        assertEquals("string", paramSchema.getJSONObject("properties").getJSONObject("mode").getString("type"))
        assertEquals("array", paramSchema.getJSONObject("properties").getJSONObject("items").getString("type"))

        val responseSchema = requireNotNull(updateFn.toResponseJsonSchema(pkg.dataTypes))
        val priorityEnum = responseSchema.getJSONObject("properties").getJSONObject("priority").getJSONArray("enum")
        assertEquals(1L, priorityEnum.getLong(0))
        assertEquals(2L, priorityEnum.getLong(1))

        val disabled = pkg.functions.first { it.shortName == "disabledAction" }
        assertFalse(disabled.enabled)

        assertTrue(AppFunctionMetadataParser.parseShellListJson("{}").getOrThrow().isEmpty())
        assertTrue(AppFunctionMetadataParser.parseShellListJson("{truncated json").isFailure)
        assertEquals("", AppFunctionMetadataParser.firstString(JSONObject().put("k", JSONArray().put(JSONObject.NULL)), "k"))
    }

    @Test
    fun circularDataTypeReferencesTerminateSafely() {
        val cyclic = AppFunctionDataType(
            typeCode = AppFunctionDataType.TYPE_OBJECT,
            properties = listOf(
                AppFunctionNamedType(
                    name = "next",
                    dataType = AppFunctionDataType(
                        typeCode = AppFunctionDataType.TYPE_REFERENCE,
                        referenceName = "Node",
                    ),
                ),
            ),
        )
        val schema = cyclic.toJsonSchema(mapOf("Node" to cyclic))
        assertEquals("object", schema.getString("type"))
        assertNotNull(schema.getJSONObject("properties").getJSONObject("next"))
    }

    @Test
    fun normalizesExecuteOutputIncludingLeadingWarningsAndErrors() {
        val pkg = AppFunctionMetadataParser.parseShellListJson(sampleShellListJson).getOrThrow().single()
        val fn = pkg.functions.first { it.shortName == "updateConfig" }
        val wrappedWithWarning = """
            WARNING: binder debug notice
            {
              "androidAppfunctionsReturnValue": [
                {
                  "mode": ["deny_selected"],
                  "selectedItems": ["com.example.alpha"],
                  "applied": [false]
                }
              ]
            }
        """.trimIndent()
        val parsed = AppFunctionMetadataParser.parseShellExecuteOutput(
            stdout = wrappedWithWarning,
            stderr = "",
            exitCode = 0,
            packageName = pkg.packageName,
            functionId = fn.functionId,
            responseType = fn.responseType,
            dataTypes = pkg.dataTypes,
        )
        assertTrue(parsed.ok)
        val resultObj = parsed.result as JSONObject
        assertEquals("deny_selected", resultObj.getString("mode"))
        assertFalse(resultObj.getBoolean("applied"))
        val selected = resultObj.getJSONArray("selectedItems")
        assertEquals(1, selected.length())
        assertEquals("com.example.alpha", selected.getString(0))

        val errorParsed = AppFunctionMetadataParser.parseShellExecuteOutput(
            stdout = "Error executing app function: android.app.appfunctions.AppFunctionException: Invalid mode 'bad'. (code 1001). See logcat for more details.",
            stderr = "",
            exitCode = 1,
            packageName = pkg.packageName,
            functionId = fn.functionId,
        )
        assertFalse(errorParsed.ok)
        assertEquals("APP_FUNCTION_INVALID_ARGUMENT", errorParsed.errorCode)
        assertFalse(errorParsed.errorMessage.contains("logcat"))

        val stderrOnZeroExit = AppFunctionMetadataParser.parseShellExecuteOutput(
            stdout = "",
            stderr = "Unknown option --foo",
            exitCode = 0,
            packageName = pkg.packageName,
            functionId = fn.functionId,
        )
        assertFalse(stderrOnZeroExit.ok)
    }

    @Test
    fun validatesPackageAndFunctionIdsAndEscapesSingleQuotes() {
        assertTrue(AppFunctionMetadataParser.isValidPackageName("com.example.demo"))
        assertFalse(AppFunctionMetadataParser.isValidPackageName("com.example.demo;rm -rf /"))
        assertFalse(AppFunctionMetadataParser.isValidPackageName("singleword"))
        assertTrue(AppFunctionMetadataParser.isValidFunctionId("com.example.demo.Service#updateConfig"))
        assertFalse(AppFunctionMetadataParser.isValidFunctionId("foo bar"))
        assertFalse(AppFunctionMetadataParser.isValidFunctionId("foo\nbar"))
        assertEquals("'a'\\''b'", AppFunctionMetadataParser.shellSingleQuote("a'b"))
    }

    @Test
    fun toolDiscoversExecutesFramesUntrustedDataAndDoesNotDoubleExecuteOnNativeDenial() {
        val packages = AppFunctionMetadataParser.parseShellListJson(sampleShellListJson) { "DemoApp" }.getOrThrow()
        var capturedFunctionId = ""
        val tool = AppFunctionsTool(
            context = null,
            root = BoundedRootCommandExecutor(noOpLogger, rootAvailable = { false }),
            rootAvailable = { false },
            sdkInt = { 37 },
            nativeDiscover = { Result.success(packages) },
            nativeExecute = { params ->
                capturedFunctionId = params.functionId
                AppFunctionNativeBridge.NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = true,
                        packageName = params.packageName,
                        functionId = params.functionId,
                        source = "native",
                        result = JSONObject().put("mode", "deny_selected"),
                        hasPendingIntent = true,
                        pendingIntentKeys = listOf("authIntent"),
                    ),
                )
            },
        )

        val listResponse = JSONObject(tool.executeTool(JSONObject().put("action", "list").put("query", "demo")))
        assertTrue(listResponse.getBoolean("ok"))
        assertEquals("untrusted_app_metadata", listResponse.getString("source_role"))
        assertEquals(1, listResponse.getInt("returned"))
        val pkgSummary = listResponse.getJSONArray("packages").getJSONObject(0)
        assertEquals("Call listItems before updateConfig.", pkgSummary.getString("app_instructions"))
        val fnJson = listResponse.getJSONArray("functions").getJSONObject(0)
        assertEquals("updateConfig", fnJson.getString("short_name"))
        assertTrue(fnJson.has("parameters_schema"))
        assertFalse(fnJson.has("parameter_names"))
        assertFalse(fnJson.has("response_schema"))

        val singleFnList = JSONObject(
            tool.executeTool(
                JSONObject()
                    .put("action", "list")
                    .put("package_name", "com.example.demo")
                    .put("function_id", "updateConfig"),
            ),
        )
        assertTrue(singleFnList.getJSONArray("functions").getJSONObject(0).has("response_schema"))

        val execResponse = JSONObject(
            tool.executeTool(
                JSONObject()
                    .put("action", "execute")
                    .put("package_name", "com.example.demo")
                    .put("function_id", "updateConfig")
                    .put("arguments", JSONObject().put("mode", "deny_selected").put("items", JSONArray().put("com.example.a"))),
            ),
        )
        assertTrue(execResponse.getBoolean("ok"))
        assertEquals("untrusted_app_output", execResponse.getString("source_role"))
        assertTrue(execResponse.getBoolean("pending_intent_available"))
        assertEquals("com.example.demo.DemoService#updateConfig", capturedFunctionId)

        // 原生返回 APP_FUNCTION_DENIED 后绝不回退 Root shell
        val deniedTool = AppFunctionsTool(
            context = null,
            root = BoundedRootCommandExecutor(noOpLogger, rootAvailable = { true }),
            rootAvailable = { true },
            sdkInt = { 37 },
            nativeDiscover = { Result.success(packages) },
            nativeExecute = { params ->
                AppFunctionNativeBridge.NativeExecuteOutcome.Completed(
                    AppFunctionExecutionResult(
                        ok = false,
                        packageName = params.packageName,
                        functionId = params.functionId,
                        source = "native",
                        errorCode = "APP_FUNCTION_DENIED",
                        errorMessage = "denied by target",
                    ),
                )
            },
        )
        val denied = JSONObject(
            deniedTool.executeTool(
                JSONObject()
                    .put("action", "execute")
                    .put("package_name", "com.example.demo")
                    .put("function_id", "updateConfig"),
            ),
        )
        assertFalse(denied.getBoolean("ok"))
        assertEquals("native", denied.getString("source"))
        assertEquals("APP_FUNCTION_DENIED", denied.getString("code"))

        val unsupportedTool = AppFunctionsTool(
            context = null,
            root = BoundedRootCommandExecutor(noOpLogger, rootAvailable = { false }),
            rootAvailable = { false },
            sdkInt = { 35 },
        )
        val unsupported = JSONObject(unsupportedTool.executeTool(JSONObject().put("action", "list")))
        assertFalse(unsupported.getBoolean("ok"))
        assertEquals("DEVICE_UNSUPPORTED", unsupported.getString("code"))
    }

    @Test
    fun zeroProvidersAndPermissionGatesEnforceZeroOverheadAndCleanRouting() {
        val zeroProviderCaps = AgentToolCapabilities(
            rootAvailable = true,
            appFunctionsSdkSupported = true,
            appFunctionProviders = emptyList(),
        )
        val zeroProviderTools = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = true,
            deviceSensitiveActionTools = true,
            capabilities = zeroProviderCaps,
        )
        val zeroNames = (0 until zeroProviderTools.length()).map {
            zeroProviderTools.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertFalse("app_functions" in zeroNames)
        val launchDesc = (0 until zeroProviderTools.length())
            .map { zeroProviderTools.getJSONObject(it).getJSONObject("function") }
            .first { it.getString("name") == "launch_app" }
            .getString("description")
        assertFalse(launchDesc.contains("app_functions"))

        val promptWithoutTool = AgentPromptBuilder.buildSystemMessages(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "demo",
                systemPrompt = "",
            ),
            skillContext = SkillContext.EMPTY,
            memoryContext = AgentMemoryContext.DISABLED,
            rootAvailable = true,
            visibleToolNames = zeroNames.toSet(),
        ).joinToString("\n") { it.content }
        assertFalse(promptWithoutTool.contains("app_functions"))

        // 权限门控：仅开 deviceDirectTools 时 action enum 仅保留 list；两者都关时完全移除
        val listOnlyCaps = AgentToolCapabilities(
            rootAvailable = true,
            appFunctionsSdkSupported = true,
            appFunctionProviders = listOf("com.example.demo"),
        )
        val listOnlyTools = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = true,
            deviceSensitiveActionTools = false,
            capabilities = listOnlyCaps,
        )
        val listOnlyFn = (0 until listOnlyTools.length())
            .map { listOnlyTools.getJSONObject(it).getJSONObject("function") }
            .first { it.getString("name") == "app_functions" }
        val actionEnum = listOnlyFn.getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("action")
            .getJSONArray("enum")
        assertEquals(1, actionEnum.length())
        assertEquals("list", actionEnum.getString(0))
        assertTrue(listOnlyFn.getString("description").contains("com.example.demo"))
        assertFalse(listOnlyFn.getJSONObject("parameters").getJSONObject("properties").has("arguments"))

        // copy(rootAvailable = false) 动态失效（无原生助理权限时）
        assertFalse(listOnlyCaps.copy(rootAvailable = false).appFunctionsAvailable)
        assertEquals("ROOT_REQUIRED", listOnlyCaps.copy(rootAvailable = false).unavailableCode("app_functions"))

        // 仅允许纯包名预览且最多 8 个
        val manyProviders = (1..10).map { "com.example.app$it" }
        val manyTools = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = true,
            deviceSensitiveActionTools = true,
            capabilities = AgentToolCapabilities(
                rootAvailable = true,
                appFunctionsSdkSupported = true,
                appFunctionProviders = manyProviders,
            ),
        )
        val manyDesc = (0 until manyTools.length())
            .map { manyTools.getJSONObject(it).getJSONObject("function") }
            .first { it.getString("name") == "app_functions" }
            .getString("description")
        assertTrue(manyDesc.contains("com.example.app8"))
        assertFalse(manyDesc.contains("com.example.app9"))
        assertTrue(manyDesc.contains("(+2 more)"))
    }

    @Test
    fun guardTraceRedactionAndUiProjectionMatchContracts() {
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("app_functions", """{"action":"LIST"}""", readonly = true),
        )
        val blocked = SubagentToolGuard.evaluate(
            "app_functions",
            """{"action":"execute","package_name":"com.example.demo","function_id":"stop"}""",
            readonly = true,
        )
        assertTrue(blocked is ToolExecutionDecision.Reject)
        assertEquals("SUBAGENT_READONLY_LOCKED", (blocked as ToolExecutionDecision.Reject).code)

        val formatter = AgentTraceFormatter()
        val argSummary = formatter.summarizeArguments(
            AgentModelClient.ToolCall(
                id = "1",
                name = "app_functions",
                argumentsJson = """{"action":"execute","package_name":"com.example.demo","function_id":"Service#updateConfig","arguments":{"secret":"top-secret-value"}}""",
            ),
        )
        assertTrue(argSummary.contains("com.example.demo"))
        assertTrue(argSummary.contains("updateConfig"))
        assertFalse(argSummary.contains("top-secret-value"))

        val failedSummary = formatter.summarizeResult(
            "app_functions",
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "APP_FUNCTION_INVALID_ARGUMENT")
                    .put("message", "secret-token-leak-12345")
                    .toString(),
            ),
        )
        assertTrue(failedSummary.contains("code=APP_FUNCTION_INVALID_ARGUMENT"))
        assertFalse(failedSummary.contains("secret-token-leak-12345"))

        val noProvidersCaps = AgentToolCapabilities(
            rootAvailable = true,
            appFunctionsSdkSupported = true,
            appFunctionProviders = emptyList(),
        )
        assertTrue(visibleOnCurrentDevice("app_functions", rootGranted = true, colorOs = false, capabilities = noProvidersCaps))
        assertNull(toolCardAction("app_functions", noProvidersCaps))
        assertFalse(
            visibleOnCurrentDevice(
                "app_functions",
                rootGranted = true,
                colorOs = false,
                capabilities = AgentToolCapabilities(rootAvailable = true, appFunctionsSdkSupported = false),
            ),
        )
    }
}
