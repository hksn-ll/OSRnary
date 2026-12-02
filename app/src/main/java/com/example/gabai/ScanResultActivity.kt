package com.example.gabai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.ImageButton
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.media.ExifInterface
import android.graphics.Matrix

import android.os.Build
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class ScanResultActivity : AppCompatActivity() {

    private var currentSelectedText: String = ""
    private var currentSurroundingSentence: String = ""
    private var currentSurroundingParagraph: String = ""
    private var currentIsWholeParagraph: Boolean = false

    private fun hideSystemBars() {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        val btnAnalyze = findViewById<android.view.View>(R.id.btn_analyze_action)
        if (btnAnalyze is android.widget.Button) {
            btnAnalyze.isEnabled = true
            if (currentSelectedText.isNotBlank()) {
                val classification = GabAIUtils.classifyTextSpan(currentSelectedText, forceParagraph = currentIsWholeParagraph)
                btnAnalyze.text = classification.actionButtonLabel
            }
        }
        // Always try to hide it when this screen is open
        val intent = android.content.Intent(this, FloatingControlService::class.java)
        intent.action = "ACTION_HIDE"
        startService(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    override fun onPause() {
        super.onPause()
        // ONLY show it if the user actually enabled it in the HomeFragment
        val isEnabled = getSharedPreferences("GabAI_Prefs", MODE_PRIVATE).getBoolean("bubble_enabled", false)
        if (isEnabled) {
            val intent = android.content.Intent(this, FloatingControlService::class.java)
            intent.action = "ACTION_SHOW"
            startService(intent)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)

        // Make truly immersive fullscreen: extend behind cutout & hide status/nav bars
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        setContentView(R.layout.activity_scan_result)


        val imageView = findViewById<ImageView>(R.id.screenshot_view)
        val overlayView = findViewById<TextOverlayView>(R.id.text_overlay)
        val closeBtn = findViewById<ImageButton>(R.id.close_button)

        // 1. Get image from memory (instant zero-delay) or fallback to file path
        val memoryBitmap = ScanImageHolder.currentBitmap
        if (memoryBitmap != null && !memoryBitmap.isRecycled) {
            imageView.setImageBitmap(memoryBitmap)
            runScanner(memoryBitmap, overlayView, imageView)
        } else {
            val imagePath = intent.getStringExtra("IMG_PATH")
            if (imagePath != null) {
                val originalBitmap = BitmapFactory.decodeFile(imagePath)
                if (originalBitmap != null) {
                    val correctedBitmap = rotateImageIfRequired(originalBitmap, imagePath)
                    imageView.setImageBitmap(correctedBitmap)
                    runScanner(correctedBitmap, overlayView, imageView)
                }
            }
        }

        findViewById<ImageButton>(R.id.close_button).setOnClickListener {
            finishAndRemoveTask()
        }

        startHudAnimations()
        startLaserSweep()
    }

    private var laserAnimator: android.animation.ValueAnimator? = null

    private fun startLaserSweep() {
        val laser = findViewById<android.view.View>(R.id.scanner_laser_sweep) ?: return
        val container = findViewById<android.view.View>(R.id.scanner_laser_container) ?: return

        container.post {
            val totalHeight = container.height.toFloat()
            if (totalHeight <= 0f) return@post

            laser.visibility = android.view.View.VISIBLE
            laser.alpha = 0.9f

            laserAnimator?.cancel()
            val startY = -60f * resources.displayMetrics.density
            val endY = totalHeight

            laserAnimator = android.animation.ValueAnimator.ofFloat(startY, endY).apply {
                duration = 2600
                repeatMode = android.animation.ValueAnimator.RESTART
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    laser.translationY = anim.animatedValue as Float
                }
                start()
            }
        }
    }

    private fun stopOrFadeLaserSweep() {
        val laser = findViewById<android.view.View>(R.id.scanner_laser_sweep) ?: return
        laser.animate().alpha(0f).setDuration(240).withEndAction {
            laserAnimator?.cancel()
            laser.visibility = android.view.View.GONE
        }.start()
    }

    private fun startHudAnimations() {
        val hudCard = findViewById<android.view.View>(R.id.ll_instruction_hud)
        val bounceArrow = findViewById<android.view.View>(R.id.iv_hud_bounce_arrow)

        hudCard?.let { view ->
            view.post {
                view.pivotX = view.width / 2f
                view.pivotY = view.height / 2f
            }
            val scaleX = android.animation.ObjectAnimator.ofFloat(view, "scaleX", 1f, 1.03f).apply {
                duration = 1100
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
            }
            val scaleY = android.animation.ObjectAnimator.ofFloat(view, "scaleY", 1f, 1.03f).apply {
                duration = 1100
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
            }
            android.animation.AnimatorSet().apply {
                playTogether(scaleX, scaleY)
                start()
            }
        }

        bounceArrow?.let { view ->
            android.animation.ObjectAnimator.ofFloat(view, "translationY", 0f, 10f).apply {
                duration = 750
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun hideInstructionHud() {
        val hud = findViewById<android.view.View>(R.id.instruction_overlay) ?: return
        if (hud.visibility == android.view.View.VISIBLE) {
            hud.animate()
                .alpha(0f)
                .translationY(-40f)
                .setDuration(220)
                .withEndAction {
                    hud.visibility = android.view.View.GONE
                }
                .start()
        }
    }

    private fun runScanner(bitmap: Bitmap, overlay: TextOverlayView, imageView: ImageView) {
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                if (visionText.text.isBlank()) {
                    stopOrFadeLaserSweep()
                    hideInstructionHud()
                    GabAIDialogs.showNoticeDialog(
                        context = this,
                        title = "No Text Detected",
                        message = "We couldn't detect readable text in this capture. Please ensure the text is well-lit, in focus, and clear.",
                        buttonText = "Try Again",
                        badgeIcon = "🔍",
                        onAction = { finish() }
                    )
                    return@addOnSuccessListener
                }

                imageView.post {
                    overlay.setTextResult(visionText, bitmap.width, bitmap.height, imageView.width, imageView.height)
                    val btnFullPara = findViewById<android.widget.TextView>(R.id.btn_scan_full_paragraph)
                    if (overlay.hasMultiWordParagraph()) {
                        val wCount = overlay.getMainParagraphWordCount()
                        btnFullPara?.text = if (wCount > 0) "📄 Scan Paragraph ($wCount w)" else "📄 Scan Paragraph"
                        btnFullPara?.visibility = android.view.View.VISIBLE
                        btnFullPara?.setOnClickListener {
                            GabAIUtils.performHaptic(it)
                            overlay.selectMainParagraph()
                        }
                    } else {
                        btnFullPara?.visibility = android.view.View.GONE
                    }
                }

                // Hide instruction HUD and stop laser sweep as soon as user touches the screen
                overlay.setOnTouchStartListener {
                    hideInstructionHud()
                    stopOrFadeLaserSweep()
                }

                // Handle word/phrase/sentence/whole-paragraph selection cleanly
                overlay.setOnSelectionListener { payload ->
                    stopOrFadeLaserSweep()
                    updateBottomCard(payload, overlay)
                }
            }
            .addOnFailureListener { e ->
                stopOrFadeLaserSweep()
                hideInstructionHud()
                GabAIDialogs.showNoticeDialog(
                    context = this,
                    title = "Recognition Error",
                    message = "Could not process image text: ${e.localizedMessage ?: "Unknown error"}. Please try capturing again.",
                    buttonText = "Retake",
                    badgeIcon = "⚠️",
                    onAction = { finish() }
                )
            }
        val card = findViewById<androidx.cardview.widget.CardView>(R.id.result_card)
        makeDraggable(card)
    }

    private fun updateBottomCard(payload: TextOverlayView.SelectionPayload, overlay: TextOverlayView) {
        hideInstructionHud()
        stopOrFadeLaserSweep()

        val text = payload.selectedText
        val sentence = payload.surroundingSentence
        val paragraph = payload.surroundingParagraph

        currentSelectedText = text
        currentSurroundingSentence = sentence
        currentSurroundingParagraph = paragraph
        currentIsWholeParagraph = payload.isWholeParagraph

        val card = findViewById<androidx.cardview.widget.CardView>(R.id.result_card)
        val title = findViewById<android.widget.TextView>(R.id.card_title)
        val body = findViewById<android.widget.TextView>(R.id.card_body)
        val badge = findViewById<android.widget.TextView>(R.id.tv_selection_badge)
        val btnAnalyze = findViewById<android.view.View>(R.id.btn_analyze_action)
        val btnExpandParagraph = findViewById<android.widget.TextView>(R.id.btn_expand_paragraph)

        // Classify selection mode (Word vs Phrase vs Sentence vs Paragraph aware)
        val classification = GabAIUtils.classifyTextSpan(text, forceParagraph = payload.isWholeParagraph)
        badge?.text = classification.badgeLabel
        (btnAnalyze as? android.widget.Button)?.text = classification.actionButtonLabel

        // Offer 1-tap "Full Paragraph" snap whenever the user tapped a word/phrase inside a larger paragraph
        val canExpandToParagraph = !payload.isWholeParagraph &&
            payload.paragraphWordCount >= 6 &&
            payload.paragraphWordCount > payload.selectedWordCount + 2
        if (canExpandToParagraph) {
            btnExpandParagraph?.visibility = android.view.View.VISIBLE
            btnExpandParagraph?.text = "📄 Full Paragraph (${payload.paragraphWordCount}w)"
            btnExpandParagraph?.setOnClickListener {
                GabAIUtils.performHaptic(it)
                overlay.selectCurrentParagraph()
            }
        } else {
            btnExpandParagraph?.visibility = android.view.View.GONE
        }

        when (classification.type) {
            GabAIUtils.TextSpanType.WORD -> {
                title.text = classification.cleanText
                title.textSize = 20f
                body.maxLines = 4
                val previewContext = if (paragraph.isNotBlank() && !paragraph.equals(text, ignoreCase = true)) paragraph else sentence
                body.text = if (previewContext.isNotBlank() && previewContext.trim() != text.trim()) {
                    "\"$previewContext\""
                } else {
                    "Tap below for AI definition & pronunciation..."
                }
            }
            GabAIUtils.TextSpanType.PHRASE -> {
                title.text = classification.cleanText
                title.textSize = 18f
                body.maxLines = 4
                val previewContext = if (paragraph.isNotBlank() && !paragraph.equals(text, ignoreCase = true)) paragraph else sentence
                body.text = if (previewContext.isNotBlank() && previewContext.trim() != text.trim()) {
                    "\"$previewContext\""
                } else {
                    "Tap below for meaning, context & role..."
                }
            }
            GabAIUtils.TextSpanType.SENTENCE -> {
                title.text = "Selected Sentence"
                title.textSize = 16f
                body.maxLines = 5
                body.text = "\"$text\""
            }
            GabAIUtils.TextSpanType.PARAGRAPH -> {
                title.text = "Clean Paragraph Ready (${classification.wordCount} words)"
                title.textSize = 16f
                body.maxLines = 6
                body.text = text
            }
        }

        btnAnalyze?.setOnClickListener {
            openOverviewScreen()
        }

        // Animated reveal for result card
        if (card.visibility != android.view.View.VISIBLE) {
            card.visibility = android.view.View.VISIBLE
            card.alpha = 0f
            card.translationY = 160f
            card.animate()
                .alpha(1f)
                .translationY(0f)
                .setInterpolator(android.view.animation.OvershootInterpolator(0.7f))
                .setDuration(280)
                .start()
        } else {
            card.animate()
                .scaleX(1.02f)
                .scaleY(1.02f)
                .setDuration(80)
                .withEndAction {
                    card.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                }
                .start()
        }
    }

    // This function makes any view follow your finger
    private fun makeDraggable(view: android.view.View) {
        view.setOnTouchListener(object : android.view.View.OnTouchListener {
            var dY = 0f
            var startY = 0f
            var isClick = false

            override fun onTouch(v: android.view.View, event: android.view.MotionEvent): Boolean {
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        dY = v.y - event.rawY
                        startY = event.rawY
                        isClick = true // Assume it's a click until it moves
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        // If moved more than 10 pixels, it is a DRAG, not a click
                        if (Math.abs(event.rawY - startY) > 10) {
                            isClick = false
                        }

                        v.y = event.rawY + dY
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        // Card dragging finished; do not trigger overview on card background tap
                    }
                    else -> return false
                }
                return true
            }
        })
    }

    private var lastOverviewLaunchTime = 0L

    private fun openOverviewScreen() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastOverviewLaunchTime < 1000) return
        lastOverviewLaunchTime = now

        val btnAnalyze = findViewById<android.view.View>(R.id.btn_analyze_action)
        if (btnAnalyze is android.widget.Button) {
            btnAnalyze.isEnabled = false
            btnAnalyze.text = "Loading..."
        }
        GabAIUtils.performHaptic(btnAnalyze, android.view.HapticFeedbackConstants.CONFIRM)

        if (currentSelectedText.isNotEmpty()) {
            val scanSource = intent.getStringExtra("SCAN_SOURCE") ?: "camera"
            val intent = android.content.Intent(this, OverviewActivity::class.java)
            intent.putExtra("SELECTED_TEXT", currentSelectedText)
            intent.putExtra("SURROUNDING_SENTENCE", currentSurroundingSentence)
            intent.putExtra("SURROUNDING_PARAGRAPH", currentSurroundingParagraph)
            intent.putExtra("IS_WHOLE_PARAGRAPH", currentIsWholeParagraph)
            intent.putExtra("SCAN_SOURCE", scanSource)
            startActivity(intent)
        }
    }
    private fun rotateImageIfRequired(img: Bitmap, path: String): Bitmap {
        val ei = ExifInterface(path)
        val orientation = ei.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)

        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> rotateImage(img, 90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> rotateImage(img, 180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> rotateImage(img, 270f)
            else -> img
        }
    }

    private fun rotateImage(img: Bitmap, degree: Float): Bitmap {
        val matrix = Matrix()
        matrix.postRotate(degree)
        val rotatedImg = Bitmap.createBitmap(img, 0, 0, img.width, img.height, matrix, true)
        img.recycle() // Clean up memory from the old sideways image
        return rotatedImg
    }

    override fun onDestroy() {
        super.onDestroy()
        laserAnimator?.cancel()
        laserAnimator = null
        ScanImageHolder.clear()

        findViewById<ImageView>(R.id.screenshot_view)?.setImageDrawable(null)

        val imagePath = intent.getStringExtra("IMG_PATH")
        if (imagePath != null) {
            try {
                val f = java.io.File(imagePath)
                if (f.exists() && f.absolutePath.startsWith(cacheDir.absolutePath)) {
                    f.delete()
                }
            } catch (_: Exception) {}
        }
    }
}