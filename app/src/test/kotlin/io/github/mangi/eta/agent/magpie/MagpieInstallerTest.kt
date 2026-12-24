package io.github.mangi.eta.agent.magpie

import io.github.mangi.eta.agent.terminal.DetachedTask
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentPaths
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MagpieInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readInstallStatusRequiresMatchingRevisionAndParsesVersion() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        assertFalse(MagpieInstaller.readInstallStatus(rootfs).installed)

        val marker = File(rootfs, AlpineEnvironmentPaths.MAGPIE_MARKER)
        marker.writeText(MagpieInstaller.markerContent("0.1.7216"))
        val ready = MagpieInstaller.readInstallStatus(rootfs)
        assertTrue(ready.installed)
        assertEquals("0.1.7216", ready.version)

        marker.writeText("profile=999\nversion=0.1.7216\n")
        val mismatch = MagpieInstaller.readInstallStatus(rootfs)
        assertFalse(mismatch.installed)
        assertNull(mismatch.version)
    }

    @Test
    fun wrapperScriptsShareConfigDirectoryAndLoadWebKeyFromFile() {
        val cli = MagpieInstaller.cliWrapperScript()
        assertTrue(cli.contains("XDG_CONFIG_HOME=/workspace/.magpie"))
        assertTrue(cli.contains("MAGPIE_NO_KEYCHAIN=1"))
        assertTrue(cli.contains("exec /opt/eta/magpie/current/magpie"))

        val serve = MagpieInstaller.serveWrapperScript()
        assertTrue(serve.contains("XDG_CONFIG_HOME=/workspace/.magpie"))
        assertTrue(serve.contains("MAGPIE_NO_KEYCHAIN=1"))
        assertTrue(serve.contains("MAGPIE_ADDR=127.0.0.1:3425"))
        assertTrue(serve.contains("/workspace/.magpie/.web-key"))
        assertTrue(serve.contains("serve --web=127.0.0.1:3430"))
    }

    @Test
    fun gatewayEndpointAndDaemonTaskRecognitionMatchExpectedBoundaries() {
        assertTrue(MagpieGatewayHost.isLocalMagpieEndpoint("http://127.0.0.1:3425/v1/responses".toHttpUrl()))
        assertTrue(MagpieGatewayHost.isLocalMagpieEndpoint("http://localhost:3425/v1/messages".toHttpUrl()))
        assertFalse(MagpieGatewayHost.isLocalMagpieEndpoint("http://127.0.0.1:8080/v1/responses".toHttpUrl()))
        assertFalse(MagpieGatewayHost.isLocalMagpieEndpoint("https://api.openai.com/v1/responses".toHttpUrl()))

        val magpieTask = DetachedTask(
            id = "dm_1234",
            pid = 42,
            token = "tok",
            command = MagpieInstaller.SERVE_WRAPPER_PATH,
            cwd = "/workspace",
            identity = "user",
            environment = TerminalEnvironment.DEBIAN,
            logPath = "/workspace/daemon/dm_1234.log",
            startedAt = 1L,
            description = MagpieGatewayHost.DAEMON_DESCRIPTION,
        )
        val unrelatedTask = magpieTask.copy(
            command = "python3 -m http.server",
            description = "web",
        )
        assertTrue(MagpieGatewayHost.isMagpieTask(magpieTask))
        assertFalse(MagpieGatewayHost.isMagpieTask(unrelatedTask))
    }
}
