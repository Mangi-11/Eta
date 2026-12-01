package io.github.mangi.eta.data.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 助理消息未读数与最后阅读时间随应用重启保留。 */
internal class PersonalAssistantUnreadStore(private val prefs: SharedPreferences) {
    private val count = MutableStateFlow(prefs.getInt("unread_count", 0))
    val unreadCount = count.asStateFlow()
    private var viewing: Any? = null
    private var lastReadAt = prefs.getLong("last_read_at", 0L)
    private var lastMessageId = prefs.getString("last_unread_message_id", null)

    @Synchronized
    fun setViewing(owner: Any, visible: Boolean) {
        if (visible) {
            viewing = owner
            markRead()
        } else if (viewing === owner) {
            viewing = null
        }
    }

    @Synchronized
    fun recordDelivery(messageId: String, deliveredAt: Long, appForeground: Boolean) {
        if (appForeground && viewing != null) {
            markRead()
        } else if (messageId != lastMessageId &&
            (deliveredAt >= lastReadAt || lastReadAt > System.currentTimeMillis())
        ) {
            val next = (count.value + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            prefs.edit().putInt("unread_count", next).putString("last_unread_message_id", messageId).commit()
            lastMessageId = messageId
            count.value = next
        }
    }

    @Synchronized
    fun markRead(now: Long = System.currentTimeMillis()) {
        lastReadAt = now
        prefs.edit().putInt("unread_count", 0).putLong("last_read_at", now).apply()
        count.value = 0
    }

    companion object {
        @Volatile private var instance: PersonalAssistantUnreadStore? = null

        fun get(context: Context): PersonalAssistantUnreadStore = instance ?: synchronized(this) {
            instance ?: PersonalAssistantUnreadStore(
                context.applicationContext.getSharedPreferences("eta_personal_assistant_unread", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
