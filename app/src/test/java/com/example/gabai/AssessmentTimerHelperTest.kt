package com.example.gabai

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [AssessmentTimerHelper] verifying wall-clock countdown math,
 * urgency classification, reading speed (WPM), and formatting.
 */
class AssessmentTimerHelperTest {

    @Test
    fun wallClockRemainingTime_continuesElapsingWhileAppBackgrounded() {
        val start = 1_700_000_000_000L
        val deadline = start + (15 * 60 * 1000L) // 15 minutes

        // 5 minutes elapsed while minimized
        val remaining = AssessmentTimerHelper.computeRemainingMs(deadline, start + 300_000L)
        assertEquals(600_000L, remaining)
        assertEquals("10:00", AssessmentTimerHelper.formatCountdown(remaining))

        // Past deadline clamps cleanly to 0
        val expired = AssessmentTimerHelper.computeRemainingMs(deadline, deadline + 45_000L)
        assertEquals(0L, expired)
        assertEquals("00:00", AssessmentTimerHelper.formatCountdown(expired))
        assertEquals(AssessmentTimerHelper.TimerUrgency.EXPIRED, AssessmentTimerHelper.classifyUrgency(expired))
    }

    @Test
    fun classifyUrgency_triggersWarningAndCriticalThresholds() {
        assertEquals(AssessmentTimerHelper.TimerUrgency.NORMAL, AssessmentTimerHelper.classifyUrgency(181_000L))
        assertEquals(AssessmentTimerHelper.TimerUrgency.WARNING, AssessmentTimerHelper.classifyUrgency(180_000L))
        assertEquals(AssessmentTimerHelper.TimerUrgency.WARNING, AssessmentTimerHelper.classifyUrgency(61_000L))
        assertEquals(AssessmentTimerHelper.TimerUrgency.CRITICAL, AssessmentTimerHelper.classifyUrgency(60_000L))
        assertEquals(AssessmentTimerHelper.TimerUrgency.CRITICAL, AssessmentTimerHelper.classifyUrgency(1_000L))
        assertEquals(AssessmentTimerHelper.TimerUrgency.EXPIRED, AssessmentTimerHelper.classifyUrgency(0L))
    }

    @Test
    fun wpmAndElapsedFormatting_handleStandardAndEdgeValues() {
        assertEquals(180, AssessmentTimerHelper.calculateWpm(wordCount = 150, readingSeconds = 50L))
        assertEquals(0, AssessmentTimerHelper.calculateWpm(wordCount = 150, readingSeconds = 0L))
        assertEquals("42s", AssessmentTimerHelper.formatElapsedDuration(42_500L))
        assertEquals("3m", AssessmentTimerHelper.formatElapsedDuration(180_000L))
        assertEquals("4m 18s", AssessmentTimerHelper.formatElapsedDuration(258_000L))
        assertEquals("Untimed", AssessmentTimerHelper.formatTimerBadge(0))
        assertEquals("⏱️ 15m", AssessmentTimerHelper.formatTimerBadge(15))
    }

    @Test
    fun indexForTimerMinutes_mapsExactAndCustomValuesCleanly() {
        assertEquals(0, AssessmentTimerHelper.indexForTimerMinutes(0))
        assertEquals(3, AssessmentTimerHelper.indexForTimerMinutes(15))
        assertEquals(4, AssessmentTimerHelper.indexForTimerMinutes(18))
        assertEquals(AssessmentTimerHelper.PRESET_MINUTES.lastIndex, AssessmentTimerHelper.indexForTimerMinutes(90))
    }
}
