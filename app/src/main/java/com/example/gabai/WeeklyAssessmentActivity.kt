package com.example.gabai

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class WeeklyAssessmentActivity : AppCompatActivity() {

    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private var assessmentId = ""
    private var assessmentTitle = "Weekly Assessment"
    private var subjectName = "Subject"
    private var classId = ""
    private var className = ""
    private var schoolId = ""
    private var studentFullName = "Student"
    private var readingPassage = ""

    private val questions = mutableListOf<AssessmentQuestion>()
    private var currentIndex = 0
    private var studentAnswers = IntArray(0)
    private var hasFinishedReading = false
    private var isTeacherRedirected = false
    private var isSubmitted = false

    // Wall-Clock Timer & Anti-Cheating Telemetry
    private var timerMinutes = 0
    private var quizStartedAtMs = 0L
    private var deadlineEpochMs = 0L
    private var focusLossCount = 0
    private var pendingFocusLossNotice = false
    private var lastUrgencyAlert: AssessmentTimerHelper.TimerUrgency = AssessmentTimerHelper.TimerUrgency.NORMAL
    private var countDownTimer: CountDownTimer? = null

    // Stage 1 Passage Reading Stopwatch
    private var readingStartTimeMillis = 0L
    private var passageReadingSecs = 0L
    private var readingSpeedWpm = 0
    private val readingTimerHandler = Handler(Looper.getMainLooper())
    private var readingTimerRunnable: Runnable? = null

    private val prefName: String
        get() = "weekly_assessment_session_${assessmentId}_${auth.currentUser?.uid ?: ""}"

    data class AssessmentQuestion(
        val q: String,
        val options: List<String>,
        val ans: Int,
        val explanation: String
    )

    private lateinit var layoutPassageReading: View
    private lateinit var layoutRunner: View
    private lateinit var layoutResults: View

    private lateinit var tvPassageWordCount: TextView
    private lateinit var tvPassageReadingTitle: TextView
    private lateinit var tvPassageReadingBody: TextView
    private lateinit var btnDoneReadingWeekly: Button

    private lateinit var cardInlinePassage: View
    private lateinit var tvInlinePassageBody: TextView
    private lateinit var btnCloseInlinePassage: View
    private lateinit var tvBtnReadPassageLabel: TextView

    private lateinit var tvProgressCounter: TextView
    private lateinit var tvProgressPercent: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvQuestionBadge: TextView
    private lateinit var tvQuestionText: TextView

    private val optCards = mutableListOf<MaterialCardView>()
    private val optBadges = mutableListOf<TextView>()
    private val optTexts = mutableListOf<TextView>()

    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button

    private fun redirectTeacherToEditor() {
        if (isTeacherRedirected) return
        isTeacherRedirected = true
        val editorIntent = Intent(this, QuizEditorActivity::class.java).apply {
            putExtra("IS_WEEKLY_ASSESSMENT", true)
            putExtra("ASSESSMENT_ID", assessmentId)
            if (classId.isNotEmpty()) putExtra("CLASS_ID", classId)
            if (className.isNotEmpty()) putExtra("CLASS_NAME", className)
            if (subjectName.isNotEmpty()) putExtra("SUBJECT_NAME", subjectName)
        }
        startActivity(editorIntent)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GabAIUtils.applyHardwareMaxRefreshRate(this)
        setContentView(R.layout.activity_weekly_assessment)

        assessmentId = intent.getStringExtra("ASSESSMENT_ID") ?: return finish()

        // Strict Teacher Role Guard: Teachers should never take or submit student Weekly Assessments
        val gabaiPrefs = getSharedPreferences("GabAI_Prefs", Context.MODE_PRIVATE)
        val cachedRole = (gabaiPrefs.getString("cached_user_role", null) ?: gabaiPrefs.getString("user_role", ""))?.lowercase() ?: ""
        if (cachedRole == "teacher") {
            redirectTeacherToEditor()
            return
        }

        // Exit protection for hardware back button / gesture
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                confirmExit()
            }
        })

        // Bind header
        findViewById<ImageButton>(R.id.btn_close_assessment).setOnClickListener {
            confirmExit()
        }

        findViewById<View>(R.id.btn_open_palette)?.setOnClickListener {
            showQuestionPaletteDialog()
        }

        layoutPassageReading = findViewById(R.id.layout_passage_reading)
        layoutRunner = findViewById(R.id.layout_quiz_runner)
        layoutResults = findViewById(R.id.layout_quiz_results)

        tvPassageWordCount = findViewById(R.id.tv_passage_word_count)
        tvPassageReadingTitle = findViewById(R.id.tv_passage_reading_title)
        tvPassageReadingBody = findViewById(R.id.tv_passage_reading_body)
        btnDoneReadingWeekly = findViewById(R.id.btn_done_reading_weekly)

        cardInlinePassage = findViewById(R.id.card_inline_passage)
        tvInlinePassageBody = findViewById(R.id.tv_inline_passage_body)
        btnCloseInlinePassage = findViewById(R.id.btn_close_inline_passage)
        tvBtnReadPassageLabel = findViewById(R.id.tv_btn_read_passage_label)

        btnDoneReadingWeekly.setOnClickListener {
            GabAIUtils.performHaptic(it)
            if (readingStartTimeMillis > 0L) {
                val elapsedSecs = ((System.currentTimeMillis() - readingStartTimeMillis) / 1000L).coerceAtLeast(1L)
                if (timerMinutes > 0 && elapsedSecs < AssessmentTimerHelper.MIN_READING_GUARDRAIL_SECS) {
                    GabAIUtils.showSnackbar(this, "Please take a moment to read the passage carefully before starting.")
                    return@setOnClickListener
                }
                passageReadingSecs = elapsedSecs
                val wc = readingPassage.split(Regex("\\s+")).count { token -> token.isNotBlank() }
                readingSpeedWpm = AssessmentTimerHelper.calculateWpm(wc, passageReadingSecs)
            }
            stopReadingStopwatch()
            hasFinishedReading = true
            if (quizStartedAtMs == 0L) quizStartedAtMs = System.currentTimeMillis()
            if (timerMinutes > 0 && deadlineEpochMs == 0L) {
                deadlineEpochMs = System.currentTimeMillis() + (timerMinutes * 60_000L)
            }
            saveCurrentSession()
            layoutPassageReading.visibility = View.GONE
            layoutRunner.visibility = View.VISIBLE
            layoutResults.visibility = View.GONE
            displayCurrentQuestion()
            if (timerMinutes > 0) startOrResumeWallClockTimer()
        }

        btnCloseInlinePassage.setOnClickListener {
            GabAIUtils.performHaptic(it)
            cardInlinePassage.visibility = View.GONE
            tvBtnReadPassageLabel.text = "Read Passage"
        }

        tvProgressCounter = findViewById(R.id.tv_progress_counter)
        tvProgressPercent = findViewById(R.id.tv_progress_percent)
        progressBar = findViewById(R.id.progress_quiz)
        tvQuestionBadge = findViewById(R.id.tv_question_badge)
        tvQuestionText = findViewById(R.id.tv_question_text)

        optCards.add(findViewById(R.id.card_opt_0))
        optCards.add(findViewById(R.id.card_opt_1))
        optCards.add(findViewById(R.id.card_opt_2))
        optCards.add(findViewById(R.id.card_opt_3))

        optBadges.add(findViewById(R.id.badge_opt_0))
        optBadges.add(findViewById(R.id.badge_opt_1))
        optBadges.add(findViewById(R.id.badge_opt_2))
        optBadges.add(findViewById(R.id.badge_opt_3))

        optTexts.add(findViewById(R.id.tv_opt_0))
        optTexts.add(findViewById(R.id.tv_opt_1))
        optTexts.add(findViewById(R.id.tv_opt_2))
        optTexts.add(findViewById(R.id.tv_opt_3))

        for (i in 0..3) {
            optCards[i].setOnClickListener {
                selectOption(i)
            }
        }

        btnPrev = findViewById(R.id.btn_prev_question)
        btnNext = findViewById(R.id.btn_next_question)

        btnPrev.setOnClickListener {
            if (currentIndex > 0) {
                currentIndex--
                displayCurrentQuestion()
            }
        }

        btnNext.setOnClickListener {
            if (studentAnswers.isNotEmpty() && studentAnswers[currentIndex] == -1) {
                GabAIUtils.showSnackbar(this, "Please select an answer to continue.")
                return@setOnClickListener
            }

            if (currentIndex < questions.size - 1) {
                currentIndex++
                displayCurrentQuestion()
            } else {
                confirmSubmit()
            }
        }

        findViewById<Button>(R.id.btn_finish_assessment).setOnClickListener {
            finish()
        }

        loadStudentInfo()
        loadAssessmentData()
    }

    override fun onResume() {
        super.onResume()
        if (timerMinutes > 0 && !isSubmitted && layoutRunner.visibility == View.VISIBLE && deadlineEpochMs > 0L) {
            startOrResumeWallClockTimer()
            if (pendingFocusLossNotice) {
                pendingFocusLossNotice = false
                GabAIUtils.showSnackbar(
                    this,
                    "⚠️ App switch #$focusLossCount recorded. Stay inside GabAI during timed assessments."
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentSession()
    }

    override fun onStop() {
        super.onStop()
        val isActivelyTakingTimed = timerMinutes > 0 &&
            !isSubmitted &&
            !isFinishing &&
            !isChangingConfigurations &&
            layoutResults.visibility != View.VISIBLE &&
            (layoutRunner.visibility == View.VISIBLE || layoutPassageReading.visibility == View.VISIBLE)
        if (isActivelyTakingTimed) {
            focusLossCount++
            pendingFocusLossNotice = true
        }
        saveCurrentSession()
    }

    override fun onDestroy() {
        super.onDestroy()
        countDownTimer?.cancel()
        countDownTimer = null
        stopReadingStopwatch()
    }

    private fun startReadingStopwatch() {
        val tvReadTimer = findViewById<TextView>(R.id.tv_weekly_reading_timer)
        if (readingStartTimeMillis == 0L) {
            readingStartTimeMillis = System.currentTimeMillis()
        }
        tvReadTimer?.visibility = View.VISIBLE
        stopReadingStopwatch()
        readingTimerRunnable = object : Runnable {
            override fun run() {
                val elapsedSecs = ((System.currentTimeMillis() - readingStartTimeMillis) / 1000L).coerceAtLeast(0L)
                val m = elapsedSecs / 60L
                val s = elapsedSecs % 60L
                tvReadTimer?.text = String.format(Locale.US, "⏱️ %02d:%02d", m, s)
                readingTimerHandler.postDelayed(this, 1000L)
            }
        }
        readingTimerHandler.post(readingTimerRunnable!!)
    }

    private fun stopReadingStopwatch() {
        readingTimerRunnable?.let { readingTimerHandler.removeCallbacks(it) }
        readingTimerRunnable = null
    }

    private fun startOrResumeWallClockTimer() {
        if (timerMinutes <= 0 || isSubmitted) return
        val chipContainer = findViewById<View>(R.id.chip_weekly_timer_container)
        val tvCountdown = findViewById<TextView>(R.id.tv_weekly_timer_countdown)
        chipContainer?.visibility = View.VISIBLE

        if (quizStartedAtMs == 0L) quizStartedAtMs = System.currentTimeMillis()
        if (deadlineEpochMs == 0L) {
            deadlineEpochMs = System.currentTimeMillis() + (timerMinutes * 60_000L)
            saveCurrentSession()
        }

        val initialRemaining = AssessmentTimerHelper.computeRemainingMs(deadlineEpochMs, System.currentTimeMillis())
        if (initialRemaining <= 0L) {
            updateTimerUi(0L, chipContainer, tvCountdown)
            handleTimeExpired()
            return
        }

        countDownTimer?.cancel()
        updateTimerUi(initialRemaining, chipContainer, tvCountdown)
        countDownTimer = object : CountDownTimer(initialRemaining, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val wallRemaining = AssessmentTimerHelper.computeRemainingMs(deadlineEpochMs, System.currentTimeMillis())
                updateTimerUi(wallRemaining, chipContainer, tvCountdown)
                if (wallRemaining <= 0L) {
                    cancel()
                    handleTimeExpired()
                }
            }

            override fun onFinish() {
                updateTimerUi(0L, chipContainer, tvCountdown)
                handleTimeExpired()
            }
        }.start()
    }

    private fun updateTimerUi(remainingMs: Long, chipContainer: View?, tvCountdown: TextView?) {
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
                    GabAIUtils.performHaptic(chipContainer, HapticFeedbackConstants.CLOCK_TICK)
                    GabAIUtils.showSnackbar(this, "⚠️ Less than 3 minutes remaining!")
                }
            }
            AssessmentTimerHelper.TimerUrgency.CRITICAL,
            AssessmentTimerHelper.TimerUrgency.EXPIRED -> {
                chipContainer?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                tvCountdown?.setTextColor(Color.parseColor("#DC2626"))
                if (lastUrgencyAlert != AssessmentTimerHelper.TimerUrgency.CRITICAL && lastUrgencyAlert != AssessmentTimerHelper.TimerUrgency.EXPIRED) {
                    lastUrgencyAlert = urgency
                    GabAIUtils.performHaptic(chipContainer, HapticFeedbackConstants.REJECT)
                    if (urgency == AssessmentTimerHelper.TimerUrgency.CRITICAL) {
                        GabAIUtils.showSnackbar(this, "🚨 Less than 1 minute left! Auto-submits at 00:00.")
                    }
                }
            }
        }
    }

    private fun handleTimeExpired() {
        if (isSubmitted || isFinishing || isDestroyed) return
        countDownTimer?.cancel()
        countDownTimer = null
        GabAIUtils.showSnackbar(this, "⏱️ Time's up! Submitting your recorded answers now...")
        submitAssessment(isTimedOut = true)
    }

    private fun saveCurrentSession() {
        if (assessmentId.isEmpty() || questions.isEmpty() || isSubmitted || layoutResults.visibility == View.VISIBLE) return
        try {
            val prefs = getSharedPreferences(prefName, Context.MODE_PRIVATE)
            val jsonArray = JSONArray()
            for (q in questions) {
                val obj = JSONObject()
                obj.put("q", q.q)
                val optsArray = JSONArray()
                q.options.forEach { optsArray.put(it) }
                obj.put("opts", optsArray)
                obj.put("ans", q.ans)
                obj.put("exp", q.explanation)
                jsonArray.put(obj)
            }
            val answersArray = JSONArray()
            studentAnswers.forEach { answersArray.put(it) }

            prefs.edit()
                .putBoolean("has_saved_session", true)
                .putString("saved_questions", jsonArray.toString())
                .putString("saved_answers", answersArray.toString())
                .putInt("saved_current_index", currentIndex)
                .putBoolean("saved_has_finished_reading", hasFinishedReading)
                .putLong("saved_quiz_started_at", quizStartedAtMs)
                .putLong("saved_deadline_epoch", deadlineEpochMs)
                .putInt("saved_focus_loss_count", focusLossCount)
                .putLong("saved_passage_reading_secs", passageReadingSecs)
                .putInt("saved_reading_wpm", readingSpeedWpm)
                .apply()
        } catch (_: Exception) {}
    }

    private fun restoreSavedSession(): Boolean {
        if (assessmentId.isEmpty()) return false
        try {
            val prefs = getSharedPreferences(prefName, Context.MODE_PRIVATE)
            if (!prefs.getBoolean("has_saved_session", false)) return false
            val qStr = prefs.getString("saved_questions", null) ?: return false
            val aStr = prefs.getString("saved_answers", null) ?: return false

            val qArr = JSONArray(qStr)
            val aArr = JSONArray(aStr)
            val restoredQuestions = mutableListOf<AssessmentQuestion>()
            for (i in 0 until qArr.length()) {
                val obj = qArr.getJSONObject(i)
                val q = obj.getString("q")
                val optsArr = obj.getJSONArray("opts")
                val opts = mutableListOf<String>()
                for (j in 0 until optsArr.length()) {
                    opts.add(optsArr.getString(j))
                }
                val ans = obj.getInt("ans")
                val exp = obj.optString("exp", "")
                restoredQuestions.add(AssessmentQuestion(q, opts, ans, exp))
            }

            if (restoredQuestions.isNotEmpty()) {
                questions.clear()
                questions.addAll(restoredQuestions)
                studentAnswers = IntArray(restoredQuestions.size) { idx ->
                    if (idx < aArr.length()) aArr.getInt(idx) else -1
                }
                currentIndex = prefs.getInt("saved_current_index", 0).coerceIn(0, restoredQuestions.size - 1)
                hasFinishedReading = prefs.getBoolean("saved_has_finished_reading", false) || studentAnswers.any { it != -1 }
                quizStartedAtMs = prefs.getLong("saved_quiz_started_at", 0L)
                deadlineEpochMs = prefs.getLong("saved_deadline_epoch", 0L)
                focusLossCount = prefs.getInt("saved_focus_loss_count", 0)
                passageReadingSecs = prefs.getLong("saved_passage_reading_secs", 0L)
                readingSpeedWpm = prefs.getInt("saved_reading_wpm", 0)
                progressBar.max = questions.size
                return true
            }
        } catch (_: Exception) {}
        return false
    }

    private fun clearSavedSession() {
        try {
            getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().apply()
        } catch (_: Exception) {}
    }

    private fun loadStudentInfo() {
        val uid = auth.currentUser?.uid ?: return
        db.collection("users").document(uid).get().addOnSuccessListener { doc ->
            val role = doc.getString("role")?.lowercase() ?: ""
            if (role == "teacher") {
                redirectTeacherToEditor()
                return@addOnSuccessListener
            }
            val first = doc.getString("firstName") ?: ""
            val last = doc.getString("lastName") ?: ""
            if (first.isNotEmpty() || last.isNotEmpty()) {
                studentFullName = "$first $last".trim()
            }
        }
    }

    private fun loadAssessmentData() {
        GabAIUtils.showGlobalLoading(this, "Loading assessment...")

        db.collection("weekly_assessments").document(assessmentId).get()
            .addOnSuccessListener { doc ->
                GabAIUtils.hideGlobalLoading(this)
                if (!doc.exists()) {
                    GabAIUtils.showSnackbar(this, "Assessment not found.")
                    finish()
                    return@addOnSuccessListener
                }

                assessmentTitle = doc.getString("title") ?: "Weekly Assessment"
                subjectName = doc.getString("subjectName") ?: "Subject"
                classId = doc.getString("classId") ?: ""
                className = doc.getString("className") ?: ""
                schoolId = doc.getString("schoolId") ?: ""
                readingPassage = doc.getString("passage")?.trim() ?: ""
                timerMinutes = (doc.getLong("timerMinutes") ?: doc.getLong("durationMinutes") ?: 0L).toInt().coerceIn(0, 120)

                val ownerTeacherId = doc.getString("teacherId") ?: ""
                if (ownerTeacherId.isNotEmpty() && ownerTeacherId == auth.currentUser?.uid) {
                    redirectTeacherToEditor()
                    return@addOnSuccessListener
                }

                findViewById<TextView>(R.id.tv_header_title).text = assessmentTitle
                findViewById<TextView>(R.id.tv_header_subject).text = if (timerMinutes > 0) {
                    "${subjectName.uppercase()} • ⏱️ $timerMinutes MIN"
                } else {
                    subjectName.uppercase()
                }

                val timedNotice = findViewById<TextView>(R.id.tv_weekly_timed_notice)
                if (timerMinutes > 0) {
                    timedNotice?.visibility = View.VISIBLE
                    timedNotice?.text = "⏱️ Timed Assessment ($timerMinutes min limit) • Timer runs in real time once questions start and auto-submits at 00:00. Leaving the app is logged."
                } else {
                    timedNotice?.visibility = View.GONE
                }

                val btnPassage = findViewById<View>(R.id.btn_read_passage)
                if (readingPassage.isNotBlank()) {
                    val wordCount = readingPassage.split("\\s+".toRegex()).count { it.isNotEmpty() }
                    tvPassageWordCount.text = "$wordCount words"
                    tvPassageReadingTitle.text = assessmentTitle
                    tvPassageReadingBody.text = readingPassage
                    tvInlinePassageBody.text = readingPassage

                    btnPassage?.visibility = View.VISIBLE
                    btnPassage?.setOnClickListener {
                        GabAIUtils.performHaptic(it)
                        val isCurrentlyVisible = cardInlinePassage.visibility == View.VISIBLE
                        cardInlinePassage.visibility = if (isCurrentlyVisible) View.GONE else View.VISIBLE
                        tvBtnReadPassageLabel.text = if (isCurrentlyVisible) "Read Passage" else "Hide Passage"
                    }
                } else {
                    btnPassage?.visibility = View.GONE
                    cardInlinePassage.visibility = View.GONE
                }

                val quizJson = doc.getString("quiz_pool_json") ?: "[]"
                val hasRestored = restoreSavedSession()
                if (!hasRestored) {
                    parseQuestions(quizJson)
                    if (questions.isEmpty()) {
                        GabAIUtils.showSnackbar(this, "No questions found in this assessment.")
                        finish()
                        return@addOnSuccessListener
                    }
                    studentAnswers = IntArray(questions.size) { -1 }
                    hasFinishedReading = readingPassage.isBlank()
                }
                progressBar.max = questions.size

                checkExistingSubmission()
            }
            .addOnFailureListener { e ->
                GabAIUtils.hideGlobalLoading(this)
                GabAIUtils.showSnackbar(this, "Error loading assessment: ${e.message}")
                finish()
            }
    }

    private fun parseQuestions(jsonStr: String) {
        questions.clear()
        try {
            val jsonArray = JSONArray(jsonStr)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val q = obj.optString("q", "Question")
                val optsArr = obj.optJSONArray("options") ?: JSONArray()
                val optList = mutableListOf<String>()
                for (j in 0 until 4) {
                    optList.add(optsArr.optString(j, "Option ${j + 1}"))
                }
                val ans = obj.optInt("ans", 0)
                val exp = obj.optString("explanation", "Review the key learning objectives for this topic.")

                // Anti-cheating: Shuffle the 4 options and update the correct index accordingly
                val correctText = optList.getOrElse(ans) { optList.firstOrNull() ?: "" }
                val shuffledOpts = optList.shuffled()
                val newAns = shuffledOpts.indexOf(correctText).coerceAtLeast(0)

                questions.add(AssessmentQuestion(q, shuffledOpts, newAns, exp))
            }
            // Anti-cheating: Shuffle the question order for each student
            questions.shuffle()
        } catch (e: Exception) {
            // Fallback
        }

    }

    private fun checkExistingSubmission() {
        val uid = auth.currentUser?.uid ?: return
        db.collection("assessment_submissions")
            .whereEqualTo("assessmentId", assessmentId)
            .whereEqualTo("studentUid", uid)
            .get()
            .addOnSuccessListener { snapshots ->
                if (!snapshots.isEmpty) {
                    clearSavedSession()
                    val submissionDoc = snapshots.documents[0]
                    val score = submissionDoc.getLong("score")?.toInt() ?: 0
                    val total = submissionDoc.getLong("totalQuestions")?.toInt() ?: questions.size
                    val percentage = submissionDoc.getLong("percentage")?.toInt() ?: ((score * 100) / total.coerceAtLeast(1))
                    val answersList = submissionDoc.get("answers") as? List<Map<String, Any>> ?: listOf()
                    val teacherRemark = submissionDoc.getString("teacherRemark") ?: ""
                    val elapsedMs = submissionDoc.getLong("elapsedTimeMillis") ?: 0L
                    val savedWpm = submissionDoc.getLong("readingSpeedWpm")?.toInt() ?: 0
                    val wasTimedOut = submissionDoc.getBoolean("timedOut") ?: false

                    showResultsView(score, total, percentage, answersList, teacherRemark, elapsedMs, savedWpm, wasTimedOut)
                } else {
                    showActivePhaseOrPassage()
                }
            }
            .addOnFailureListener {
                showActivePhaseOrPassage()
            }
    }

    private fun showActivePhaseOrPassage() {
        layoutResults.visibility = View.GONE
        if (readingPassage.isNotBlank() && !hasFinishedReading) {
            layoutPassageReading.visibility = View.VISIBLE
            layoutRunner.visibility = View.GONE
            findViewById<View>(R.id.chip_weekly_timer_container)?.visibility = View.GONE
            startReadingStopwatch()
        } else {
            layoutPassageReading.visibility = View.GONE
            layoutRunner.visibility = View.VISIBLE
            if (quizStartedAtMs == 0L) quizStartedAtMs = System.currentTimeMillis()
            displayCurrentQuestion()
            if (timerMinutes > 0) startOrResumeWallClockTimer()
        }
    }

    private fun displayCurrentQuestion() {
        if (currentIndex < 0 || currentIndex >= questions.size) return
        val question = questions[currentIndex]

        tvProgressCounter.text = "Question ${currentIndex + 1} of ${questions.size}"
        val pct = ((currentIndex + 1) * 100) / questions.size
        tvProgressPercent.text = "$pct%"
        progressBar.progress = currentIndex + 1

        tvQuestionBadge.text = "QUESTION ${currentIndex + 1}"
        tvQuestionText.text = question.q

        val selected = studentAnswers[currentIndex]

        for (i in 0..3) {
            optTexts[i].text = question.options.getOrElse(i) { "Option ${i + 1}" }
            if (selected == i) {
                optCards[i].setCardBackgroundColor(Color.parseColor("#F4F0FF"))
                optCards[i].strokeColor = Color.parseColor("#6C5CE7")
                optCards[i].strokeWidth = 4
                optBadges[i].setBackgroundColor(Color.parseColor("#6C5CE7"))
                optBadges[i].setTextColor(Color.WHITE)
            } else {
                optCards[i].setCardBackgroundColor(Color.WHITE)
                optCards[i].strokeColor = Color.parseColor("#EDF2F7")
                optCards[i].strokeWidth = 2
                optBadges[i].setBackgroundColor(Color.parseColor("#F1F5F9"))
                optBadges[i].setTextColor(Color.parseColor("#5341CD"))
            }
        }

        btnPrev.visibility = if (currentIndex == 0) View.INVISIBLE else View.VISIBLE
        if (currentIndex == questions.size - 1) {
            btnNext.text = "Submit Assessment ✓"
            btnNext.setBackgroundColor(Color.parseColor("#00B894"))
        } else {
            btnNext.text = "Next Question ➔"
            btnNext.setBackgroundColor(Color.parseColor("#6C5CE7"))
        }
    }

    private fun selectOption(optionIndex: Int) {
        studentAnswers[currentIndex] = optionIndex
        saveCurrentSession()
        displayCurrentQuestion()
    }

    private fun showQuestionPaletteDialog() {
        if (questions.isEmpty()) return
        val density = resources.displayMetrics.density
        val grid = GridLayout(this).apply {
            columnCount = 5
            alignmentMode = GridLayout.ALIGN_MARGINS
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
        }

        var dialog: android.app.Dialog? = null

        for (i in questions.indices) {
            val isCurrent = (i == currentIndex)
            val isAnswered = (studentAnswers.getOrElse(i) { -1 } != -1)

            val btn = TextView(this).apply {
                text = "${i + 1}"
                textSize = 14f
                gravity = android.view.Gravity.CENTER
                setTypeface(null, android.graphics.Typeface.BOLD)

                val sizePx = (46 * density).toInt()
                val params = GridLayout.LayoutParams().apply {
                    width = sizePx
                    height = sizePx
                    setMargins((6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
                }
                layoutParams = params

                when {
                    isCurrent -> {
                        setBackgroundResource(R.drawable.bg_tag_k12)
                        setTextColor(Color.parseColor("#5341CD"))
                    }
                    isAnswered -> {
                        setBackgroundColor(Color.parseColor("#5341CD"))
                        setTextColor(Color.WHITE)
                    }
                    else -> {
                        setBackgroundColor(Color.parseColor("#F1F5F9"))
                        setTextColor(Color.parseColor("#64748B"))
                    }
                }

                setOnClickListener {
                    GabAIUtils.performHaptic(it, android.view.HapticFeedbackConstants.CLOCK_TICK)
                    currentIndex = i
                    displayCurrentQuestion()
                    dialog?.dismiss()
                }
            }
            grid.addView(btn)
        }

        val scroll = ScrollView(this).apply {
            addView(grid)
        }

        dialog = GabAIDialogs.showCustomDialog(
            context = this,
            title = "Question Palette",
            subtitle = "Purple = Answered • Gray = Unanswered",
            customView = scroll,
            confirmText = null,
            cancelText = "Close",
            badgeIcon = "🔢"
        )
    }

    private fun confirmExit() {
        if (layoutResults.visibility == View.VISIBLE) {
            finish()
            return
        }

        val exitMsg = if (timerMinutes > 0) {
            "Your answers are saved, but the $timerMinutes-minute countdown keeps running in real time even if you exit!"
        } else {
            "Your assessment answers are safely preserved. You can resume anytime!"
        }

        GabAIDialogs.showConfirmDialog(
            context = this,
            title = "Exit Assessment?",
            message = exitMsg,
            confirmText = "Exit",
            cancelText = "Keep Going",
            isDestructive = true,
            badgeIcon = "📝",
            onConfirm = {
                saveCurrentSession()
                finish()
            }
        )
    }

    private fun confirmSubmit() {
        // Check if any unanswered
        val unanswered = studentAnswers.count { it == -1 }
        if (unanswered > 0) {
            GabAIDialogs.showConfirmDialog(
                context = this,
                title = "Unanswered Questions",
                message = "You have $unanswered unanswered question(s). Are you sure you want to submit?",
                confirmText = "Submit Anyway",
                cancelText = "Review Questions",
                isDestructive = false,
                badgeIcon = "⚠️",
                onConfirm = { submitAssessment() }
            )
        } else {
            GabAIDialogs.showConfirmDialog(
                context = this,
                title = "Submit Assessment?",
                message = "Are you ready to submit your answers? You will see your score and detailed educational explanations immediately.",
                confirmText = "Submit",
                cancelText = "Cancel",
                isDestructive = false,
                badgeIcon = "🚀",
                onConfirm = { submitAssessment() }
            )
        }
    }

    private fun submitAssessment(isTimedOut: Boolean = false) {
        if (isTeacherRedirected || isSubmitted) return
        val gabaiPrefs = getSharedPreferences("GabAI_Prefs", Context.MODE_PRIVATE)
        val cachedRole = (gabaiPrefs.getString("cached_user_role", null) ?: gabaiPrefs.getString("user_role", ""))?.lowercase() ?: ""
        if (cachedRole == "teacher") {
            redirectTeacherToEditor()
            return
        }

        val uid = auth.currentUser?.uid ?: return
        isSubmitted = true
        countDownTimer?.cancel()
        countDownTimer = null
        stopReadingStopwatch()
        GabAIUtils.showGlobalLoading(this, if (isTimedOut) "Time's up! Auto-submitting..." else "Calculating score and submitting...")

        var score = 0
        val submissionItems = mutableListOf<Map<String, Any>>()

        for (i in questions.indices) {
            val chosen = studentAnswers[i]
            val correctAns = questions[i].ans
            val isCorrect = (chosen == correctAns)
            if (isCorrect) score++

            val chosenText = if (chosen in 0 until questions[i].options.size) questions[i].options[chosen] else "Unanswered"
            val correctText = if (correctAns in 0 until questions[i].options.size) questions[i].options[correctAns] else ""

            submissionItems.add(
                mapOf(
                    "qIndex" to i,
                    "question" to questions[i].q,
                    "targetWord" to subjectName,
                    "selectedOption" to chosen,
                    "selectedText" to chosenText,
                    "userAnswer" to chosenText,
                    "correctOption" to correctAns,
                    "correctText" to correctText,
                    "correctAnswer" to correctText,
                    "isCorrect" to isCorrect,
                    "explanation" to questions[i].explanation,
                    "options" to questions[i].options,
                    "mechanic" to "WEEKLY_ASSESSMENT"
                )
            )
        }

        val total = questions.size
        val percentage = if (total > 0) (score * 100) / total else 0
        val isPassed = (percentage >= 50)
        val xpEarned = if (isPassed) 50 else 0
        val nowMs = System.currentTimeMillis()
        val elapsedMs = if (quizStartedAtMs > 0L) (nowMs - quizStartedAtMs).coerceAtLeast(1_000L) else 0L

        val studentGender = getSharedPreferences("GabAI_Prefs", Context.MODE_PRIVATE).getString("cached_user_gender", "unspecified") ?: "unspecified"
        // 1. Save to assessment_submissions (includes both studentId & studentUid for strict Firestore rule compliance)
        val submissionData = hashMapOf<String, Any>(
            "assessmentId" to assessmentId,
            "assessmentTitle" to assessmentTitle,
            "subjectName" to subjectName,
            "studentId" to uid,
            "studentUid" to uid,
            "studentName" to studentFullName,
            "studentGender" to studentGender,
            "classId" to classId,
            "className" to className,
            "schoolId" to schoolId,
            "score" to score,
            "totalQuestions" to total,
            "percentage" to percentage,
            "timerMinutes" to timerMinutes,
            "elapsedTimeMillis" to elapsedMs,
            "passageReadingTimeSeconds" to passageReadingSecs,
            "readingSpeedWpm" to readingSpeedWpm,
            "timedOut" to isTimedOut,
            "focusLossCount" to focusLossCount,
            "answers" to submissionItems,
            "submittedAt" to nowMs
        )

        // 1. Save to assessment_submissions with deterministic ID to prevent duplicate submissions & XP exploits
        val submissionDocId = "${assessmentId}_${uid}"
        val submissionRef = db.collection("assessment_submissions").document(submissionDocId)

        submissionRef.get().addOnSuccessListener { priorDoc ->
            val isFirstSubmission = !priorDoc.exists()

            submissionRef.set(submissionData)
                .addOnSuccessListener {
                    // 2. Save to user's quiz_history
                    val historyData = hashMapOf(
                        "quizType" to "weekly_assessment",
                        "assessmentId" to assessmentId,
                        "title" to assessmentTitle,
                        "finalScore" to score,
                        "totalAttempts" to total,
                        "studentGender" to studentGender,
                        "timerMinutes" to timerMinutes,
                        "elapsedTimeMillis" to elapsedMs,
                        "readingSpeedWpm" to readingSpeedWpm,
                        "timedOut" to isTimedOut,
                        "focusLossCount" to focusLossCount,
                        "xpEarned" to if (isFirstSubmission) xpEarned else 0,
                        "isPassed" to isPassed,
                        "timestamp" to nowMs,
                        "items" to submissionItems
                    )
                    db.collection("users").document(uid).collection("quiz_history").add(historyData)

                    // 3. Award XP only if passed and on first submission
                    if (isPassed && isFirstSubmission) {
                        if (XPManager.canEarnXP(this)) {
                            XPManager.addXP(this, xpEarned)
                        }
                        QuestManager.addProgress(this, QuestManager.QUEST_QUIZ)
                    }

                    clearSavedSession()
                    GabAIUtils.hideGlobalLoading(this)
                    showResultsView(score, total, percentage, submissionItems, "", elapsedMs, readingSpeedWpm, isTimedOut)
                }
                .addOnFailureListener { e ->
                    isSubmitted = false
                    GabAIUtils.hideGlobalLoading(this)
                    GabAIUtils.showSnackbar(this, "Failed to submit: ${e.message}")
                }
        }.addOnFailureListener {
            submissionRef.set(submissionData)
                .addOnSuccessListener {
                    clearSavedSession()
                    GabAIUtils.hideGlobalLoading(this)
                    showResultsView(score, total, percentage, submissionItems, "", elapsedMs, readingSpeedWpm, isTimedOut)
                }
                .addOnFailureListener { e ->
                    isSubmitted = false
                    GabAIUtils.hideGlobalLoading(this)
                    GabAIUtils.showSnackbar(this, "Failed to submit: ${e.message}")
                }
        }
    }

    private fun showResultsView(
        score: Int,
        total: Int,
        percentage: Int,
        answersList: List<Map<String, Any>>,
        teacherRemark: String = "",
        elapsedTimeMs: Long = 0L,
        wpm: Int = 0,
        wasTimedOut: Boolean = false
    ) {
        countDownTimer?.cancel()
        stopReadingStopwatch()
        findViewById<View>(R.id.chip_weekly_timer_container)?.visibility = View.GONE
        layoutPassageReading.visibility = View.GONE
        layoutRunner.visibility = View.GONE
        layoutResults.visibility = View.VISIBLE

        val tvTimingSummary = findViewById<TextView>(R.id.tv_result_timing_summary)
        val timingParts = mutableListOf<String>()
        if (elapsedTimeMs > 0L) {
            timingParts.add("⏱️ ${AssessmentTimerHelper.formatElapsedDuration(elapsedTimeMs)}")
        }
        if (wpm > 0) {
            timingParts.add("📖 $wpm WPM")
        }
        if (wasTimedOut) {
            timingParts.add("Auto-Submitted (Time's Up)")
        }
        if (timingParts.isNotEmpty()) {
            tvTimingSummary?.visibility = View.VISIBLE
            tvTimingSummary?.text = timingParts.joinToString(" • ")
        } else {
            tvTimingSummary?.visibility = View.GONE
        }

        val cardRemark = findViewById<View>(R.id.card_teacher_remark)
        val tvRemarkBody = findViewById<TextView>(R.id.tv_teacher_remark_body)
        if (teacherRemark.isNotBlank()) {
            cardRemark?.visibility = View.VISIBLE
            tvRemarkBody?.text = "\"$teacherRemark\""
        } else {
            cardRemark?.visibility = View.GONE
        }

        val cardResultsPassage = findViewById<View>(R.id.card_results_passage)
        val tvResultsPassageBody = findViewById<TextView>(R.id.tv_results_passage_body)
        val btnToggleResultsPassage = findViewById<TextView>(R.id.btn_toggle_results_passage)
        val headerResultsPassage = findViewById<View>(R.id.header_results_passage)
        if (readingPassage.isNotBlank()) {
            cardResultsPassage?.visibility = View.VISIBLE
            tvResultsPassageBody?.text = readingPassage
            val toggleAction = View.OnClickListener {
                GabAIUtils.performHaptic(it)
                val isShown = tvResultsPassageBody?.visibility == View.VISIBLE
                tvResultsPassageBody?.visibility = if (isShown) View.GONE else View.VISIBLE
                btnToggleResultsPassage?.text = if (isShown) "Show Passage ▼" else "Hide Passage ▲"
            }
            btnToggleResultsPassage?.setOnClickListener(toggleAction)
            headerResultsPassage?.setOnClickListener(toggleAction)
        } else {
            cardResultsPassage?.visibility = View.GONE
        }

        val tvIcon = findViewById<TextView>(R.id.tv_result_icon)
        val tvTitle = findViewById<TextView>(R.id.tv_result_title)
        val tvSubtitle = findViewById<TextView>(R.id.tv_result_subtitle)
        val tvFinalScore = findViewById<TextView>(R.id.tv_final_score)
        val tvFinalPct = findViewById<TextView>(R.id.tv_final_percentage)

        tvFinalScore.text = "$score / $total"
        tvFinalPct.text = "$percentage%"

        if (percentage >= 75) {
            tvIcon.text = "🏆"
            tvTitle.text = "Outstanding Work!"
            tvSubtitle.text = "You demonstrated strong mastery of this week's lesson!"
            tvFinalScore.setTextColor(Color.parseColor("#00B894"))
        } else if (percentage >= 50) {
            tvIcon.text = "🎉"
            tvTitle.text = "Assessment Passed!"
            tvSubtitle.text = "Good job! Review the explanations below to improve further."
            tvFinalScore.setTextColor(Color.parseColor("#5341CD"))
        } else {
            tvIcon.text = "📚"
            tvTitle.text = "Needs Review"
            tvSubtitle.text = "Review the educational explanations below and consult your teacher."
            tvFinalScore.setTextColor(Color.parseColor("#EF4444"))
        }

        // Render review question cards
        val container = findViewById<LinearLayout>(R.id.results_questions_container)
        container.removeAllViews()

        for (i in answersList.indices) {
            val item = answersList[i]
            val qText = item["question"] as? String ?: (questions.getOrNull(i)?.q ?: "Question ${i + 1}")
            val isCorrect = item["isCorrect"] as? Boolean ?: false
            val selectedText = item["selectedText"] as? String ?: "No Answer"
            val correctText = item["correctText"] as? String ?: (questions.getOrNull(i)?.let { it.options.getOrNull(it.ans) } ?: "")
            val explanation = item["explanation"] as? String ?: (questions.getOrNull(i)?.explanation ?: "")

            val row = layoutInflater.inflate(R.layout.item_question_review, container, false)

            row.findViewById<TextView>(R.id.tv_review_q_number).text = "Question ${i + 1}"
            val badge = row.findViewById<TextView>(R.id.tv_review_badge)
            if (isCorrect) {
                badge.text = "Correct ✓"
                badge.setBackgroundColor(Color.parseColor("#D1FAE5"))
                badge.setTextColor(Color.parseColor("#065F46"))
            } else {
                badge.text = "Incorrect ✗"
                badge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                badge.setTextColor(Color.parseColor("#B91C1C"))
            }

            row.findViewById<TextView>(R.id.tv_review_q_text).text = qText
            row.findViewById<TextView>(R.id.tv_review_student_ans).text = selectedText

            val correctContainer = row.findViewById<View>(R.id.container_correct_ans)
            if (!isCorrect) {
                correctContainer.visibility = View.VISIBLE
                row.findViewById<TextView>(R.id.tv_review_correct_ans).text = correctText
            } else {
                correctContainer.visibility = View.GONE
            }

            val tvExp = row.findViewById<TextView>(R.id.tv_review_explanation)
            tvExp.text = if (explanation.isNotBlank()) explanation else "Review the key reading concepts for this question."

            container.addView(row)
        }
    }

    override fun onBackPressed() {
        confirmExit()
    }
}
