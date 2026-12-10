package com.rge.aistudio.testing

/**
 * 7-state evidence-backed verification badges defined in `docs/TEST_STRATEGY.md`.
 * Badges are derived strictly from engine compiler, validator, or `rge-testkit` outputs.
 */
enum class VerificationBadge(val label: String) {
    COMPILED_SUCCESSFULLY("COMPILED"),
    VALIDATED_SUCCESSFULLY("VALIDATED"),
    RUNTIME_STARTED("RUNTIME STARTED"),
    TEST_PASSED("TEST PASSED"),
    PARTIALLY_PASSED("PARTIALLY PASSED"),
    FAILED("FAILED"),
    NOT_TESTED("NOT TESTED"),
}

/**
 * Structured evidence backing a [VerificationBadge] so the UI and AI repair loop
 * never hallucinate a passing state.
 */
data class VerificationEvidence(
    val badge: VerificationBadge = VerificationBadge.NOT_TESTED,
    val summary: String = "No deterministic tests executed yet.",
    val totalTests: Int = 0,
    val passedTests: Int = 0,
    val failedTests: Int = 0,
    val erroredTests: Int = 0,
    val durationMs: Long = 0L,
    val stateHashes: List<String> = emptyList(),
    val failureDiagnostics: List<String> = emptyList(),
) {
    val canAutoRepair: Boolean
        get() = badge == VerificationBadge.FAILED || badge == VerificationBadge.PARTIALLY_PASSED
}
