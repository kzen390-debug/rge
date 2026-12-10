package com.rge.aistudio

import com.rge.ai.policy.AiMessageRole
import com.rge.aistudio.context.ContextBuilder
import com.rge.aistudio.context.ProjectContextSnapshot
import com.rge.aistudio.context.SecretRedactor
import com.rge.aistudio.data.AiMessageEntity
import com.rge.aistudio.ui.AiStudioMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBuilderTest {

    @Test
    fun buildsCompactModeSpecificSystemPromptAndRedactsSecrets() {
        val snapshot = ProjectContextSnapshot(
            projectName = "Starter Platformer",
            activeScene = "scenes/main.scene.json",
            editorStateJson = """{"selected_entity_id":"ent_player","entities":[{"id":"ent_player","name":"Hero"},{"id":"ent_floor","name":"Floor"}]}""",
            selectedEntityDetailJson = """{"id":"ent_player","name":"Hero","position":[100,200]}""",
            projectAssetsJson = """{"scenes":["scenes/main.scene.json"],"scripts":["scripts/player.rhai"],"assets":["assets/sprites/hero.png"]}""",
            scriptLogsJson = """{"logs":["jumped"],"errors":[]}""",
            activeScriptPath = "scripts/player.rhai",
            activeScriptSource = """fn on_update(dt) { // leaked sk-or-v1-secretkey1234567890 }""",
        )

        val prompt = ContextBuilder.buildSystemPrompt(AiStudioMode.BUILD, snapshot)
        assertTrue(prompt.contains("Build (STAGED WRITE)"))
        assertTrue(prompt.contains("ent_player(Hero)"))
        assertTrue(prompt.contains("scripts/player.rhai"))
        assertFalse(prompt.contains("sk-or-v1-secretkey1234567890"))
        assertTrue(prompt.contains("[REDACTED_OPENROUTER_KEY]"))
    }

    @Test
    fun trimsLongHistoryAndDropsErrorMessages() {
        val history = (1..20).map { idx ->
            AiMessageEntity(
                id = idx.toLong(),
                sessionId = "s1",
                role = if (idx % 2 == 1) AiMessageRole.USER.name else AiMessageRole.ASSISTANT.name,
                content = "Message #$idx " + "x".repeat(120),
                isError = idx == 18,
                createdAtEpochMs = idx.toLong() * 1000L,
            )
        }

        val built = ContextBuilder.buildMessages(
            mode = AiStudioMode.TEST,
            snapshot = ProjectContextSnapshot(),
            history = history,
            userPrompt = "Run smoke test",
            maxHistoryChars = 600,
            maxHistoryMessages = 6,
        )

        // System + bounded history + current user prompt
        assertEquals(AiMessageRole.SYSTEM, built.first().role)
        assertEquals(AiMessageRole.USER, built.last().role)
        assertEquals("Run smoke test", built.last().content)
        assertTrue(built.size <= 8)
        assertTrue(built.none { it.content.contains("Message #18") })
    }

    @Test
    fun secretRedactorScrubsBearerAndApiKeyPatterns() {
        val raw = "Authorization: Bearer supersecret_token_1234567890 and api_key=my_very_secret_key_9999"
        val clean = SecretRedactor.redact(raw)
        assertFalse(clean.contains("supersecret_token_1234567890"))
        assertFalse(clean.contains("my_very_secret_key_9999"))
        assertTrue(clean.contains("[REDACTED_TOKEN]"))
        assertTrue(clean.contains("[REDACTED_KEY]"))
    }
}
