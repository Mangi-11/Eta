package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.agent.terminal.LinuxDistribution
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxAndroidBuildInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactManifestPinsVersionedOfficialDownloadsAndIntegrityMetadata() {
        val artifacts = LinuxAndroidBuildInstaller.ARTIFACTS

        assertEquals(listOf("android-cli-launcher", "android-cli"), artifacts.map { it.id })
        assertTrue(
            artifacts.all { artifact ->
                artifact.url.startsWith(
                    "https://dl.google.com/android/cli/${LinuxAndroidBuildInstaller.ANDROID_CLI_VERSION}/linux_arm64/",
                )
            },
        )
        assertTrue(artifacts.all { artifact -> artifact.sha256.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(artifacts.all { artifact -> artifact.sizeBytes > 1_000_000L })
        assertEquals(5_546_048L + 65_230_776L, artifacts.sumOf { it.sizeBytes })
        assertTrue(LinuxAndroidBuildInstaller.MIN_AVAILABLE_BYTES >= 1536L * 1024L * 1024L)

        assertEquals(
            artifacts,
            LinuxAndroidBuildInstaller.artifactsFor(LinuxDistribution.DEBIAN, listOf("arm64-v8a")),
        )
        assertNull(
            LinuxAndroidBuildInstaller.artifactsFor(LinuxDistribution.ALPINE, listOf("arm64-v8a")),
        )
        assertNull(
            LinuxAndroidBuildInstaller.artifactsFor(LinuxDistribution.DEBIAN, listOf("x86_64")),
        )
    }

    @Test
    fun androidBuildReadinessUsesCurrentMarkerRevision() {
        val rootfs = temporaryFolder.newFolder("android-build-rootfs")

        assertFalse(linuxAndroidBuildReady(rootfs))
        File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).writeText("profile=0\n")
        assertFalse(linuxAndroidBuildReady(rootfs))
        File(rootfs, AlpineEnvironmentPaths.ANDROID_BUILD_MARKER).writeText(
            "profile=${AlpineEnvironmentPaths.ANDROID_BUILD_REVISION}\n",
        )
        assertTrue(linuxAndroidBuildReady(rootfs))
    }

    @Test
    fun gradlePropertiesBlockAdaptsHeapAndConcurrencyToDeviceRam() {
        val ram16g = LinuxAndroidBuildInstaller.gradlePropertiesBlock(16L * 1024 * 1024 * 1024)
        val ram12g = LinuxAndroidBuildInstaller.gradlePropertiesBlock(12L * 1024 * 1024 * 1024)
        val ram8g = LinuxAndroidBuildInstaller.gradlePropertiesBlock(8L * 1024 * 1024 * 1024)

        listOf(ram16g, ram12g, ram8g).forEach { block ->
            assertTrue(block.startsWith(LinuxAndroidBuildInstaller.GRADLE_MANAGED_START))
            assertTrue(block.endsWith(LinuxAndroidBuildInstaller.GRADLE_MANAGED_END))
            assertTrue(block.contains("org.gradle.java.installations.paths=${LinuxAndroidBuildInstaller.JAVA_25_HOME}"))
            assertTrue(block.contains("org.gradle.java.installations.auto-download=false"))
            assertTrue(block.contains("org.gradle.vfs.watch=false"))
            assertTrue(block.contains("android.builder.sdkDownload=false"))
            assertTrue(block.contains("systemProp.java.net.preferIPv4Stack=true"))
            assertTrue(block.contains("-Djava.net.preferIPv4Stack=true"))
        }

        assertTrue(ram16g.contains("-Xmx3g"))
        assertTrue(ram16g.contains("kotlin.daemon.jvmargs=-Xmx3g"))
        assertTrue(ram16g.contains("org.gradle.workers.max=4"))
        assertFalse(ram16g.contains("in-process"))

        assertTrue(ram12g.contains("-Xmx4g"))
        assertTrue(ram12g.contains("kotlin.compiler.execution.strategy=in-process"))
        assertTrue(ram12g.contains("org.gradle.workers.max=2"))

        assertTrue(ram8g.contains("-Xmx2g"))
        assertTrue(ram8g.contains("kotlin.compiler.execution.strategy=in-process"))
        assertTrue(ram8g.contains("org.gradle.workers.max=2"))
    }

    @Test
    fun shellScriptsPassPosixSyntaxCheck() {
        val scripts = listOf(
            LinuxAndroidBuildInstaller.ANDROID_ENV_PROFILE_SCRIPT,
            LinuxAndroidBuildInstaller.ANDROID_CLI_WRAPPER,
            LinuxAndroidBuildInstaller.installSdkAndConfigureCommand(16L * 1024 * 1024 * 1024),
            LinuxAndroidBuildInstaller.verifyAndMarkCommand(),
        )
        scripts.forEach { script ->
            val process = ProcessBuilder("sh", "-n").start()
            process.outputStream.use { output ->
                output.write(script.toByteArray())
            }
            assertEquals("Shell syntax error in script:\n$script", 0, process.waitFor())
        }
        val sdkScript = LinuxAndroidBuildInstaller.installSdkAndConfigureCommand(16L * 1024 * 1024 * 1024)
        assertTrue(sdkScript.contains("eta_sdk_missing"))
        assertTrue(sdkScript.contains("platforms/${LinuxAndroidBuildInstaller.DEFAULT_SDK_PLATFORM_DIR}/android.jar"))
        assertTrue(sdkScript.contains("build-tools/${LinuxAndroidBuildInstaller.DEFAULT_BUILD_TOOLS_DIR}/source.properties"))
    }

    @Test
    fun gradlePropertiesUpsertPreservesUserLinesAndIsIdempotent() {
        val propsFile = File(temporaryFolder.root, ".gradle/gradle.properties")
        val initialBlock = LinuxAndroidBuildInstaller.gradlePropertiesBlock(12L * 1024 * 1024 * 1024)
        val updatedBlock = LinuxAndroidBuildInstaller.gradlePropertiesBlock(16L * 1024 * 1024 * 1024)

        runSh(LinuxAndroidBuildInstaller.gradlePropertiesUpsertScript(propsFile.absolutePath, initialBlock))
        val firstPass = propsFile.readText()
        assertEquals(initialBlock + "\n", firstPass)

        propsFile.writeText(
            "systemProp.http.proxyHost=127.0.0.1\n\n" +
                firstPass +
                "org.gradle.caching=true\n",
        )
        runSh(LinuxAndroidBuildInstaller.gradlePropertiesUpsertScript(propsFile.absolutePath, updatedBlock))
        val secondPass = propsFile.readText()
        assertTrue(secondPass.contains("systemProp.http.proxyHost=127.0.0.1"))
        assertTrue(secondPass.contains("org.gradle.caching=true"))
        assertTrue(secondPass.contains(updatedBlock))
        assertFalse(secondPass.contains("kotlin.compiler.execution.strategy=in-process"))

        runSh(LinuxAndroidBuildInstaller.gradlePropertiesUpsertScript(propsFile.absolutePath, updatedBlock))
        assertEquals(secondPass, propsFile.readText())
    }

    private fun runSh(script: String) {
        val process = ProcessBuilder("sh", "-e").redirectErrorStream(true).start()
        process.outputStream.use { output ->
            output.write(script.toByteArray())
        }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals("Shell command failed:\n$output", 0, process.waitFor())
    }
}
