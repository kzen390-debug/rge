package com.rge.aistudio.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persisted AI Studio conversation session scoped to a project key.
 * Stored strictly in app-private Room SQLite — never exported into `.rge` archives.
 */
@Entity(
    tableName = "ai_sessions",
    indices = [Index(value = ["projectKey", "updatedAtEpochMs"])],
)
data class AiSessionEntity(
    @PrimaryKey val id: String,
    val projectKey: String,
    val title: String,
    val mode: String,
    val provider: String,
    val modelId: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

/**
 * Persisted chat message belonging to an [AiSessionEntity].
 */
@Entity(
    tableName = "ai_messages",
    foreignKeys = [
        ForeignKey(
            entity = AiSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId", "createdAtEpochMs"])],
)
data class AiMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val role: String,
    val content: String,
    val toolCallsJson: String? = null,
    val isError: Boolean = false,
    val createdAtEpochMs: Long,
)

/**
 * Append-only security & policy audit trail (privacy consent, policy blocks, quota warnings).
 */
@Entity(
    tableName = "ai_audit_events",
    indices = [Index(value = ["sessionId", "createdAtEpochMs"])],
)
data class AiAuditEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val eventType: String,
    val detail: String,
    val createdAtEpochMs: Long,
)
