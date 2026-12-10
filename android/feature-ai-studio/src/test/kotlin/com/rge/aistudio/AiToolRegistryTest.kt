package com.rge.aistudio

import com.rge.ai.policy.AiToolCall
import com.rge.aistudio.agent.AiToolRegistry
import com.rge.aistudio.agent.ToolPermission
import com.rge.aistudio.agent.ToolValidationResult
import com.rge.aistudio.ui.AiStudioMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiToolRegistryTest {

    @Test
    fun registryContainsAll30SpecifiedTools() {
        assertEquals(30, AiToolRegistry.allTools.size)
        assertEquals(11, AiToolRegistry.allTools.count { it.permission == ToolPermission.READ })
        assertEquals(8, AiToolRegistry.allTools.count { it.permission == ToolPermission.WRITE_STAGED })
        assertEquals(11, AiToolRegistry.allTools.count { it.permission == ToolPermission.RUNTIME })
    }

    @Test
    fun askAndPlanModesBlockWriteAndRuntimeTools() {
        val writeCall = AiToolCall("tc_1", "create_entity", """{"name":"Coin"}""")
        val runtimeCall = AiToolCall("tc_2", "compile_scripts", "{}")

        val askWrite = AiToolRegistry.validateInvocation(AiStudioMode.ASK, writeCall)
        assertTrue(askWrite is ToolValidationResult.Rejected && askWrite.isSecurityBlock)

        val planRuntime = AiToolRegistry.validateInvocation(AiStudioMode.PLAN, runtimeCall)
        assertTrue(planRuntime is ToolValidationResult.Rejected && planRuntime.isSecurityBlock)

        val testWrite = AiToolRegistry.validateInvocation(AiStudioMode.TEST, writeCall)
        assertTrue(testWrite is ToolValidationResult.Rejected && testWrite.isSecurityBlock)

        val testRuntime = AiToolRegistry.validateInvocation(AiStudioMode.TEST, runtimeCall)
        assertTrue(testRuntime is ToolValidationResult.Valid)
    }

    @Test
    fun rejectsUnregisteredShellAndFilesystemTools() {
        val shellCall = AiToolCall("tc_shell", "run_shell", """{"cmd":"rm -rf /"}""")
        val res = AiToolRegistry.validateInvocation(AiStudioMode.BUILD, shellCall)
        assertTrue(res is ToolValidationResult.Rejected && res.isSecurityBlock)
    }

    @Test
    fun rejectsPathTraversalAndAbsolutePaths() {
        assertFalse(AiToolRegistry.isSafeProjectPath("../secrets.txt"))
        assertFalse(AiToolRegistry.isSafeProjectPath("/etc/passwd"))
        assertFalse(AiToolRegistry.isSafeProjectPath("scripts/../../evil.rhai"))
        assertFalse(AiToolRegistry.isSafeProjectPath("C:\\Windows\\win.ini"))
        assertTrue(AiToolRegistry.isSafeProjectPath("scripts/player.rhai"))
        assertTrue(AiToolRegistry.isSafeProjectPath("assets/sprites/coin.png"))

        val traversalCall = AiToolCall(
            id = "tc_trav",
            name = "update_script",
            argumentsJson = """{"path":"scripts/../evil.rhai","source":"print(1);"}""",
        )
        val res = AiToolRegistry.validateInvocation(AiStudioMode.BUILD, traversalCall)
        assertTrue(res is ToolValidationResult.Rejected && res.isSecurityBlock)
    }

    @Test
    fun rejectsMissingRequiredArgumentsAndMalformedJson() {
        val missingArg = AiToolCall("tc_m", "create_script", """{"path":"scripts/a.rhai"}""")
        val r1 = AiToolRegistry.validateInvocation(AiStudioMode.BUILD, missingArg)
        assertTrue(r1 is ToolValidationResult.Rejected)

        val badJson = AiToolCall("tc_j", "create_entity", "not-json")
        val r2 = AiToolRegistry.validateInvocation(AiStudioMode.BUILD, badJson)
        assertTrue(r2 is ToolValidationResult.Rejected)
    }
}
