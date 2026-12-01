package io.github.mangi.eta.data.repository

import android.app.Application
import android.content.Context
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PersonalAssistantUnreadStoreTest {
    @Test
    fun backgroundDeliveriesPersistAndOpeningTheAssistantClearsUnread() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("unread-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val first = PersonalAssistantUnreadStore(prefs)
        first.recordDelivery("one", 10, appForeground = false)
        first.recordDelivery("two", 20, appForeground = true)
        first.recordDelivery("two", 20, appForeground = true)
        val restarted = PersonalAssistantUnreadStore(prefs)
        assertEquals(2, restarted.unreadCount.value)

        val viewer = Any()
        restarted.setViewing(viewer, true)
        restarted.recordDelivery("visible", System.currentTimeMillis(), appForeground = true)
        assertEquals(0, restarted.unreadCount.value)

        restarted.recordDelivery("background", System.currentTimeMillis(), appForeground = false)
        assertEquals(1, PersonalAssistantUnreadStore(prefs).unreadCount.value)
        restarted.setViewing(viewer, false)
        restarted.markRead()
        assertEquals(0, PersonalAssistantUnreadStore(prefs).unreadCount.value)
    }

    @Test
    fun resettingThePersonalAssistantClearsThePersistedBadge() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = PersonalAssistantUnreadStore.get(context)
        store.recordDelivery(UUID.randomUUID().toString(), System.currentTimeMillis(), appForeground = false)
        assertEquals(1, store.unreadCount.value)

        PersonalAssistantSessionRepository.clear(context)

        assertEquals(0, store.unreadCount.value)
        val prefs = context.getSharedPreferences("eta_personal_assistant_unread", Context.MODE_PRIVATE)
        assertEquals(0, PersonalAssistantUnreadStore(prefs).unreadCount.value)
    }
}
