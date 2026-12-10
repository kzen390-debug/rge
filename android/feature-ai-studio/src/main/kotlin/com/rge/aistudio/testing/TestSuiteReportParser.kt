package com.rge.aistudio.testing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RgeAssertionOutcome(
    @SerialName("assertion_type") val assertionType: String = "",
    val passed: Boolean = false,
    val detail: String = "",
)

@Serializable
data class RgeTestCaseReport(
    @SerialName("test_id") val testId: String = "",
    @SerialName("test_path") val testPath: String = "",
    val scene: String = "",
    val status: String = "error",
    @SerialName("ticks_executed") val ticksExecuted: Int = 0,
    @SerialName("fixed_dt_hz") val fixedDtHz: Int = 60,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("state_hash") val stateHash: String = "",
    @SerialName("final_scene") val finalScene: String = "",
    @SerialName("script_errors") val scriptErrors: List<String> = emptyList(),
    @SerialName("script_logs") val scriptLogs: List<String> = emptyList(),
    @SerialName("collision_count") val collisionCount: Int = 0,
    @SerialName("trigger_count") val triggerCount: Int = 0,
    val assertions: List<RgeAssertionOutcome> = emptyList(),
    val error: String? = null,
)

@Serializable
data class RgeTestSuiteReport(
    @SerialName("project_name") val projectName: String = "",
    val status: String = "error",
    val total: Int = 0,
    val passed: Int = 0,
    val failed: Int = 0,
    val errored: Int = 0,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    val results: List<RgeTestCaseReport> = emptyList(),
)

/**
 * Parses deterministic JSON output from `rge-testkit` (`RgeEngineController.runProjectTestsJson`)
 * into strongly-typed reports and evidence-backed [VerificationEvidence].
 */
object TestSuiteReportParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseReport(rawJson: String): RgeTestSuiteReport? =
        runCatching { json.decodeFromString<RgeTestSuiteReport>(rawJson) }.getOrNull()

    fun toVerificationEvidence(rawJson: String): VerificationEvidence {
        val report = parseReport(rawJson)
            ?: return VerificationEvidence(
                badge = VerificationBadge.FAILED,
                summary = "Failed to parse test runner JSON output.",
                erroredTests = 1,
                failureDiagnostics = listOf("Malformed test runner JSON: ${rawJson.take(200)}"),
            )

        val statusNorm = report.status.lowercase()
        if (statusNorm == "unavailable") {
            return VerificationEvidence(
                badge = VerificationBadge.NOT_TESTED,
                summary = "Engine test runner is not attached.",
            )
        }

        if (report.total == 0) {
            return if (statusNorm == "error" || report.errored > 0) {
                VerificationEvidence(
                    badge = VerificationBadge.FAILED,
                    summary = "Test harness error before executing tests.",
                    erroredTests = report.errored.coerceAtLeast(1),
                    durationMs = report.durationMs,
                    failureDiagnostics = listOf("Test suite returned status=error with 0 test cases."),
                )
            } else {
                VerificationEvidence(
                    badge = VerificationBadge.NOT_TESTED,
                    summary = "No .rgetest.json test specs found in project.",
                    durationMs = report.durationMs,
                )
            }
        }

        val diagnostics = buildDiagnostics(report)
        val hashes = report.results.mapNotNull { it.stateHash.takeIf(String::isNotBlank) }

        val badge = when {
            report.passed == report.total && report.failed == 0 && report.errored == 0 ->
                VerificationBadge.TEST_PASSED
            report.passed > 0 && (report.failed > 0 || report.errored > 0) ->
                VerificationBadge.PARTIALLY_PASSED
            else ->
                VerificationBadge.FAILED
        }

        val summary = when (badge) {
            VerificationBadge.TEST_PASSED ->
                "All ${report.passed}/${report.total} deterministic tests passed (${report.durationMs}ms)."
            VerificationBadge.PARTIALLY_PASSED ->
                "${report.passed}/${report.total} passed, ${report.failed} failed, ${report.errored} errored (${report.durationMs}ms)."
            else ->
                "0/${report.total} passed (${report.failed} failed, ${report.errored} errored)."
        }

        return VerificationEvidence(
            badge = badge,
            summary = summary,
            totalTests = report.total,
            passedTests = report.passed,
            failedTests = report.failed,
            erroredTests = report.errored,
            durationMs = report.durationMs,
            stateHashes = hashes,
            failureDiagnostics = diagnostics,
        )
    }

    private fun buildDiagnostics(report: RgeTestSuiteReport): List<String> {
        val list = mutableListOf<String>()
        for (case in report.results) {
            if (case.status.equals("passed", ignoreCase = true)) continue
            if (!case.error.isNullOrBlank()) {
                list.add("[${case.testId}] error: ${case.error}")
            }
            for (err in case.scriptErrors) {
                list.add("[${case.testId}] script_error: $err")
            }
            for (assertion in case.assertions.filter { !it.passed }) {
                list.add("[${case.testId}] assertion '${assertion.assertionType}' failed: ${assertion.detail}")
            }
        }
        return list
    }
}
