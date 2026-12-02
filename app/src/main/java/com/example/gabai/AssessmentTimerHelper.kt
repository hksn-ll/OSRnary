package com.example.gabai

import java.util.Locale
import kotlin.math.ceil

/**
 * Pure JVM helper for wall-clock assessment timers, urgency thresholds, reading rate (WPM),
 * and formatting across Teacher Weekly Assessments and Library Material Quizzes.
 */
object AssessmentTimerHelper {

    enum class TimerUrgency {
        NORMAL,
        WARNING,   // <= 3 minutes remaining
        CRITICAL,  // <= 1 minute remaining
        EXPIRED    // 0 ms remaining
    }

    const val WARNING_THRESHOLD_MS = 180_000L
    const val CRITICAL_THRESHOLD_MS = 60_000L
    const val DEFAULT_WEEKLY_TIMER_MINUTES = 15
    const val MIN_READING_GUARDRAIL_SECS = 5L

    val PRESET_MINUTES = listOf(0, 5, 10, 15, 20, 30, 45, 60)

    fun presetLabels(highlightDefault15: Boolean = true): List<String> = PRESET_MINUTES.map { mins ->
        when {
            mins == 0 -> "No Time Limit (Untimed)"
            mins == DEFAULT_WEEKLY_TIMER_MINUTES && highlightDefault15 -> "$mins Minutes (Recommended)"
            else -> "$mins Minutes"
        }
    }

    fun indexForTimerMinutes(timerMinutes: Int): Int {
        val exact = PRESET_MINUTES.indexOf(timerMinutes)
        if (exact >= 0) return exact
        if (timerMinutes <= 0) return 0
        // Snap closest higher preset, or max
        val nextUp = PRESET_MINUTES.indexOfFirst { it >= timerMinutes }
        return if (nextUp >= 0) nextUp else PRESET_MINUTES.lastIndex
    }

    /**
     * Computes remaining time against an absolute wall-clock deadline so minimizing the app
     * cannot pause or freeze the timer.
     */
    fun computeRemainingMs(deadlineEpochMs: Long, nowEpochMs: Long): Long {
        if (deadlineEpochMs <= 0L) return 0L
        return (deadlineEpochMs - nowEpochMs).coerceAtLeast(0L)
    }

    fun classifyUrgency(remainingMs: Long): TimerUrgency = when {
        remainingMs <= 0L -> TimerUrgency.EXPIRED
        remainingMs <= CRITICAL_THRESHOLD_MS -> TimerUrgency.CRITICAL
        remainingMs <= WARNING_THRESHOLD_MS -> TimerUrgency.WARNING
        else -> TimerUrgency.NORMAL
    }

    fun formatCountdown(remainingMs: Long): String {
        val safeMs = remainingMs.coerceAtLeast(0L)
        val totalSecs = ceil(safeMs / 1000.0).toLong()
        val mins = totalSecs / 60L
        val secs = totalSecs % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    fun formatElapsedDuration(elapsedMs: Long): String {
        val totalSecs = (elapsedMs.coerceAtLeast(0L) / 1000L)
        val mins = totalSecs / 60L
        val secs = totalSecs % 60L
        return when {
            mins <= 0L -> "${secs}s"
            secs == 0L -> "${mins}m"
            else -> "${mins}m ${secs}s"
        }
    }

    fun calculateWpm(wordCount: Int, readingSeconds: Long): Int {
        if (wordCount <= 0 || readingSeconds <= 0L) return 0
        return ((wordCount.toDouble() / readingSeconds.toDouble()) * 60.0).toInt()
    }

    fun formatTimerBadge(timerMinutes: Int): String {
        return if (timerMinutes > 0) "⏱️ ${timerMinutes}m" else "Untimed"
    }
}
