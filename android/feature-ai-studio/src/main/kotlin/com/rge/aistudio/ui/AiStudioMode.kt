package com.rge.aistudio.ui

/**
 * AI Studio operational modes defined in `docs/AI_AGENT_TOOLS.md`.
 */
enum class AiStudioMode(
    val displayName: String,
    val permissionBadge: String,
    val description: String,
) {
    ASK(
        displayName = "Ask",
        permissionBadge = "READ-ONLY",
        description = "Inspect project state, explain Rhai scripts, and answer questions without modifying files.",
    ),
    PLAN(
        displayName = "Plan",
        permissionBadge = "READ-ONLY",
        description = "Design step-by-step architecture, entity layouts, and test plans before making changes.",
    ),
    BUILD(
        displayName = "Build",
        permissionBadge = "STAGED WRITE",
        description = "Propose validated scene and script edits via pre-change checkpoints and explicit diff approval.",
    ),
    TEST(
        displayName = "Test",
        permissionBadge = "RUNTIME",
        description = "Author and run deterministic .rgetest.json gameplay tests and inspect script/physics logs.",
    ),
    ;

    companion object {
        fun fromWire(value: String?): AiStudioMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: ASK
    }
}
