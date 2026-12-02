package com.example.gabai

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class ProgressDashboardActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_progress_dashboard)
        GabAIUtils.applyHardwareMaxRefreshRate(this)

        val blurHeader = findViewById<FastBlurView>(R.id.blur_header_progress)
        val blurTarget = findViewById<FastBlurTarget>(R.id.blur_target_progress)
        GabAIUtils.setupBlurView(blurHeader, blurTarget)

        val headerInner = findViewById<View>(R.id.progress_header)
        val scrollContent = findViewById<View>(R.id.scroll_progress)
        GabAIUtils.applyHeaderAndScrollInsets(headerInner, scrollContent, extraBufferDp = 16)

        val btnBack = findViewById<ImageButton>(R.id.btn_back)
        GabAIUtils.addSpringPressEffect(btnBack) { finish() }

        val cardQuizHistory = findViewById<View>(R.id.card_quiz_history)
        GabAIUtils.addSpringPressEffect(cardQuizHistory) {
            startActivity(Intent(this, QuizHistoryActivity::class.java))
        }

        findViewById<View>(R.id.btn_progress_srs_info)?.let { infoBtn ->
            GabAIUtils.addSpringPressEffect(infoBtn) {
                GabAIDialogs.showSrsExplainerDialog(this, "student")
            }
        }

        loadXPData()
        calculateAnalytics()

        // Cascade entrance animation
        val cardRank = findViewById<View>(R.id.card_rank)
        val statsGrid = findViewById<View>(R.id.layout_stats_grid)
        val cardSrs = findViewById<View>(R.id.card_srs_retention)
        GabAIUtils.animateCascade(listOfNotNull(cardRank, statsGrid, cardSrs, cardQuizHistory), 40L)
    }

    private fun loadXPData() {
        val level = XPManager.getLevel(this)
        val xp = XPManager.getXP(this)
        val maxXP = XPManager.getMaxXPForLevel(level)

        findViewById<TextView>(R.id.tv_level).text = "Level $level"
        findViewById<TextView>(R.id.tv_xp).text = "$xp / $maxXP XP to next level"

        val progressBar = findViewById<ProgressBar>(R.id.progress_xp)
        progressBar.max = maxXP
        GabAIUtils.animateProgress(progressBar, xp)
    }

    private fun calculateAnalytics() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        GabAIUtils.showGlobalLoading(this)

        // 1. Analyze full SM-2 vocabulary deck from history
        db.collection("users").document(uid).collection("history")
            .get()
            .addOnSuccessListener { historyDocs ->
                val deckItems = historyDocs.documents.mapNotNull { SrsTelemetrySync.parseDeckItem(it) }
                val summary = SrsScheduler.summarizeDeck(deckItems)

                findViewById<TextView>(R.id.tv_words_mastered).text = summary.masteredWords.toString()
                findViewById<TextView>(R.id.tv_srs_mastered_count)?.text = "${summary.masteredWords} (${summary.masteryRatePct}%)"
                findViewById<TextView>(R.id.tv_srs_learning_count)?.text = "${summary.learningWords + summary.relearningWords}"
                findViewById<TextView>(R.id.tv_srs_due_count)?.text = "${summary.dueWords}"

                val efStr = String.format(java.util.Locale.US, "%.2f", summary.avgEaseFactor)
                findViewById<TextView>(R.id.tv_srs_avg_ef)?.text = "EF $efStr"

                val speedStr = if (summary.avgLatencyMs > 0L) {
                    "${SrsScheduler.formatLatency(summary.avgLatencyMs)} • ${SrsScheduler.classifyFluencyTier(summary.avgLatencyMs)}"
                } else {
                    "Take a quiz"
                }
                findViewById<TextView>(R.id.tv_srs_avg_latency)?.text = speedStr

                val barM = findViewById<View>(R.id.bar_srs_mastered)
                val barL = findViewById<View>(R.id.bar_srs_learning)
                val barD = findViewById<View>(R.id.bar_srs_due)
                val hasData = summary.totalWords > 0
                barM?.layoutParams = (barM?.layoutParams as? android.widget.LinearLayout.LayoutParams)?.apply {
                    weight = if (hasData) summary.masteredWords.toFloat().coerceAtLeast(0.05f) else 1f
                }
                barL?.layoutParams = (barL?.layoutParams as? android.widget.LinearLayout.LayoutParams)?.apply {
                    weight = if (hasData) (summary.learningWords + summary.relearningWords).toFloat().coerceAtLeast(0.05f) else 1f
                }
                barD?.layoutParams = (barD?.layoutParams as? android.widget.LinearLayout.LayoutParams)?.apply {
                    weight = if (hasData) summary.dueWords.toFloat().coerceAtLeast(0.05f) else 1f
                }

                // Keep users/{uid} SM-2 summary synchronized
                SrsTelemetrySync.syncForUser(uid)

                // 2. Calculate Overall Quiz Accuracy
                db.collection("users").document(uid).collection("quiz_history")
                    .get()
                    .addOnSuccessListener { quizDocs ->
                        var totalScore = 0
                        var totalAttempts = 0

                        for (doc in quizDocs.documents) {
                            totalScore += doc.getLong("finalScore")?.toInt() ?: 0
                            totalAttempts += doc.getLong("totalAttempts")?.toInt() ?: 0
                        }

                        val accuracy = if (totalAttempts > 0) {
                            ((totalScore.toDouble() / totalAttempts.toDouble()) * 100).toInt()
                        } else {
                            0
                        }

                        findViewById<TextView>(R.id.tv_accuracy).text = "$accuracy%"
                        GabAIUtils.hideGlobalLoading(this)
                    }
                    .addOnFailureListener {
                        GabAIUtils.hideGlobalLoading(this)
                        GabAIUtils.showSnackbar(this, "Failed to load accuracy.")
                    }
            }
            .addOnFailureListener {
                GabAIUtils.hideGlobalLoading(this)
                GabAIUtils.showSnackbar(this, "Failed to load mastered words.")
            }
    }
}