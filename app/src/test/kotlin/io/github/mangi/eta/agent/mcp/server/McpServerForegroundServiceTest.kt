package io.github.mangi.eta.agent.mcp.server

import android.app.Application
import android.app.Notification
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class McpServerForegroundServiceTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        EtaMcpServerHost.disable(context)
        setCachedTokenForTest(null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun notificationDisplaysEndpointUrlOpensHostScreenAndExposesStopAction() {
        val lanNotification = McpServerForegroundService.buildNotification(
            context,
            EtaMcpServerHost.Status(running = true, port = 8790, lanAddresses = listOf("192.168.1.8")),
        )
        assertEquals(
            context.getString(R.string.mcp_host_fg_title),
            lanNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
        assertEquals(
            "http://192.168.1.8:8790/mcp",
            lanNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(
            MainActivity.ACTION_OPEN_MCP_SERVER_HOST,
            shadowOf(lanNotification.contentIntent).savedIntent.action,
        )
        val stopAction = lanNotification.actions.single()
        assertEquals(context.getString(R.string.mcp_host_action_stop), stopAction.title.toString())
        assertEquals(EtaMcpServerHost.ACTION_STOP, shadowOf(stopAction.actionIntent).savedIntent.action)

        val localOnlyNotification = McpServerForegroundService.buildNotification(
            context,
            EtaMcpServerHost.Status(running = true, port = 8790, lanAddresses = emptyList()),
        )
        assertEquals(
            "http://127.0.0.1:8790/mcp",
            localOnlyNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
    }

    @Test
    fun hostLifecycleStartsDedicatedForegroundServiceAndStopsCleanlyWithoutLeakingToken() {
        val fakeToken = "eta_fake_test_token_value"
        setCachedTokenForTest(fakeToken)
        McpServerHostSettingsRepository.update(context) {
            it.copy(enabled = true, port = 0, lanEnabled = false)
        }
        EtaMcpServerHost.applySettings(context)
        val status = EtaMcpServerHost.status.value
        assertTrue(status.running)
        val boundPort = requireNotNull(status.port)
        val startedServices = generateSequence { shadowOf(context).nextStartedService }.toList()
        assertTrue(startedServices.any { it.component?.className == McpServerForegroundService::class.java.name })
        assertTrue(startedServices.none { it.component?.className?.contains("AgentExecutionService") == true })

        val controller = Robolectric.buildService(McpServerForegroundService::class.java).create().startCommand(0, 1)
        try {
            val notification = requireNotNull(shadowOf(controller.get()).lastForegroundNotification)
            assertEquals(
                "http://127.0.0.1:$boundPort/mcp",
                notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
            )
            assertFalse(notification.extras.toString().contains(fakeToken))

            EtaMcpServerHost.disable(context)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(EtaMcpServerHost.status.value.running)
            assertTrue(shadowOf(controller.get()).isForegroundStopped)
        } finally {
            controller.destroy()
        }
    }

    private fun setCachedTokenForTest(token: String?) {
        McpServerHostSettingsRepository::class.java.getDeclaredField("cachedToken").apply {
            isAccessible = true
            set(McpServerHostSettingsRepository, token)
        }
    }
}
