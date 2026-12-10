package com.rge.aistudio.data

import android.content.Context
import com.rge.aistudio.context.SecretRedactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Repository contract for AI Studio sessions, messages, and security audit events.
 */
interface AiChatRepository {
    fun observeSessions(projectKey: String): Flow<List<AiSessionEntity>>
    fun observeMessages(sessionId: String): Flow<List<AiMessageEntity>>
    suspend fun getOrCreateDefaultSession(
        projectKey: String,
        mode: String,
        provider: String,
        modelId: String,
    ): AiSessionEntity

    suspend fun updateSessionMeta(
        sessionId: String,
        mode: String,
        provider: String,
        modelId: String,
    )

    suspend fun appendMessage(
        sessionId: String,
        role: String,
        content: String,
        toolCallsJson: String? = null,
        isError: Boolean = false,
    ): Long

    suspend fun updateMessage(messageId: Long, content: String, isError: Boolean = false)
    suspend fun getMessagesOnce(sessionId: String): List<AiMessageEntity>
    suspend fun clearSessionMessages(sessionId: String)
    suspend fun recordAuditEvent(sessionId: String, eventType: String, detail: String)
}

/**
 * Production Room-backed implementation that redacts secrets before writing to SQLite.
 */
class RoomAiChatRepository(
    private val dao: AiStudioDao,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AiChatRepository {

    override fun observeSessions(projectKey: String): Flow<List<AiSessionEntity>> =
        dao.observeSessions(projectKey)

    override fun observeMessages(sessionId: String): Flow<List<AiMessageEntity>> =
        dao.observeMessages(sessionId)

    override suspend fun getOrCreateDefaultSession(
        projectKey: String,
        mode: String,
        provider: String,
        modelId: String,
    ): AiSessionEntity {
        val defaultId = "session_${projectKey.lowercase().replace(Regex("[^a-z0-9_-]"), "_")}"
        val existing = dao.getSession(defaultId)
        if (existing != null) return existing
        val now = clockMs()
        val created = AiSessionEntity(
            id = defaultId,
            projectKey = projectKey,
            title = "$projectKey Studio",
            mode = mode,
            provider = provider,
            modelId = modelId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        dao.upsertSession(created)
        return created
    }

    override suspend fun updateSessionMeta(
        sessionId: String,
        mode: String,
        provider: String,
        modelId: String,
    ) {
        val current = dao.getSession(sessionId) ?: return
        dao.upsertSession(
            current.copy(
                mode = mode,
                provider = provider,
                modelId = modelId,
                updatedAtEpochMs = clockMs(),
            ),
        )
    }

    override suspend fun appendMessage(
        sessionId: String,
        role: String,
        content: String,
        toolCallsJson: String?,
        isError: Boolean,
    ): Long {
        val now = clockMs()
        val sanitized = SecretRedactor.redact(content)
        val id = dao.insertMessage(
            AiMessageEntity(
                sessionId = sessionId,
                role = role,
                content = sanitized,
                toolCallsJson = toolCallsJson?.let { SecretRedactor.redact(it) },
                isError = isError,
                createdAtEpochMs = now,
            ),
        )
        dao.getSession(sessionId)?.let { session ->
            dao.upsertSession(session.copy(updatedAtEpochMs = now))
        }
        return id
    }

    override suspend fun updateMessage(messageId: Long, content: String, isError: Boolean) {
        dao.updateMessage(messageId, SecretRedactor.redact(content), isError)
    }

    override suspend fun getMessagesOnce(sessionId: String): List<AiMessageEntity> =
        dao.getMessagesOnce(sessionId)

    override suspend fun clearSessionMessages(sessionId: String) {
        dao.clearMessages(sessionId)
    }

    override suspend fun recordAuditEvent(sessionId: String, eventType: String, detail: String) {
        dao.insertAuditEvent(
            AiAuditEventEntity(
                sessionId = sessionId,
                eventType = eventType,
                detail = SecretRedactor.redact(detail),
                createdAtEpochMs = clockMs(),
            ),
        )
    }

    companion object {
        fun create(context: Context): AiChatRepository =
            RoomAiChatRepository(AiStudioDatabase.getInstance(context.applicationContext).dao())
    }
}

/**
 * Deterministic in-memory repository for JVM unit tests.
 */
class InMemoryAiChatRepository(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AiChatRepository {

    private val nextMsgId = AtomicLong(1L)
    private val nextAuditId = AtomicLong(1L)
    private val sessions = MutableStateFlow<Map<String, AiSessionEntity>>(emptyMap())
    private val messages = MutableStateFlow<List<AiMessageEntity>>(emptyList())
    val auditEvents = MutableStateFlow<List<AiAuditEventEntity>>(emptyList())

    override fun observeSessions(projectKey: String): Flow<List<AiSessionEntity>> =
        sessions.map { map ->
            map.values.filter { it.projectKey == projectKey }.sortedByDescending { it.updatedAtEpochMs }
        }

    override fun observeMessages(sessionId: String): Flow<List<AiMessageEntity>> =
        messages.map { list -> list.filter { it.sessionId == sessionId }.sortedBy { it.id } }

    override suspend fun getOrCreateDefaultSession(
        projectKey: String,
        mode: String,
        provider: String,
        modelId: String,
    ): AiSessionEntity {
        val defaultId = "session_${projectKey.lowercase().replace(Regex("[^a-z0-9_-]"), "_")}"
        sessions.value[defaultId]?.let { return it }
        val now = clockMs()
        val created = AiSessionEntity(
            id = defaultId.ifBlank { UUID.randomUUID().toString() },
            projectKey = projectKey,
            title = "$projectKey Studio",
            mode = mode,
            provider = provider,
            modelId = modelId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        sessions.value = sessions.value + (created.id to created)
        return created
    }

    override suspend fun updateSessionMeta(
        sessionId: String,
        mode: String,
        provider: String,
        modelId: String,
    ) {
        val current = sessions.value[sessionId] ?: return
        sessions.value = sessions.value + (
            sessionId to current.copy(
                mode = mode,
                provider = provider,
                modelId = modelId,
                updatedAtEpochMs = clockMs(),
            )
            )
    }

    override suspend fun appendMessage(
        sessionId: String,
        role: String,
        content: String,
        toolCallsJson: String?,
        isError: Boolean,
    ): Long {
        val id = nextMsgId.getAndIncrement()
        val now = clockMs()
        val entry = AiMessageEntity(
            id = id,
            sessionId = sessionId,
            role = role,
            content = SecretRedactor.redact(content),
            toolCallsJson = toolCallsJson?.let { SecretRedactor.redact(it) },
            isError = isError,
            createdAtEpochMs = now,
        )
        messages.value = messages.value + entry
        sessions.value[sessionId]?.let { s ->
            sessions.value = sessions.value + (sessionId to s.copy(updatedAtEpochMs = now))
        }
        return id
    }

    override suspend fun updateMessage(messageId: Long, content: String, isError: Boolean) {
        val sanitized = SecretRedactor.redact(content)
        messages.value = messages.value.map { msg ->
            if (msg.id == messageId) msg.copy(content = sanitized, isError = isError) else msg
        }
    }

    override suspend fun getMessagesOnce(sessionId: String): List<AiMessageEntity> =
        messages.value.filter { it.sessionId == sessionId }.sortedBy { it.id }

    override suspend fun clearSessionMessages(sessionId: String) {
        messages.value = messages.value.filterNot { it.sessionId == sessionId }
    }

    override suspend fun recordAuditEvent(sessionId: String, eventType: String, detail: String) {
        val event = AiAuditEventEntity(
            id = nextAuditId.getAndIncrement(),
            sessionId = sessionId,
            eventType = eventType,
            detail = SecretRedactor.redact(detail),
            createdAtEpochMs = clockMs(),
        )
        auditEvents.value = auditEvents.value + event
    }
}
