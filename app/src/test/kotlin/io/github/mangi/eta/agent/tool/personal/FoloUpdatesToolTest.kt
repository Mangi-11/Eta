package io.github.mangi.eta.agent.tool.personal

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FoloUpdatesToolTest {
    @Test
    fun buildsOnlyVerifiedCliQueriesWithValidatedNumbers() {
        fun request(json: String) = checkNotNull(FoloUpdatesTool.Request.parse(JSONObject(json)))
        assertEquals("folo -f json timeline --limit 20 --unread-only", request("{}").command())
        assertEquals("folo -f json timeline --limit 50 --view 5",
            request("""{"mode":"timeline","limit":99,"view":5}""").command())
        assertEquals("folo -f json subscription list", request("""{"mode":"subscriptions"}""").command())
        for (args in listOf("""{"mode":"timeline; id"}""", """{"view":"5;id"}""", """{"view":0.5}""", """{"view":6}""")) {
            assertNull(FoloUpdatesTool.Request.parse(JSONObject(args)))
        }
    }

    @Test
    fun boundsAndProjectsEntryAndSubscriptionPayloads() {
        val request = checkNotNull(FoloUpdatesTool.Request.parse(JSONObject().put("limit", 1)))
        val response = FoloUpdatesTool.parseResult(
            """{"ok":true,"data":{"entries":[{"entries":{"title":"A","url":"https://example.org/p?token=SECRET","description":"Summary"},"feeds":{"title":"News","token":"SECRET"}},{"entries":{"title":"B"}}]}}""", request,
        )
        assertEquals(1, response.getInt("count"))
        val entry = response.getJSONArray("items").getJSONObject(0)
        assertEquals("News", entry.getString("source"))
        assertEquals("https://example.org/p", entry.getString("url"))
        assertFalse(response.toString().contains("SECRET"))
        val subscriptions = FoloUpdatesTool.parseResult(
            """{"ok":true,"data":{"subscriptions":[{"feeds":{"title":"Friends"},"category":"Local"}]}}""",
            FoloUpdatesTool.Request("subscriptions", 20, null),
        )
        assertEquals("Friends", subscriptions.getJSONArray("items").getJSONObject(0).getString("title"))
        assertEquals("FOLO_UNAVAILABLE", FoloUpdatesTool.parseResult("""{"ok":false}""", request).getString("code"))
    }
}
