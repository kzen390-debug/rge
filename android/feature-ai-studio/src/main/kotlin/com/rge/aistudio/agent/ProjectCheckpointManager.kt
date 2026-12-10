package com.rge.aistudio.agent

import java.security.MessageDigest
import java.util.UUID

data class ProjectCheckpointSummary(
    val id: String,
    val label: String,
    val createdAtEpochMs: Long,
    val sha256Short: String,
    val byteSize: Int,
)

/**
 * Manages automatic pre-change `.rge` archive checkpoints so every AI-applied modification
 * can be rolled back in 1 tap (or automatically rolled back if a multi-step patch fails).
 *
 * Checkpoints live strictly in memory/app-private storage and are never included in `.rge` exports.
 */
class ProjectCheckpointManager(
    private val maxCheckpoints: Int = 10,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class StoredCheckpoint(
        val summary: ProjectCheckpointSummary,
        val archiveBytes: ByteArray,
    )

    private val checkpoints = ArrayDeque<StoredCheckpoint>()

    @Synchronized
    fun listCheckpoints(): List<ProjectCheckpointSummary> =
        checkpoints.map { it.summary }.reversed()

    @Synchronized
    fun captureCheckpoint(
        label: String,
        gateway: ProjectAgentGateway,
    ): ProjectCheckpointSummary? {
        val bytes = gateway.exportProjectCheckpointBytes() ?: return null
        if (bytes.isEmpty()) return null

        val summary = ProjectCheckpointSummary(
            id = "cp_${UUID.randomUUID().toString().take(8)}",
            label = label.trim().ifEmpty { "Pre-AI change" },
            createdAtEpochMs = clockMs(),
            sha256Short = sha256Short(bytes),
            byteSize = bytes.size,
        )
        checkpoints.addLast(StoredCheckpoint(summary = summary, archiveBytes = bytes.copyOf()))
        while (checkpoints.size > maxCheckpoints) {
            checkpoints.removeFirst()
        }
        return summary
    }

    @Synchronized
    fun restoreCheckpoint(
        checkpointId: String,
        gateway: ProjectAgentGateway,
    ): Result<ProjectCheckpointSummary> {
        val target = checkpoints.firstOrNull { it.summary.id == checkpointId }
            ?: return Result.failure(IllegalArgumentException("Checkpoint '$checkpointId' not found."))

        val restored = gateway.restoreProjectCheckpointBytes(target.archiveBytes.copyOf())
        return if (restored) {
            gateway.onProjectMutated()
            Result.success(target.summary)
        } else {
            Result.failure(IllegalStateException("Engine failed to restore checkpoint '${target.summary.label}'."))
        }
    }

    @Synchronized
    fun clear() {
        checkpoints.clear()
    }

    private fun sha256Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
