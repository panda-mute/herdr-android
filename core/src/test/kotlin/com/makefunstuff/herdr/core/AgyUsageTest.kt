package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.AgyUsage
import kotlin.test.*

class AgyUsageTest {
    @Test fun separatesGroupsAndKeepsRemainingRatherThanUsed() {
        val text = """
GEMINI MODELS
 Weekly Limit Remaining
 [████░] 89.91%
 Refreshes in 6d 0h 2m
 Five Hour Limit Remaining
 [██░░] 20.50%
 Refreshes in 3h 23m
CLAUDE AND GPT MODELS
 Weekly Limit Remaining
 [████] 100.00%
 Quota available
"""
        val limits = AgyUsage.parse(text)
        assertEquals(3, limits.size)
        assertEquals(89.91, limits[0].remaining)
        assertEquals("Refreshes in 3h 23m", limits[1].reset)
        assertEquals("CLAUDE AND GPT MODELS", limits[2].group)
        assertEquals(limits, AgyUsage.parse(text + text))
    }
    @Test fun unknownAndInvalidQuotaDoNotInventAvailability() {
        assertTrue(AgyUsage.parse("Loading quota…").isEmpty())
        assertTrue(AgyUsage.parse("Weekly Limit Remaining\n1000%").isEmpty())
        val lower = AgyUsage.parse("GEMINI MODELS\nWeekly limit remaining\n50%\n")
        assertEquals("Weekly limit", lower.single().name)
    }
}
