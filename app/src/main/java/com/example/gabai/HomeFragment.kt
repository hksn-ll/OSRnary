package com.example.gabai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.example.gabai.databinding.FragmentHomeBinding
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.Manifest
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import android.os.Build

class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    private var currentCompletedQuests: List<String> = emptyList()
    private var userListener: ListenerRegistration? = null
    private var assessmentListener: ListenerRegistration? = null
    private var timedAssessmentListener: ListenerRegistration? = null
    private var announcementListener: ListenerRegistration? = null
    private var latestAnnouncement: Announcement? = null

    // This handles the pop-up result
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            // Permission allowed! Open the camera
            startActivity(Intent(requireContext(), CameraActivity::class.java))
        } else {
            // Permission denied
            com.example.gabai.GabAIUtils.showSnackbar(requireContext(), "Camera permission is required to scan books.")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        setupDashboard()
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        playEntranceAnimation()
    }

    fun playEntranceAnimation() {
        if (_binding == null || !isAdded) return
        val viewsToAnimate = listOfNotNull(
            binding.containerGreeting,
            binding.cardAnnouncementBanner.takeIf { it.visibility == View.VISIBLE },
            binding.cardHeroXp,
            binding.sectionDivisionTimedAssessment.takeIf { it.visibility == View.VISIBLE },
            binding.questBoardContainer.takeIf { it.visibility == View.VISIBLE },
            binding.sectionWeeklyAssessments.takeIf { it.visibility == View.VISIBLE },
            binding.headerYourJourney,
            binding.btnLearningProgress,
            binding.btnDailyQuests,
            binding.btnAchievements,
            binding.btnLeaderboard,
            binding.btnJoinClass,
            binding.headerTools,
            binding.btnOpenCamera,
            binding.btnOpenLibrary,
            binding.btnStartQuiz,
            binding.btnFavs,
            binding.btnHistory
        )
        GabAIUtils.animateCascade(viewsToAnimate, baseDelay = 30L, startDelayOffset = 180L)
    }

    override fun onResume() {
        super.onResume()
        updateFeatureLockState(XPManager.canEarnXP(requireContext()))
        loadActiveDivisionTimedAssessment()
        loadActiveWeeklyAssessments()
        loadActiveAnnouncements()
    }

    private fun setupDashboard() {
        val cachedName = requireContext().getSharedPreferences("GabAI_Prefs", Context.MODE_PRIVATE)
            .getString("cached_first_name", null)
        if (!cachedName.isNullOrEmpty()) {
            binding.tvGreetingTitle.text = "Hello, $cachedName!"
        }

        // Zero-latency pre-cache announcement display
        loadCachedAnnouncement()

        // Check lock status for the Leaderboard and Daily Quests UI
        updateFeatureLockState(XPManager.canEarnXP(requireContext()))

        loadActiveDivisionTimedAssessment()
        loadActiveWeeklyAssessments()

        GabAIUtils.addSpringPressEffect(binding.btnLearningProgress) {
            startActivity(Intent(requireContext(), ProgressDashboardActivity::class.java))
        }
        GabAIUtils.addSpringPressEffect(binding.btnAchievements) {
            startActivity(Intent(requireContext(), AchievementsActivity::class.java))
        }
        GabAIUtils.addSpringPressEffect(binding.btnDailyQuests) {
            if (com.example.gabai.XPManager.canEarnXP(requireContext())) {
                startActivity(Intent(requireContext(), DailyQuestsActivity::class.java))
            } else {
                com.example.gabai.GabAIUtils.showSnackbar(requireContext(), "Quests Locked! 🔒 Complete your Apprentice Quests first.")
            }
        }
        GabAIUtils.addSpringPressEffect(binding.btnLeaderboard) {
            if (com.example.gabai.XPManager.canEarnXP(requireContext())) {
                startActivity(Intent(requireContext(), LeaderboardActivity::class.java))
            } else {
                com.example.gabai.GabAIUtils.showSnackbar(
                    requireContext(),
                    "Leaderboard Locked! 🔒 Complete your Apprentice Quests to unlock the Ranking System."
                )
            }
        }
        GabAIUtils.addSpringPressEffect(binding.btnOpenLibrary) {
            val mainAct = activity as? MainActivity
            if (mainAct?.isBubbleActive() == true) {
                startActivity(Intent(requireContext(), LibraryActivity::class.java))
            } else {
                GabAIDialogs.showConfirmDialog(
                    context = requireContext(),
                    title = "Companion Required",
                    message = "Activate the GabAI Floating Bubble to assist your reading inside the Digital Library.",
                    confirmText = "Turn On & Open",
                    cancelText = "Cancel",
                    isDestructive = false,
                    iconRes = R.drawable.ic_floating_gabai_lens,
                    onConfirm = {
                        mainAct?.toggleBubble(enable = true) {
                            startActivity(Intent(requireContext(), LibraryActivity::class.java))
                        }
                    }
                )
            }
        }
        GabAIUtils.addSpringPressEffect(binding.btnOpenCamera) {
            val permission = Manifest.permission.CAMERA
            if (ContextCompat.checkSelfPermission(requireContext(), permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startActivity(Intent(requireContext(), CameraActivity::class.java))
            } else {
                requestPermissionLauncher.launch(permission)
            }
        }
        GabAIUtils.addSpringPressEffect(binding.btnStartQuiz) { startActivity(Intent(requireContext(), QuizActivity::class.java)) }
        binding.root.findViewById<View>(R.id.btn_how_srs_works)?.let { srsInfoBtn ->
            GabAIUtils.addSpringPressEffect(srsInfoBtn) {
                GabAIDialogs.showSrsExplainerDialog(requireContext(), "student")
            }
        }
        GabAIUtils.addSpringPressEffect(binding.btnFavs) { startActivity(Intent(requireContext(), FavoritesActivity::class.java)) }
        GabAIUtils.addSpringPressEffect(binding.btnHistory) { startActivity(Intent(requireContext(), HistoryActivity::class.java)) }

        val joinBtnId = resources.getIdentifier("btn_join_class", "id", requireContext().packageName)
        if (joinBtnId != 0) {
            binding.root.findViewById<android.widget.Button>(joinBtnId)?.let { btn ->
                GabAIUtils.addSpringPressEffect(btn) { showJoinClassDialog() }
            }
        }
        binding.root.findViewById<android.widget.Button>(R.id.btn_quest_details)?.let { btn ->
            GabAIUtils.addSpringPressEffect(btn) { showQuestDetailsDialog() }
        }
        setupQuestRowClickListener(R.id.row_quest_bubble, ApprenticeQuestHelper.QUEST_BUBBLE)
        setupQuestRowClickListener(R.id.row_quest_bubble_scan, ApprenticeQuestHelper.QUEST_BUBBLE_SCAN)
        setupQuestRowClickListener(R.id.row_quest_test, ApprenticeQuestHelper.QUEST_TEST)
        setupQuestRowClickListener(R.id.row_quest_scan, ApprenticeQuestHelper.QUEST_SCAN)
        setupQuestRowClickListener(R.id.row_quest_save, ApprenticeQuestHelper.QUEST_SAVE)
        setupQuestRowClickListener(R.id.row_quest_history, ApprenticeQuestHelper.QUEST_HISTORY)
        setupQuestRowClickListener(R.id.row_quest_detail, ApprenticeQuestHelper.QUEST_DETAIL)
        setupQuestRowClickListener(R.id.row_quest_library, ApprenticeQuestHelper.QUEST_LIBRARY)

        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        // Real-time listener for user progress & onboarding (non-blocking, cached data renders immediately)
        userListener?.remove()
        userListener = db.collection("users").document(uid).addSnapshotListener { snapshot, e ->

            if (e != null || snapshot == null || !snapshot.exists() || _binding == null || !isAdded) return@addSnapshotListener
            val firstName = snapshot.getString("firstName") ?: snapshot.getString("first_name") ?: ""
            if (firstName.isNotEmpty()) {
                binding.tvGreetingTitle.text = "Hello, $firstName!"
            }
            val currentLevel = snapshot.getLong("level")?.toInt() ?: 1
            val currentXP = snapshot.getLong("current_xp")?.toInt() ?: 0
            val currentStreak = snapshot.getLong("current_streak")?.toInt() ?: 0
            val maxXP = com.example.gabai.XPManager.getMaxXPForLevel(currentLevel)

            // Update live SM-2 Spaced Repetition Deck indicators on Recall Quiz card
            val srsTotalObj = snapshot.getLong("srs_total_words")
            if (srsTotalObj == null) {
                // Self-heal aggregate SM-2 telemetry for existing accounts on first open
                SrsTelemetrySync.syncForUser(uid)
            } else {
                val srsTotal = srsTotalObj.toInt()
                val srsDue = snapshot.getLong("srs_due_words")?.toInt() ?: 0
                val srsMastered = snapshot.getLong("words_mastered")?.toInt() ?: 0
                val srsAvgEf = snapshot.getDouble("srs_avg_ease_factor") ?: SrsScheduler.DEFAULT_EASE_FACTOR

                val tvDueBadge = binding.root.findViewById<TextView>(R.id.tv_srs_due_badge)
                val tvDeckMeta = binding.root.findViewById<TextView>(R.id.tv_srs_deck_meta)
                if (srsDue > 0) {
                    tvDueBadge?.text = "🔔 $srsDue Due"
                    tvDueBadge?.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#FEF3C7"))
                    tvDueBadge?.setTextColor(android.graphics.Color.parseColor("#B45309"))
                } else if (srsTotal > 0) {
                    tvDueBadge?.text = "✅ Caught Up"
                    tvDueBadge?.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#D1FAE5"))
                    tvDueBadge?.setTextColor(android.graphics.Color.parseColor("#047857"))
                } else {
                    tvDueBadge?.text = "SM-2 Ready"
                    tvDueBadge?.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#EEF2FF"))
                    tvDueBadge?.setTextColor(android.graphics.Color.parseColor("#5341CD"))
                }

                tvDeckMeta?.text = if (srsTotal > 0) {
                    val efStr = String.format(java.util.Locale.US, "%.2f", srsAvgEf)
                    "SM-2: $srsTotal words • $srsMastered mastered • Avg EF $efStr"
                } else {
                    "SM-2 Deck: Scan words to build your 1d → 6d schedule"
                }
            }

            // Onboarding gamification checks
            val rawIsOnboarded = snapshot.getBoolean("is_onboarded") ?: false
            val completedQuests = (snapshot.get("quests_completed") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList<String>()
            currentCompletedQuests = completedQuests // Save for the dialog

            // --- THE GRAND UNLOCK LOGIC (NOW REQUIRES 8 QUESTS) ---
            val isBubbleDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_BUBBLE)
            val isBubbleScanDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_BUBBLE_SCAN)
            val isTrialsDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_TEST) || completedQuests.contains("read")
            val isScanDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_SCAN)
            val isSaveDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_SAVE)
            val isHistoryDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_HISTORY)
            val isDetailDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_DETAIL)
            val isLibraryDone = completedQuests.contains(ApprenticeQuestHelper.QUEST_LIBRARY)
            val allQuestsDone = isBubbleDone && isBubbleScanDone && isTrialsDone && isScanDone && isSaveDone && isHistoryDone && isDetailDone && isLibraryDone

            // 🟢 CRITICAL SELF-HEALING: If an account was prematurely marked as is_onboarded = true
            // but has NOT completed all 8 apprentice quests, repair is_onboarded back to false!
            val isOnboarded = if (rawIsOnboarded && !allQuestsDone) {
                XPManager.setOnboarded(requireContext(), false)
                false
            } else {
                rawIsOnboarded
            }

            XPManager.syncFromFirestore(requireContext(), currentXP, currentLevel, isOnboarded)
            QuestManager.syncStreakFromFirestore(requireContext(), currentStreak)

            if (!isOnboarded && allQuestsDone) {
                XPManager.setOnboarded(requireContext(), true)
                updateFeatureLockState(true)
                binding.root.findViewById<View>(R.id.locked_xp_view).visibility = View.GONE
                binding.root.findViewById<View>(R.id.unlocked_xp_view).visibility = View.VISIBLE
                binding.root.findViewById<View>(R.id.quest_board_container).visibility = View.GONE

                binding.tvLevelLabel.text = "LEVEL $currentLevel"
                binding.tvXpLabel.text = "$currentXP / $maxXP XP"
                binding.xpProgressBar.max = maxXP
                binding.xpProgressBar.progress = currentXP

                // Show the massive engaging cheer!
                showGrandUnlockCelebration()
                return@addSnapshotListener
            }

            if (isOnboarded) {
                // UI: UNLOCKED STATE
                updateFeatureLockState(true)
                binding.root.findViewById<View>(R.id.locked_xp_view).visibility = View.GONE
                binding.root.findViewById<View>(R.id.unlocked_xp_view).visibility = View.VISIBLE
                binding.root.findViewById<View>(R.id.quest_board_container).visibility = View.GONE

                binding.tvLevelLabel.text = "LEVEL $currentLevel"
                binding.tvXpLabel.text = "$currentXP / $maxXP XP"
                binding.xpProgressBar.max = maxXP
                binding.xpProgressBar.progress = currentXP
            } else {
                // UI: LOCKED STATE (Apprentice Mode)
                updateFeatureLockState(false)
                binding.root.findViewById<View>(R.id.locked_xp_view).visibility = View.VISIBLE
                binding.root.findViewById<View>(R.id.unlocked_xp_view).visibility = View.GONE
                binding.root.findViewById<View>(R.id.quest_board_container).visibility = View.VISIBLE

                // Update badge and quest rows with clean Google Stitch styling
                val countDone = listOf(isBubbleDone, isBubbleScanDone, isTrialsDone, isScanDone, isSaveDone, isHistoryDone, isDetailDone, isLibraryDone).count { it }
                binding.root.findViewById<android.widget.TextView>(R.id.tv_quest_progress_badge)?.text = "$countDone of 8 Unlocked"

                setQuestRowState(R.id.row_quest_bubble, R.id.indicator_quest_bubble, R.id.quest_bubble, R.id.badge_quest_bubble, "Activate the Floating Bubble", isBubbleDone)
                setQuestRowState(R.id.row_quest_bubble_scan, R.id.indicator_quest_bubble_scan, R.id.quest_bubble_scan, R.id.badge_quest_bubble_scan, "Scan Text with Floating Bubble", isBubbleScanDone)
                setQuestRowState(R.id.row_quest_test, R.id.indicator_quest_test, R.id.quest_test, R.id.badge_quest_test, "Pass the Initiation Trials", isTrialsDone)
                setQuestRowState(R.id.row_quest_scan, R.id.indicator_quest_scan, R.id.quest_scan, R.id.badge_quest_scan, "Scan a text with the Camera", isScanDone)
                setQuestRowState(R.id.row_quest_save, R.id.indicator_quest_save, R.id.quest_save, R.id.badge_quest_save, "Save a word to Favorites", isSaveDone)
                setQuestRowState(R.id.row_quest_history, R.id.indicator_quest_history, R.id.quest_history, R.id.badge_quest_history, "Check your Scan History", isHistoryDone)
                setQuestRowState(R.id.row_quest_detail, R.id.indicator_quest_detail, R.id.quest_detail, R.id.badge_quest_detail, "View Saved Content", isDetailDone)
                setQuestRowState(R.id.row_quest_library, R.id.indicator_quest_library, R.id.quest_library, R.id.badge_quest_library, "Open the Digital Library", isLibraryDone)
            }
        }
    }

    private fun updateFeatureLockState(isUnlocked: Boolean) {
        if (_binding == null || !isAdded) return
        if (isUnlocked) {
            binding.tvLeaderboardTitle.text = "Leaderboard"
            binding.tvLeaderboardTitle.setTextColor(android.graphics.Color.parseColor("#161D1F"))
            binding.tvLeaderboardSubtitle.text = "Rank in your section"
            binding.tvLeaderboardSubtitle.setTextColor(android.graphics.Color.parseColor("#64748B"))
            binding.ivLeaderboardIcon.setImageResource(R.drawable.ic_leaderboard)
            binding.ivLeaderboardIcon.clearColorFilter()

            binding.tvDailyQuestsTitle.text = "Daily Quests"
            binding.tvDailyQuestsTitle.setTextColor(android.graphics.Color.parseColor("#161D1F"))
            binding.tvDailyQuestsSubtitle.text = "Daily tasks for bonus XP"
            binding.tvDailyQuestsSubtitle.setTextColor(android.graphics.Color.parseColor("#64748B"))
            binding.ivDailyQuestsIcon.setImageResource(R.drawable.ic_task_alt)
            binding.ivDailyQuestsIcon.clearColorFilter()
        } else {
            binding.tvLeaderboardTitle.text = "Leaderboard (Locked)"
            binding.tvLeaderboardTitle.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.tvLeaderboardSubtitle.text = "Complete Apprentice Quests to unlock"
            binding.tvLeaderboardSubtitle.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.ivLeaderboardIcon.setImageResource(R.drawable.ic_lock)
            binding.ivLeaderboardIcon.setColorFilter(android.graphics.Color.parseColor("#94A3B8"))

            binding.tvDailyQuestsTitle.text = "Daily Quests (Locked)"
            binding.tvDailyQuestsTitle.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.tvDailyQuestsSubtitle.text = "Complete Apprentice Quests to unlock"
            binding.tvDailyQuestsSubtitle.setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            binding.ivDailyQuestsIcon.setImageResource(R.drawable.ic_lock)
            binding.ivDailyQuestsIcon.setColorFilter(android.graphics.Color.parseColor("#94A3B8"))
        }
    }

    private fun setQuestRowState(
        containerId: Int,
        indicatorId: Int,
        textId: Int,
        badgeId: Int?,
        title: String,
        isDone: Boolean
    ) {
        val container = binding.root.findViewById<View>(containerId) ?: return
        val indicator = binding.root.findViewById<android.widget.ImageView>(indicatorId)
        val textView = binding.root.findViewById<android.widget.TextView>(textId)
        val badge = if (badgeId != null) binding.root.findViewById<View>(badgeId) else null

        textView?.text = title

        if (isDone) {
            container.setBackgroundResource(R.drawable.bg_quest_row_done)
            indicator?.setBackgroundResource(R.drawable.bg_badge_mint)
            indicator?.setImageResource(R.drawable.ic_check_bold)
            indicator?.setColorFilter(android.graphics.Color.parseColor("#006B55"))
            indicator?.setPadding(10, 10, 10, 10)
            textView?.setTextColor(android.graphics.Color.parseColor("#64748B"))
            textView?.paintFlags = (textView?.paintFlags ?: 0) or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            badge?.visibility = View.VISIBLE
        } else {
            container.setBackgroundResource(R.drawable.bg_quest_row_pending)
            indicator?.setBackgroundResource(R.drawable.bg_quest_indicator_pending)
            indicator?.setImageResource(R.drawable.ic_radio_button_unchecked)
            indicator?.setColorFilter(android.graphics.Color.parseColor("#94A3B8"))
            indicator?.setPadding(8, 8, 8, 8)
            textView?.setTextColor(android.graphics.Color.parseColor("#161D1F"))
            textView?.paintFlags = (textView?.paintFlags ?: 0) and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
            badge?.visibility = View.GONE
        }
    }

    private fun setupQuestRowClickListener(rowId: Int, questId: String) {
        binding.root.findViewById<View>(rowId)?.let { row ->
            GabAIUtils.addSpringPressEffect(row) {
                GabAIDialogs.showQuestNavigationDialog(requireContext(), questId)
            }
        }
    }

    private fun showQuestDetailsDialog() {
        // Launch the epic full-screen Quest Details Activity!
        startActivity(Intent(requireContext(), QuestDetailsActivity::class.java))
    }
    private fun showGrandUnlockCelebration() {
        GabAIDialogs.showNoticeDialog(
            context = requireContext(),
            title = "RANK UNLOCKED!",
            message = "Incredible work! You have mastered all the basic tools and passed the trials. Your Leveling System is now permanently unlocked.\n\nGo forth and start earning XP!",
            buttonText = "Accept Rank & Enter GabAI",
            badgeIcon = "🏆",
            cancelable = false
        )
    }
    private fun showJoinClassDialog() {
        GabAIDialogs.showJoinClassDialog(
            requireContext(),
            onScanQrClicked = { activeDialog ->
                activeDialog.dismiss()
                startGoogleQrScan()
            },
            onJoinCodeSubmitted = { activeDialog, code ->
                activeDialog.dismiss()
                joinClassWithCode(code)
            }
        )
    }

    private fun startGoogleQrScan() {
        try {
            val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            val scanner = com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(requireContext(), options)

            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    val rawValue = barcode.rawValue?.trim() ?: ""
                    val cleanCode = extractCleanJoinCode(rawValue)
                    if (cleanCode.length == 6) {
                        try {
                            GabAIUtils.performHaptic(requireView(), android.view.HapticFeedbackConstants.CONFIRM)
                        } catch (_: Exception) {}
                        joinClassWithCode(cleanCode)
                    } else {
                        GabAIUtils.showSnackbar(requireContext(), "Scanned code '$cleanCode' is not a valid 6-character Teacher Code.")
                    }
                }
                .addOnCanceledListener {
                    // User canceled scanning
                }
                .addOnFailureListener { e ->
                    GabAIUtils.showSnackbar(requireContext(), "Scan failed: ${e.message}")
                }
        } catch (e: Exception) {
            GabAIUtils.showSnackbar(requireContext(), "Could not launch scanner: ${e.message}")
        }
    }

    private fun extractCleanJoinCode(raw: String): String {
        var result = raw.trim()
        if (result.contains("/")) {
            result = result.substringAfterLast("/")
        }
        if (result.contains(":")) {
            result = result.substringAfterLast(":")
        }
        return result.replace(Regex("[^A-Za-z0-9]"), "").uppercase()
    }

    private fun joinClassWithCode(joinCode: String) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        GabAIUtils.showGlobalLoading(requireContext())

        // 1. Find the Teacher with this Join Code
        db.collection("users")
            .whereEqualTo("role", "teacher")
            .whereEqualTo("joinCode", joinCode)
            .get()
            .addOnSuccessListener { userSnaps ->
                if (userSnaps.isEmpty) {
                    GabAIUtils.hideGlobalLoading(requireContext())
                    GabAIUtils.showSnackbar(requireContext(), "No teacher found with that code.")
                    return@addOnSuccessListener
                }

                val teacherDoc = userSnaps.documents[0]
                val teacherId = teacherDoc.id
                val teacherSchoolId = teacherDoc.getString("schoolId") ?: "" // 🟢 NEW: Get Teacher's School ID
                val isTeacherApproved = teacherDoc.getBoolean("isApproved") ?: false

                // 🟢 STRICT CHECK: Enforce Faculty Accreditation
                if (!isTeacherApproved) {
                    GabAIUtils.hideGlobalLoading(requireContext())
                    GabAIDialogs.showNoticeDialog(
                        context = requireContext(),
                        title = "Faculty Account Inactive ⚠️",
                        message = "This educator's account is currently pending verification or has been deactivated by school administration. You cannot join this class at this time.",
                        buttonText = "Understood",
                        badgeIcon = "⚠️"
                    )
                    return@addOnSuccessListener
                }

                // 2. Fetch the student's data
                db.collection("users").document(uid).get().addOnSuccessListener { studentDoc ->
                    val studentSchoolId = studentDoc.getString("schoolId") ?: ""

                    // ==========================================
                    // 🟢 STRICT CHECK: Enforce School Boundaries
                    // ==========================================
                    if (teacherSchoolId.isBlank() || studentSchoolId.isBlank() || !teacherSchoolId.equals(studentSchoolId, ignoreCase = true)) {
                        GabAIUtils.hideGlobalLoading(requireContext())
                        GabAIDialogs.showNoticeDialog(
                            context = requireContext(),
                            title = "School Boundary Alert 🚫",
                            message = "This QR / Teacher Code belongs to a teacher from another school. You can only join classes within your own registered school.",
                            buttonText = "Understood",
                            badgeIcon = "🚫"
                        )
                        return@addOnSuccessListener
                    }
                    // ==========================================

                    val studentSection = studentDoc.getString("section") ?: ""
                    val studentGrade = studentDoc.getString("grade") ?: ""

                    if (studentGrade.isEmpty() || studentSection.isEmpty()) {
                        GabAIUtils.hideGlobalLoading(requireContext())
                        GabAIDialogs.showNoticeDialog(
                            context = requireContext(),
                            title = "Incomplete Profile ⚠️",
                            message = "Your account is missing grade or section information. Please contact your class adviser to set up your section first.",
                            buttonText = "Understood",
                            badgeIcon = "⚠️"
                        )
                        return@addOnSuccessListener
                    }

                    val fullClassName = "$studentGrade - $studentSection"
                    val teacherName = teacherDoc.getString("name") ?: "Teacher"

                    // Check if this class already exists for this section in the school
                    db.collection("classes")
                        .whereEqualTo("schoolId", studentSchoolId)
                        .whereEqualTo("className", fullClassName)
                        .get()
                        .addOnSuccessListener { classSnaps ->
                            GabAIUtils.hideGlobalLoading(requireContext())
                            if (classSnaps.isEmpty) {
                                // Strictly reject: Students NEVER create classrooms
                                GabAIDialogs.showNoticeDialog(
                                    context = requireContext(),
                                    title = "Classroom Not Found 🏫",
                                    message = "Your class adviser has not created section '$fullClassName' yet. Please ask your class adviser to create this section before joining subject classes.",
                                    buttonText = "Understood",
                                    badgeIcon = "🏫"
                                )
                            } else {
                                val classDoc = classSnaps.documents[0]
                                val classDocId = classDoc.id
                                val joinedList = classDoc.get("joinedStudents") as? List<*> ?: emptyList<Any>()
                                val teacherIds = classDoc.get("teacherIds") as? List<*> ?: emptyList<Any>()
                                @Suppress("UNCHECKED_CAST")
                                val subjectEnrollments = classDoc.get("subjectEnrollments") as? Map<String, List<*>>
                                val teacherStudentList = subjectEnrollments?.get(teacherId) ?: emptyList<Any>()

                                val alreadyStudentJoined = teacherStudentList.contains(uid) || (joinedList.contains(uid) && teacherIds.contains(teacherId) && subjectEnrollments == null)

                                if (alreadyStudentJoined) {
                                    GabAIUtils.showSnackbar(requireContext(), "You are already enrolled in $teacherName's class for $fullClassName!")
                                    return@addOnSuccessListener
                                }

                                val updates = hashMapOf<String, Any>(
                                    "teacherIds" to com.google.firebase.firestore.FieldValue.arrayUnion(teacherId),
                                    "joinedStudents" to com.google.firebase.firestore.FieldValue.arrayUnion(uid),
                                    "subjectEnrollments.$teacherId" to com.google.firebase.firestore.FieldValue.arrayUnion(uid)
                                )

                                db.collection("classes").document(classDocId)
                                    .update(updates)
                                    .addOnSuccessListener {
                                        db.collection("users").document(uid).update(
                                            mapOf(
                                                "enrolledTeacherIds" to com.google.firebase.firestore.FieldValue.arrayUnion(teacherId),
                                                "enrolledClasses" to com.google.firebase.firestore.FieldValue.arrayUnion(classDocId)
                                            )
                                        )
                                        GabAIUtils.showSnackbar(requireContext(), "Successfully joined $teacherName's class for $fullClassName! 🎉")
                                    }
                                    .addOnFailureListener { e ->
                                        GabAIUtils.showSnackbar(requireContext(), "Failed to join: ${e.message}")
                                    }
                            }
                        }
                }
            }
            .addOnFailureListener {
                GabAIUtils.hideGlobalLoading(requireContext())
                GabAIUtils.showSnackbar(requireContext(), "Error connecting to server.")
            }
    }

    // =========================================================================
    // 🏛️ COGNITIVE & DEMOGRAPHIC MATCHING HELPERS
    // =========================================================================
    private fun isGradeMatching(docGradeRaw: String?, studentGradeRaw: String?): Boolean {
        val docGrade = docGradeRaw?.trim() ?: ""
        val studentGrade = studentGradeRaw?.trim() ?: ""

        // If assessment has no grade restriction, student has no grade set, or assessment is division-universal
        if (docGrade.isEmpty() || studentGrade.isEmpty() ||
            docGrade.equals("ALL", ignoreCase = true) || docGrade.contains("ALL", ignoreCase = true)) {
            return true
        }

        // Extract student's numeric grade (e.g. "Grade 7" -> 7, "7 - Rizal" -> 7, "8" -> 8)
        val studentNumMatch = Regex("\\b(7|8|9|10)\\b").find(studentGrade)
        val studentGradeNum = studentNumMatch?.value?.toIntOrNull()

        // Full Junior High School range check (Grades 7-10)
        val isFullJhsRange = docGrade.contains("7-10") ||
                docGrade.contains("Junior High", ignoreCase = true) ||
                (docGrade.contains("7") && docGrade.contains("10"))
        if (isFullJhsRange) {
            return studentGradeNum == null || studentGradeNum in 7..10
        }

        // Targeted specific grade numbers (e.g., "Grade 7 Only" -> [7])
        if (studentGradeNum != null) {
            val docNumMatches = Regex("\\b(7|8|9|10)\\b").findAll(docGrade).mapNotNull { it.value.toIntOrNull() }.toList()
            if (docNumMatches.isNotEmpty()) {
                return studentGradeNum in docNumMatches
            }
        }

        // Fallback fuzzy contains
        return docGrade.contains(studentGrade, ignoreCase = true) || studentGrade.contains(docGrade, ignoreCase = true)
    }

    private fun isSchoolOrDistrictMatching(doc: com.google.firebase.firestore.DocumentSnapshot, studentSchoolId: String?): Boolean {
        val docSchoolId = doc.getString("schoolId")?.trim() ?: ""
        val docDistrict = doc.getString("districtScope")?.trim() ?: ""
        val sSchoolId = studentSchoolId?.trim() ?: ""

        val isDocUniversal = (docSchoolId.isEmpty() || docSchoolId.equals("ALL", ignoreCase = true)) &&
                (docDistrict.isEmpty() || docDistrict.equals("ALL", ignoreCase = true) || docDistrict.contains("ALL", ignoreCase = true))
        if (isDocUniversal) return true

        if (sSchoolId.isEmpty()) return true

        if (docSchoolId.isNotEmpty() && !docSchoolId.equals("ALL", ignoreCase = true)) {
            if (docSchoolId.equals(sSchoolId, ignoreCase = true)) return true
        }

        if (docDistrict.isNotEmpty() && !docDistrict.equals("ALL", ignoreCase = true)) {
            val studentSchool = SchoolRepository.defaultSchools.firstOrNull { it.schoolId == sSchoolId }
            val studentDistrict = studentSchool?.district ?: ""
            if (studentDistrict.isNotEmpty()) {
                if (docDistrict.contains("District 1", ignoreCase = true) && studentDistrict.contains("District 1", ignoreCase = true)) return true
                if (docDistrict.contains("District 2", ignoreCase = true) && studentDistrict.contains("District 2", ignoreCase = true)) return true
            }
        }

        return (docSchoolId.isEmpty() || docSchoolId.equals("ALL", ignoreCase = true)) &&
                (docDistrict.isEmpty() || docDistrict.equals("ALL", ignoreCase = true))
    }

    // =========================================================================
    // 🏛️ LOAD ACTIVE SDO DIVISION STANDARDIZED TIMED ASSESSMENT
    // =========================================================================
    private fun loadActiveDivisionTimedAssessment() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()
        val prefs = requireContext().getSharedPreferences("GabAI_Prefs", Context.MODE_PRIVATE)

        db.collection("users").document(uid).get().addOnSuccessListener { userDoc ->
            if (!isAdded || _binding == null) return@addOnSuccessListener
            val studentSchoolId = userDoc.getString("schoolId") ?: prefs.getString("cached_user_school_id", "") ?: ""
            val studentGrade = userDoc.getString("grade") ?: userDoc.getString("gradeLevel") ?: prefs.getString("cached_user_grade", "") ?: ""

            fun bindDoc(targetDoc: com.google.firebase.firestore.DocumentSnapshot, count: Int, subDoc: com.google.firebase.firestore.DocumentSnapshot?) {
                if (!isAdded || _binding == null) return
                binding.tvDivisionTimedStatusBadge.text = if (count > 1) "$count Active Tests" else "SDO Official"

                val assessmentId = targetDoc.id
                val title = targetDoc.getString("title") ?: "Phil-IRI Standardized Reading Assessment"
                val purpose = targetDoc.getString("assessmentPurpose") ?: "Phil-IRI Pre-Test (Diagnostic)"
                val compactPurpose = purpose.replace(Regex("\\s*\\(.*?\\)"), "").trim().ifEmpty { purpose }
                val timerMins = targetDoc.getLong("timerMinutes")?.toInt() ?: targetDoc.getLong("durationMinutes")?.toInt() ?: 20
                val wordCount = targetDoc.getLong("passageWordCount")?.toInt() ?: 280
                val rawDistrict = targetDoc.getString("districtScope") ?: "All Valenzuela Schools"
                val district = if (rawDistrict.equals("ALL", ignoreCase = true)) "All Valenzuela Schools" else rawDistrict

                binding.tvDivTimedTitle.text = title
                binding.tvDivTimedPurposePill.text = compactPurpose
                binding.tvDivTimedTimerBadge.text = "⏱️ $timerMins min limit"
                binding.tvDivTimedMeta.text = "$district • Standardized Passage (~$wordCount words)${if (count > 1) " • 1 of $count Assigned" else ""}"
                binding.sectionDivisionTimedAssessment.visibility = View.VISIBLE

                if (subDoc != null && subDoc.exists()) {
                    val score = subDoc.getLong("score")?.toInt() ?: 0
                    val total = subDoc.getLong("totalQuestions")?.toInt() ?: 5
                    val pct = subDoc.getLong("percentage")?.toInt() ?: ((score * 100) / total.coerceAtLeast(1))
                    val wpm = subDoc.getLong("readingSpeedWpm")?.toInt() ?: 0
                    val philIriLevel = subDoc.getString("philIriLevel") ?: (if (pct >= 80) "Independent" else if (pct >= 59) "Instructional" else "Frustration")

                    val speedTag = if (wpm > 0) " • ${wpm} WPM" else ""
                    val statusIcon = if (pct <= 58) "⚠️" else "✓"
                    binding.tvDivTimedScorePill.visibility = View.VISIBLE
                    binding.tvDivTimedScorePill.text = "Phil-IRI: $philIriLevel ($score/$total • $pct%$speedTag) $statusIcon"

                    val (bgTint, textCol) = when {
                        pct >= 80 -> Pair("#D1FAE5", "#065F46")
                        pct >= 59 -> Pair("#E0E7FF", "#3730A3")
                        else -> Pair("#FEE2E2", "#991B1B")
                    }
                    binding.tvDivTimedScorePill.setBackgroundResource(R.drawable.bg_level_pill)
                    binding.tvDivTimedScorePill.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(bgTint))
                    binding.tvDivTimedScorePill.setTextColor(android.graphics.Color.parseColor(textCol))

                    binding.btnActionDivTimed.setBackgroundResource(R.drawable.btn_gradient_stitch)
                    if (pct <= 58) {
                        binding.btnActionDivTimed.text = "View Diagnostic & Remedial ➔"
                        binding.btnActionDivTimed.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#E11D48"))
                    } else {
                        binding.btnActionDivTimed.text = "View Diagnostic Report ➔"
                        binding.btnActionDivTimed.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#00B894"))
                    }
                } else {
                    binding.tvDivTimedScorePill.visibility = View.GONE
                    binding.btnActionDivTimed.text = "Take Timed Assessment ➔"
                    binding.btnActionDivTimed.setBackgroundResource(R.drawable.btn_gradient_stitch)
                    binding.btnActionDivTimed.backgroundTintList = null
                }

                val launchTimedAssessment = {
                    val ctx = context
                    if (ctx != null) {
                        val intent = Intent(ctx, TimedAssessmentActivity::class.java).apply {
                            putExtra("ASSESSMENT_ID", assessmentId)
                        }
                        startActivity(intent)
                    }
                }

                GabAIUtils.addSpringPressEffect(binding.cardDivisionTimedAssessment) {
                    GabAIUtils.performHaptic(binding.cardDivisionTimedAssessment)
                    launchTimedAssessment()
                }

                binding.btnActionDivTimed.setOnClickListener {
                    launchTimedAssessment()
                }
            }

            fun processMatchingAssessments(validDocs: List<com.google.firebase.firestore.DocumentSnapshot>) {
                if (validDocs.isEmpty()) {
                    binding.sectionDivisionTimedAssessment.visibility = View.GONE
                    return
                }

                // Query submissions by this student to prioritize untaken assessments
                db.collection("timed_assessment_submissions")
                    .whereEqualTo("studentUid", uid)
                    .get()
                    .addOnSuccessListener { subSnaps ->
                        if (!isAdded || _binding == null) return@addOnSuccessListener
                        val submissionMap = subSnaps.documents.associateBy { it.getString("assessmentId") ?: "" }

                        // Prioritize first UNTAKEN assessment
                        val untakenDoc = validDocs.firstOrNull { !submissionMap.containsKey(it.id) }
                        if (untakenDoc != null) {
                            bindDoc(untakenDoc, validDocs.size, null)
                        } else {
                            // All are taken, bind the first/most recent with its submission data
                            val chosenDoc = validDocs.first()
                            bindDoc(chosenDoc, validDocs.size, submissionMap[chosenDoc.id])
                        }
                    }
                    .addOnFailureListener {
                        // Fallback: Bind without submission check
                        bindDoc(validDocs.first(), validDocs.size, null)
                    }
            }

            fun checkWeeklyFallback() {
                db.collection("weekly_assessments")
                    .whereEqualTo("status", "active")
                    .whereEqualTo("isDivisionUniform", true)
                    .get()
                    .addOnSuccessListener { weeklySnaps ->
                        if (!isAdded || _binding == null) return@addOnSuccessListener
                        val validWeekly = weeklySnaps.documents.filter { doc ->
                            val docGrade = doc.getString("grade") ?: ""
                            isSchoolOrDistrictMatching(doc, studentSchoolId) && isGradeMatching(docGrade, studentGrade)
                        }
                        processMatchingAssessments(validWeekly)
                    }
                    .addOnFailureListener {
                        if (isAdded && _binding != null) {
                            binding.sectionDivisionTimedAssessment.visibility = View.GONE
                        }
                    }
            }

            timedAssessmentListener?.remove()
            timedAssessmentListener = db.collection("division_timed_assessments")
                .whereEqualTo("status", "active")
                .addSnapshotListener { snapshots, error ->
                    if (!isAdded || _binding == null) return@addSnapshotListener
                    if (error != null || snapshots == null || snapshots.isEmpty) {
                        checkWeeklyFallback()
                        return@addSnapshotListener
                    }

                    val validDocs = snapshots.documents.filter { doc ->
                        val docGrade = doc.getString("grade") ?: ""
                        isSchoolOrDistrictMatching(doc, studentSchoolId) && isGradeMatching(docGrade, studentGrade)
                    }

                    if (validDocs.isEmpty()) {
                        checkWeeklyFallback()
                    } else {
                        processMatchingAssessments(validDocs)
                    }
                }
        }
    }

    // =========================================================================
    // 🟢 LOAD ACTIVE WEEKLY ASSESSMENTS FOR STUDENT
    // =========================================================================
    private fun loadActiveWeeklyAssessments() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        db.collection("users").document(uid).get().addOnSuccessListener { userDoc ->
            if (!isAdded || _binding == null) return@addOnSuccessListener
            val studentSchoolId = userDoc.getString("schoolId") ?: ""
            val studentGrade = userDoc.getString("grade") ?: ""
            val studentSection = userDoc.getString("section") ?: ""
            val studentEnrolledClasses = (userDoc.get("enrolledClasses") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList<String>()

            assessmentListener?.remove()
            assessmentListener = db.collection("weekly_assessments")
                .whereEqualTo("status", "active")
                .addSnapshotListener { snapshots, error ->
                    if (!isAdded || _binding == null || error != null || snapshots == null) return@addSnapshotListener

                    val matchingDocs = snapshots.documents.filter { doc ->
                        val isDivision = doc.getBoolean("isDivisionUniform") == true || doc.getString("sourceType") == "division_uniform"
                        if (isDivision) return@filter false

                        val docSchoolId = doc.getString("schoolId") ?: ""
                        val docGrade = doc.getString("grade") ?: ""
                        val docClassName = doc.getString("className") ?: ""
                        val docClassId = doc.getString("classId") ?: ""

                        val schoolMatches = docSchoolId.isEmpty() || studentSchoolId.isEmpty() || docSchoolId == studentSchoolId
                        val gradeMatches = isGradeMatching(docGrade, studentGrade)
                        val sectionMatches = docClassName.isBlank() || docClassName.contains("All", ignoreCase = true) ||
                            (studentSection.isNotBlank() && (docClassName.contains(studentSection, ignoreCase = true) || studentSection.contains(docClassName, ignoreCase = true))) ||
                            (docClassId.isNotBlank() && studentEnrolledClasses.contains(docClassId))

                        schoolMatches && gradeMatches && sectionMatches
                    }

                    if (matchingDocs.isEmpty()) {
                        binding.sectionWeeklyAssessments.visibility = View.GONE
                        return@addSnapshotListener
                    }

                    binding.sectionWeeklyAssessments.visibility = View.VISIBLE
                    binding.tvAssessmentActiveBadge.text = "${matchingDocs.size} Active"
                    binding.containerAssessmentCards.removeAllViews()

                    db.collection("assessment_submissions")
                        .whereEqualTo("studentUid", uid)
                        .get()
                        .addOnSuccessListener { subSnaps ->
                            if (!isAdded || _binding == null) return@addOnSuccessListener
                            val submissionsByAssessment = subSnaps.documents.associateBy { it.getString("assessmentId") ?: "" }

                            for (doc in matchingDocs) {
                                val assessmentId = doc.id
                                val title = doc.getString("title") ?: "Weekly Assessment"
                                val subject = doc.getString("subjectName") ?: "Subject"
                                val teacher = doc.getString("teacherName") ?: "Teacher"
                                val className = doc.getString("className") ?: ""
                                val count = doc.getLong("questionCount")?.toInt() ?: 10
                                val dueMillis = doc.getLong("dueDate") ?: 0L
                                val timerMins = (doc.getLong("timerMinutes") ?: doc.getLong("durationMinutes") ?: 0L).toInt()

                                val card = layoutInflater.inflate(R.layout.item_weekly_assessment_card, binding.containerAssessmentCards, false)

                                card.findViewById<TextView>(R.id.tv_assessment_subject_badge).text = subject
                                card.findViewById<TextView>(R.id.tv_assessment_item_count).text = if (timerMins > 0) {
                                    "$count Items • ⏱️ ${timerMins}m"
                                } else {
                                    "$count Items"
                                }
                                card.findViewById<TextView>(R.id.tv_assessment_title).text = title
                                card.findViewById<TextView>(R.id.tv_assessment_meta).text = "Assigned by $teacher • $className"

                                if (dueMillis > 0) {
                                    val sdf = java.text.SimpleDateFormat("MMM dd", java.util.Locale.getDefault())
                                    card.findViewById<TextView>(R.id.tv_assessment_due_date).text = "Due: ${sdf.format(java.util.Date(dueMillis))}"
                                } else {
                                    card.findViewById<TextView>(R.id.tv_assessment_due_date).visibility = View.GONE
                                }

                                val subDoc = submissionsByAssessment[assessmentId]
                                val pill = card.findViewById<TextView>(R.id.tv_assessment_score_pill)
                                val btn = card.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_action_assessment)

                                if (subDoc != null) {
                                    val score = subDoc.getLong("score")?.toInt() ?: 0
                                    val total = subDoc.getLong("totalQuestions")?.toInt() ?: count
                                    val pct = subDoc.getLong("percentage")?.toInt() ?: ((score * 100) / total.coerceAtLeast(1))

                                    pill.visibility = View.VISIBLE
                                    pill.text = "Completed • $score/$total ($pct%) ✓"
                                    pill.setBackgroundResource(R.drawable.bg_level_pill)
                                    pill.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#D1FAE5"))
                                    pill.setTextColor(android.graphics.Color.parseColor("#065F46"))
                                    btn.text = "View Results ➔"
                                    btn.setBackgroundResource(R.drawable.btn_gradient_stitch)
                                    btn.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#00B894"))
                                } else {
                                    pill.visibility = View.GONE
                                    btn.text = "Start Assessment ➔"
                                    btn.setBackgroundResource(R.drawable.btn_gradient_stitch)
                                    btn.backgroundTintList = null
                                }

                                card.setOnClickListener {
                                    val ctx = context ?: return@setOnClickListener
                                    val intent = Intent(ctx, WeeklyAssessmentActivity::class.java).apply {
                                        putExtra("ASSESSMENT_ID", assessmentId)
                                    }
                                    startActivity(intent)
                                }

                                btn.setOnClickListener {
                                    val ctx = context ?: return@setOnClickListener
                                    val intent = Intent(ctx, WeeklyAssessmentActivity::class.java).apply {
                                        putExtra("ASSESSMENT_ID", assessmentId)
                                    }
                                    startActivity(intent)
                                }

                                val currentBinding = _binding ?: return@addOnSuccessListener
                                currentBinding.containerAssessmentCards.addView(card)
                            }
                        }
                }
        }
    }

    private fun loadCachedAnnouncement() {
        val context = context ?: return
        val cached = AnnouncementRepository.getCachedAnnouncement(context)
        if (cached != null && _binding != null) {
            latestAnnouncement = cached
            binding.tvBannerTitle.text = cached.title.ifEmpty { "Official Bulletin" }
            binding.tvBannerSnippet.text = cached.content
            binding.tvBannerAuthor.text = cached.authorName.ifEmpty { "Administration" }
            val seenCount = (cached.seenCount).coerceAtLeast(cached.seenUserIds.size.toLong())
            binding.tvBannerSeen.text = "👁️ $seenCount views"
            binding.cardAnnouncementBanner.visibility = View.VISIBLE
        }
    }

    private fun loadActiveAnnouncements() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()

        db.collection("users").document(uid).get().addOnSuccessListener { userDoc ->
            if (!isAdded || _binding == null) return@addOnSuccessListener
            val studentSchoolId = userDoc.getString("schoolId") ?: ""
            val studentName = "${userDoc.getString("firstName") ?: ""} ${userDoc.getString("lastName") ?: ""}".trim().ifEmpty { "Learner" }
            @Suppress("UNCHECKED_CAST")
            val classIds = userDoc.get("enrolledClasses") as? List<String> ?: emptyList()

            announcementListener?.remove()
            announcementListener = AnnouncementRepository.listenAnnouncementsForStudent(studentSchoolId, classIds) { announcements ->
                if (!isAdded || _binding == null) return@listenAnnouncementsForStudent

                if (announcements.isEmpty()) {
                    binding.cardAnnouncementBanner.visibility = View.GONE
                    context?.let { ctx -> AnnouncementRepository.cacheLatestAnnouncement(ctx, null) }
                    return@listenAnnouncementsForStudent
                }

                val newest = announcements.first()
                latestAnnouncement = newest
                context?.let { ctx -> AnnouncementRepository.cacheLatestAnnouncement(ctx, newest) }

                binding.tvBannerTitle.text = newest.title.ifEmpty { "Official Bulletin" }
                binding.tvBannerSnippet.text = newest.content
                binding.tvBannerAuthor.text = newest.authorName.ifEmpty { "Administration" }
                val isDivision = newest.schoolId == "ALL" || newest.scope == "division"
                binding.tvBannerScope.text = if (isDivision) "DIVISION-WIDE BULLETIN" else "SCHOOL ADVISORY"

                val seenCount = (newest.seenCount).coerceAtLeast(newest.seenUserIds.size.toLong())
                binding.tvBannerSeen.text = "👁️ $seenCount views"

                val hasSeen = AnnouncementRepository.hasUserSeen(newest, uid)
                binding.badgeAnnouncementUnread.visibility = if (!hasSeen) View.VISIBLE else View.GONE

                GabAIUtils.addSpringPressEffect(binding.cardAnnouncementBanner) {
                    GabAIUtils.performHaptic(binding.cardAnnouncementBanner)
                    binding.badgeAnnouncementUnread.visibility = View.GONE
                    GabAIDialogs.showAnnouncementDetailDialog(
                        context = requireContext(),
                        announcement = newest,
                        currentUid = uid,
                        currentRole = "student",
                        currentUserName = studentName,
                        userSchoolId = studentSchoolId
                    )
                }

                binding.cardAnnouncementBanner.visibility = View.VISIBLE
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        userListener?.remove()
        userListener = null
        assessmentListener?.remove()
        assessmentListener = null
        timedAssessmentListener?.remove()
        timedAssessmentListener = null
        announcementListener?.remove()
        announcementListener = null
        _binding = null
    }
}