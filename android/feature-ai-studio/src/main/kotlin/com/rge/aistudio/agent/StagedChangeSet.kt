package com.rge.aistudio.agent

enum class StagedChangeStatus {
    PENDING_APPROVAL,
    APPLIED,
    REJECTED,
    ROLLED_BACK,
}

enum class StagedOpKind(val badge: String) {
    CREATE("CREATE"),
    UPDATE("UPDATE"),
    DELETE("DELETE"),
}

sealed interface StagedOperation {
    val toolCallId: String
    val toolName: String
    val kind: StagedOpKind
    val target: String
    val summary: String
    val diffPreview: String
    val isDestructive: Boolean

    data class CreateEntity(
        override val toolCallId: String,
        val name: String,
        val worldX: Float,
        val worldY: Float,
        val spriteAsset: String,
        override val diffPreview: String,
    ) : StagedOperation {
        override val toolName: String = "create_entity"
        override val kind: StagedOpKind = StagedOpKind.CREATE
        override val target: String = name
        override val summary: String = "Create entity '$name' at (${worldX.toInt()}, ${worldY.toInt()})"
        override val isDestructive: Boolean = false
    }

    data class UpdateEntity(
        override val toolCallId: String,
        val entityId: String,
        val patchJson: String,
        override val toolName: String = "update_entity",
        override val summary: String = "Update entity '$entityId'",
        override val diffPreview: String,
    ) : StagedOperation {
        override val kind: StagedOpKind = StagedOpKind.UPDATE
        override val target: String = entityId
        override val isDestructive: Boolean = false
    }

    data class DeleteEntity(
        override val toolCallId: String,
        val entityId: String,
        override val diffPreview: String,
    ) : StagedOperation {
        override val toolName: String = "delete_entity"
        override val kind: StagedOpKind = StagedOpKind.DELETE
        override val target: String = entityId
        override val summary: String = "Delete entity '$entityId' (destructive)"
        override val isDestructive: Boolean = true
    }

    data class UpsertScript(
        override val toolCallId: String,
        override val toolName: String,
        val path: String,
        val source: String,
        val isNew: Boolean,
        override val diffPreview: String,
    ) : StagedOperation {
        override val kind: StagedOpKind = if (isNew) StagedOpKind.CREATE else StagedOpKind.UPDATE
        override val target: String = path
        override val summary: String = if (isNew) "Create script '$path'" else "Update script '$path'"
        override val isDestructive: Boolean = false
    }
}

data class StagedChangeSet(
    val id: String,
    val sessionId: String,
    val createdAtEpochMs: Long,
    val operations: List<StagedOperation>,
    val status: StagedChangeStatus = StagedChangeStatus.PENDING_APPROVAL,
    val appliedCheckpointId: String? = null,
) {
    val hasDestructiveOperations: Boolean
        get() = operations.any { it.isDestructive }
}

/**
 * Generates compact, mobile-readable unified diffs for scripts and entity patches
 * before the user approves a [StagedChangeSet].
 */
object DiffPreviewBuilder {

    fun buildTextDiff(
        path: String,
        before: String?,
        after: String,
        maxLines: Int = 60,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("--- ${if (before == null) "/dev/null" else "a/$path"}")
        sb.appendLine("+++ b/$path")

        val oldLines = before?.lines().orEmpty()
        val newLines = after.lines()
        val diffLines = mutableListOf<String>()

        if (before == null) {
            for (line in newLines) {
                diffLines.add("+ $line")
            }
        } else {
            val maxLen = maxOf(oldLines.size, newLines.size)
            for (i in 0 until maxLen) {
                val oldLine = oldLines.getOrNull(i)
                val newLine = newLines.getOrNull(i)
                when {
                    oldLine == newLine && oldLine != null -> diffLines.add("  $oldLine")
                    else -> {
                        if (oldLine != null) diffLines.add("- $oldLine")
                        if (newLine != null) diffLines.add("+ $newLine")
                    }
                }
            }
        }

        val shown = diffLines.take(maxLines)
        for (line in shown) {
            sb.appendLine(line)
        }
        if (diffLines.size > maxLines) {
            sb.appendLine("... (${diffLines.size - maxLines} more lines)")
        }
        return sb.toString().trimEnd()
    }

    fun buildEntityPatchDiff(
        entityId: String,
        beforeJson: String?,
        patchJson: String,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("--- entity/$entityId (current)")
        sb.appendLine("+++ entity/$entityId (patch)")
        if (!beforeJson.isNullOrBlank() && beforeJson != "null") {
            sb.appendLine("- ${beforeJson.take(240)}")
        }
        sb.appendLine("+ ${patchJson.take(360)}")
        return sb.toString().trimEnd()
    }
}
