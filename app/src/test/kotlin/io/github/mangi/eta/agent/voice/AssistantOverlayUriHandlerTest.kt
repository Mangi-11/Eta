package io.github.mangi.eta.agent.voice

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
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
@Config(sdk = [36], application = Application::class)
class AssistantOverlayUriHandlerTest {
    @Test
    fun buildIntentAllowsHttpAndHttpsWithNewTaskAndBrowsable() {
        val intent = buildOverlayWebUriIntent("  HTTPS://example.com/docs?q=1  ")

        assertNotNull(intent)
        assertEquals(Intent.ACTION_VIEW, intent!!.action)
        assertEquals("HTTPS://example.com/docs?q=1", intent.dataString)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    @Test
    fun buildIntentRejectsNonWebSchemesAndInvalidUris() {
        val rejected = listOf(
            "",
            "   ",
            "https://",
            "http:///path",
            "javascript:alert(1)",
            "intent://example.com#Intent;scheme=https;end",
            "file:///etc/hosts",
            "content://io.github.mangi.eta/file",
            "tel:10086",
        )

        for (raw in rejected) {
            assertNull("应拒绝链接: $raw", buildOverlayWebUriIntent(raw))
        }
    }

    @Test
    fun handlerStartsActivityAndDismissesOnSuccess() {
        var launched: Intent? = null
        var opened = false
        var failed: Throwable? = null
        val handler = AssistantOverlayUriHandler(
            startActivity = { launched = it },
            onOpened = { opened = true },
            onFailed = { failed = it },
        )

        handler.openUri("https://example.com/article")

        assertNotNull(launched)
        assertEquals("https://example.com/article", launched!!.dataString)
        assertTrue(opened)
        assertNull(failed)
    }

    @Test
    fun handlerSwallowsLaunchFailureWithoutDismissing() {
        var opened = false
        var failed: Throwable? = null
        val handler = AssistantOverlayUriHandler(
            startActivity = { throw ActivityNotFoundException("no browser") },
            onOpened = { opened = true },
            onFailed = { failed = it },
        )

        handler.openUri("https://example.com/article")

        assertFalse(opened)
        assertTrue(failed is ActivityNotFoundException)
    }

    @Test
    fun handlerIgnoresUnsupportedSchemeWithoutLaunching() {
        var launched = false
        var opened = false
        val handler = AssistantOverlayUriHandler(
            startActivity = { launched = true },
            onOpened = { opened = true },
        )

        handler.openUri("intent://scan/#Intent;scheme=zxing;end")

        assertFalse(launched)
        assertFalse(opened)
    }
}
