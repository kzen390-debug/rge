package com.rge.aistudio.testing

import com.rge.ai.AiRouterService
import com.rge.ai.policy.AiChatChunk
import com.rge.ai.policy.AiChatRequest
import com.rge.ai.policy.AiModelDescriptor
import com.rge.ai.policy.AiToolCall
import com.rge.aistudio.agent.AiToolRegistry
import com.rge.aistudio.agent.ApplyChangeSetResult
import com.rge.aistudio.agent.ProjectAgentExecutor
import com.rge.aistudio.agent.ProjectAgentGateway
import com.rge.aistudio.agent.ProjectCheckpointSummary
import com.rge.aistudio.agent.StagedChangeSet
import com.rge.aistudio.context.ContextBuilder
import com.rge.aistudio.context.SecretRedactor
import com.rge.aistudio.ui.AiStudioMode

data class RepairAttemptRecord(
    val attemptNumber: Int,
    val toolCallsCount: Int,
    val summary: String,
    val evidenceAfter: VerificationEvidence,
)

sealed interface SelfRepairResult {
    data class Passed(
        val attemptsUsed: Int,
        val toolCallsUsed: Int,
        val evidence: VerificationEvidence,
        val history: List<RepairAttemptRecord>,
        val lastCheckpoint: ProjectCheckpointSummary? = null,
    ) : SelfRepairResult

    data class AwaitingApproval(
        val attemptNumber: Int,
        val toolCallsUsed: Int,
        val changeSet: StagedChangeSet,
        val evidence: VerificationEvidence,
        val assistantSummary: String,
        val requiresDestructiveConfirm: Boolean = false,
    ) : SelfRepairResult

    data class Exhausted(
        val attemptsUsed: Int,
        val toolCallsUsed: Int,
        val reason: String,
        val latestEvidence: VerificationEvidence,
        val history: List<RepairAttemptRecord>,
        val lastCheckpoint: ProjectCheckpointSummary? = null,
    ) : SelfRepairResult
}

/**
 * Bounded automated testing & self-repair loop enforcing `docs/TEST_STRATEGY.md`:
 * - Hard maximum of [MAX_REPAIR_ATTEMPTS] (3) repair attempts per task.
 * - Hard maximum of [MAX_TOOL_CALLS_PER_TASK] (20) total tool calls per task.
 * - Strict `FreeModelPolicy` enforcement via [AiRouterService].
 * - Destructive operations (`delete_entity`) ALWAYS pause for explicit user approval even
 *   when `autoApplyNonDestructive = true`.
 * - Every applied repair automatically captures a pre-change `.rge` checkpoint.
 */
