package com.zapret.byedpi.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeResultTaxonomyTest {
    @Test
    fun plannerErrorsDoNotCountAsServiceFailures() {
        for (failure in listOf(ProbeFailure.STRATEGY_INVALID, ProbeFailure.PLANNER_ERROR)) {
            val result = ProbeResult.fail(failure, "planner")
            assertTrue("$failure must be neutral", result.isServiceNeutral)
            assertFalse("$failure must not be a DPI problem", result.isDpiProblem)
        }
    }
}
