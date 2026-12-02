package com.example.gabai

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.CountDownTimer
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONArray
import org.json.JSONObject

class MaterialQuizActivity : AppCompatActivity() {

    private var currentQuizIndex = 0
    private var currentScore = 0
    private var totalAttempts = 0
    private var quizList = mutableListOf<GeneratedQuestion>()

    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private val sessionResults = mutableListOf<Map<String, Any>>()
    private var materialId = ""

    // Wall-Clock Timer & Anti-Cheating Integrity State
    private var quizTimerMinutes = 0
    private var quizStartedAtMs = 0L
    private var deadlineEpochMs = 0L
    private var focusLossCount = 0
    private var pendingFocusLossNotice = false
    private var isFinalized = false
    private var lastUrgencyAlert = AssessmentTimerHelper.TimerUrgency.NORMAL
    private var countDownTimer: CountDownTimer? = null

    private val prefName: String
        get() = "material_quiz_session_${materialId}_${auth.currentUser?.uid ?: ""}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GabAIUtils.applyHardwareMaxRefreshRate(this)
        setContentView(R.layout.activity_quiz)

        val root = findViewById<View>(R.id.quiz_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, systemBars.top + 20, v.paddingRight, v.paddingBottom)
            insets
        }

        materialId = intent.getStringExtra("MATERIAL_ID") ?: return finish()
        val materialTitle = intent.getStringExtra("MATERIAL_TITLE") ?: "Reading Quiz"

        findViewById<TextView>(R.id.quiz_header).text = materialTitle
        findViewById<TextView>(R.id.question_text).text = "Checking your records..."
        findViewById<View>(R.id.options_container).visibility = View.GONE

        // Hide vocabulary-quest-specific UI views that do not belong to reading comprehension
        findViewById<View>(R.id.layout_lifelines)?.visibility = View.GONE
        findViewById<View>(R.id.layout_segmented_progress)?.visibility = View.GONE
        findViewById<View>(R.id.tv_fuel_pods)?.visibility = View.GONE
        findViewById<View>(R.id.tv_combo_streak)?.visibility = View.GONE
        findViewById<View>(R.id.layout_impostor_container)?.visibility = View.GONE
        findViewById<View>(R.id.layout_rapid_match)?.visibility = View.GONE
        findViewById<View>(R.id.layout_cloze_slot)?.visibility = View.GONE
        findViewById<View>(R.id.card_explanation)?.visibility = View.GONE
        findViewById<View>(R.id.btn_next_question)?.visibility = View.GONE
        findViewById<View>(R.id.progress_quiz)?.visibility = View.VISIBLE

        // Header back button with safe exit confirmation
        findViewById<View>(R.id.btn_back)?.let { btn ->
            GabAIUtils.addSpringPressEffect(btn) {
                if (quizList.isNotEmpty() && currentQuizIndex < quizList.size) {
                    saveCurrentSession()
                    GabAIDialogs.showNoticeDialog(
                        context = this,
                        title = "Progress Saved",
                        message = "Your quiz progress has been safely preserved. You can resume anytime!",
                        buttonText = "Exit Quiz",
                        badgeIcon = "💾",
                        onDismiss = { finish() }
                    )
                } else {
                    finish()
                }
            }
        }

        findViewById<Button>(R.id.btn_quiz_history).setOnClickListener {
            startActivity(Intent(this, QuizHistoryActivity::class.java))
            finish()
        }

        checkIfAlreadyPassed()
    }

    override fun onResume() {
        super.onResume()
        if (quizTimerMinutes > 0 && !isFinalized && quizList.isNotEmpty() && currentQuizIndex < quizList.size && deadlineEpochMs > 0L) {
            startOrResumeMaterialTimer()
            if (pendingFocusLossNotice) {
                pendingFocusLossNotice = false
                GabAIUtils.showSnackbar(this, "⚠️ App switch #$focusLossCount recorded during timed quiz.")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isFinalized && quizList.isNotEmpty() && currentQuizIndex < quizList.size) {
            saveCurrentSession()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isFinalized && quizList.isNotEmpty() && currentQuizIndex < quizList.size) {
            if (quizTimerMinutes > 0 && !isFinishing && !isChangingConfigurations) {
                focusLossCount++
                pendingFocusLossNotice = true
            }
            saveCurrentSession()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        countDownTimer?.cancel()
        countDownTimer = null
    }

    private fun startOrResumeMaterialTimer() {
        if (quizTimerMinutes <= 0 || isFinalized) return
        val chipContainer = findViewById<View>(R.id.chip_material_timer_container)
        val tvCountdown = findViewById<TextView>(R.id.tv_material_timer_countdown)
        chipContainer?.visibility = View.VISIBLE

        if (quizStartedAtMs == 0L) quizStartedAtMs = System.currentTimeMillis()
        if (deadlineEpochMs == 0L) {
            deadlineEpochMs = System.currentTimeMillis() + (quizTimerMinutes * 60_000L)
            saveCurrentSession()
        }

        val initialRemaining = AssessmentTimerHelper.computeRemainingMs(deadlineEpochMs, System.currentTimeMillis())
        if (initialRemaining <= 0L) {
            updateMaterialTimerUi(0L, chipContainer, tvCountdown)
            showFinalResults(timedOut = true)
            return
        }

        countDownTimer?.cancel()
        updateMaterialTimerUi(initialRemaining, chipContainer, tvCountdown)
        countDownTimer = object : CountDownTimer(initialRemaining, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val wallRem = AssessmentTimerHelper.computeRemainingMs(deadlineEpochMs, System.currentTimeMillis())
                updateMaterialTimerUi(wallRem, chipContainer, tvCountdown)
                if (wallRem <= 0L) {
                    cancel()
                    showFinalResults(timedOut = true)
                }
            }

            override fun onFinish() {
                updateMaterialTimerUi(0L, chipContainer, tvCountdown)
                showFinalResults(timedOut = true)
            }
        }.start()
    }

    private fun updateMaterialTimerUi(remainingMs: Long, chipContainer: View?, tvCountdown: TextView?) {
        tvCountdown?.text = AssessmentTimerHelper.formatCountdown(remainingMs)
        val urgency = AssessmentTimerHelper.classifyUrgency(remainingMs)
        when (urgency) {
            AssessmentTimerHelper.TimerUrgency.NORMAL -> {
                chipContainer?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F4F0FF"))
                tvCountdown?.setTextColor(Color.parseColor("#5341CD"))
            }
            AssessmentTimerHelper.TimerUrgency.WARNING -> {
                chipContainer?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                tvCountdown?.setTextColor(Color.parseColor("#B45309"))
                if (lastUrgencyAlert == AssessmentTimerHelper.TimerUrgency.NORMAL) {
                    lastUrgencyAlert = AssessmentTimerHelper.TimerUrgency.WARNING
                    GabAIUtils.showSnackbar(this, "⚠️ Less than 3 minutes left!")
                }
            }
            AssessmentTimerHelper.TimerUrgency.CRITICAL,
            AssessmentTimerHelper.TimerUrgency.EXPIRED -> {
                chipContainer?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                tvCountdown?.setTextColor(Color.parseColor("#DC2626"))
                if (lastUrgencyAlert != AssessmentTimerHelper.TimerUrgency.CRITICAL && lastUrgencyAlert != AssessmentTimerHelper.TimerUrgency.EXPIRED) {
                    lastUrgencyAlert = urgency
                    if (urgency == AssessmentTimerHelper.TimerUrgency.CRITICAL) {
                        GabAIUtils.showSnackbar(this, "🚨 Less than 1 minute left!")
                    }
                }
            }
        }
    }

    private fun saveCurrentSession() {
        if (materialId.isEmpty() || quizList.isEmpty() || isFinalized) return
        val prefs = getSharedPreferences(prefName, Context.MODE_PRIVATE)
        val jsonArray = JSONArray()
        for (q in quizList) {
            val obj = JSONObject()
            obj.put("q", q.question)
            val optsArray = JSONArray()
            q.options.forEach { optsArray.put(it) }
            obj.put("opts", optsArray)
            obj.put("ans", q.correctIndex)
            jsonArray.put(obj)
        }

        val resultsArray = JSONArray()
        for (res in sessionResults) {
            val rObj = JSONObject()
            rObj.put("question", res["question"] as? String ?: "")
            rObj.put("targetWord", res["targetWord"] as? String ?: "")
            rObj.put("correctAnswer", res["correctAnswer"] as? String ?: "")
            rObj.put("userAnswer", res["userAnswer"] as? String ?: "")
            rObj.put("isCorrect", res["isCorrect"] as? Boolean ?: false)
            val optArr = JSONArray()
            (res["options"] as? List<*>)?.forEach { optArr.put(it.toString()) }
            rObj.put("options", optArr)
            rObj.put("mechanic", res["mechanic"] as? String ?: "READING_COMPREHENSION")
            rObj.put("explanation", res["explanation"] as? String ?: "")
            resultsArray.put(rObj)
        }

        prefs.edit()
            .putBoolean("has_saved_session", true)
            .putString("saved_quiz_data", jsonArray.toString())
            .putString("saved_session_results", resultsArray.toString())
            .putInt("saved_current_index", currentQuizIndex)
            .putInt("saved_score", currentScore)
            .putInt("saved_attempts", totalAttempts)
            .putInt("saved_timer_minutes", quizTimerMinutes)
            .putLong("saved_quiz_started_at", quizStartedAtMs)
            .putLong("saved_deadline_epoch", deadlineEpochMs)
            .putInt("saved_focus_loss_count", focusLossCount)
            .apply()
    }

    private fun restoreSavedSession(): Boolean {
        if (materialId.isEmpty()) return false
        val prefs = getSharedPreferences(prefName, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("has_saved_session", false)) return false

        val dataStr = prefs.getString("saved_quiz_data", null) ?: return false
        try {
            val jsonArray = JSONArray(dataStr)
            val restored = mutableListOf<GeneratedQuestion>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val q = obj.getString("q")
                val optsArray = obj.getJSONArray("opts")
                val opts = mutableListOf<String>()
                for (j in 0 until optsArray.length()) {
                    opts.add(optsArray.getString(j))
                }
                val ans = obj.getInt("ans")
                restored.add(GeneratedQuestion(q, opts, ans))
            }

            if (restored.isNotEmpty()) {
                quizList = restored
                currentQuizIndex = prefs.getInt("saved_current_index", 0)
                currentScore = prefs.getInt("saved_score", 0)
                totalAttempts = prefs.getInt("saved_attempts", 0)
                quizTimerMinutes = prefs.getInt("saved_timer_minutes", 0)
                quizStartedAtMs = prefs.getLong("saved_quiz_started_at", 0L)
                deadlineEpochMs = prefs.getLong("saved_deadline_epoch", 0L)
                focusLossCount = prefs.getInt("saved_focus_loss_count", 0)

                sessionResults.clear()
                val resultsStr = prefs.getString("saved_session_results", null)
                if (resultsStr != null) {
                    try {
                        val rArr = JSONArray(resultsStr)
                        for (i in 0 until rArr.length()) {
                            val rObj = rArr.getJSONObject(i)
                            val optList = mutableListOf<String>()
                            val optArr = rObj.optJSONArray("options")
                            if (optArr != null) {
                                for (j in 0 until optArr.length()) {
                                    optList.add(optArr.getString(j))
                                }
                            }
                            sessionResults.add(hashMapOf(
                                "question" to rObj.optString("question", ""),
                                "targetWord" to rObj.optString("targetWord", ""),
                                "correctAnswer" to rObj.optString("correctAnswer", ""),
                                "userAnswer" to rObj.optString("userAnswer", ""),
                                "isCorrect" to rObj.optBoolean("isCorrect", false),
                                "options" to optList,
                                "mechanic" to rObj.optString("mechanic", "READING_COMPREHENSION"),
                                "explanation" to rObj.optString("explanation", "")
                            ))
                        }
                    } catch (_: Exception) {}
                }

                findViewById<View>(R.id.options_container).visibility = View.VISIBLE
                findViewById<Button>(R.id.btn_restart).setOnClickListener { finish() }
                showCurrentQuestion()
                if (quizTimerMinutes > 0) startOrResumeMaterialTimer()
                GabAIUtils.showSnackbar(this, "Resumed saved quiz session! 📖")
                return true
            }
        } catch (_: Exception) {}
        return false
    }

    private fun clearSavedSession() {
        getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun checkIfAlreadyPassed() {
        val userId = auth.currentUser?.uid ?: return finish()

        db.collection("users").document(userId).collection("quiz_history")
            .whereEqualTo("materialId", materialId)
            .get()
            .addOnSuccessListener { docs ->
                val passedDoc = docs.documents.find { it.getBoolean("isPassed") == true }

                if (passedDoc != null) {
                    val score = passedDoc.getLong("finalScore")?.toInt() ?: 0
                    val attempts = passedDoc.getLong("totalQuestions")?.toInt()
                        ?: passedDoc.getLong("totalAttempts")?.toInt()
                        ?: 0
                    showAlreadyPassedScreen(score, maxOf(attempts, score))
                } else {
                    if (!restoreSavedSession()) {
                        loadQuizFromFirestore()
                    }
                }
            }
            .addOnFailureListener {
                if (!restoreSavedSession()) {
                    loadQuizFromFirestore()
                }
            }
    }

    private fun showAlreadyPassedScreen(score: Int, attempts: Int) {
        clearSavedSession()
        findViewById<View>(R.id.options_container).visibility = View.GONE
        val resultView = findViewById<View>(R.id.result_view)
        resultView.visibility = View.VISIBLE

        findViewById<TextView>(R.id.final_score_text).apply {
            visibility = View.VISIBLE
            text = "✨ Quiz Already Mastered! ✨\nPrevious Score: $score / $attempts\nYou have satisfied this lesson's requirements."
            setTextColor(Color.parseColor("#059669"))
        }

        findViewById<Button>(R.id.btn_restart).apply {
            text = "Back to Home"
            setOnClickListener {
                navigateBackToHome()
            }
        }
    }

    private fun navigateBackToHome() {
        try {
            val intentHide = Intent(this, FloatingControlService::class.java).apply {
                action = "ACTION_HIDE"
            }
            startService(intentHide)
        } catch (_: Exception) {}
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(intent)
        finish()
    }

    private fun loadQuizFromFirestore() {
        findViewById<TextView>(R.id.question_text).text = "Loading reading quiz..."
        db.collection("library_materials").document(materialId).get()
            .addOnSuccessListener { doc ->
                val jsonStr = doc.getString("quiz_pool_json") ?: "[]"
                val maxItems = doc.getLong("quiz_max_items")?.toInt() ?: 5
                quizTimerMinutes = (doc.getLong("quiz_timer_minutes") ?: doc.getLong("timerMinutes") ?: 0L).toInt().coerceIn(0, 120)

                try {
                    val jsonArray = JSONArray(jsonStr)
                    val allQuestions = mutableListOf<GeneratedQuestion>()

                    for (i in 0 until jsonArray.length()) {
                        val obj = jsonArray.getJSONObject(i)
                        val q = obj.optString("q", "").trim()
                        if (q.isBlank()) continue
                        val opts = obj.optJSONArray("options") ?: JSONArray()
                        val optList = mutableListOf<String>()
                        for (j in 0 until opts.length()) {
                            val optText = opts.optString(j, "").trim()
                            if (optText.isNotBlank()) {
                                optList.add(optText)
                            }
                        }
                        if (optList.size < 2) continue

                        val ans = obj.optInt("ans", 0).coerceIn(0, optList.size - 1)
                        val correctText = optList[ans]
                        val shuffledOpts = optList.shuffled()
                        val newAns = shuffledOpts.indexOf(correctText).coerceAtLeast(0)

                        allQuestions.add(GeneratedQuestion(q, shuffledOpts, newAns))
                    }

                    quizList = allQuestions.shuffled().take(maxItems).toMutableList()

                    if (quizList.isNotEmpty()) {
                        quizStartedAtMs = System.currentTimeMillis()
                        if (quizTimerMinutes > 0) {
                            deadlineEpochMs = quizStartedAtMs + (quizTimerMinutes * 60_000L)
                        }
                        findViewById<View>(R.id.options_container).visibility = View.VISIBLE
                        findViewById<Button>(R.id.btn_restart).setOnClickListener { finish() }
                        showCurrentQuestion()
                        if (quizTimerMinutes > 0) startOrResumeMaterialTimer()
                    } else throw Exception("Empty Quiz Pool")

                } catch (e: Exception) {
                    val resultView = findViewById<View>(R.id.result_view)
                    val btnRestart = findViewById<Button>(R.id.btn_restart)
                    val scoreText = findViewById<TextView>(R.id.final_score_text)

                    scoreText.visibility = View.VISIBLE
                    scoreText.text = "Error loading quiz data (${e.localizedMessage ?: "network issue"})."
                    btnRestart.text = "Retry"
                    btnRestart.setOnClickListener {
                        resultView.visibility = View.GONE
                        loadQuizFromFirestore()
                    }
                    resultView.visibility = View.VISIBLE
                }
            }
    }

    private fun showCurrentQuestion() {
        if (currentQuizIndex >= quizList.size) {
            showFinalResults()
            return
        }

        val qData = quizList[currentQuizIndex]
        findViewById<TextView>(R.id.question_text).text = qData.question
        findViewById<TextView>(R.id.tv_question_badge)?.text = "READING COMPREHENSION 📖"
        findViewById<TextView>(R.id.tv_question_step_hint)?.text = "QUESTION ${currentQuizIndex + 1}"
        findViewById<TextView>(R.id.tv_progress_counter)?.text = "Question ${currentQuizIndex + 1} of ${quizList.size}"
        val pct = ((currentQuizIndex + 1) * 100) / quizList.size.coerceAtLeast(1)
        findViewById<TextView>(R.id.tv_progress_percent)?.text = "$pct%"
        findViewById<android.widget.ProgressBar>(R.id.progress_quiz)?.apply {
            max = quizList.size
            progress = currentQuizIndex + 1
        }

        findViewById<View>(R.id.card_explanation)?.visibility = View.GONE
        findViewById<View>(R.id.btn_next_question)?.visibility = View.GONE

        val buttons = listOf(
            findViewById<MaterialButton>(R.id.btn_choice1),
            findViewById<MaterialButton>(R.id.btn_choice2),
            findViewById<MaterialButton>(R.id.btn_choice3),
            findViewById<MaterialButton>(R.id.btn_choice4)
        )

        for (i in buttons.indices) {
            val btn = buttons[i]
            if (i < qData.options.size) {
                btn.visibility = View.VISIBLE
                btn.isEnabled = true
                val letter = ('A' + i)
                btn.text = "$letter)  ${qData.options[i]}"
                btn.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
                btn.strokeColor = ColorStateList.valueOf(Color.parseColor("#EDF2F7"))
                btn.setTextColor(Color.parseColor("#161D1F"))
                btn.setOnClickListener {
                    GabAIUtils.performHaptic(it, HapticFeedbackConstants.CLOCK_TICK)
                    checkAnswer(i, qData)
                }
            } else {
                btn.visibility = View.GONE
            }
        }
    }

    private fun checkAnswer(selectedIndex: Int, qData: GeneratedQuestion) {
        val buttons = listOf(
            findViewById<MaterialButton>(R.id.btn_choice1),
            findViewById<MaterialButton>(R.id.btn_choice2),
            findViewById<MaterialButton>(R.id.btn_choice3),
            findViewById<MaterialButton>(R.id.btn_choice4)
        )

        // Lock all buttons immediately to prevent multi-tapping
        buttons.forEach { it.isEnabled = false }

        totalAttempts++
        val isCorrect = (selectedIndex == qData.correctIndex)
        val selectedText = qData.options.getOrElse(selectedIndex) { "" }
        val correctText = qData.options.getOrElse(qData.correctIndex) { "" }

        if (isCorrect) {
            currentScore++
            GabAIUtils.performHaptic(buttons.getOrNull(selectedIndex) ?: findViewById(R.id.quiz_root), HapticFeedbackConstants.CONFIRM)
            if (selectedIndex in buttons.indices) {
                val chosenBtn = buttons[selectedIndex]
                chosenBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))
                chosenBtn.strokeColor = ColorStateList.valueOf(Color.parseColor("#00B894"))
                chosenBtn.setTextColor(Color.parseColor("#065F46"))
            }
        } else {
            GabAIUtils.performHaptic(buttons.getOrNull(selectedIndex) ?: findViewById(R.id.quiz_root), HapticFeedbackConstants.REJECT)
            if (selectedIndex in buttons.indices) {
                val chosenBtn = buttons[selectedIndex]
                chosenBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF2F2"))
                chosenBtn.strokeColor = ColorStateList.valueOf(Color.parseColor("#EF4444"))
                chosenBtn.setTextColor(Color.parseColor("#991B1B"))
            }
            if (qData.correctIndex in buttons.indices) {
                val correctBtn = buttons[qData.correctIndex]
                correctBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))
                correctBtn.strokeColor = ColorStateList.valueOf(Color.parseColor("#00B894"))
                correctBtn.setTextColor(Color.parseColor("#065F46"))
            }
        }

        sessionResults.add(hashMapOf(
            "question" to qData.question,
            "targetWord" to correctText,
            "correctAnswer" to correctText,
            "userAnswer" to selectedText,
            "isCorrect" to isCorrect,
            "options" to qData.options,
            "mechanic" to "READING_COMPREHENSION",
            "explanation" to "Correct answer: $correctText"
        ))

        saveCurrentSession()

        // Reveal Educational Explanation and Next Question button
        val cardExplanation = findViewById<View>(R.id.card_explanation)
        val tvExplanation = findViewById<TextView>(R.id.tv_explanation)
        val btnNextQuestion = findViewById<MaterialButton>(R.id.btn_next_question)

        tvExplanation?.text = if (isCorrect) {
            "Excellent comprehension! \"$correctText\" accurately reflects the reading material."
        } else {
            "Review: The correct answer is \"$correctText\"."
        }
        cardExplanation?.visibility = View.VISIBLE

        btnNextQuestion?.apply {
            visibility = View.VISIBLE
            text = if (currentQuizIndex + 1 >= quizList.size) "Complete Reading Quiz 🏆" else "Next Question ➔"
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (currentQuizIndex + 1 >= quizList.size) "#00B894" else "#6C5CE7"))
            setOnClickListener {
                GabAIUtils.performHaptic(it, HapticFeedbackConstants.CLOCK_TICK)
                currentQuizIndex++
                saveCurrentSession()
                showCurrentQuestion()
            }
        }
    }

    private fun showFinalResults(timedOut: Boolean = false) {
        if (isFinalized) return
        isFinalized = true
        countDownTimer?.cancel()
        countDownTimer = null
        findViewById<View>(R.id.chip_material_timer_container)?.visibility = View.GONE
        clearSavedSession()
        val isPassed = currentScore >= (quizList.size / 2.0)
        val nowMs = System.currentTimeMillis()
        val elapsedMs = if (quizStartedAtMs > 0L) (nowMs - quizStartedAtMs).coerceAtLeast(1_000L) else 0L

        // 🟢 PREVENT REPEAT XP FARMING EXPLOIT:
        // First mastery awards full 30 XP. Repeat reviews award +5 Review XP.
        val progressPrefs = getSharedPreferences("gabai_material_progress", android.content.Context.MODE_PRIVATE)
        val progressKey = "mastered_${materialId}_${auth.currentUser?.uid ?: ""}"
        val isFirstMastery = !progressPrefs.getBoolean(progressKey, false)

        val xpEarned = if (isPassed) {
            if (isFirstMastery) 30 else 5
        } else 0

        if (isPassed) {
            progressPrefs.edit().putBoolean(progressKey, true).apply()
            if (XPManager.canEarnXP(this)) {
                XPManager.addXP(this, xpEarned)
            }
            QuestManager.addProgress(this, QuestManager.QUEST_QUIZ)
        }

        val userId = auth.currentUser?.uid
        if (userId != null && (sessionResults.isNotEmpty() || timedOut)) {
            val historyData = hashMapOf(
                "quizType" to "material",
                "materialId" to materialId,
                "isPassed" to isPassed,
                "timestamp" to nowMs,
                "finalScore" to currentScore,
                "totalAttempts" to totalAttempts,
                "totalQuestions" to quizList.size,
                "timerMinutes" to quizTimerMinutes,
                "elapsedTimeMillis" to elapsedMs,
                "timedOut" to timedOut,
                "focusLossCount" to focusLossCount,
                "xpEarned" to xpEarned,
                "isFirstMastery" to isFirstMastery,
                "items" to sessionResults
            )
            db.collection("users").document(userId).collection("quiz_history").add(historyData)
        }

        findViewById<View>(R.id.options_container).visibility = View.GONE
        findViewById<View>(R.id.card_explanation)?.visibility = View.GONE
        findViewById<View>(R.id.btn_next_question)?.visibility = View.GONE

        val resultView = findViewById<View>(R.id.result_view)
        val layoutXpSummary = findViewById<View>(R.id.layout_xp_summary)
        val tvXpTotal = findViewById<TextView>(R.id.tv_xp_total)
        val tvXpDetails = findViewById<TextView>(R.id.tv_xp_details)

        if (isPassed) {
            layoutXpSummary?.visibility = View.VISIBLE
            tvXpTotal?.text = "+$xpEarned XP"
            tvXpDetails?.text = if (isFirstMastery) "Reading Comprehension Mastered: +$xpEarned XP" else "Reading Review Revision: +$xpEarned XP"
        } else {
            layoutXpSummary?.visibility = View.GONE
        }

        findViewById<TextView>(R.id.final_score_text).apply {
            visibility = View.VISIBLE
            val totalQ = quizList.size.coerceAtLeast(1)
            val timeNote = if (timedOut) "\n⏱️ Time expired — answers auto-submitted." else if (elapsedMs > 0L && quizTimerMinutes > 0) "\n⏱️ Completed in ${AssessmentTimerHelper.formatElapsedDuration(elapsedMs)}" else ""
            if (isPassed) {
                text = "Quiz Passed! 🎉\nYou scored $currentScore / $totalQ$timeNote"
                setTextColor(Color.parseColor("#059669"))
            } else {
                text = "Quiz Failed. ❌\nYou scored $currentScore / $totalQ.\nYou must score at least 50% to pass.$timeNote"
                setTextColor(Color.parseColor("#EF4444"))
            }
        }

        findViewById<Button>(R.id.btn_restart).apply {
            text = if (isPassed) "Back to Home" else "Retry Quiz"
            setOnClickListener {
                if (isPassed) {
                    navigateBackToHome()
                } else {
                    val retryIntent = intent
                    finish()
                    startActivity(retryIntent)
                }
            }
        }

        resultView.visibility = View.VISIBLE
    }
}