class BoundedSelfRepairLoop(
    private val router: AiRouterService,
    private val gateway: ProjectAgentGateway,
    private val executor: ProjectAgentExecutor,
) {
    companion object {
        const val MAX_REPAIR_ATTEMPTS: Int = 3
        const val MAX_TOOL_CALLS_PER_TASK: Int = 20
    }

    suspend fun run(
        sessionId: String,
        model: AiModelDescriptor,
        testFilter: String = "",
        autoApplyNonDestructive: Boolean = false,
        onAttemptProgress: (attempt: Int, toolCallsUsed: Int, status: String) -> Unit = { _, _, _ -> },
    ): SelfRepairResult {
        var evidence = TestSuiteReportParser.toVerificationEvidence(gateway.runProjectTestsJson(testFilter))
        if (evidence.badge == VerificationBadge.TEST_PASSED) {
            return SelfRepairResult.Passed(
                attemptsUsed = 0,
                toolCallsUsed = 0,
                evidence = evidence,
                history = emptyList(),
            )
        }
        if (evidence.badge == VerificationBadge.NOT_TESTED) {
            return SelfRepairResult.Exhausted(
                attemptsUsed = 0,
                toolCallsUsed = 0,
                reason = evidence.summary,
                latestEvidence = evidence,
                history = emptyList(),
            )
        }

        val history = mutableListOf<RepairAttemptRecord>()
        var totalToolCalls = 0
        var lastCheckpoint: ProjectCheckpointSummary? = null

        for (attempt in 1..MAX_REPAIR_ATTEMPTS) {
            if (totalToolCalls >= MAX_TOOL_CALLS_PER_TASK) {
                return SelfRepairResult.Exhausted(
                    attemptsUsed = attempt - 1,
                    toolCallsUsed = totalToolCalls,
                    reason = "Reached hard tool-call budget ($MAX_TOOL_CALLS_PER_TASK tool calls/task).",
                    latestEvidence = evidence,
                    history = history,
                    lastCheckpoint = lastCheckpoint,
                )
            }

            onAttemptProgress(attempt, totalToolCalls, "Repair attempt $attempt/$MAX_REPAIR_ATTEMPTS...")

            val repairPrompt = buildRepairPrompt(attempt, evidence, history)
            val messages = ContextBuilder.buildMessages(
                mode = AiStudioMode.BUILD,
                snapshot = gateway.getProjectSnapshot(),
                history = emptyList(),
                userPrompt = repairPrompt,
            )
            val tools = AiToolRegistry.toolsForMode(AiStudioMode.BUILD)

            val textBuffer = StringBuilder()
            val proposedCalls = mutableListOf<AiToolCall>()
            var streamError: String? = null

            router.streamChat(
                model = model,
                request = AiChatRequest(messages = messages, tools = tools, temperature = 0.1),
            ).collect { chunk ->
                when (chunk) {
                    is AiChatChunk.TextDelta -> textBuffer.append(chunk.text)
                    is AiChatChunk.ToolCallDelta -> proposedCalls.add(chunk.toolCall)
                    is AiChatChunk.Done -> Unit
                    is AiChatChunk.Error -> streamError = chunk.message
                }
            }

            if (streamError != null) {
                return SelfRepairResult.Exhausted(
                    attemptsUsed = attempt,
                    toolCallsUsed = totalToolCalls,
                    reason = "AI provider error during repair attempt $attempt: $streamError",
                    latestEvidence = evidence,
                    history = history,
                    lastCheckpoint = lastCheckpoint,
                )
            }

            val remainingBudget = (MAX_TOOL_CALLS_PER_TASK - totalToolCalls).coerceAtLeast(0)
            val boundedCalls = proposedCalls.take(remainingBudget)
            totalToolCalls += boundedCalls.size

            if (boundedCalls.isEmpty()) {
                history.add(
                    RepairAttemptRecord(
                        attemptNumber = attempt,
                        toolCallsCount = 0,
                        summary = textBuffer.toString().ifBlank { "Model proposed no tool calls." },
                        evidenceAfter = evidence,
                    ),
                )
                continue
            }

            val batch = executor.processToolCalls(
                sessionId = sessionId,
                mode = AiStudioMode.BUILD,
                toolCalls = boundedCalls,
            )

            val changeSet = batch.stagedChangeSet
            if (changeSet == null) {
                history.add(
                    RepairAttemptRecord(
                        attemptNumber = attempt,
                        toolCallsCount = boundedCalls.size,
                        summary = "Executed ${boundedCalls.size} diagnostic/read tool(s); no edits staged.",
                        evidenceAfter = evidence,
                    ),
                )
                continue
            }

            // Interactive mode OR destructive operations always pause for explicit user approval.
            if (!autoApplyNonDestructive || changeSet.hasDestructiveOperations) {
                return SelfRepairResult.AwaitingApproval(
                    attemptNumber = attempt,
                    toolCallsUsed = totalToolCalls,
                    changeSet = changeSet,
                    evidence = evidence,
                    assistantSummary = textBuffer.toString().ifBlank {
                        "Proposed ${changeSet.operations.size} repair change(s) on attempt $attempt/$MAX_REPAIR_ATTEMPTS."
                    },
                    requiresDestructiveConfirm = changeSet.hasDestructiveOperations,
                )
            }

            when (val applyRes = executor.applyChangeSet(changeSet, confirmDestructive = false)) {
                is ApplyChangeSetResult.Applied -> {
                    lastCheckpoint = applyRes.checkpoint ?: lastCheckpoint
                    evidence = TestSuiteReportParser.toVerificationEvidence(gateway.runProjectTestsJson(testFilter))
                    history.add(
                        RepairAttemptRecord(
                            attemptNumber = attempt,
                            toolCallsCount = boundedCalls.size,
                            summary = "Applied ${changeSet.operations.size} fix(es): ${evidence.summary}",
                            evidenceAfter = evidence,
                        ),
                    )
                    if (evidence.badge == VerificationBadge.TEST_PASSED) {
                        return SelfRepairResult.Passed(
                            attemptsUsed = attempt,
                            toolCallsUsed = totalToolCalls,
                            evidence = evidence,
                            history = history,
                            lastCheckpoint = lastCheckpoint,
                        )
                    }
                }

                is ApplyChangeSetResult.RequiresDestructiveConfirmation -> {
                    return SelfRepairResult.AwaitingApproval(
                        attemptNumber = attempt,
                        toolCallsUsed = totalToolCalls,
                        changeSet = changeSet,
                        evidence = evidence,
                        assistantSummary = "Repair attempt $attempt requires destructive confirmation.",
                        requiresDestructiveConfirm = true,
                    )
                }

                is ApplyChangeSetResult.FailedAndRolledBack -> {
                    lastCheckpoint = applyRes.rolledBackToCheckpoint ?: lastCheckpoint
                    history.add(
                        RepairAttemptRecord(
                            attemptNumber = attempt,
                            toolCallsCount = boundedCalls.size,
                            summary = "Patch failed & auto-rolled back: ${applyRes.error}",
                            evidenceAfter = evidence,
                        ),
                    )
                }
            }
        }

        return SelfRepairResult.Exhausted(
            attemptsUsed = MAX_REPAIR_ATTEMPTS,
            toolCallsUsed = totalToolCalls,
            reason = "Tests still failing after $MAX_REPAIR_ATTEMPTS bounded repair attempts.",
            latestEvidence = evidence,
            history = history,
            lastCheckpoint = lastCheckpoint,
        )
    }

    private fun buildRepairPrompt(
        attempt: Int,
        evidence: VerificationEvidence,
        history: List<RepairAttemptRecord>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("Automated Self-Repair Attempt $attempt of $MAX_REPAIR_ATTEMPTS.")
        sb.appendLine("Current test status: ${evidence.badge.label} — ${evidence.summary}")
        if (evidence.failureDiagnostics.isNotEmpty()) {
            sb.appendLine("Failure diagnostics:")
            for (diag in evidence.failureDiagnostics.take(8)) {
                sb.appendLine("- $diag")
            }
        }
        if (history.isNotEmpty()) {
            sb.appendLine("Prior attempts (do not repeat failed fixes):")
            for (h in history) {
                sb.appendLine("- Attempt ${h.attemptNumber}: ${h.summary}")
            }
        }
        sb.appendLine("Propose minimal, deterministic Rhai script or entity patch tool calls to make all tests pass.")
        return SecretRedactor.redact(sb.toString().trim())
    }
}
