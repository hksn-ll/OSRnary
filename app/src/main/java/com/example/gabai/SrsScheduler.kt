package com.example.gabai

import kotlin.math.ceil
import kotlin.math.round

/**
 * Latency-Calibrated SuperMemo SM-2 Spaced Repetition Scheduler.
 *
 * Implements the published SuperMemo SM-2 recurrence (Woźniak, 1990):
 *  - I(1) = 1 day
 *  - I(2) = 6 days
 *  - I(n) = ceil(I(n - 1) * EF') for n > 2
 *  - EF'  = max(1.3, EF + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))), EF_0 = 2.5
 *  - If q < 3: repetition resets to 0 with an immediate 30-second short-lag recovery
 *    (Pimsleur, 1967; Leitner, 1972) before restarting I(1) = 1 day.
 *
 * Quality grade (q) is derived objectively from quiz accuracy and millisecond
 * response latency, grounded in Adaptive Response-Time-Based Sequencing
 * (Mettler, Massey, & Kellman, 2016) and the Lexical Quality Hypothesis (Perfetti, 2007).
 */
object SrsScheduler {

    const val DEFAULT_EASE_FACTOR = 2.5
    const val MIN_EASE_FACTOR = 1.3
    const val FLUENT_LATENCY_MS = 4_000L
    const val MODERATE_LATENCY_MS = 10_000L
    const val SHORT_LAG_RETRY_MS = 30_000L
    const val DAY_MS = 24L * 60L * 60L * 1000L
    const val MASTERED_MIN_INTERVAL_DAYS = 6
    const val MASTERED_MIN_REPETITIONS = 2

    enum class SrsStage(
        val label: String,
        val badgeHexBg: String,
        val badgeHexText: String
    ) {
        NEW("New", "#F1F5F9", "#475569"),
        RELEARNING("Re-learning", "#FFE4E6", "#BE123C"),
        LEARNING("Learning", "#DBEAFE", "#1D4ED8"),
        MASTERED("Mastered", "#D1FAE5", "#047857")
    }

    data class SrsReviewOutcome(
        val qualityQ: Int,
        val qualityLabel: String,
        val previousEaseFactor: Double,
        val newEaseFactor: Double,
        val previousRepetition: Int,
        val newRepetition: Int,
        val newIntervalDays: Int,
        val nextReviewTimestamp: Long,
        val isShortLagRetry: Boolean,
        val latencyMs: Long,
        val stage: SrsStage
    ) {
        fun formatCompactSummary(): String {
            val speedStr = formatLatency(latencyMs)
            val prevEfStr = String.format(java.util.Locale.US, "%.2f", previousEaseFactor)
            val newEfStr = String.format(java.util.Locale.US, "%.2f", newEaseFactor)
            return if (isShortLagRetry) {
                "Missed (q=$qualityQ) • Reset n=0 • EF $prevEfStr → $newEfStr • Quick retry in 30s, then Day 1"
            } else {
                val icon = when (qualityQ) {
                    5 -> "⚡"
                    4 -> "✅"
                    else -> "🐢"
                }
                val nextLabel = if (newIntervalDays == 1) "in 1 day" else "in $newIntervalDays days"
                "$icon $speedStr → q=$qualityQ ($qualityLabel) • EF $prevEfStr → $newEfStr • Next: $nextLabel (n=$newRepetition)"
            }
        }
    }

    data class DeckItemMetrics(
        val word: String,
        val repetitionCount: Int,
        val intervalDays: Int,
        val easeFactor: Double,
        val nextReviewMs: Long,
        val lastLatencyMs: Long = 0L,
        val lastQualityQ: Int = 0,
        val totalReviews: Int = 0,
        val lapses: Int = 0
    )

    data class DeckSummary(
        val totalWords: Int,
        val masteredWords: Int,
        val learningWords: Int,
        val relearningWords: Int,
        val newWords: Int,
        val dueWords: Int,
        val avgEaseFactor: Double,
        val avgLatencyMs: Long,
        val totalReviews: Int,
        val challengingWords: List<DeckItemMetrics>
    ) {
        val masteryRatePct: Int
            get() = if (totalWords > 0) ((masteredWords * 100.0) / totalWords).toInt() else 0
    }

