package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.core.AgentLogger
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import io.github.mangi.eta.agent.terminal.LinuxDistribution

class LinuxApkAnalysisInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactManifestPinsOfficialHttpsDownloadsAndIntegrityMetadata() {
        val artifacts = LinuxApkAnalysisInstaller.ARTIFACTS
        val githubArtifacts = artifacts.filterNot { it.id == "aapt2" }
        val aapt2 = artifacts.single { it.id == "aapt2" }

        assertEquals(listOf("jadx", "apktool", "smali", "baksmali", "aapt2"), artifacts.map { it.id })
        assertTrue(githubArtifacts.all { artifact -> artifact.url.startsWith("https://github.com/") })
        assertTrue(githubArtifacts.all { artifact -> artifact.preferredUrls.size == 1 })
        assertTrue(
            githubArtifacts.all { artifact ->
                artifact.preferredUrls.single().startsWith("https://gh-proxy.com/")
            },
        )
        assertTrue(
            githubArtifacts.all { artifact ->
                artifact.preferredUrls.all { preferred -> preferred.endsWith(artifact.url) }
            },
        )
        assertTrue(aapt2.url.startsWith("https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/"))
        assertTrue(aapt2.url.endsWith("-linux_arm64.jar"))
        assertTrue(aapt2.preferredUrls.isEmpty())
        assertTrue(artifacts.all { artifact -> artifact.sha256.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(artifacts.all { artifact -> artifact.sizeBytes > 1_000_000L })
        assertEquals(101_227_257L, artifacts.sumOf { artifact -> artifact.sizeBytes })
        assertTrue(LinuxApkAnalysisInstaller.MIN_AVAILABLE_BYTES > artifacts.sumOf { it.sizeBytes } * 2)
    }

    @Test
    fun cachedArtifactVerificationRejectsWrongSizeAndDigest() {
        val file = temporaryFolder.newFile("artifact.bin")
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = file.name,
            url = "https://example.invalid/artifact.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
        )
        val downloader = VerifiedArtifactDownloader()

        file.writeText("ab")
        assertFalse(downloader.verify(artifact, file))
        file.writeText("abd")
        assertFalse(downloader.verify(artifact, file))
        file.writeText("abc")
        assertTrue(downloader.verify(artifact, file))
    }

    @Test
    fun apktoolWrapperInjectsArm64Aapt2OnlyForBuildSubcommand() {
        val wrapper = LinuxApkAnalysisInstaller.APKTOOL_WRAPPER
        val aapt2Wrapper = LinuxApkAnalysisInstaller.AAPT2_WRAPPER

        listOf(wrapper, aapt2Wrapper).forEach { script ->
            val syntax = ProcessBuilder("sh", "-n").start()
            syntax.outputStream.use { it.write(script.toByteArray()) }
            assertEquals(0, syntax.waitFor())
        }
        assertFalse(wrapper.contains("APKTOOL_BUILD_UNAVAILABLE"))
        assertTrue(aapt2Wrapper.contains("exec /opt/eta/apk-analysis/current/aapt2/aapt2"))

        val fakeAapt2 = temporaryFolder.newFile("fake-aapt2").apply { setExecutable(true) }
        val fakeBin = temporaryFolder.newFolder("fake-bin")
        File(fakeBin, "java").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$@\"\n")
            setExecutable(true)
        }
        val testScript = File(temporaryFolder.root, "apktool-test.sh").apply {
            writeText(
                wrapper.replace(
                    "/opt/eta/apk-analysis/current/aapt2/aapt2",
                    fakeAapt2.absolutePath,
                ),
            )
            setExecutable(true)
        }
        fun invoke(vararg args: String): List<String> {
            val process = ProcessBuilder(listOf("sh", testScript.absolutePath) + args).apply {
                environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
            }.start()
            val out = process.inputStream.bufferedReader().readLines()
            assertEquals(0, process.waitFor())
            return out
        }

        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "b", "--aapt", fakeAapt2.absolutePath, "app_dir"),
            invoke("b", "app_dir"),
        )
        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "build", "--aapt", fakeAapt2.absolutePath, "-o", "out.apk", "app_dir"),
            invoke("build", "-o", "out.apk", "app_dir"),
        )
        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "-v", "b", "app_dir", "--aapt", fakeAapt2.absolutePath),
            invoke("-v", "b", "app_dir"),
        )
        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "d", "build"),
            invoke("d", "build"),
        )
        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "b", "-a", "/custom/aapt2", "app_dir"),
            invoke("b", "-a", "/custom/aapt2", "app_dir"),
        )
        assertEquals(
            listOf("-jar", "/opt/eta/apk-analysis/current/lib/apktool.jar", "b", "--help"),
            invoke("b", "--help"),
        )
    }

    @Test
    fun javaWrapperUsesDistributionJavaAlternative() {
        val wrapper = LinuxApkAnalysisInstaller.JAVA_WRAPPER

        assertTrue(wrapper.contains("exec /usr/bin/java"))
    }

    @Test
    fun javaRuntimeUsesSelectedDistributionStablePackage() {
        val alpineCommand = linuxApkJavaInstallCommand(LinuxDistribution.ALPINE)
        val debianCommand = linuxApkJavaInstallCommand(LinuxDistribution.DEBIAN)

        assertTrue(alpineCommand.contains("apk info -e"))
        assertTrue(alpineCommand.contains("'openjdk25-jdk'"))
        assertTrue(alpineCommand.contains("/usr/local/bin/eta-apk"))
        assertTrue(alpineCommand.contains("apk add --no-cache --timeout 30"))
        assertTrue(debianCommand.contains("dpkg-query -W -f='\${Status}'"))
        assertTrue(debianCommand.contains("'openjdk-25-jdk-headless'"))
        assertTrue(debianCommand.contains("/usr/local/bin/eta-apt"))
        assertTrue(debianCommand.contains("-o Acquire::http::Timeout=30"))

        listOf(alpineCommand, debianCommand).forEach { script ->
            val syntax = ProcessBuilder("sh", "-n").start()
            syntax.outputStream.use { it.write(script.toByteArray()) }
            assertEquals(0, syntax.waitFor())
        }
    }

    @Test
    fun downloaderUsesPinnedFallbackAfterOfficialEndpointFails() = runBlocking {
        val requestedHosts = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedHosts += request.url.host
                if (request.url.host == "official.invalid") {
                    response(request, 502, ByteArray(0))
                } else {
                    response(request, 200, "abc".encodeToByteArray())
                }
            }
            .build()
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = "fixture.bin",
            url = "https://official.invalid/fixture.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
            fallbackUrls = listOf("https://fallback.invalid/fixture.bin"),
        )
        val target = File(temporaryFolder.root, artifact.fileName)

        assertTrue(VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target))
        assertEquals(listOf("official.invalid", "fallback.invalid"), requestedHosts)
        assertEquals("abc", target.readText())
    }

    @Test
    fun downloaderUsesPreferredMirrorBeforeOfficialEndpoint() = runBlocking {
        val requestedHosts = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedHosts += request.url.host
                response(request, 200, "abc".encodeToByteArray())
            }
            .build()
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = "preferred-fixture.bin",
            url = "https://official.invalid/fixture.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
            preferredUrls = listOf("https://mirror.invalid/fixture.bin"),
        )
        val target = File(temporaryFolder.root, artifact.fileName)

        assertTrue(VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target))
        assertEquals(listOf("mirror.invalid"), requestedHosts)
    }

    private fun response(request: Request, code: Int, body: ByteArray): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Failed")
            .body(body.toResponseBody())
            .build()

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
