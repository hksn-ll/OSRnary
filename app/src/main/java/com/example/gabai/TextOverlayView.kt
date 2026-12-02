package com.example.gabai

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.google.mlkit.vision.text.Text
import kotlin.math.max
import kotlin.math.min

class TextOverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    data class SelectionPayload(
        val selectedText: String,
        val surroundingSentence: String,
        val surroundingParagraph: String,
        val isWholeParagraph: Boolean,
        val selectedWordCount: Int,
        val paragraphWordCount: Int,
        val paragraphIndex: Int
    )

    // 1. Setup Paints (Colors)
    private val boxPaint = Paint().apply {
        color = Color.argb(95, 108, 92, 231) // GabAI Purple (#6C5CE7) transparent
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val boxStrokePaint = Paint().apply {
        color = Color.rgb(108, 92, 231) // Solid GabAI Purple border
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }

    private val cursorLinePaint = Paint().apply {
        color = Color.rgb(83, 65, 205) // Deep GabAI Indigo (#5341CD)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        isAntiAlias = true
    }

    private val pinPaint = Paint().apply {
        color = Color.rgb(83, 65, 205) // Deep GabAI Indigo (#5341CD) for handles
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val pinDotPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    // Idle State Paints (Soft Glowing Target Indicators & Clean Paragraph Region Outlines)
    private val idleBoxPaint = Paint().apply {
        color = Color.argb(22, 129, 140, 248)
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val idleStrokePaint = Paint().apply {
        color = Color.argb(65, 165, 180, 252)
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }

    private val paragraphFrameFillPaint = Paint().apply {
        color = Color.argb(18, 99, 102, 241)
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val paragraphFrameStrokePaint = Paint().apply {
        color = Color.argb(95, 165, 180, 252)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
        isAntiAlias = true
    }

    // 2. Reconstructed Data Holders (strictly ordered by paragraph -> line -> word)
    private data class WordBox(
        val text: String,
        val rect: RectF,
        val paragraphIndex: Int,
        val lineIndex: Int,
        val cleanParagraphText: String
    )

    private var reconstructedDoc = ParagraphOcrReconstructor.ReconstructedDocument(emptyList(), emptyList())
    private val allWords = mutableListOf<WordBox>()
    private val paragraphScreenRects = mutableListOf<RectF>()

    // Selection State
    private var startIndex = -1
    private var endIndex = -1
    private var onTouchStarted: (() -> Unit)? = null
    private var onSelectionFinished: ((SelectionPayload) -> Unit)? = null

    // Selection Drag Mode
    private enum class DragMode { NONE, SELECTION, DRAG_START_HANDLE, DRAG_END_HANDLE }
    private var currentDragMode = DragMode.NONE

    // Idle Animation State
    private var idlePulseProgress = 0.35f
    private var idleAnimator: android.animation.ValueAnimator? = null

    // Scaling
    private var scaleX = 1f
    private var scaleY = 1f

    private val density: Float
        get() = resources.displayMetrics.density

    // 3. Receive Data from Activity (uses strictly transitive ParagraphOcrReconstructor)
    fun setTextResult(text: Text, imgWidth: Int, imgHeight: Int, viewWidth: Int, viewHeight: Int) {
        allWords.clear()
        paragraphScreenRects.clear()
        startIndex = -1
        endIndex = -1

        // Calculate Scale to map image coordinates to screen coordinates
        scaleX = viewWidth.toFloat() / imgWidth.toFloat()
        scaleY = viewHeight.toFloat() / imgHeight.toFloat()
        val scale = min(scaleX, scaleY)
        scaleX = scale
        scaleY = scale

        // Calculate centering offset (because fitCenter puts letterbox bars)
        val offsetX = (viewWidth - (imgWidth * scale)) / 2f
        val offsetY = (viewHeight - (imgHeight * scale)) / 2f

        reconstructedDoc = ParagraphOcrReconstructor.reconstructFromMlKit(
            visionText = text,
            scale = scale,
            offsetX = offsetX,
            offsetY = offsetY
        )

        for (para in reconstructedDoc.paragraphs) {
            paragraphScreenRects.add(
                RectF(
                    para.bounds.left - 6f * density,
                    para.bounds.top - 4f * density,
                    para.bounds.right + 6f * density,
                    para.bounds.bottom + 4f * density
                )
            )
        }

        for (w in reconstructedDoc.words) {
            val paraText = reconstructedDoc.paragraphs.getOrNull(w.paragraphIndex)?.cleanText ?: w.text
            allWords.add(
                WordBox(
                    text = w.text,
                    rect = RectF(w.rect.left, w.rect.top, w.rect.right, w.rect.bottom),
                    paragraphIndex = w.paragraphIndex,
                    lineIndex = w.lineIndexInParagraph,
                    cleanParagraphText = paraText
                )
            )
        }

        startIdleAnimation()
        invalidate()
    }

    fun hasMultiWordParagraph(): Boolean {
        return reconstructedDoc.paragraphs.any { it.wordCount >= 4 }
    }

    fun getMainParagraphWordCount(): Int {
        val idx = ParagraphOcrReconstructor.findMainParagraphIndex(reconstructedDoc.paragraphs, height.toFloat())
        return reconstructedDoc.paragraphs.getOrNull(idx)?.wordCount ?: 0
    }

    /**
     * Snaps the highlight cleanly to the entire enclosing paragraph of the current selection
     * (or the main detected paragraph if nothing is selected yet).
     */
    fun selectCurrentParagraph(): Boolean {
        if (reconstructedDoc.paragraphs.isEmpty()) return false
        val anchor = if (startIndex in allWords.indices) {
            allWords[startIndex].paragraphIndex
        } else {
            ParagraphOcrReconstructor.findMainParagraphIndex(reconstructedDoc.paragraphs, height.toFloat())
        }
        return selectParagraphByIndex(anchor)
    }

    /**
     * 1-tap full-paragraph capture: highlights the primary body paragraph on screen cleanly.
     */
    fun selectMainParagraph(): Boolean {
        if (reconstructedDoc.paragraphs.isEmpty()) return false
        val mainIdx = ParagraphOcrReconstructor.findMainParagraphIndex(reconstructedDoc.paragraphs, height.toFloat())
        return selectParagraphByIndex(mainIdx)
    }

    private fun selectParagraphByIndex(paragraphIndex: Int): Boolean {
        val para = reconstructedDoc.paragraphs.getOrNull(paragraphIndex) ?: return false
        if (para.startWordIndex !in allWords.indices || para.endWordIndex !in allWords.indices) return false
        onTouchStarted?.invoke()
        startIndex = para.startWordIndex
        endIndex = para.endWordIndex
        currentDragMode = DragMode.NONE
        performHapticTick()
        invalidate()
        emitSelection(forceWholeParagraph = true)
        return true
    }

    fun startIdleAnimation() {
        if (idleAnimator?.isRunning == true) return
        idleAnimator = android.animation.ValueAnimator.ofFloat(0.2f, 0.7f).apply {
            duration = 1400
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                idlePulseProgress = anim.animatedValue as Float
                if (startIndex == -1) {
                    invalidate()
                }
            }
            start()
        }
    }

    fun stopIdleAnimation() {
        idleAnimator?.cancel()
        idleAnimator = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopIdleAnimation()
    }

    fun setOnSelectionListener(action: (SelectionPayload) -> Unit) {
        onSelectionFinished = action
    }

    fun setOnTouchStartListener(action: () -> Unit) {
        onTouchStarted = action
    }

    private fun performHapticTick() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                performHapticFeedback(android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            } else {
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            }
        } catch (_: Exception) {}
    }

    // 4. Handle Touch (Ultra-Snappy & Draggable Handles)
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                onTouchStarted?.invoke()

                // 1. Check if user grabbed the existing start or end handles
                if (startIndex != -1 && endIndex != -1 && allWords.isNotEmpty()) {
                    val first = min(startIndex, endIndex)
                    val last = max(startIndex, endIndex)
                    val startBox = allWords[first].rect
                    val endBox = allWords[last].rect
                    val r = 8f * density
                    val cursorExt = 2f * density
                    val handleTouchRadius = 38f * density

                    val startHandleX = startBox.left - r
                    val startHandleY = startBox.bottom + cursorExt + r
                    if (kotlin.math.hypot(x - startHandleX, y - startHandleY) <= handleTouchRadius) {
                        currentDragMode = DragMode.DRAG_START_HANDLE
                        performHapticTick()
                        return true
                    }

                    val endHandleX = endBox.right + r
                    val endHandleY = endBox.bottom + cursorExt + r
                    if (kotlin.math.hypot(x - endHandleX, y - endHandleY) <= handleTouchRadius) {
                        currentDragMode = DragMode.DRAG_END_HANDLE
                        performHapticTick()
                        return true
                    }
                }

                // 2. Direct hit or nearest word snapping (no missed touches in word gaps)
                val index = findNearestWordIndex(x, y, maxDistance = 44f * density)
                if (index != -1) {
                    startIndex = index
                    endIndex = index
                    currentDragMode = DragMode.SELECTION
                    performHapticTick()
                    invalidate()
                    return true
                }

                // Tapped far outside any text -> clear selection
                startIndex = -1
                endIndex = -1
                currentDragMode = DragMode.NONE
                invalidate()
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (currentDragMode == DragMode.NONE || allWords.isEmpty()) return true

                val nearest = findNearestWordIndex(x, y, maxDistance = 90f * density)
                if (nearest != -1) {
                    when (currentDragMode) {
                        DragMode.DRAG_START_HANDLE -> {
                            if (nearest <= endIndex) {
                                if (nearest != startIndex) {
                                    startIndex = nearest
                                    performHapticTick()
                                    invalidate()
                                }
                            } else {
                                val oldEnd = endIndex
                                startIndex = oldEnd
                                endIndex = nearest
                                currentDragMode = DragMode.DRAG_END_HANDLE
                                performHapticTick()
                                invalidate()
                            }
                        }
                        DragMode.DRAG_END_HANDLE -> {
                            if (nearest >= startIndex) {
                                if (nearest != endIndex) {
                                    endIndex = nearest
                                    performHapticTick()
                                    invalidate()
                                }
                            } else {
                                val oldStart = startIndex
                                endIndex = oldStart
                                startIndex = nearest
                                currentDragMode = DragMode.DRAG_START_HANDLE
                                performHapticTick()
                                invalidate()
                            }
                        }
                        DragMode.SELECTION -> {
                            if (nearest != endIndex) {
                                endIndex = nearest
                                performHapticTick()
                                invalidate()
                            }
                        }
                        DragMode.NONE -> {}
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (startIndex != -1 && endIndex != -1 && allWords.isNotEmpty()) {
                    emitSelection(forceWholeParagraph = false)
                }
                currentDragMode = DragMode.NONE
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun emitSelection(forceWholeParagraph: Boolean) {
        if (startIndex !in allWords.indices || endIndex !in allWords.indices) return
        val first = min(startIndex, endIndex)
        val last = max(startIndex, endIndex)

        val selectedText = ParagraphOcrReconstructor.buildSelectionText(reconstructedDoc.words, first, last)
        if (selectedText.isBlank()) return

        val startPara = reconstructedDoc.paragraphForWord(first)
        val endPara = reconstructedDoc.paragraphForWord(last)
        val sameParagraph = startPara != null && endPara != null && startPara.paragraphIndex == endPara.paragraphIndex

        val surroundingParagraph = when {
            sameParagraph -> startPara!!.cleanText
            startPara != null && endPara != null -> selectedText
            else -> selectedText
        }

        val selectedWordCount = selectedText.split(Regex("\\s+")).count { it.isNotBlank() }
        val paragraphWordCount = surroundingParagraph.split(Regex("\\s+")).count { it.isNotBlank() }
        val sentenceCount = ParagraphOcrReconstructor.splitIntoSentences(selectedText).size

        val spansWholeParagraph = sameParagraph && startPara != null &&
            first <= startPara.startWordIndex && last >= startPara.endWordIndex && startPara.wordCount >= 6

        val isWholeParagraph = forceWholeParagraph ||
            spansWholeParagraph ||
            !sameParagraph ||
            selectedWordCount >= 25 ||
            (selectedWordCount >= 16 && sentenceCount >= 2)

        val surroundingSentence = if (isWholeParagraph) {
            surroundingParagraph
        } else {
            ParagraphOcrReconstructor.extractEnclosingSentence(surroundingParagraph, selectedText)
        }

        onSelectionFinished?.invoke(
            SelectionPayload(
                selectedText = selectedText,
                surroundingSentence = surroundingSentence,
                surroundingParagraph = surroundingParagraph,
                isWholeParagraph = isWholeParagraph,
                selectedWordCount = selectedWordCount,
                paragraphWordCount = paragraphWordCount,
                paragraphIndex = startPara?.paragraphIndex ?: 0
            )
        )
    }

    // 5. Drawing (Clean Row-Merged Highlight Bands + Subtle Paragraph Frames)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (startIndex != -1 && endIndex != -1 && allWords.isNotEmpty()) {
            val first = min(startIndex, endIndex)
            val last = max(startIndex, endIndex)

            // Merge selected words by (paragraphIndex, lineIndex) into smooth continuous row bars
            val rowRects = linkedMapOf<Long, RectF>()
            val padX = 2.5f * density
            val padY = 1.5f * density
            for (i in first..last) {
                val w = allWords[i]
                val rowKey = (w.paragraphIndex.toLong() shl 20) or w.lineIndex.toLong()
                val existing = rowRects[rowKey]
                if (existing == null) {
                    rowRects[rowKey] = RectF(
                        w.rect.left - padX,
                        w.rect.top - padY,
                        w.rect.right + padX,
                        w.rect.bottom + padY
                    )
                } else {
                    existing.union(
                        w.rect.left - padX,
                        w.rect.top - padY,
                        w.rect.right + padX,
                        w.rect.bottom + padY
                    )
                }
            }

            val corner = 8f * density
            for (rowRect in rowRects.values) {
                canvas.drawRoundRect(rowRect, corner, corner, boxPaint)
                canvas.drawRoundRect(rowRect, corner, corner, boxStrokePaint)
            }

            val startBox = allWords[first].rect
            val endBox = allWords[last].rect

            cursorLinePaint.strokeWidth = 2.5f * density
            val cursorExt = 2f * density

            // 1. Vertical selection edge cursor lines at start & end boundaries
            canvas.drawLine(
                startBox.left,
                startBox.top - cursorExt,
                startBox.left,
                startBox.bottom + cursorExt,
                cursorLinePaint
            )
            canvas.drawLine(
                endBox.right,
                endBox.top - cursorExt,
                endBox.right,
                endBox.bottom + cursorExt,
                cursorLinePaint
            )

            // 2. Native teardrop cursor pin pointers pointing directly up to the cursor lines
            drawLeftPin(canvas, startBox.left, startBox.bottom + cursorExt)
            drawRightPin(canvas, endBox.right, endBox.bottom + cursorExt)

        } else if (allWords.isNotEmpty()) {
            // Idle State: Soft paragraph framing + subtle pulsating detected-word pills
            val fillAlpha = (20 * (idlePulseProgress / 0.7f)).toInt().coerceIn(8, 36)
            val strokeAlpha = (65 * (idlePulseProgress / 0.7f)).toInt().coerceIn(22, 85)

            paragraphFrameFillPaint.color = Color.argb((fillAlpha * 0.7f).toInt(), 99, 102, 241)
            paragraphFrameStrokePaint.color = Color.argb((strokeAlpha * 1.15f).toInt().coerceAtMost(120), 165, 180, 252)
            for (pRect in paragraphScreenRects) {
                canvas.drawRoundRect(pRect, 12f * density, 12f * density, paragraphFrameFillPaint)
                canvas.drawRoundRect(pRect, 12f * density, 12f * density, paragraphFrameStrokePaint)
            }

            idleBoxPaint.color = Color.argb(fillAlpha, 129, 140, 248)
            idleStrokePaint.color = Color.argb(strokeAlpha, 165, 180, 252)

            for (w in allWords) {
                canvas.drawRoundRect(w.rect, 8f, 8f, idleBoxPaint)
                canvas.drawRoundRect(w.rect, 8f, 8f, idleStrokePaint)
            }
        }
    }

    private fun drawLeftPin(canvas: Canvas, tipX: Float, tipY: Float) {
        val r = 8f * density
        val path = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX, tipY + r)
            arcTo(tipX - (2f * r), tipY, tipX, tipY + (2f * r), 0f, 270f, false)
            lineTo(tipX, tipY)
            close()
        }
        canvas.drawPath(path, pinPaint)
        canvas.drawCircle(tipX - r, tipY + r, 2.2f * density, pinDotPaint)
    }

    private fun drawRightPin(canvas: Canvas, tipX: Float, tipY: Float) {
        val r = 8f * density
        val path = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX + r, tipY)
            arcTo(tipX, tipY, tipX + (2f * r), tipY + (2f * r), 270f, 270f, false)
            lineTo(tipX, tipY)
            close()
        }
        canvas.drawPath(path, pinPaint)
        canvas.drawCircle(tipX + r, tipY + r, 2.2f * density, pinDotPaint)
    }

    // Helper: Find nearest word with line-aware projection
    private fun findNearestWordIndex(x: Float, y: Float, maxDistance: Float = 60f * density): Int {
        if (allWords.isEmpty()) return -1

        // 1. Direct bounding box hit test.
        for (i in allWords.indices) {
            if (allWords[i].rect.contains(x, y)) {
                return i
            }
        }

        // 2. Nearest word projection prioritizing words on the same horizontal line.
        var bestIndex = -1
        var minScore = Float.MAX_VALUE

        for (i in allWords.indices) {
            val r = allWords[i].rect

            val dx = when {
                x < r.left -> r.left - x
                x > r.right -> x - r.right
                else -> 0f
            }

            val dy = when {
                y < r.top -> r.top - y
                y > r.bottom -> y - r.bottom
                else -> 0f
            }

            val score = kotlin.math.sqrt((dx * dx) + (dy * dy * 3.5f))
            if (score < minScore) {
                minScore = score
                bestIndex = i
            }
        }

        return if (minScore <= maxDistance) bestIndex else -1
    }
}
