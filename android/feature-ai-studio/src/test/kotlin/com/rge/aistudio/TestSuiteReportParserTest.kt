package com.rge.aistudio

import com.rge.aistudio.testing.TestSuiteReportParser
import com.rge.aistudio.testing.VerificationBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TestSuiteReportParserTest {

    @Test
    fun parsesPassingSuiteToTestPassedBadge() {
        val raw = """
            {
              "project_name": "Platformer",
              "status": "passed",
              "total": 2,
              "passed": 2,
              "failed": 0,
              "errored": 0,
              "duration_ms": 42,
              "results": [
                {"test_id": "jump_test", "status": "passed", "state_hash": "abc123", "assertions": []},
                {"test_id": "coin_test", "status": "passed", "state_hash": "def456", "assertions": []}
              ]
            }
        """.trimIndent()

        val ev = TestSuiteReportParser.toVerificationEvidence(raw)
        assertEquals(VerificationBadge.TEST_PASSED, ev.badge)
        assertEquals(2, ev.passedTests)
        assertEquals(listOf("abc123", "def456"), ev.stateHashes)
        assertFalse(ev.canAutoRepair)
    }

    @Test
    fun parsesPartialFailureAndExtractsDiagnostics() {
        val raw = """
            {
              "project_name": "Platformer",
              "status": "failed",
              "total": 2,
              "passed": 1,
              "failed": 1,
              "errored": 0,
              "duration_ms": 55,
              "results": [
                {"test_id": "jump_test", "status": "passed", "assertions": []},
                {
                  "test_id": "coin_test",
                  "status": "failed",
                  "script_errors": ["Undefined variable 'score'"],
                  "assertions": [
                    {"assertion_type": "trigger_occurred", "passed": false, "detail": "No trigger between player and coin"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val ev = TestSuiteReportParser.toVerificationEvidence(raw)
        assertEquals(VerificationBadge.PARTIALLY_PASSED, ev.badge)
        assertTrue(ev.canAutoRepair)
        assertEquals(2, ev.failureDiagnostics.size)
        assertTrue(ev.failureDiagnostics.any { it.contains("Undefined variable 'score'") })
        assertTrue(ev.failureDiagnostics.any { it.contains("trigger_occurred") })
    }

    @Test
    fun parsesEmptySuiteAsNotTested() {
        val raw = """{"project_name":"Blank","status":"passed","total":0,"passed":0,"failed":0,"errored":0,"duration_ms":1,"results":[]}"""
        val ev = TestSuiteReportParser.toVerificationEvidence(raw)
        assertEquals(VerificationBadge.NOT_TESTED, ev.badge)
        assertFalse(ev.canAutoRepair)
    }
}
