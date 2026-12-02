package com.example.gabai

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TeacherPerformanceActivity : AppCompatActivity() {

    private lateinit var classId: String
    private lateinit var className: String
    private lateinit var sectionName: String
    private lateinit var schoolId: String
    private lateinit var grade: String

    private val db = FirebaseFirestore.getInstance()
    private var allCompiledStats: List<StudentStats> = listOf()

    data class StudentStats(
        val uid: String,
        val name: String,
        val level: Int,
        var streak: Int = 0,
        var totalQuizzes: Int = 0,
        var averageScore: Int = 0,
        var wordsMastered: Int = 0,
        var srsTotalWords: Int = 0,
        var srsDueWords: Int = 0,
        var srsLearningWords: Int = 0,
        var srsAvgEaseFactor: Double = SrsScheduler.DEFAULT_EASE_FACTOR,
        var srsAvgLatencyMs: Long = 0L,
        var masteryTier: String = "Needs Support",
        var isAtRisk: Boolean = false,
        val photoUrl: String? = null,
        var totalXp: Int = 0,
        var philIriTier: String? = null,
        var gender: String = "unspecified",
        var interventionStatus: String = "none",
        var interventionNotes: String = ""
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GabAIUtils.applyHardwareMaxRefreshRate(this)
        setContentView(R.layout.activity_teacher_performance)

        classId = intent.getStringExtra("CLASS_ID") ?: return finish()
        className = intent.getStringExtra("CLASS_NAME") ?: "Class Performance"
        sectionName = intent.getStringExtra("SECTION_NAME") ?: ""
        schoolId = intent.getStringExtra("SCHOOL_ID") ?: ""
        grade = intent.getStringExtra("GRADE") ?: ""

        findViewById<TextView>(R.id.tv_class_name).text = className

        val blurHeader = findViewById<FastBlurView>(R.id.blur_header_performance)
        val blurTarget = findViewById<FastBlurTarget>(R.id.blur_target_performance)
        if (blurHeader != null && blurTarget != null) {
            GabAIUtils.setupBlurView(blurHeader, blurTarget)
        }

        val headerInner = findViewById<View>(R.id.perf_header)
        val scrollContent = findViewById<View>(R.id.scroll_teacher_performance)
        GabAIUtils.applyHeaderAndScrollInsets(headerInner ?: blurHeader, scrollContent, extraBufferDp = 16)

        val btnBack = findViewById<ImageButton>(R.id.btn_back)
        GabAIUtils.addSpringPressEffect(btnBack) { finish() }

        findViewById<View>(R.id.btn_teacher_srs_info)?.let { infoBtn ->
            GabAIUtils.addSpringPressEffect(infoBtn) {
                GabAIDialogs.showSrsExplainerDialog(this, "teacher")
            }
        }

        val btnExport = findViewById<View>(R.id.btn_export_roster)
        if (btnExport != null) {
            GabAIUtils.addSpringPressEffect(btnExport) {
                GabAIDialogs.showSelectionDialog(
                    context = this,
                    title = "Export Class Report",
                    subtitle = "Select format for $className",
                    items = listOf(
                        "📄  PDF Report (Printable)",
                        "📊  CSV Spreadsheet (Excel)"
                    ),
                    badgeIcon = "📄"
                ) { index, _ ->
                    when (index) {
                        0 -> exportRosterToPdf(allCompiledStats, isSupportOnly = false)
                        1 -> exportRosterToCsv(allCompiledStats, "roster")
                    }
                }
            }
        }

        loadPerformanceData()
    }

    private fun loadPerformanceData() {
        val container = findViewById<LinearLayout>(R.id.student_list_container)
        GabAIUtils.showGlobalLoading(this)

        val fontJakarta = try {
            ResourcesCompat.getFont(this, R.font.font_plus_jakarta_sans)
        } catch (_: Exception) {
            null
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val classDoc = db.collection("classes").document(classId).get().await()
                val ownerTeacherId = classDoc.getString("teacherId") ?: ""
                val currentUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: ""
                val isAdviser = (classDoc.getBoolean("isAdviser") == true && ownerTeacherId == currentUid)
                val joinedStudents = classDoc.get("joinedStudents") as? List<String> ?: listOf()

                val studentSnaps = db.collection("users")
                    .whereEqualTo("role", "student")
                    .whereEqualTo("schoolId", schoolId)
                    .whereEqualTo("section", sectionName)
                    .whereEqualTo("grade", grade)
                    .get()
                    .await()

                val targetStudents = if (isAdviser) {
                    studentSnaps.documents
                } else {
                    studentSnaps.documents.filter { joinedStudents.contains(it.id) }
                }

                if (targetStudents.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        GabAIUtils.hideGlobalLoading(this@TeacherPerformanceActivity)
                        findViewById<View>(R.id.card_search_perf_students)?.visibility = View.GONE
                        container.addView(TextView(this@TeacherPerformanceActivity).apply {
                            text = "No students enrolled in this section yet."
                            textSize = 15f
                            setTextColor(Color.parseColor("#64748B"))
                            setPadding(0, 40, 0, 0)
                        })
                    }
                    return@launch
                }

                val compiledStats = mutableListOf<StudentStats>()
                val classAllDeckItems = mutableListOf<SrsScheduler.DeckItemMetrics>()
                var classTotalScore = 0
                var classTotalAttempts = 0
                var classTotalStreak = 0
                var classTotalQuizzes = 0
                var classTotalWords = 0
                var classSrsTotalWords = 0
                var classSrsDueWords = 0
                var classSrsLearningWords = 0
                var classEfSum = 0.0
                var classEfSamples = 0
                var classLatencySum = 0L
                var classLatencySamples = 0

                for (userDoc in targetStudents) {
                    val studentId = userDoc.id
                    val fName = userDoc.getString("firstName") ?: ""
                    val lName = userDoc.getString("lastName") ?: ""
                    val username = userDoc.getString("username") ?: ""
                    val rawName = "$fName $lName".trim().ifEmpty { username.ifEmpty { "Student" } }
                    val displayName = if (username.isNotBlank()) "$rawName (@$username)" else rawName
                    val photoUrl = userDoc.getString("photoUrl")
                    val studentLevel = userDoc.getLong("level")?.toInt() ?: 1
                    val rawGender = userDoc.getString("gender") ?: userDoc.getString("sex") ?: "unspecified"
                    val stats = StudentStats(studentId, displayName, studentLevel, photoUrl = photoUrl, totalXp = userDoc.getLong("current_xp")?.toInt() ?: 0, gender = rawGender.trim().lowercase())

                    val quizDocs = db.collection("users").document(studentId)
                        .collection("quiz_history").get().await()

                    var studentScore = 0
                    var studentAttempts = 0
                    stats.totalQuizzes = quizDocs.size()

                    for (quiz in quizDocs) {
                        studentScore += quiz.getLong("finalScore")?.toInt() ?: 0
                        studentAttempts += quiz.getLong("totalAttempts")?.toInt() ?: 0
                    }

                    if (studentAttempts > 0) {
                        stats.averageScore = ((studentScore.toDouble() / studentAttempts) * 100).toInt()
                    }

                    val streak = userDoc.getLong("current_streak")?.toInt() ?: 0
                    stats.streak = streak

                    // Fetch full SM-2 vocabulary deck from history (fallback gracefully to denormalized user fields)
                    val wordDocs = try {
                        db.collection("users").document(studentId).collection("history").get().await()
                    } catch (_: Exception) {
                        null
                    }
                    if (wordDocs != null) {
                        val studentItems = wordDocs.documents.mapNotNull { SrsTelemetrySync.parseDeckItem(it) }
                        val deckSummary = SrsScheduler.summarizeDeck(studentItems)
                        stats.wordsMastered = deckSummary.masteredWords
                        stats.srsTotalWords = deckSummary.totalWords
                        stats.srsDueWords = deckSummary.dueWords
                        stats.srsLearningWords = deckSummary.learningWords + deckSummary.relearningWords
                        stats.srsAvgEaseFactor = deckSummary.avgEaseFactor
                        stats.srsAvgLatencyMs = deckSummary.avgLatencyMs
                        classAllDeckItems.addAll(studentItems)
                    } else {
                        stats.wordsMastered = userDoc.getLong("words_mastered")?.toInt() ?: 0
                        stats.srsTotalWords = userDoc.getLong("srs_total_words")?.toInt() ?: stats.wordsMastered
                        stats.srsDueWords = userDoc.getLong("srs_due_words")?.toInt() ?: 0
                        stats.srsLearningWords = userDoc.getLong("srs_learning_words")?.toInt() ?: 0
                        stats.srsAvgEaseFactor = userDoc.getDouble("srs_avg_ease_factor") ?: SrsScheduler.DEFAULT_EASE_FACTOR
                        stats.srsAvgLatencyMs = userDoc.getLong("srs_avg_latency_ms") ?: 0L
                    }
                    classTotalWords += stats.wordsMastered
                    classSrsTotalWords += stats.srsTotalWords
                    classSrsDueWords += stats.srsDueWords
                    classSrsLearningWords += stats.srsLearningWords
                    if (stats.srsTotalWords > 0) {
                        classEfSum += stats.srsAvgEaseFactor
                        classEfSamples++
                    }
                    if (stats.srsAvgLatencyMs > 0L) {
                        classLatencySum += stats.srsAvgLatencyMs
                        classLatencySamples++
                    }

                    // Determine Reading Mastery Tier
                    stats.masteryTier = when {
                        stats.totalQuizzes == 0 -> "Needs Support"
                        stats.averageScore >= 80 -> "Mastery"
                        stats.averageScore >= 60 -> "Proficient"
                        else -> "Needs Support"
                    }
                    stats.philIriTier = userDoc.getString("phil_iri_tier") ?: userDoc.getString("diagnostic_tier")
                    stats.interventionStatus = userDoc.getString("interventionStatus")?.trim() ?: "none"
                    stats.interventionNotes = userDoc.getString("interventionNotes")?.trim() ?: ""
                    stats.isAtRisk = (stats.totalQuizzes == 0 || stats.averageScore < 60 || stats.philIriTier?.lowercase() == "frustration")

                    classTotalScore += studentScore
                    classTotalAttempts += studentAttempts
                    classTotalStreak += streak
                    classTotalQuizzes += stats.totalQuizzes

                    compiledStats.add(stats)
                }

                val avgClassScore = if (classTotalAttempts > 0) ((classTotalScore.toDouble() / classTotalAttempts) * 100).toInt() else 0
                val avgClassStreak = if (compiledStats.isNotEmpty()) classTotalStreak / compiledStats.size else 0

                val totalStudentsCount = compiledStats.size
                var masteryCount = 0
                var proficientCount = 0
                var supportCount = 0

                for (s in compiledStats) {
                    when (s.masteryTier) {
                        "Mastery" -> masteryCount++
                        "Proficient" -> proficientCount++
                        else -> supportCount++
                    }
                }

                val masteryPct = if (totalStudentsCount > 0) (masteryCount * 100) / totalStudentsCount else 0
                val proficientPct = if (totalStudentsCount > 0) (proficientCount * 100) / totalStudentsCount else 0
                val supportPct = if (totalStudentsCount > 0) (supportCount * 100) / totalStudentsCount else 0

                withContext(Dispatchers.Main) {
                    GabAIUtils.hideGlobalLoading(this@TeacherPerformanceActivity)

                    // 1. Overall Benchmarks
                    findViewById<TextView>(R.id.tv_avg_score).text = "$avgClassScore%"
                    findViewById<TextView>(R.id.tv_avg_streak).text = "$avgClassStreak"
                    findViewById<TextView>(R.id.tv_total_quizzes).text = "$classTotalQuizzes"
                    findViewById<TextView>(R.id.tv_total_words_mastered)?.text = "$classTotalWords Words Mastered 📚"

                    // 2. Multi-segment Mastery Bar
                    val barAdv = findViewById<View>(R.id.bar_mastery_advanced)
                    val barProf = findViewById<View>(R.id.bar_mastery_proficient)
                    val barSupp = findViewById<View>(R.id.bar_mastery_support)

                    barAdv?.layoutParams = (barAdv?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (totalStudentsCount > 0) masteryCount.coerceAtLeast(0).toFloat() else 1f
                    }
                    barProf?.layoutParams = (barProf?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (totalStudentsCount > 0) proficientCount.coerceAtLeast(0).toFloat() else 1f
                    }
                    barSupp?.layoutParams = (barSupp?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (totalStudentsCount > 0) supportCount.coerceAtLeast(0).toFloat() else 1f
                    }

                    findViewById<TextView>(R.id.tv_stat_mastery)?.text = "$masteryCount ($masteryPct%)"
                    findViewById<TextView>(R.id.tv_stat_proficient)?.text = "$proficientCount ($proficientPct%)"
                    findViewById<TextView>(R.id.tv_stat_support)?.text = "$supportCount ($supportPct%)"

                    // 2.5 Populate Class SM-2 Spaced Repetition Analytics Card
                    val classMasteryRatePct = if (classSrsTotalWords > 0) ((classTotalWords * 100.0) / classSrsTotalWords).toInt() else 0
                    val classAvgEf = if (classEfSamples > 0) SrsScheduler.roundTwoDecimals(classEfSum / classEfSamples) else SrsScheduler.DEFAULT_EASE_FACTOR
                    val classAvgLatencyMs = if (classLatencySamples > 0) classLatencySum / classLatencySamples else 0L

                    findViewById<TextView>(R.id.tv_class_srs_mastered)?.text = "$classTotalWords ($classMasteryRatePct%)"
                    findViewById<TextView>(R.id.tv_class_srs_avg_ef)?.text = "EF ${String.format(Locale.US, "%.2f", classAvgEf)}"
                    findViewById<TextView>(R.id.tv_class_srs_latency)?.text = if (classAvgLatencyMs > 0L) {
                        "${SrsScheduler.formatLatency(classAvgLatencyMs)} (${SrsScheduler.classifyFluencyTier(classAvgLatencyMs).substringBefore(" ")})"
                    } else {
                        "--"
                    }
                    findViewById<TextView>(R.id.tv_class_srs_deck_summary)?.text =
                        "$classSrsTotalWords words tracked • $classSrsLearningWords learning • $classSrsDueWords due for review"

                    val barClassM = findViewById<View>(R.id.bar_class_srs_mastered)
                    val barClassL = findViewById<View>(R.id.bar_class_srs_learning)
                    val barClassD = findViewById<View>(R.id.bar_class_srs_due)
                    val hasClassSrs = classSrsTotalWords > 0
                    barClassM?.layoutParams = (barClassM?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (hasClassSrs) classTotalWords.toFloat().coerceAtLeast(0.05f) else 1f
                    }
                    barClassL?.layoutParams = (barClassL?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (hasClassSrs) classSrsLearningWords.toFloat().coerceAtLeast(0.05f) else 1f
                    }
                    barClassD?.layoutParams = (barClassD?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        weight = if (hasClassSrs) classSrsDueWords.toFloat().coerceAtLeast(0.05f) else 1f
                    }

                    val challengingContainer = findViewById<LinearLayout>(R.id.container_class_challenging_words)
                    if (challengingContainer != null) {
                        challengingContainer.removeAllViews()
                        val grouped = classAllDeckItems
                            .groupBy { it.word.lowercase(Locale.US) }
                            .map { (_, entries) ->
                                val displayWord = entries.first().word
                                val totalLapses = entries.sumOf { it.lapses }
                                val avgEf = SrsScheduler.roundTwoDecimals(entries.map { it.easeFactor }.average())
                                val avgLat = entries.mapNotNull { it.lastLatencyMs.takeIf { ms -> ms > 0L } }
                                    .let { l -> if (l.isNotEmpty()) l.average().toLong() else 0L }
                                Triple(displayWord, totalLapses, Pair(avgEf, avgLat))
                            }
                            .filter { it.second > 0 || it.third.first < SrsScheduler.DEFAULT_EASE_FACTOR }
                            .sortedWith(compareByDescending<Triple<String, Int, Pair<Double, Long>>> { it.second }.thenBy { it.third.first })
                            .take(5)

                        val density = resources.displayMetrics.density
                        if (grouped.isEmpty()) {
                            challengingContainer.addView(TextView(this@TeacherPerformanceActivity).apply {
                                text = if (classSrsTotalWords > 0) {
                                    "All tracked vocabulary currently maintains stable Ease Factors (EF ≥ 2.50)."
                                } else {
                                    "Challenging vocabulary words will appear here once students complete Recall Quizzes."
                                }
                                textSize = 11.5f
                                setTextColor(Color.parseColor("#64748B"))
                                setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
                            })
                        } else {
                            for ((word, lapsesCount, metricsPair) in grouped) {
                                val (wEf, wLat) = metricsPair
                                val rowChip = LinearLayout(this@TeacherPerformanceActivity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = android.view.Gravity.CENTER_VERTICAL
                                    background = android.graphics.drawable.GradientDrawable().apply {
                                        cornerRadius = 10f * density
                                        setColor(Color.parseColor("#FFF1F2"))
                                    }
                                    val hp = (10 * density).toInt()
                                    val vp = (6 * density).toInt()
                                    setPadding(hp, vp, hp, vp)
                                    layoutParams = LinearLayout.LayoutParams(
                                        LinearLayout.LayoutParams.MATCH_PARENT,
                                        LinearLayout.LayoutParams.WRAP_CONTENT
                                    ).apply { bottomMargin = (6 * density).toInt() }
                                }
                                val tvW = TextView(this@TeacherPerformanceActivity).apply {
                                    text = word
                                    textSize = 12f
                                    setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                                    setTextColor(Color.parseColor("#881337"))
                                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                                }
                                val latPart = if (wLat > 0L) " • ${SrsScheduler.formatLatency(wLat)}" else ""
                                val tvMeta = TextView(this@TeacherPerformanceActivity).apply {
                                    text = "EF ${String.format(Locale.US, "%.2f", wEf)} • $lapsesCount lapse(s)$latPart"
                                    textSize = 11f
                                    setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                                    setTextColor(Color.parseColor("#BE123C"))
                                }
                                rowChip.addView(tvW)
                                rowChip.addView(tvMeta)
                                challengingContainer.addView(rowChip)
                            }
                        }
                    }

                    // Gender Disaggregation Analytics (Student Profile)
                    val boysList = compiledStats.filter { it.gender.startsWith("m") }
                    val girlsList = compiledStats.filter { it.gender.startsWith("f") }
                    val boysAvgScore = if (boysList.isNotEmpty()) boysList.map { it.averageScore }.average().toInt() else 0
                    val girlsAvgScore = if (girlsList.isNotEmpty()) girlsList.map { it.averageScore }.average().toInt() else 0

                    fun countPhilIriTiers(list: List<StudentStats>): Triple<Int, Int, Int> {
                        var ind = 0
                        var ins = 0
                        var fru = 0
                        for (s in list) {
                            val t = s.philIriTier?.lowercase()
                            when {
                                t == "independent" || (t == null && s.averageScore >= 80) -> ind++
                                t == "instructional" || (t == null && s.averageScore in 59..79) -> ins++
                                else -> fru++
                            }
                        }
                        return Triple(ind, ins, fru)
                    }
                    val (boysInd, boysIns, boysFru) = countPhilIriTiers(boysList)
                    val (girlsInd, girlsIns, girlsFru) = countPhilIriTiers(girlsList)

                    findViewById<TextView>(R.id.tv_gender_ratio_label)?.text = "${boysList.size} Boys • ${girlsList.size} Girls"
                    findViewById<TextView>(R.id.tv_gender_boys_count)?.text = "${boysList.size} learners"
                    findViewById<TextView>(R.id.tv_gender_boys_avg_score)?.text = "$boysAvgScore%"
                    findViewById<TextView>(R.id.tv_gender_boys_phil_iri)?.text = "Ind: $boysInd • Ins: $boysIns • Fru: $boysFru"

                    findViewById<TextView>(R.id.tv_gender_girls_count)?.text = "${girlsList.size} learners"
                    findViewById<TextView>(R.id.tv_gender_girls_avg_score)?.text = "$girlsAvgScore%"
                    findViewById<TextView>(R.id.tv_gender_girls_phil_iri)?.text = "Ind: $girlsInd • Ins: $girlsIns • Fru: $girlsFru"

                    // 3. Early Support Attention Banner
                    val cardAlert = findViewById<View>(R.id.card_at_risk_alert)
                    val tvAlertText = findViewById<TextView>(R.id.tv_at_risk_alert_text)
                    val btnAlertAction = findViewById<TextView>(R.id.btn_filter_at_risk_action)

                    if (supportCount > 0) {
                        cardAlert?.visibility = View.VISIBLE
                        tvAlertText?.text = "$supportCount learner(s) scored below 60% or have not taken quizzes"
                    } else {
                        cardAlert?.visibility = View.GONE
                    }

                    compiledStats.sortByDescending { it.averageScore }
                    allCompiledStats = compiledStats

                    val btnExportAtRisk = findViewById<View>(R.id.btn_export_at_risk)
                    if (btnExportAtRisk != null) {
                        GabAIUtils.addSpringPressEffect(btnExportAtRisk) {
                            val atRiskList = allCompiledStats.filter { it.isAtRisk }
                            GabAIDialogs.showSelectionDialog(
                                context = this@TeacherPerformanceActivity,
                                title = "Export Support List",
                                subtitle = "Learners needing reading assistance (${atRiskList.size})",
                                items = listOf(
                                    "📄  PDF Report (Printable)",
                                    "📊  CSV Spreadsheet (Excel)"
                                ),
                                badgeIcon = "⚠️"
                            ) { index, _ ->
                                when (index) {
                                    0 -> exportRosterToPdf(atRiskList, isSupportOnly = true)
                                    1 -> exportRosterToCsv(atRiskList, "support_learners")
                                }
                            }
                        }
                    }

                    val searchCard = findViewById<View>(R.id.card_search_perf_students)
                    val searchInput = findViewById<EditText>(R.id.et_search_perf_students)
                    val btnClearSearch = findViewById<ImageButton>(R.id.btn_clear_search_perf_students)
                    val noSearchCard = findViewById<View>(R.id.card_no_search_students)

                    searchCard?.visibility = View.VISIBLE
                    val studentCards = mutableListOf<Pair<StudentStats, View>>()
                    val rowViews = mutableListOf<View>()

                    container.removeAllViews()

                    for (student in compiledStats) {
                        val card = com.google.android.material.card.MaterialCardView(this@TeacherPerformanceActivity).apply {
                            radius = resources.displayMetrics.density * 18
                            strokeWidth = (resources.displayMetrics.density * 1.2f).toInt()
                            setStrokeColor(android.content.res.ColorStateList.valueOf(Color.parseColor("#E2E8F0")))
                            setCardBackgroundColor(Color.WHITE)
                            cardElevation = 0f
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { setMargins(0, 0, 0, (resources.displayMetrics.density * 10).toInt()) }
                        }

                        val row = LinearLayout(this@TeacherPerformanceActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = android.view.Gravity.CENTER_VERTICAL
                            val p = (resources.displayMetrics.density * 14).toInt()
                            setPadding(p, p, p, p)
                        }

                        // Squircle avatar
                        val avatar = android.widget.FrameLayout(this@TeacherPerformanceActivity).apply {
                            val size = (resources.displayMetrics.density * 44).toInt()
                            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                                marginEnd = (resources.displayMetrics.density * 12).toInt()
                            }
                            setBackgroundResource(R.drawable.bg_avatar_squircle_border)
                            clipToOutline = true
                        }
                        val avatarMonogram = TextView(this@TeacherPerformanceActivity).apply {
                            text = student.name.firstOrNull { it.isLetter() }?.uppercaseChar()?.toString() ?: "👤"
                            textSize = 17f
                            setTextColor(Color.parseColor("#5341CD"))
                            typeface = fontJakarta ?: typeface
                            setTypeface(typeface, Typeface.BOLD)
                            layoutParams = android.widget.FrameLayout.LayoutParams(
                                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                                android.view.Gravity.CENTER
                            )
                        }
                        val avatarPhoto = android.widget.ImageView(this@TeacherPerformanceActivity).apply {
                            layoutParams = android.widget.FrameLayout.LayoutParams(
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                            )
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            visibility = View.GONE
                        }
                        avatar.addView(avatarMonogram)
                        avatar.addView(avatarPhoto)

                        GabAIUtils.loadAvatarImage(student.photoUrl, avatarPhoto, avatarMonogram)

                        // Middle column
                        val col = LinearLayout(this@TeacherPerformanceActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                marginEnd = (resources.displayMetrics.density * 10).toInt()
                            }
                        }

                        // 1. Student Name (Single line, ellipsize at end to prevent clipping badges)
                        val nameText = TextView(this@TeacherPerformanceActivity).apply {
                            text = student.name
                            textSize = 14f
                            setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor("#0F172A"))
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                        }

                        // 2. Badges row: Mastery Tier + Phil-IRI
                        val badgesRow = LinearLayout(this@TeacherPerformanceActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = android.view.Gravity.CENTER_VERTICAL
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                topMargin = (resources.displayMetrics.density * 3).toInt()
                                bottomMargin = (resources.displayMetrics.density * 3).toInt()
                            }
                        }

                        val tierBadge = TextView(this@TeacherPerformanceActivity).apply {
                            text = when (student.masteryTier) {
                                "Mastery" -> "🟢 Mastery"
                                "Proficient" -> "🟡 Proficient"
                                else -> "🔴 Support Needed"
                            }
                            textSize = 10f
                            setSingleLine(true)
                            setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                            val (bgColor, txtColor) = when (student.masteryTier) {
                                "Mastery" -> Pair("#D1FAE5", "#047857")
                                "Proficient" -> Pair("#FEF3C7", "#D97706")
                                else -> Pair("#FFE4E6", "#BE123C")
                            }
                            background = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = resources.displayMetrics.density * 8
                                setColor(Color.parseColor(bgColor))
                            }
                            setTextColor(Color.parseColor(txtColor))
                            val hp = (resources.displayMetrics.density * 7).toInt()
                            val vp = (resources.displayMetrics.density * 2).toInt()
                            setPadding(hp, vp, hp, vp)
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                        }
                        badgesRow.addView(tierBadge)

                        if (!student.philIriTier.isNullOrEmpty()) {
                            val philBadge = TextView(this@TeacherPerformanceActivity).apply {
                                val isFru = student.philIriTier?.lowercase() == "frustration"
                                text = if (isFru) "Phil-IRI: Frustration ⚠️" else "Phil-IRI: ${student.philIriTier}"
                                textSize = 9.5f
                                setSingleLine(true)
                                setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                                val (pBg, pTxt) = when (student.philIriTier?.lowercase()) {
                                    "independent" -> Pair("#E0E7FF", "#4338CA")
                                    "instructional" -> Pair("#FEF3C7", "#D97706")
                                    else -> Pair("#FEE2E2", "#DC2626")
                                }
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    cornerRadius = resources.displayMetrics.density * 8
                                    setColor(Color.parseColor(pBg))
                                }
                                setTextColor(Color.parseColor(pTxt))
                                val hp = (resources.displayMetrics.density * 6).toInt()
                                val vp = (resources.displayMetrics.density * 2).toInt()
                                setPadding(hp, vp, hp, vp)
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { marginStart = (resources.displayMetrics.density * 6).toInt() }
                            }
                            badgesRow.addView(philBadge)
                        }

                        if (student.gender.startsWith("m") || student.gender.startsWith("f")) {
                            val isMale = student.gender.startsWith("m")
                            val genderBadge = TextView(this@TeacherPerformanceActivity).apply {
                                text = if (isMale) "👦 Male" else "👧 Female"
                                textSize = 9.5f
                                setSingleLine(true)
                                setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    cornerRadius = resources.displayMetrics.density * 8
                                    setColor(Color.parseColor(if (isMale) "#EEF2FF" else "#FDF2F8"))
                                    setStroke((resources.displayMetrics.density * 1).toInt(), Color.parseColor(if (isMale) "#C7D2FE" else "#FBCFE8"))
                                }
                                setTextColor(Color.parseColor(if (isMale) "#3730A3" else "#9D174D"))
                                val hp = (resources.displayMetrics.density * 6).toInt()
                                val vp = (resources.displayMetrics.density * 2).toInt()
                                setPadding(hp, vp, hp, vp)
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { marginStart = (resources.displayMetrics.density * 6).toInt() }
                            }
                            badgesRow.addView(genderBadge)
                        }

                        // 3. Gamification & SM-2 Spaced Repetition stats
                        val efFormatted = String.format(Locale.US, "%.2f", student.srsAvgEaseFactor)
                        val srsLine = if (student.srsTotalWords > 0) {
                            "SM-2: ${student.wordsMastered}/${student.srsTotalWords} Mastered • ${student.srsDueWords} Due • EF $efFormatted"
                        } else {
                            "Lvl ${student.level} • ${student.totalQuizzes} Quizzes • ${student.wordsMastered} Words 📚 • Streak ${student.streak} 🔥"
                        }
                        val statsText = TextView(this@TeacherPerformanceActivity).apply {
                            text = srsLine
                            textSize = 11f
                            setTextColor(Color.parseColor("#64748B"))
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                        }

                        col.addView(nameText)
                        col.addView(badgesRow)

                        val hasActiveIntervention = (student.interventionStatus.isNotEmpty() && student.interventionStatus != "none") ||
                            student.interventionNotes.isNotEmpty()
                        if (hasActiveIntervention) {
                            val interventionLabel = when (student.interventionStatus) {
                                "remedial_reading" -> "🚨 Remedial Session"
                                "peer_tutoring" -> "👥 Peer Tutoring"
                                "phonics_catchup" -> "📖 Phonics Catch-up"
                                "parent_conference" -> "📞 Parent Conference"
                                "elln_clinic" -> "🏥 ELLN Clinic"
                                else -> "🏫 Admin Guidance"
                            }
                            val noteSuffix = if (student.interventionNotes.isNotEmpty()) " • ${student.interventionNotes}" else ""
                            val tvInterventionRow = TextView(this@TeacherPerformanceActivity).apply {
                                text = "$interventionLabel$noteSuffix"
                                textSize = 10.5f
                                setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                                setTextColor(Color.parseColor("#4338CA"))
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    cornerRadius = resources.displayMetrics.density * 7
                                    setColor(Color.parseColor("#EEF2FF"))
                                }
                                val hp = (resources.displayMetrics.density * 7).toInt()
                                val vp = (resources.displayMetrics.density * 3).toInt()
                                setPadding(hp, vp, hp, vp)
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = (resources.displayMetrics.density * 3).toInt() }
                            }
                            col.addView(tvInterventionRow)
                        }

                        col.addView(statsText)

                        // Right Pill: Score Accuracy
                        val scoreBadge = TextView(this@TeacherPerformanceActivity).apply {
                            text = "${student.averageScore}%"
                            textSize = 12.5f
                            setTypeface(fontJakarta ?: typeface, Typeface.BOLD)
                            val scoreBg = when {
                                student.averageScore >= 80 -> R.drawable.bg_bento_mint
                                student.averageScore >= 60 -> R.drawable.bg_bento_orange
                                else -> R.drawable.bg_bento_rose
                            }
                            val scoreColor = when {
                                student.averageScore >= 80 -> Color.parseColor("#00875A")
                                student.averageScore >= 60 -> Color.parseColor("#D97706")
                                else -> Color.parseColor("#E11D48")
                            }
                            setBackgroundResource(scoreBg)
                            setTextColor(scoreColor)
                            val hp = (resources.displayMetrics.density * 10).toInt()
                            val vp = (resources.displayMetrics.density * 5).toInt()
                            setPadding(hp, vp, hp, vp)
                        }

                        row.addView(avatar)
                        row.addView(col)
                        row.addView(scoreBadge)

                        card.addView(row)

                        GabAIUtils.addSpringPressEffect(card) {
                            val sheet = StudentProfileBottomSheet.newInstance(
                                studentId = student.uid,
                                studentName = student.name,
                                grade = grade,
                                section = sectionName,
                                level = student.level,
                                xp = student.totalQuizzes * 25,
                                isTeacherView = true
                            )
                            sheet.show(supportFragmentManager, "StudentProfileSheet")
                        }

                        container.addView(card)
                        rowViews.add(card)
                        studentCards.add(Pair(student, card))
                    }

                    // 4. Interactive Filter Chips logic
                    var currentFilter = "ALL"
                    val chipAll = findViewById<TextView>(R.id.chip_filter_all)
                    val chipMastery = findViewById<TextView>(R.id.chip_filter_mastery)
                    val chipProficient = findViewById<TextView>(R.id.chip_filter_proficient)
                    val chipSupport = findViewById<TextView>(R.id.chip_filter_support)
                    val chipBoys = findViewById<TextView>(R.id.chip_filter_boys)
                    val chipGirls = findViewById<TextView>(R.id.chip_filter_girls)
                    val chipTop = findViewById<TextView>(R.id.chip_filter_top)
                    val chipStreaks = findViewById<TextView>(R.id.chip_filter_streaks)

                    chipAll?.text = "All ($totalStudentsCount)"
                    chipMastery?.text = "Mastery 🟢 ($masteryCount)"
                    chipProficient?.text = "Proficient 🟡 ($proficientCount)"
                    chipSupport?.text = "Needs Support ⚠️ ($supportCount)"
                    chipBoys?.text = "Boys 👦 (${boysList.size})"
                    chipGirls?.text = "Girls 👧 (${girlsList.size})"

                    val allChips = listOf(
                        Pair("ALL", chipAll),
                        Pair("MASTERY", chipMastery),
                        Pair("PROFICIENT", chipProficient),
                        Pair("SUPPORT", chipSupport),
                        Pair("BOYS", chipBoys),
                        Pair("GIRLS", chipGirls),
                        Pair("TOP", chipTop),
                        Pair("STREAKS", chipStreaks)
                    )

                    fun applyFilterAndSearch() {
                        val q = searchInput?.text?.toString()?.trim()?.lowercase() ?: ""
                        btnClearSearch?.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                        var matchCount = 0

                        allChips.forEach { (filterKey, chipView) ->
                            if (chipView != null) {
                                if (filterKey == currentFilter) {
                                    chipView.setBackgroundResource(R.drawable.bg_bento_purple)
                                    chipView.setTextColor(Color.parseColor("#5341CD"))
                                } else {
                                    chipView.setBackgroundResource(R.drawable.bg_pill_white)
                                    chipView.setTextColor(Color.parseColor("#64748B"))
                                }
                            }
                        }

                        studentCards.forEach { (st, cardView) ->
                            val textMatch = q.isEmpty() || st.name.lowercase().contains(q)
                            val filterMatch = when (currentFilter) {
                                "ALL" -> true
                                "MASTERY" -> st.masteryTier == "Mastery"
                                "PROFICIENT" -> st.masteryTier == "Proficient"
                                "SUPPORT" -> st.isAtRisk
                                "BOYS" -> st.gender.startsWith("m")
                                "GIRLS" -> st.gender.startsWith("f")
                                "TOP" -> st.averageScore >= 85
                                "STREAKS" -> st.streak > 0
                                else -> true
                            }
                            val shouldShow = textMatch && filterMatch
                            cardView.visibility = if (shouldShow) View.VISIBLE else View.GONE
                            if (shouldShow) matchCount++
                        }

                        noSearchCard?.visibility = if (matchCount == 0 && (q.isNotEmpty() || currentFilter != "ALL")) View.VISIBLE else View.GONE
                    }

                    allChips.forEach { (filterKey, chipView) ->
                        chipView?.let { btn ->
                            GabAIUtils.addSpringPressEffect(btn) {
                                GabAIUtils.performHaptic(btn, android.view.HapticFeedbackConstants.CLOCK_TICK)
                                currentFilter = filterKey
                                applyFilterAndSearch()
                            }
                        }
                    }

                    btnAlertAction?.let { btn ->
                        GabAIUtils.addSpringPressEffect(btn) {
                            GabAIUtils.performHaptic(btn, android.view.HapticFeedbackConstants.CONFIRM)
                            currentFilter = "SUPPORT"
                            applyFilterAndSearch()
                        }
                    }

                    searchInput?.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                            applyFilterAndSearch()
                        }
                        override fun afterTextChanged(s: Editable?) {}
                    })

                    btnClearSearch?.let { btn ->
                        GabAIUtils.addSpringPressEffect(btn) {
                            searchInput?.setText("")
                        }
                    }

                    applyFilterAndSearch()
                    GabAIUtils.animateCascade(rowViews, 25L)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    GabAIUtils.hideGlobalLoading(this@TeacherPerformanceActivity)
                    GabAIUtils.showSnackbar(this@TeacherPerformanceActivity, "Error loading data: ${e.message}")
                }
            }
        }
    }

    private fun exportRosterToCsv(studentsToExport: List<StudentStats>, filenamePrefix: String) {
        if (studentsToExport.isEmpty()) {
            Toast.makeText(this, "No learner data available to export.", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val safeSection = if (sectionName.isNotBlank()) sectionName else className
            val cleanPrefix = if (filenamePrefix == "support_learners") "Reading_Support_List" else "Class_Reading_Report"
            val fileName = "${cleanPrefix}_${safeSection.replace("\\s+".toRegex(), "_")}.csv"
            val file = File(cacheDir, fileName)

            val csvContent = buildString {
                append("\uFEFF") // UTF-8 BOM for Microsoft Excel compatibility
                appendLine("Student Name,Sex/Gender,Status,Phil-IRI Tier,Quiz Accuracy (%),SM-2 Words Mastered (>=6d),SRS Total Words,SRS Due Now,Avg Ease Factor (EF),Avg Recall Latency (ms),Quizzes Taken,Streak (Days),Level,Total XP")
                for (s in studentsToExport) {
                    val cleanName = s.name.replace("\"", "\"\"")
                    val genderLabel = if (s.gender.startsWith("m")) "Male" else if (s.gender.startsWith("f")) "Female" else "Unspecified"
                    val cleanTier = s.masteryTier.replace("\"", "\"\"")
                    val cleanPhilIri = (s.philIriTier ?: "N/A").replace("\"", "\"\"")
                    val efStr = String.format(Locale.US, "%.2f", s.srsAvgEaseFactor)
                    appendLine("\"$cleanName\",\"$genderLabel\",\"$cleanTier\",\"$cleanPhilIri\",${s.averageScore},${s.wordsMastered},${s.srsTotalWords},${s.srsDueWords},$efStr,${s.srsAvgLatencyMs},${s.totalQuizzes},${s.streak},${s.level},${s.totalXp}")
                }
            }

            file.writeText(csvContent, Charsets.UTF_8)

            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                file
            )

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "Class Reading Report - $className")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share or Save CSV"))
        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportRosterToPdf(studentsToExport: List<StudentStats>, isSupportOnly: Boolean = false) {
        if (studentsToExport.isEmpty()) {
            Toast.makeText(this, "No learner data available to export.", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val pdfDoc = PdfDocument()
            val pageWidth = 595
            val pageHeight = 842
            val margin = 36f
            val usableWidth = pageWidth - (margin * 2)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }

            var pageNumber = 1
            var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
            var page = pdfDoc.startPage(pageInfo)
            var canvas = page.canvas

            val dateStr = SimpleDateFormat("MMMM d, yyyy", Locale.US).format(Date())

            // Function to draw header
            fun drawHeader(c: Canvas, isFirstPage: Boolean) {
                // Top accent line
                fillPaint.color = Color.parseColor("#5341CD")
                c.drawRect(margin, 24f, pageWidth - margin, 27f, fillPaint)

                if (isFirstPage) {
                    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    paint.textSize = 9.5f
                    paint.color = Color.parseColor("#475569")
                    c.drawText("GABAI READING PLATFORM • ACADEMIC LITERACY REPORT", margin, 44f, paint)

                    paint.textSize = 8.5f
                    paint.color = Color.parseColor("#64748B")
                    c.drawText("Schools Division of Valenzuela City", margin, 56f, paint)

                    paint.textSize = 17f
                    paint.color = Color.parseColor("#0F172A")
                    val titleText = if (isSupportOnly) "Reading Support List" else "Class Reading Report"
                    c.drawText(titleText, margin, 78f, paint)

                    // Metadata Box
                    val boxTop = 90f
                    val boxBottom = 148f
                    fillPaint.color = Color.parseColor("#F8FAFC")
                    strokePaint.color = Color.parseColor("#E2E8F0")
                    strokePaint.strokeWidth = 1f
                    val metaRect = RectF(margin, boxTop, pageWidth - margin, boxBottom)
                    c.drawRoundRect(metaRect, 8f, 8f, fillPaint)
                    c.drawRoundRect(metaRect, 8f, 8f, strokePaint)

                    paint.textSize = 9f
                    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    paint.color = Color.parseColor("#334155")
                    c.drawText("Class: $className", margin + 14f, boxTop + 18f, paint)
                    c.drawText("Section: ${if (sectionName.isNotBlank()) sectionName else "General"}", margin + 14f, boxTop + 33f, paint)
                    c.drawText("Grade: ${if (grade.isNotBlank()) grade else "Secondary"}", margin + 14f, boxTop + 48f, paint)

                    val midX = margin + (usableWidth / 2f)
                    c.drawText("School ID: ${if (schoolId.isNotBlank()) schoolId else "Valenzuela"}", midX, boxTop + 18f, paint)
                    c.drawText("Date: $dateStr", midX, boxTop + 33f, paint)
                    c.drawText("Total Learners: ${studentsToExport.size}", midX, boxTop + 48f, paint)

                    // Summary KPI Cards
                    val kpiTop = 158f
                    val kpiHeight = 42f
                    val kpiGap = 8f
                    val kpiWidth = (usableWidth - (kpiGap * 2)) / 3f

                    val avgScoreVal = if (studentsToExport.isNotEmpty()) {
                        studentsToExport.map { it.averageScore }.average().toInt()
                    } else 0
                    val avgStreakVal = if (studentsToExport.isNotEmpty()) {
                        studentsToExport.map { it.streak }.average().toInt()
                    } else 0
                    val supportCount = studentsToExport.count { it.averageScore < 60 || it.isAtRisk }
                    val highCount = studentsToExport.count { it.averageScore >= 85 }
                    val midCount = (studentsToExport.size - highCount - supportCount).coerceAtLeast(0)

                    // KPI 1: Class Average
                    val kpi1Rect = RectF(margin, kpiTop, margin + kpiWidth, kpiTop + kpiHeight)
                    fillPaint.color = Color.parseColor("#F0FDF4")
                    strokePaint.color = Color.parseColor("#BBF7D0")
                    c.drawRoundRect(kpi1Rect, 6f, 6f, fillPaint)
                    c.drawRoundRect(kpi1Rect, 6f, 6f, strokePaint)

                    paint.textSize = 13f
                    paint.color = Color.parseColor("#15803D")
                    c.drawText("$avgScoreVal%", margin + 10f, kpiTop + 22f, paint)
                    paint.textSize = 8f
                    paint.color = Color.parseColor("#166534")
                    c.drawText("Average Score", margin + 10f, kpiTop + 34f, paint)

                    // KPI 2: Average Streak
                    val kpi2X = margin + kpiWidth + kpiGap
                    val kpi2Rect = RectF(kpi2X, kpiTop, kpi2X + kpiWidth, kpiTop + kpiHeight)
                    fillPaint.color = Color.parseColor("#FFFBEB")
                    strokePaint.color = Color.parseColor("#FDE68A")
                    c.drawRoundRect(kpi2Rect, 6f, 6f, fillPaint)
                    c.drawRoundRect(kpi2Rect, 6f, 6f, strokePaint)

                    paint.textSize = 13f
                    paint.color = Color.parseColor("#B45309")
                    c.drawText("$avgStreakVal Days", kpi2X + 10f, kpiTop + 22f, paint)
                    paint.textSize = 8f
                    paint.color = Color.parseColor("#92400E")
                    c.drawText("Average Streak", kpi2X + 10f, kpiTop + 34f, paint)

                    // KPI 3: Breakdown
                    val kpi3X = kpi2X + kpiWidth + kpiGap
                    val kpi3Rect = RectF(kpi3X, kpiTop, kpi3X + kpiWidth, kpiTop + kpiHeight)
                    fillPaint.color = Color.parseColor("#F8FAFC")
                    strokePaint.color = Color.parseColor("#E2E8F0")
                    c.drawRoundRect(kpi3Rect, 6f, 6f, fillPaint)
                    c.drawRoundRect(kpi3Rect, 6f, 6f, strokePaint)

                    paint.textSize = 10.5f
                    paint.color = Color.parseColor("#1E293B")
                    c.drawText("$highCount High • $midCount Mid • $supportCount Support", kpi3X + 8f, kpiTop + 21f, paint)
                    paint.textSize = 8f
                    paint.color = Color.parseColor("#64748B")
                    c.drawText("Mastery Breakdown", kpi3X + 8f, kpiTop + 34f, paint)
                } else {
                    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    paint.textSize = 10f
                    paint.color = Color.parseColor("#475569")
                    c.drawText("$className — Reading Report (Page $pageNumber)", margin, 44f, paint)
                }
            }

            // Function to draw Table Header
            fun drawTableHeader(c: Canvas, topY: Float) {
                fillPaint.color = Color.parseColor("#EEF2FF")
                strokePaint.color = Color.parseColor("#C7D2FE")
                val headerRect = RectF(margin, topY, pageWidth - margin, topY + 20f)
                c.drawRoundRect(headerRect, 4f, 4f, fillPaint)
                c.drawRoundRect(headerRect, 4f, 4f, strokePaint)

                paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                paint.textSize = 8f
                paint.color = Color.parseColor("#3730A3")

                c.drawText("#", margin + 6f, topY + 14f, paint)
                c.drawText("Learner Name", margin + 26f, topY + 14f, paint)
                c.drawText("Sex", margin + 185f, topY + 14f, paint)
                c.drawText("Status", margin + 225f, topY + 14f, paint)
                c.drawText("Score", margin + 315f, topY + 14f, paint)
                c.drawText("Words", margin + 365f, topY + 14f, paint)
                c.drawText("Quizzes", margin + 420f, topY + 14f, paint)
                c.drawText("Streak", margin + 475f, topY + 14f, paint)
            }

            // Draw first page header
            drawHeader(canvas, true)
            var currentY = 212f
            drawTableHeader(canvas, currentY)
            currentY += 24f

            val rowHeight = 17f
            val maxRowsY = pageHeight - 110f // room for signatures or footer

            studentsToExport.forEachIndexed { index, s ->
                if (currentY + rowHeight > maxRowsY) {
                    // Draw page footer before closing
                    paint.textSize = 7.5f
                    paint.color = Color.parseColor("#94A3B8")
                    paint.typeface = Typeface.DEFAULT
                    canvas.drawText("GabAI Reading Assistant • Classroom Literacy Record", margin, pageHeight - 20f, paint)
                    canvas.drawText("Page $pageNumber", pageWidth - margin - 35f, pageHeight - 20f, paint)

                    pdfDoc.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    page = pdfDoc.startPage(pageInfo)
                    canvas = page.canvas

                    drawHeader(canvas, false)
                    currentY = 56f
                    drawTableHeader(canvas, currentY)
                    currentY += 24f
                }

                // Row background (zebra striping)
                if (index % 2 == 1) {
                    fillPaint.color = Color.parseColor("#F8FAFC")
                    canvas.drawRect(margin, currentY, pageWidth - margin, currentY + rowHeight, fillPaint)
                }

                // Row bottom border
                strokePaint.color = Color.parseColor("#F1F5F9")
                strokePaint.strokeWidth = 0.8f
                canvas.drawLine(margin, currentY + rowHeight, pageWidth - margin, currentY + rowHeight, strokePaint)

                // Text
                paint.textSize = 8f
                paint.typeface = Typeface.DEFAULT
                paint.color = Color.parseColor("#475569")
                canvas.drawText("${index + 1}", margin + 6f, currentY + 12f, paint)

                paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                paint.color = Color.parseColor("#0F172A")
                val cleanName = if (s.name.length > 24) s.name.substring(0, 22) + "…" else s.name
                canvas.drawText(cleanName, margin + 26f, currentY + 12f, paint)

                // Sex column
                val sexLabel = if (s.gender.startsWith("m")) "Male" else if (s.gender.startsWith("f")) "Female" else "-"
                paint.typeface = Typeface.DEFAULT
                paint.textSize = 7.5f
                paint.color = Color.parseColor("#475569")
                canvas.drawText(sexLabel, margin + 185f, currentY + 12f, paint)

                // Status label
                val (tierColor, tierText) = when {
                    s.averageScore >= 85 -> Pair("#059669", "Mastery")
                    s.averageScore >= 60 -> Pair("#D97706", "Proficient")
                    else -> Pair("#E11D48", "Needs Support")
                }
                paint.color = Color.parseColor(tierColor)
                paint.textSize = 7.5f
                paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                canvas.drawText(tierText, margin + 225f, currentY + 12f, paint)

                paint.color = Color.parseColor("#334155")
                paint.typeface = Typeface.DEFAULT
                canvas.drawText("${s.averageScore}%", margin + 310f, currentY + 12f, paint)
                canvas.drawText("${s.wordsMastered}", margin + 365f, currentY + 12f, paint)
                canvas.drawText("${s.totalQuizzes}", margin + 420f, currentY + 12f, paint)
                canvas.drawText("${s.streak}d", margin + 475f, currentY + 12f, paint)

                currentY += rowHeight
            }

            // Signatory Block (Check if enough room, else create last page)
            if (currentY + 70f > pageHeight - 35f) {
                paint.textSize = 7.5f
                paint.color = Color.parseColor("#94A3B8")
                paint.typeface = Typeface.DEFAULT
                canvas.drawText("GabAI Reading Assistant • Classroom Literacy Record", margin, pageHeight - 20f, paint)
                canvas.drawText("Page $pageNumber", pageWidth - margin - 35f, pageHeight - 20f, paint)

                pdfDoc.finishPage(page)
                pageNumber++
                pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                page = pdfDoc.startPage(pageInfo)
                canvas = page.canvas
                drawHeader(canvas, false)
                currentY = 65f
            } else {
                currentY += 20f
            }

            // Draw signatures
            val sigLineY = currentY + 26f
            strokePaint.color = Color.parseColor("#94A3B8")
            strokePaint.strokeWidth = 1f

            // Left: Prepared by Teacher
            canvas.drawLine(margin + 16f, sigLineY, margin + 180f, sigLineY, strokePaint)
            paint.textSize = 8f
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paint.color = Color.parseColor("#334155")
            canvas.drawText("Prepared by:", margin + 16f, sigLineY - 6f, paint)
            paint.typeface = Typeface.DEFAULT
            paint.color = Color.parseColor("#64748B")
            canvas.drawText("Subject Teacher / Class Adviser", margin + 16f, sigLineY + 12f, paint)

            // Right: Noted by Principal
            val rightSigX = pageWidth - margin - 180f
            canvas.drawLine(rightSigX, sigLineY, pageWidth - margin - 16f, sigLineY, strokePaint)
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paint.color = Color.parseColor("#334155")
            canvas.drawText("Noted by:", rightSigX, sigLineY - 6f, paint)
            paint.typeface = Typeface.DEFAULT
            paint.color = Color.parseColor("#64748B")
            canvas.drawText("School Head / Principal", rightSigX, sigLineY + 12f, paint)

            // Final page footer
            paint.textSize = 7.5f
            paint.color = Color.parseColor("#94A3B8")
            paint.typeface = Typeface.DEFAULT
            canvas.drawText("GabAI Reading Assistant • Classroom Literacy Record", margin, pageHeight - 20f, paint)
            canvas.drawText("Page $pageNumber", pageWidth - margin - 35f, pageHeight - 20f, paint)

            pdfDoc.finishPage(page)

            // Save PDF to cache
            val safeSection = if (sectionName.isNotBlank()) sectionName else className
            val cleanPrefix = if (isSupportOnly) "Reading_Support_Report" else "Class_Reading_Report"
            val fileName = "${cleanPrefix}_${safeSection.replace("\\s+".toRegex(), "_")}.pdf"
            val file = File(cacheDir, fileName)

            val outputStream = FileOutputStream(file)
            pdfDoc.writeTo(outputStream)
            outputStream.flush()
            outputStream.close()
            pdfDoc.close()

            // Share / Print via Android Intent
            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                file
            )

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_SUBJECT, "Class Reading Report - $className")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share or Print PDF Report"))
        } catch (e: Exception) {
            Toast.makeText(this, "PDF export failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}