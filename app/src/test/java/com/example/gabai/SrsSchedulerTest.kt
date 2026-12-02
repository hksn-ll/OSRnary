package com.example.gabai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SrsScheduler] verifying SuperMemo SM-2 math (Woźniak, 1990)
 * and objective response-time quality grade mapping (Mettler, Massey, & Kellman, 2016).
 */
class SrsSchedulerTest {

    @Test
    fun deriveQualityGrade_respectsLatencyThresholdsAndAccuracy() {
        assertEquals(5, SrsScheduler.deriveQualityGrade(true, 1_500L).first)
        assertEquals(5, SrsScheduler.deriveQualityGrade(true, 4_000L).first)
        assertEquals(4, SrsScheduler.deriveQualityGrade(true, 4_001L).first)
        assertEquals(4, SrsScheduler.deriveQualityGrade(true, 10_000L).first)
        assertEquals(3, SrsScheduler.deriveQualityGrade(true, 10_001L).first)
        assertEquals(1, SrsScheduler.deriveQualityGrade(false, 1_200L).first)
    }

    @Test
    fun sm2Progression_fluentRecallsFollowPublishedFormula() {
        val now = 1_700_000_000_000L

        // Repetition 1: I(1) = 1 day, EF: 2.50 -> 2.60 (q = 5)
        val r1 = SrsScheduler.computeNextSchedule(
            currentRepetition = 0,
            currentIntervalDays = 0,
            currentEaseFactor = 2.5,
            isCorrect = true,
            latencyMs = 2_400L,
            nowMs = now
        )
        assertEquals(5, r1.qualityQ)
        assertEquals(1, r1.newRepetition)
        assertEquals(1, r1.newIntervalDays)
        assertEquals(2.60, r1.newEaseFactor, 0.001)
        assertEquals(now + SrsScheduler.DAY_MS, r1.nextReviewTimestamp)
        assertFalse(r1.isShortLagRetry)
        assertEquals(SrsScheduler.SrsStage.LEARNING, r1.stage)

        // Repetition 2: I(2) = 6 days, EF: 2.60 -> 2.70 (q = 5)
        val r2 = SrsScheduler.computeNextSchedule(
            currentRepetition = r1.newRepetition,
            currentIntervalDays = r1.newIntervalDays,
            currentEaseFactor = r1.newEaseFactor,
            isCorrect = true,
            latencyMs = 3_100L,
            nowMs = now
        )
        assertEquals(2, r2.newRepetition)
        assertEquals(6, r2.newIntervalDays)
        assertEquals(2.70, r2.newEaseFactor, 0.001)
        assertEquals(SrsScheduler.SrsStage.MASTERED, r2.stage)

        // Repetition 3: I(3) = ceil(6 * 2.80) = 17 days (q = 5 -> EF 2.80)
        val r3 = SrsScheduler.computeNextSchedule(
            currentRepetition = r2.newRepetition,
            currentIntervalDays = r2.newIntervalDays,
            currentEaseFactor = r2.newEaseFactor,
            isCorrect = true,
            latencyMs = 2_000L,
            nowMs = now
        )
        assertEquals(3, r3.newRepetition)
        assertEquals(2.80, r3.newEaseFactor, 0.001)
        assertEquals(17, r3.newIntervalDays)
        assertEquals(SrsScheduler.SrsStage.MASTERED, r3.stage)
    }

    @Test
    fun sm2ModerateAndEffortfulRecall_adjustEaseFactorAccurately() {
        // q = 4 leaves EF unchanged (delta = 0.0)
        val good = SrsScheduler.computeNextSchedule(1, 1, 2.5, true, 6_500L)
        assertEquals(4, good.qualityQ)
        assertEquals(2.50, good.newEaseFactor, 0.001)
        assertEquals(6, good.newIntervalDays)

        // q = 3 lowers EF by 0.14 (2.50 -> 2.36)
        val hard = SrsScheduler.computeNextSchedule(1, 1, 2.5, true, 12_500L)
        assertEquals(3, hard.qualityQ)
        assertEquals(2.36, hard.newEaseFactor, 0.001)
        assertEquals(6, hard.newIntervalDays)
    }

    @Test
    fun sm2Lapse_resetsRepetitionAndEnforcesEaseFloor() {
        val now = 1_700_000_000_000L
        val lapse = SrsScheduler.computeNextSchedule(
            currentRepetition = 3,
            currentIntervalDays = 15,
            currentEaseFactor = 2.5,
            isCorrect = false,
            latencyMs = 5_000L,
            nowMs = now
        )
        assertEquals(1, lapse.qualityQ)
        assertEquals(0, lapse.newRepetition)
        assertEquals(1, lapse.newIntervalDays)
        assertEquals(1.96, lapse.newEaseFactor, 0.001) // 2.5 + (0.1 - 4*(0.08 + 0.08)) = 1.96
        assertTrue(lapse.isShortLagRetry)
        assertEquals(now + SrsScheduler.SHORT_LAG_RETRY_MS, lapse.nextReviewTimestamp)
        assertEquals(SrsScheduler.SrsStage.RELEARNING, lapse.stage)

        // Repeated lapses must never drop EF below 1.30
        val floorLapse = SrsScheduler.computeNextSchedule(0, 1, 1.40, false, 8_000L, now)
        assertEquals(1.30, floorLapse.newEaseFactor, 0.001)
    }

    @Test
    fun legacyRepetitionInferenceAndDeckSummary_areAccurate() {
        assertEquals(0, SrsScheduler.inferRepetition(null, 1))
        assertEquals(1, SrsScheduler.inferRepetition(null, 4))
        assertEquals(2, SrsScheduler.inferRepetition(null, 7))
        assertEquals(3, SrsScheduler.inferRepetition(null, 14))
        assertEquals(5, SrsScheduler.inferRepetition(5, 1))

        val now = 1_700_000_000_000L
        val summary = SrsScheduler.summarizeDeck(
            listOf(
                SrsScheduler.DeckItemMetrics("ubiquitous", 2, 6, 2.60, now + 5 * SrsScheduler.DAY_MS, 2_800L, 5, 2, 0),
                SrsScheduler.DeckItemMetrics("ephemeral", 0, 1, 1.96, now - 1_000L, 9_000L, 1, 2, 2),
                SrsScheduler.DeckItemMetrics("catalyst", 1, 1, 2.50, now + SrsScheduler.DAY_MS, 5_000L, 4, 1, 0),
                SrsScheduler.DeckItemMetrics("resilient", 0, 0, 2.50, now - 5_000L, 0L, 0, 0, 0)
            ),
            nowMs = now
        )
        assertEquals(4, summary.totalWords)
        assertEquals(1, summary.masteredWords)
        assertEquals(1, summary.learningWords)
        assertEquals(1, summary.relearningWords)
        assertEquals(1, summary.newWords)
        assertEquals(2, summary.dueWords)
        assertEquals(25, summary.masteryRatePct)
        assertEquals("ephemeral", summary.challengingWords.first().word)
    }
}
