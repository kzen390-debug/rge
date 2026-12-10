package com.rge.aistudio.context

/**
 * Decoupled snapshot of the currently loaded `.rge` project passed from the host app into
 * `:feature-ai-studio` so the editor and AI Studio stay strictly decoupled.
 */
data class ProjectContextSnapshot(
    val projectName: String = "Untitled",
    val activeScene: String = "scenes/main.scene.json",
    val editorStateJson: String = "{}",
    val selectedEntityDetailJson: String = "null",
    val projectAssetsJson: String = "{}",
    val scriptLogsJson: String = "{}",
    val engineStatsJson: String = "{}",
    val activeScriptPath: String? = null,
    val activeScriptSource: String? = null,
)
