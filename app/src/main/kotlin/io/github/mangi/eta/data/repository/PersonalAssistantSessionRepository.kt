package io.github.mangi.eta.data.repository

import io.github.mangi.eta.data.model.ReasoningEffort
import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationDao
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.PersonalAssistantSession

/** 按需创建助理主会话，并在清空时保留固定的会话行。 */
internal object PersonalAssistantSessionRepository {
    suspend fun ensure(context: Context): String {
        val database = EtaDatabase.get(context)
        return database.withTransaction { ensure(database.conversationDao(), System.currentTimeMillis()) }
    }

    internal suspend fun ensure(dao: ConversationDao, now: Long): String {
        val id = PersonalAssistantSession.CONVERSATION_ID
        dao.ensureConversationRow(ConversationEntity(id, PersonalAssistantSession.TITLE, false,
            reasoningEffort = ReasoningEffort.OFF.wireValue, createdAt = now, updatedAt = now, kind = PersonalAssistantSession.KIND))
        dao.markAssistantConversation(id)
        return id
    }

    suspend fun clear(context: Context) {
        val database = EtaDatabase.get(context)
        database.withTransaction {
            val dao = database.conversationDao()
            val id = ensure(dao, System.currentTimeMillis())
            dao.deleteMessagesFrom(id, 0)
            dao.deleteContextCheckpoint(id)
            dao.resetAssistantConversationMetadata(id)
            dao.touchConversation(id, System.currentTimeMillis())
        }
        PersonalAssistantUnreadStore.get(context).markRead()
    }
}