    /**
     * Maps objective quiz accuracy and response latency to SM-2 quality grade q in {1, 3, 4, 5}.
     */
    fun deriveQualityGrade(isCorrect: Boolean, latencyMs: Long): Pair<Int, String> {
        val safeLatency = latencyMs.coerceAtLeast(0L)
        return when {
            !isCorrect -> 1 to "Lapse"
            safeLatency <= FLUENT_LATENCY_MS -> 5 to "Fluent"
            safeLatency <= MODERATE_LATENCY_MS -> 4 to "Good"
            else -> 3 to "Effortful"
        }
    }

    /**
     * Executes one SM-2 review transition given current word state and response telemetry.
     */
    fun computeNextSchedule(
        currentRepetition: Int,
        currentIntervalDays: Int,
        currentEaseFactor: Double,
        isCorrect: Boolean,
        latencyMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): SrsReviewOutcome {
        val safeRep = currentRepetition.coerceAtLeast(0)
        val safeInterval = currentIntervalDays.coerceAtLeast(0)
        val safeEf = (if (currentEaseFactor > 0.0) currentEaseFactor else DEFAULT_EASE_FACTOR)
            .coerceAtLeast(MIN_EASE_FACTOR)
        val safeLatency = latencyMs.coerceAtLeast(0L)

        val (q, qLabel) = deriveQualityGrade(isCorrect, safeLatency)
        val delta = 0.1 - (5 - q) * (0.08 + (5 - q) * 0.02)
        val newEf = roundTwoDecimals((safeEf + delta).coerceAtLeast(MIN_EASE_FACTOR))

        return if (q < 3) {
            SrsReviewOutcome(
                qualityQ = q,
                qualityLabel = qLabel,
                previousEaseFactor = roundTwoDecimals(safeEf),
                newEaseFactor = newEf,
                previousRepetition = safeRep,
                newRepetition = 0,
                newIntervalDays = 1,
                nextReviewTimestamp = nowMs + SHORT_LAG_RETRY_MS,
                isShortLagRetry = true,
                latencyMs = safeLatency,
                stage = SrsStage.RELEARNING
            )
        } else {
            val newRep = safeRep + 1
            val newInterval = when (newRep) {
                1 -> 1
                2 -> 6
                else -> ceil(safeInterval.coerceAtLeast(1) * newEf).toInt()
                    .coerceAtLeast(safeInterval + 1)
            }
            val nextTs = nowMs + (newInterval * DAY_MS)
            val stage = classifyStage(
                repetitionCount = newRep,
                intervalDays = newInterval,
                totalReviews = newRep,
                lapses = 0
            )
            SrsReviewOutcome(
                qualityQ = q,
                qualityLabel = qLabel,
                previousEaseFactor = roundTwoDecimals(safeEf),
                newEaseFactor = newEf,
                previousRepetition = safeRep,
                newRepetition = newRep,
                newIntervalDays = newInterval,
                nextReviewTimestamp = nextTs,
                isShortLagRetry = false,
                latencyMs = safeLatency,
                stage = stage
            )
        }
    }

    /**
     * Backward-compatible inference of SM-2 repetition count for legacy history documents
     * created prior to SM-2 rollout (which only persisted `interval`).
     */
    fun inferRepetition(storedRepetition: Int?, intervalDays: Int): Int {
        if (storedRepetition != null && storedRepetition >= 0) return storedRepetition
        return when {
            intervalDays >= 14 -> 3
            intervalDays >= MASTERED_MIN_INTERVAL_DAYS -> 2
            intervalDays >= 2 -> 1
            else -> 0
        }
    }

    fun isMastered(repetitionCount: Int, intervalDays: Int): Boolean {
        return repetitionCount >= MASTERED_MIN_REPETITIONS || intervalDays >= MASTERED_MIN_INTERVAL_DAYS
    }

    fun isDue(nextReviewMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        return nextReviewMs <= 0L || nextReviewMs <= nowMs
    }

