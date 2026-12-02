package com.example.gabai

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Aggregates a student's `users/{uid}/history` SM-2 deck into lightweight summary fields
 * persisted on `users/{uid}` so HomeFragment, TeacherPerformanceActivity, and the Web
 * Admin Portal (School Admin & SDO Super Admin) render real-time SM-2 telemetry cleanly.
 */
object SrsTelemetrySync {

    fun parseDeckItem(doc: DocumentSnapshot): SrsScheduler.DeckItemMetrics? {
        val rawWord = doc.getString("word")?.trim() ?: ""
        val cleanWord = GabAIUtils.sanitizeVocabularyWord(rawWord).ifBlank { rawWord }
        if (cleanWord.isBlank()) return null
        val wordCount = cleanWord.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount !in 1..4) return null

        val interval = doc.getLong("interval")?.toInt() ?: 0
        val rep = SrsScheduler.inferRepetition(doc.getLong("repetitionCount")?.toInt(), interval)
        val ef = doc.getDouble("easeFactor") ?: SrsScheduler.DEFAULT_EASE_FACTOR
        val nextReview = doc.getLong("nextReview") ?: (doc.getLong("timestamp") ?: 0L)
        val lastLatency = doc.getLong("lastLatencyMs") ?: 0L
        val lastQ = doc.getLong("lastQualityQ")?.toInt() ?: 0
        val totalReviews = doc.getLong("totalReviews")?.toInt() ?: if (rep > 0) rep else 0
        val lapses = doc.getLong("lapses")?.toInt() ?: 0

        return SrsScheduler.DeckItemMetrics(
            word = cleanWord,
            repetitionCount = rep,
            intervalDays = interval,
            easeFactor = ef,
            nextReviewMs = nextReview,
            lastLatencyMs = lastLatency,
            lastQualityQ = lastQ,
            totalReviews = totalReviews,
            lapses = lapses
        )
    }

    fun syncForUser(
        userId: String,
        db: FirebaseFirestore = FirebaseFirestore.getInstance(),
        onSynced: ((SrsScheduler.DeckSummary) -> Unit)? = null
    ) {
        if (userId.isBlank()) return

        db.collection("users").document(userId)
            .collection("history")
            .get()
            .addOnSuccessListener { snaps ->
                val items = snaps.documents.mapNotNull { parseDeckItem(it) }
                val now = System.currentTimeMillis()
                val summary = SrsScheduler.summarizeDeck(items, now)

                val updates = hashMapOf<String, Any>(
                    "words_mastered" to summary.masteredWords,
                    "srs_total_words" to summary.totalWords,
                    "srs_due_words" to summary.dueWords,
                    "srs_learning_words" to (summary.learningWords + summary.relearningWords),
                    "srs_avg_ease_factor" to summary.avgEaseFactor,
                    "srs_avg_latency_ms" to summary.avgLatencyMs,
                    "srs_total_reviews" to summary.totalReviews,
                    "srs_last_review_at" to now
                )

                db.collection("users").document(userId)
                    .update(updates)
                    .addOnCompleteListener {
                        onSynced?.invoke(summary)
                    }
            }
    }
}
