package io.github.mangi.eta.agent.magpie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MagpieReleaseResolverTest {
    private val validSha = "41492e87f5b023d06cb17d83c057a92a290ba81cefe25184e669593cef21d692"

    @Test
    fun parseLatestFeedAcceptsValidLinuxArm64Asset() {
        val json = """
            {
              "version": "0.1.7216",
              "assets": {
                "magpie-cli-linux-arm64": {
                  "url": "https://usemagpie.ai/files/v0.1.7216/magpie-cli-linux-arm64",
                  "github": "https://github.com/yetone/magpie-releases/releases/download/v0.1.7216/magpie-cli-linux-arm64",
                  "size": 109445282,
                  "sha256": "$validSha"
                }
              }
            }
        """.trimIndent()

        val info = MagpieReleaseResolver.parseLatestFeed(json)
        assertNotNull(info)
        assertEquals("0.1.7216", info!!.version)
        assertEquals("https://usemagpie.ai/files/v0.1.7216/magpie-cli-linux-arm64", info.artifact.url)
        assertEquals(
            listOf("https://github.com/yetone/magpie-releases/releases/download/v0.1.7216/magpie-cli-linux-arm64"),
            info.artifact.fallbackUrls,
        )
        assertEquals(validSha, info.artifact.sha256)
        assertEquals(109_445_282L, info.artifact.sizeBytes)
    }

    @Test
    fun parseLatestFeedRejectsUntrustedHostHttpBadDigestAndOutOfRangeSize() {
        val badHost = """
            {"version":"0.1.7216","assets":{"magpie-cli-linux-arm64":{
              "url":"https://evil.example/magpie","size":109445282,"sha256":"$validSha"}}}
        """.trimIndent()
        val cleartext = """
            {"version":"0.1.7216","assets":{"magpie-cli-linux-arm64":{
              "url":"http://usemagpie.ai/files/magpie","size":109445282,"sha256":"$validSha"}}}
        """.trimIndent()
        val badDigest = """
            {"version":"0.1.7216","assets":{"magpie-cli-linux-arm64":{
              "url":"https://usemagpie.ai/files/magpie","size":109445282,"sha256":"not-a-sha"}}}
        """.trimIndent()
        val tooSmall = """
            {"version":"0.1.7216","assets":{"magpie-cli-linux-arm64":{
              "url":"https://usemagpie.ai/files/magpie","size":1024,"sha256":"$validSha"}}}
        """.trimIndent()
        val badVersion = """
            {"version":"0.1.7216; rm -rf /","assets":{"magpie-cli-linux-arm64":{
              "url":"https://usemagpie.ai/files/magpie","size":109445282,"sha256":"$validSha"}}}
        """.trimIndent()

        assertNull(MagpieReleaseResolver.parseLatestFeed(badHost))
        assertNull(MagpieReleaseResolver.parseLatestFeed(cleartext))
        assertNull(MagpieReleaseResolver.parseLatestFeed(badDigest))
        assertNull(MagpieReleaseResolver.parseLatestFeed(tooSmall))
        assertNull(MagpieReleaseResolver.parseLatestFeed(badVersion))
    }

    @Test
    fun isNewerVersionComparesNumericSegmentsProperly() {
        assertTrue(MagpieReleaseResolver.isNewerVersion("0.1.7217", "0.1.7216"))
        assertTrue(MagpieReleaseResolver.isNewerVersion("v0.2.0", "0.1.9999"))
        assertFalse(MagpieReleaseResolver.isNewerVersion("0.1.7216", "0.1.7216"))
        assertFalse(MagpieReleaseResolver.isNewerVersion("0.1.7215", "0.1.7216"))
    }
}
