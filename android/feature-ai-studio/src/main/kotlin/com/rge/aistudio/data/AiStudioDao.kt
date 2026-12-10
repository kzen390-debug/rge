package com.rge.aistudio.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AiStudioDao {
    @Query("SELECT * FROM ai_sessions WHERE projectKey = :projectKey ORDER BY updatedAtEpochMs DESC")
    fun observeSessions(projectKey: String): Flow<List<AiSessionEntity>>

    @Query("SELECT * FROM ai_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): AiSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: AiSessionEntity)

    @Query("DELETE FROM ai_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("SELECT * FROM ai_messages WHERE sessionId = :sessionId ORDER BY id ASC")
    fun observeMessages(sessionId: String): Flow<List<AiMessageEntity>>

    @Query("SELECT * FROM ai_messages WHERE sessionId = :sessionId ORDER BY id ASC")
    suspend fun getMessagesOnce(sessionId: String): List<AiMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: AiMessageEntity): Long

    @Query("UPDATE ai_messages SET content = :content, isError = :isError WHERE id = :messageId")
    suspend fun updateMessage(messageId: Long, content: String, isError: Boolean)

    @Query("DELETE FROM ai_messages WHERE sessionId = :sessionId")
    suspend fun clearMessages(sessionId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditEvent(event: AiAuditEventEntity): Long

    @Query("SELECT * FROM ai_audit_events WHERE sessionId = :sessionId ORDER BY id DESC LIMIT 50")
    fun observeAuditEvents(sessionId: String): Flow<List<AiAuditEventEntity>>
}
