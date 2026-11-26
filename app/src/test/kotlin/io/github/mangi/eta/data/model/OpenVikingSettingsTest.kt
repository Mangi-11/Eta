package io.github.mangi.eta.data.model

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class OpenVikingSettingsTest {
    @Test fun defaultsMatchConfirmedProductDecisions() {
        val s = OpenVikingSettings()
        assertFalse(s.enabled)
        assertEquals("eta", s.actorPeer)
        assertEquals(OpenVikingPeerScope.ACTOR, s.peerScope)
        assertEquals(OpenVikingQueryExpansion.AUTO, s.queryExpansion)
        assertEquals(OpenVikingRewriteMode.AUTO, s.rewrite)
        assertFalse(s.soulPromptEnabled)
        assertEquals(6_000, s.profileMaxTokens)
        assertEquals(4_000, s.recallMaxTokens)
        assertEquals(0.35, s.scoreThreshold, 0.0)
        assertEquals(5, s.dedupTurns)
        assertTrue(s.captureAssistantReplies)
        assertTrue(s.allowMeteredSync)
        assertEquals(20_000, s.foregroundDeadlineMs)
        assertEquals(6_000, s.commitTokenThreshold)
        assertEquals(8, s.commitTurnThreshold)
        assertEquals(60, s.minCommitIntervalSeconds)
        assertEquals(5, s.idleCommitMinutes)
        assertNull(s.connectionId())
        s.validate()
    }

    @Test fun legacySettingsAllowMeteredSyncAndCanPersistAnOptOut() {
        val legacy = Json.decodeFromString<OpenVikingSettings>(
            """{"enabled":true,"baseUrl":"https://example.invalid","secretRevision":"revision-a"}""",
        )
        assertTrue(legacy.enabled)
        assertTrue(legacy.allowMeteredSync)

        val optedOut = legacy.copy(allowMeteredSync = false)
        assertEquals(optedOut, Json.decodeFromString<OpenVikingSettings>(Json.encodeToString(optedOut)))
        assertEquals(legacy.connectionId(), optedOut.connectionId())
    }

    @Test fun savedBudgetsAndDeadlinesRemainUserOverrides() {
        val json = Json { encodeDefaults = true }
        val s = json.decodeFromString<OpenVikingSettings>(
            """{"profileMaxTokens":2000,"recallMaxTokens":1600,"foregroundDeadlineMs":10000,"commitTokenThreshold":4000,"soulPromptEnabled":true}""",
        )
        assertEquals(2_000, s.profileMaxTokens)
        assertEquals(1_600, s.recallMaxTokens)
        assertEquals(10_000, s.foregroundDeadlineMs)
        assertEquals(4_000, s.commitTokenThreshold)
        assertTrue(s.soulPromptEnabled)
        assertEquals(s, json.decodeFromString<OpenVikingSettings>(json.encodeToString(s)))
        s.validate()
    }

    @Test fun urlNormalizationIsStableAndPreservesProxyPrefix() {
        assertEquals("https://example.com/proxy", OpenVikingSettings.normalizeBaseUrl(" HTTPS://Example.COM:443/proxy/// "))
        assertEquals("https://example.com:8443", OpenVikingSettings.normalizeBaseUrl("https://example.com:8443/"))
        for (url in listOf("http://example.com", "https://user:pass@example.com", "https://example.com/?key=x",
            "https://example.com/#key", "https://example.com/../api", "https://example.com/%2e%2e/api", "not a url")) {
            try { OpenVikingSettings.normalizeBaseUrl(url); fail("Should reject URL") }
            catch (_: OpenVikingValidationException) { }
        }
    }

    @Test fun connectionIdentityRotatesOnlyForServerPeerOrCredentialRevision() {
        val s = OpenVikingSettings(baseUrl = "https://EXAMPLE.com:443/", secretRevision = "revision-a")
        assertEquals(s.connectionId(), s.copy(baseUrl = "https://example.com").connectionId())
        assertEquals(s.connectionId(), s.copy(recallMaxTokens = 3000, enabled = true).connectionId())
        assertNotEquals(s.connectionId(), s.copy(actorPeer = "other").connectionId())
        assertNotEquals(s.connectionId(), s.copy(secretRevision = "revision-b").connectionId())
        assertNotEquals(s.connectionId(), s.copy(baseUrl = "https://elsewhere.example").connectionId())
        assertEquals(64, s.connectionId()!!.length)
    }

    @Test fun deadlinesAndFiniteScoresAreValidated() {
        val s = OpenVikingSettings()
        s.copy(foregroundDeadlineMs = 500, profileMaxTokens = 0, recallMaxTokens = 64,
            scoreThreshold = 0.0, dedupTurns = 0, commitTokenThreshold = 256).validate()
        s.copy(foregroundDeadlineMs = 45_000, profileMaxTokens = 32_000, recallMaxTokens = 32_000,
            scoreThreshold = 1.0, dedupTurns = 100, commitTokenThreshold = 64_000).validate()
        for (bad in listOf(
            s.copy(foregroundDeadlineMs = 499), s.copy(foregroundDeadlineMs = 45_001),
            s.copy(profileMaxTokens = -1), s.copy(profileMaxTokens = 32_001),
            s.copy(recallMaxTokens = 63), s.copy(recallMaxTokens = 32_001),
            s.copy(scoreThreshold = Double.NaN), s.copy(scoreThreshold = -0.01), s.copy(scoreThreshold = 1.01),
            s.copy(dedupTurns = -1), s.copy(dedupTurns = 101),
            s.copy(commitTokenThreshold = 255), s.copy(commitTokenThreshold = 64_001),
            s.copy(actorPeer = "eta\r\nInjected: header"),
        )) {
            assertThrows(OpenVikingValidationException::class.java) { bad.validate() }
        }
    }
}
