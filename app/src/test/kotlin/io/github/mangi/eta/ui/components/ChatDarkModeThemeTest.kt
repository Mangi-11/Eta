package io.github.mangi.eta.ui.components

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.app.AgentAppTheme
import io.github.mangi.eta.ui.app.HomeChatTheme
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.rememberMarkdownStyle
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class ChatDarkModeThemeTest {

    @Test
    fun systemLightToDarkSwitchUpdatesMarkdownStyleWithoutRestart() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var configuration by mutableStateOf(
            Configuration(activity.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
            },
        )
        var capturedStyle: MarkdownStyle? = null
        var capturedHomeSurface = Color.Unspecified
        var capturedHomePane = Color.Unspecified

        try {
            mount(activity, scope, recomposer) {
                CompositionLocalProvider(LocalConfiguration provides configuration) {
                    AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.SYSTEM)) {
                        HomeChatTheme {
                            capturedHomeSurface = MiuixTheme.colorScheme.surface
                            capturedHomePane = MiuixTheme.colorScheme.surfaceVariant
                            capturedStyle = rememberMarkdownStyle(MarkdownTone.Answer)
                        }
                    }
                }
            }
            pumpFrames(frameClock)

            val lightStyle = requireNotNull(capturedStyle)
            assertFalse("Initial style must be light", lightStyle.isDark)
            assertTrue(capturedHomeSurface.luminance() > 0.8f)
            assertTrue(
                "Light mode text color should be dark ink, got ${lightStyle.textColor}",
                lightStyle.textColor.luminance() < 0.1f,
            )

            // 模拟跟随系统时从浅色切换到深色，不重建 Activity
            configuration = Configuration(configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
            pumpFrames(frameClock)

            val darkStyle = requireNotNull(capturedStyle)
            assertTrue("MarkdownStyle must switch to dark on live uiMode change", darkStyle.isDark)
            assertNotEquals("Home dark surface must avoid pure black", Color.Black, capturedHomeSurface)
            assertTrue(
                "Home dark pane (${capturedHomePane.luminance()}) must lift above canvas (${capturedHomeSurface.luminance()})",
                capturedHomePane.luminance() > capturedHomeSurface.luminance(),
            )
            assertTrue(
                "Dark mode text color must switch to bright ink, got ${darkStyle.textColor}",
                darkStyle.textColor.luminance() > 0.5f,
            )
            assertTrue(
                "Dark mode inline strong color must switch to bright ink, got ${darkStyle.inline.strongColor}",
                darkStyle.inline.strongColor.luminance() > 0.5f,
            )
        } finally {
            recomposer.cancel()
            scope.cancel()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun darkModeSeparatesChatCanvasFromSidePaneAndAvoidsPureBlackByDefault() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var appearance by mutableStateOf(
            AppearanceSettings(themeMode = AppearanceThemeMode.DARK, monetEnabled = false),
        )
        var settingsSurface = Color.Unspecified
        var homeBackground = Color.Unspecified
        var homeCanvas = Color.Unspecified
        var homePane = Color.Unspecified
        var homeContainer = Color.Unspecified
        var homeContainerHigh = Color.Unspecified
        var homeSummary = Color.Unspecified

        try {
            mount(activity, scope, recomposer) {
                AgentAppTheme(appearance = appearance) {
                    settingsSurface = MiuixTheme.colorScheme.surface
                    HomeChatTheme {
                        val homeColors = MiuixTheme.colorScheme
                        homeBackground = homeColors.background
                        homeCanvas = homeColors.surface
                        homePane = homeColors.surfaceVariant
                        homeContainer = homeColors.surfaceContainer
                        homeContainerHigh = homeColors.surfaceContainerHigh
                        homeSummary = homeColors.onSurfaceVariantSummary
                    }
                }
            }
            pumpFrames(frameClock)

            // 经典深色：设置页保留 Miuix 原生纯黑 surface；聊天主页形成四层中性灰阶梯
            assertEquals(Color.Black, settingsSurface)
            assertNotEquals("Default dark chat canvas must not be pure black", Color.Black, homeCanvas)
            assertTrue("Default dark canvas should be neutral charcoal", homeCanvas.red == homeCanvas.green && homeCanvas.green == homeCanvas.blue)
            assertTrue("Default dark canvas luminance=${homeCanvas.luminance()}", homeCanvas.luminance() in 0.005f..0.02f)
            assertTrue(
                "Four-tier elevation ladder must be strictly ascending: canvas(${homeCanvas.luminance()}) < pane(${homePane.luminance()}) < container(${homeContainer.luminance()}) < containerHigh(${homeContainerHigh.luminance()})",
                homeCanvas.luminance() < homePane.luminance() &&
                    homePane.luminance() < homeContainer.luminance() &&
                    homeContainer.luminance() < homeContainerHigh.luminance(),
            )
            assertTrue("Summary ink alpha should align with Monet dark readability", homeSummary.alpha >= 0.64f)

            // Monet 深色（关闭纯黑）：沿用 Monet surface，侧栏位于 surface 与 surfaceContainer 之间
            appearance = AppearanceSettings(
                themeMode = AppearanceThemeMode.DARK,
                monetEnabled = true,
                pureBlackEnabled = false,
            )
            pumpFrames(frameClock)
            assertEquals("Monet dark chat canvas should preserve Miuix Monet surface", settingsSurface, homeCanvas)
            assertNotEquals(Color.Black, homeCanvas)
            assertTrue(
                "Monet dark pane must sit cleanly between canvas and container",
                homeCanvas.luminance() < homePane.luminance() && homePane.luminance() < homeContainer.luminance(),
            )

            // Monet 纯黑：尊重纯黑画布设置，同时侧栏仍保持抬升区分
            appearance = AppearanceSettings(
                themeMode = AppearanceThemeMode.DARK,
                monetEnabled = true,
                pureBlackEnabled = true,
            )
            pumpFrames(frameClock)
            assertEquals(Color.Black, homeCanvas)
            assertNotEquals("Pure black side pane should stay distinct from chat canvas", Color.Black, homePane)
            assertTrue(homePane.luminance() > 0.004f && homePane.luminance() < homeContainer.luminance())

            // 经典浅色：侧栏为柔和 Miuix 浅灰，低于纯白卡片/玻璃控件与主画布，确保灰底白卡与玻璃按钮通透
            appearance = AppearanceSettings(
                themeMode = AppearanceThemeMode.LIGHT,
                monetEnabled = false,
            )
            pumpFrames(frameClock)
            assertTrue(
                "Light side pane (${homePane.luminance()}) must sit below chat canvas (${homeCanvas.luminance()}) and card white (${homeBackground.luminance()})",
                homePane.luminance() < homeCanvas.luminance() && homePane.luminance() < homeBackground.luminance(),
            )
        } finally {
            recomposer.cancel()
            scope.cancel()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
    }

    private fun mount(
        activity: ComponentActivity,
        scope: CoroutineScope,
        recomposer: Recomposer,
        content: @Composable () -> Unit,
    ) {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composeView = ComposeView(activity).apply {
            setParentCompositionContext(recomposer)
            setContent(content)
        }
        activity.setContentView(composeView)
    }

    private fun pumpFrames(frameClock: BroadcastFrameClock) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(4) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            looper.idle()
        }
    }
}