    fun classifyStage(
        repetitionCount: Int,
        intervalDays: Int,
        totalReviews: Int,
        lapses: Int
    ): SrsStage = when {
        isMastered(repetitionCount, intervalDays) -> SrsStage.MASTERED
        repetitionCount >= 1 -> SrsStage.LEARNING
        lapses > 0 || totalReviews > 0 -> SrsStage.RELEARNING
        else -> SrsStage.NEW
    }

    fun summarizeDeck(
        items: List<DeckItemMetrics>,
        nowMs: Long = System.currentTimeMillis(),
        maxChallenging: Int = 5
    ): DeckSummary {
        if (items.isEmpty()) {
            return DeckSummary(
                totalWords = 0,
                masteredWords = 0,
                learningWords = 0,
                relearningWords = 0,
                newWords = 0,
                dueWords = 0,
                avgEaseFactor = DEFAULT_EASE_FACTOR,
                avgLatencyMs = 0L,
                totalReviews = 0,
                challengingWords = emptyList()
            )
        }

        var mastered = 0
        var learning = 0
        var relearning = 0
        var newCount = 0
        var due = 0
        var efSum = 0.0
        var latencySum = 0L
        var latencySamples = 0
        var reviewSum = 0

        for (item in items) {
            when (classifyStage(item.repetitionCount, item.intervalDays, item.totalReviews, item.lapses)) {
                SrsStage.MASTERED -> mastered++
                SrsStage.LEARNING -> learning++
                SrsStage.RELEARNING -> relearning++
                SrsStage.NEW -> newCount++
            }
            if (isDue(item.nextReviewMs, nowMs)) due++
            efSum += item.easeFactor.coerceAtLeast(MIN_EASE_FACTOR)
            if (item.lastLatencyMs > 0L) {
                latencySum += item.lastLatencyMs
                latencySamples++
            }
            reviewSum += item.totalReviews.coerceAtLeast(0)
        }

        val challenging = items
            .filter { it.lapses > 0 || it.easeFactor < DEFAULT_EASE_FACTOR || (it.totalReviews > 0 && !isMastered(it.repetitionCount, it.intervalDays)) }
            .sortedWith(
                compareByDescending<DeckItemMetrics> { it.lapses }
                    .thenBy { it.easeFactor }
                    .thenByDescending { it.lastLatencyMs }
            )
            .take(maxChallenging)

        return DeckSummary(
            totalWords = items.size,
            masteredWords = mastered,
            learningWords = learning,
            relearningWords = relearning,
            newWords = newCount,
            dueWords = due,
            avgEaseFactor = roundTwoDecimals(efSum / items.size),
            avgLatencyMs = if (latencySamples > 0) latencySum / latencySamples else 0L,
            totalReviews = reviewSum,
            challengingWords = challenging
        )
    }

    fun formatLatency(latencyMs: Long): String {
        if (latencyMs <= 0L) return "--"
        val secs = latencyMs / 1000.0
        return String.format(java.util.Locale.US, "%.1fs", secs)
    }

    fun classifyFluencyTier(avgLatencyMs: Long): String = when {
        avgLatencyMs <= 0L -> "No reviews yet"
        avgLatencyMs <= FLUENT_LATENCY_MS -> "Automatic ⚡"
        avgLatencyMs <= MODERATE_LATENCY_MS -> "Developing"
        else -> "Effortful"
    }

    fun formatNextReviewCountdown(
        nextReviewMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (nextReviewMs <= 0L || nextReviewMs <= nowMs) return "Due now"
        val diff = nextReviewMs - nowMs
        return when {
            diff < 60_000L -> "In ${(diff / 1000L).coerceAtLeast(1L)}s"
            diff < 3_600_000L -> "In ${(diff / 60_000L).coerceAtLeast(1L)}m"
            diff < DAY_MS -> "In ${(diff / 3_600_000L).coerceAtLeast(1L)}h"
            diff < 2 * DAY_MS -> "Tomorrow"
            else -> {
                val days = ceil(diff.toDouble() / DAY_MS.toDouble()).toInt()
                "In $days days"
            }
        }
    }

    fun roundTwoDecimals(value: Double): Double = round(value * 100.0) / 100.0
}
