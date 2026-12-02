package com.example.gabai

import com.google.mlkit.vision.text.Text
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic, strictly transitive OCR reading-order and paragraph reconstructor.
 *
 * Solves two root causes of scattered OCR output:
 * 1. Preserves ML Kit's Block -> Line -> Element hierarchy instead of flattening all words
 *    into a non-transitive pairwise comparator (which yanked short words like "a", "in", ","
 *    out of order on tilted captures or multi-column pages).
 * 2. Reconstructs continuous multi-line paragraphs with soft-hyphen repair, punctuation
 *    spacing normalization, and abbreviation-safe sentence boundary extraction (never
 *    splitting sentences on visual line wraps '\n').
 */
object ParagraphOcrReconstructor {

    data class OcrRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f

        fun union(other: OcrRect): OcrRect = OcrRect(
            left = min(left, other.left),
            top = min(top, other.top),
            right = max(right, other.right),
            bottom = max(bottom, other.bottom)
        )
    }

    data class OcrWordInput(
        val text: String,
        val rect: OcrRect
    )

    data class OcrLineInput(
        val text: String,
        val rect: OcrRect,
        val words: List<OcrWordInput>
    )

    data class OcrBlockInput(
        val text: String,
        val rect: OcrRect,
        val lines: List<OcrLineInput>
    )

    data class ReconstructedLine(
        val paragraphIndex: Int,
        val lineIndexInParagraph: Int,
        val words: List<ReconstructedWord>,
        val cleanText: String,
        val bounds: OcrRect
    )

    data class ReconstructedWord(
        val globalIndex: Int,
        val text: String,
        val rect: OcrRect,
        val paragraphIndex: Int,
        val lineIndexInParagraph: Int,
        val wordIndexInLine: Int
    )

    data class ReconstructedParagraph(
        val paragraphIndex: Int,
        val lines: List<ReconstructedLine>,
        val cleanText: String,
        val bounds: OcrRect,
        val startWordIndex: Int,
        val endWordIndex: Int,
        val wordCount: Int
    )

    data class ReconstructedDocument(
        val paragraphs: List<ReconstructedParagraph>,
        val words: List<ReconstructedWord>
    ) {
        fun paragraphForWord(wordIndex: Int): ReconstructedParagraph? {
            if (wordIndex !in words.indices) return null
            val pIdx = words[wordIndex].paragraphIndex
            return paragraphs.getOrNull(pIdx)
        }
    }

    private data class NormalizedBlock(
        val lines: List<NormalizedLine>,
        val bounds: OcrRect,
        val medianLineHeight: Float
    )

    private data class NormalizedLine(
        val words: List<OcrWordInput>,
        val bounds: OcrRect,
        val text: String
    )

    private val ABBREVIATIONS = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "st.",
        "vs.", "etc.", "e.g.", "i.e.", "fig.", "no.", "vol.", "ch.",
        "p.", "pp.", "jan.", "feb.", "mar.", "apr.", "jun.", "jul.",
        "aug.", "sep.", "sept.", "oct.", "nov.", "dec.", "inc.", "ltd."
    )

    /**
     * Converts ML Kit [Text] into screen-mapped [OcrBlockInput]s and runs pure reconstruction.
     */
    fun reconstructFromMlKit(
        visionText: Text,
        scale: Float,
        offsetX: Float,
        offsetY: Float
    ): ReconstructedDocument {
        val blockInputs = mutableListOf<OcrBlockInput>()
        for (block in visionText.textBlocks) {
            val lineInputs = mutableListOf<OcrLineInput>()
            for (line in block.lines) {
                val wordInputs = mutableListOf<OcrWordInput>()
                for (element in line.elements) {
                    val box = element.boundingBox ?: continue
                    val wordText = element.text.trim()
                    if (wordText.isEmpty()) continue
                    wordInputs.add(
                        OcrWordInput(
                            text = wordText,
                            rect = OcrRect(
                                left = (box.left * scale) + offsetX,
                                top = (box.top * scale) + offsetY,
                                right = (box.right * scale) + offsetX,
                                bottom = (box.bottom * scale) + offsetY
                            )
                        )
                    )
                }
                if (wordInputs.isEmpty()) continue
                val lineBounds = unionAll(wordInputs.map { it.rect })
                lineInputs.add(
                    OcrLineInput(
                        text = line.text,
                        rect = lineBounds,
                        words = wordInputs
                    )
                )
            }
            if (lineInputs.isEmpty()) continue
            val blockBounds = unionAll(lineInputs.map { it.rect })
            blockInputs.add(
                OcrBlockInput(
                    text = block.text,
                    rect = blockBounds,
                    lines = lineInputs
                )
            )
        }
        return reconstruct(blockInputs)
    }

    /**
     * Pure JVM reading-order and paragraph reconstruction from raw OCR blocks.
     */
    fun reconstruct(blocks: List<OcrBlockInput>): ReconstructedDocument {
        if (blocks.isEmpty()) return ReconstructedDocument(emptyList(), emptyList())

        // 1. Normalize each block's lines cleanly (sort words left-to-right within each line,
        //    merge fragmented same-row lines within the same block, sort lines strictly top-to-bottom).
        val normalizedBlocks = blocks.mapNotNull { normalizeBlock(it) }
        if (normalizedBlocks.isEmpty()) return ReconstructedDocument(emptyList(), emptyList())

        // 2. Order blocks in column-aware reading order (prevents cross-column interleaving).
        val orderedBlocks = sortBlocksColumnAware(normalizedBlocks)

        // 3. Merge stacked blocks that belong to the same continuous paragraph.
        val mergedGroups = mergeContinuousParagraphBlocks(orderedBlocks)

        // 4. Emit strictly ordered words and paragraphs with global indices.
        val allWords = mutableListOf<ReconstructedWord>()
        val paragraphs = mutableListOf<ReconstructedParagraph>()

        mergedGroups.forEachIndexed { pIdx, rawLines ->
            val startGlobalIdx = allWords.size
            val reconstructedLines = mutableListOf<ReconstructedLine>()
            var pBounds: OcrRect? = null

            rawLines.forEachIndexed { lIdx, normLine ->
                val lineWords = mutableListOf<ReconstructedWord>()
                normLine.words.forEachIndexed { wIdx, w ->
                    val rw = ReconstructedWord(
                        globalIndex = allWords.size,
                        text = w.text,
                        rect = w.rect,
                        paragraphIndex = pIdx,
                        lineIndexInParagraph = lIdx,
                        wordIndexInLine = wIdx
                    )
                    allWords.add(rw)
                    lineWords.add(rw)
                }
                val cleanLineText = joinWordTokens(lineWords.map { it.text })
                val lBounds = normLine.bounds
                pBounds = if (pBounds == null) lBounds else pBounds!!.union(lBounds)
                reconstructedLines.add(
                    ReconstructedLine(
                        paragraphIndex = pIdx,
                        lineIndexInParagraph = lIdx,
                        words = lineWords,
                        cleanText = cleanLineText,
                        bounds = lBounds
                    )
                )
            }

            val endGlobalIdx = allWords.size - 1
            if (endGlobalIdx >= startGlobalIdx && pBounds != null) {
                val cleanParagraph = joinLinesCleanly(reconstructedLines.map { it.cleanText })
                val wordCount = cleanParagraph.split(Regex("\\s+")).count { it.isNotBlank() }
                paragraphs.add(
                    ReconstructedParagraph(
                        paragraphIndex = pIdx,
                        lines = reconstructedLines,
                        cleanText = cleanParagraph,
                        bounds = pBounds!!,
                        startWordIndex = startGlobalIdx,
                        endWordIndex = endGlobalIdx,
                        wordCount = wordCount
                    )
                )
            }
        }

        return ReconstructedDocument(paragraphs = paragraphs, words = allWords)
    }

    private fun normalizeBlock(block: OcrBlockInput): NormalizedBlock? {
        val cleanedLines = block.lines.mapNotNull { line ->
            val words = line.words
                .filter { it.text.isNotBlank() }
                .sortedWith(compareBy<OcrWordInput> { it.rect.centerX }.thenBy { it.rect.left })
            if (words.isEmpty()) return@mapNotNull null
            val bounds = unionAll(words.map { it.rect })
            NormalizedLine(
                words = words,
                bounds = bounds,
                text = joinWordTokens(words.map { it.text })
            )
        }.sortedBy { it.bounds.centerY }

        if (cleanedLines.isEmpty()) return null

        // Merge same-row fragments within the same block (e.g. when ML Kit splits one visual
        // line into left + right segments), strictly requiring horizontal separation so stacked
        // lines never merge.
        val mergedLines = mutableListOf<MutableList<NormalizedLine>>()
        for (line in cleanedLines) {
            val targetRow = mergedLines.lastOrNull()
            if (targetRow != null && isSameVisualRowFragment(targetRow, line)) {
                targetRow.add(line)
            } else {
                mergedLines.add(mutableListOf(line))
            }
        }

        val finalLines = mergedLines.map { rowFragments ->
            val orderedFragments = rowFragments.sortedBy { it.bounds.left }
            val allRowWords = orderedFragments.flatMap { it.words }
                .sortedWith(compareBy<OcrWordInput> { it.rect.centerX }.thenBy { it.rect.left })
            val rowBounds = unionAll(allRowWords.map { it.rect })
            NormalizedLine(
                words = allRowWords,
                bounds = rowBounds,
                text = joinWordTokens(allRowWords.map { it.text })
            )
        }.sortedBy { it.bounds.centerY }

        val heights = finalLines.map { it.bounds.height }.filter { it > 0f }.sorted()
        val medianHeight = if (heights.isEmpty()) 20f else heights[heights.size / 2]

        return NormalizedBlock(
            lines = finalLines,
            bounds = unionAll(finalLines.map { it.bounds }),
            medianLineHeight = medianHeight
        )
    }

    private fun isSameVisualRowFragment(
        existingRow: List<NormalizedLine>,
        candidate: NormalizedLine
    ): Boolean {
        val rowBounds = unionAll(existingRow.map { it.bounds })
        val vOverlap = min(rowBounds.bottom, candidate.bounds.bottom) - max(rowBounds.top, candidate.bounds.top)
        val minHeight = min(rowBounds.height, candidate.bounds.height).coerceAtLeast(1f)
        val maxHeight = max(rowBounds.height, candidate.bounds.height).coerceAtLeast(1f)
        val verticalOverlapRatio = vOverlap / minHeight
        val centerYDelta = abs(rowBounds.centerY - candidate.bounds.centerY)

        if (verticalOverlapRatio < 0.45f || centerYDelta > maxHeight * 0.55f) {
            return false
        }

        // Must NOT horizontally overlap any existing fragment on this row
        for (frag in existingRow) {
            val hOverlap = min(frag.bounds.right, candidate.bounds.right) - max(frag.bounds.left, candidate.bounds.left)
            val minWidth = min(frag.bounds.width, candidate.bounds.width).coerceAtLeast(1f)
            if (hOverlap > minWidth * 0.20f) {
                return false
            }
        }
        return true
    }

    /**
     * Sorts blocks top-to-bottom for single-column layouts and column-by-column
     * (preserving full-width headers above columns) for multi-column pages.
     */
    private fun sortBlocksColumnAware(blocks: List<NormalizedBlock>): List<NormalizedBlock> {
        if (blocks.size <= 1) return blocks

        val pageBounds = unionAll(blocks.map { it.bounds })
        val pageWidth = pageBounds.width.coerceAtLeast(1f)

        // Identify whether a genuine multi-column split exists: two non-header blocks that
        // overlap vertically while being clearly horizontally separated.
        val narrowBlocks = blocks.filter { it.bounds.width < pageWidth * 0.62f }
        var hasMultiColumn = false
        outer@ for (i in narrowBlocks.indices) {
            for (j in i + 1 until narrowBlocks.size) {
                val a = narrowBlocks[i].bounds
                val b = narrowBlocks[j].bounds
                val vOverlap = min(a.bottom, b.bottom) - max(a.top, b.top)
                val hGap = max(b.left - a.right, a.left - b.right)
                if (vOverlap > min(a.height, b.height) * 0.30f && hGap >= pageWidth * 0.03f) {
                    hasMultiColumn = true
                    break@outer
                }
            }
        }

        if (!hasMultiColumn) {
            return blocks.sortedWith(compareBy<NormalizedBlock> { it.bounds.top }.thenBy { it.bounds.left })
        }

        // Multi-column layout: partition horizontally by page midpoint while keeping full-width
        // headers/footers in their natural vertical position.
        val midX = pageBounds.centerX
        val fullWidth = blocks.filter { it.bounds.width >= pageWidth * 0.62f }
            .sortedBy { it.bounds.top }
        val leftCol = blocks.filter { it.bounds.width < pageWidth * 0.62f && it.bounds.centerX <= midX }
            .sortedBy { it.bounds.top }
        val rightCol = blocks.filter { it.bounds.width < pageWidth * 0.62f && it.bounds.centerX > midX }
            .sortedBy { it.bounds.top }

        val firstColumnTop = min(
            leftCol.firstOrNull()?.bounds?.top ?: Float.MAX_VALUE,
            rightCol.firstOrNull()?.bounds?.top ?: Float.MAX_VALUE
        )
        val topBanners = fullWidth.filter { it.bounds.bottom <= firstColumnTop + 20f }
        val bottomBanners = fullWidth.filter { it.bounds.bottom > firstColumnTop + 20f }

        return topBanners + leftCol + rightCol + bottomBanners
    }

    /**
     * Merges vertically consecutive blocks that ML Kit split mid-paragraph while keeping
     * distinct paragraphs, headings, and separate columns isolated.
     */
    private fun mergeContinuousParagraphBlocks(
        orderedBlocks: List<NormalizedBlock>
    ): List<List<NormalizedLine>> {
        if (orderedBlocks.isEmpty()) return emptyList()

        val result = mutableListOf<MutableList<NormalizedLine>>()
        val groupMeta = mutableListOf<NormalizedBlock>()

        for (block in orderedBlocks) {
            if (result.isEmpty()) {
                result.add(block.lines.toMutableList())
                groupMeta.add(block)
                continue
            }

            val prevMeta = groupMeta.last()
            val prevLines = result.last()

            if (shouldMergeBlocks(prevMeta, prevLines, block)) {
                prevLines.addAll(block.lines)
                val mergedBounds = prevMeta.bounds.union(block.bounds)
                val avgHeight = (prevMeta.medianLineHeight + block.medianLineHeight) * 0.5f
                groupMeta[groupMeta.lastIndex] = NormalizedBlock(prevLines, mergedBounds, avgHeight)
            } else {
                result.add(block.lines.toMutableList())
                groupMeta.add(block)
            }
        }

        return result
    }

    private fun shouldMergeBlocks(
        prevBlock: NormalizedBlock,
        prevLines: List<NormalizedLine>,
        nextBlock: NormalizedBlock
    ): Boolean {
        val prevLastLine = prevLines.lastOrNull() ?: return false
        val nextFirstLine = nextBlock.lines.firstOrNull() ?: return false

        val minLineH = min(prevBlock.medianLineHeight, nextBlock.medianLineHeight).coerceAtLeast(1f)
        val maxLineH = max(prevBlock.medianLineHeight, nextBlock.medianLineHeight).coerceAtLeast(1f)
        // Distinct font sizes (e.g., heading vs body paragraph) must stay separate
        if (maxLineH / minLineH > 1.35f) return false

        val avgLineH = (prevBlock.medianLineHeight + nextBlock.medianLineHeight) * 0.5f
        val verticalGap = nextFirstLine.bounds.top - prevLastLine.bounds.bottom
        // Must sit directly below with normal inter-line spacing (not a blank paragraph break)
        if (verticalGap < -avgLineH * 0.35f || verticalGap > avgLineH * 1.40f) return false

        // Horizontal overlap check (must belong to the same column)
        val hOverlap = min(prevBlock.bounds.right, nextBlock.bounds.right) -
            max(prevBlock.bounds.left, nextBlock.bounds.left)
        val minWidth = min(prevBlock.bounds.width, nextBlock.bounds.width).coerceAtLeast(1f)
        if (hOverlap < minWidth * 0.50f) return false

        // Respect explicit first-line paragraph indents when previous line already ended a sentence
        val prevText = prevLastLine.text.trim()
        val prevEndedSentence = prevText.endsWith(".") || prevText.endsWith("?") || prevText.endsWith("!") ||
            prevText.endsWith(".\"") || prevText.endsWith("?”") || prevText.endsWith("!”") || prevText.endsWith(".”")
        val bodyLeftMargin = prevLines.minOf { it.bounds.left }
        val indentDelta = nextFirstLine.bounds.left - bodyLeftMargin
        if (prevEndedSentence && indentDelta > avgLineH * 1.35f) {
            return false
        }

        // Also keep short heading-like single lines separate if previous block is a short 1-line title
        if (prevLines.size == 1 && prevLastLine.words.size <= 5 && prevLastLine.bounds.width < nextBlock.bounds.width * 0.55f && !prevText.endsWith(",") && !prevText.endsWith("-")) {
            return false
        }

        return true
    }

    /**
     * Reconstructs clean, properly spaced prose for an arbitrary contiguous slice of
     * reconstructed words (e.g. user drag selection or whole-paragraph snap).
     */
    fun buildSelectionText(
        words: List<ReconstructedWord>,
        firstIndex: Int,
        lastIndex: Int
    ): String {
        if (words.isEmpty()) return ""
        val safeFirst = firstIndex.coerceIn(0, words.lastIndex)
        val safeLast = lastIndex.coerceIn(safeFirst, words.lastIndex)

        val byParagraph = linkedMapOf<Int, LinkedHashMap<Int, MutableList<String>>>()
        for (i in safeFirst..safeLast) {
            val w = words[i]
            val lineMap = byParagraph.getOrPut(w.paragraphIndex) { linkedMapOf() }
            val tokenList = lineMap.getOrPut(w.lineIndexInParagraph) { mutableListOf() }
            tokenList.add(w.text)
        }

        return byParagraph.values.joinToString("\n\n") { lineMap ->
            val lines = lineMap.values.map { joinWordTokens(it) }
            joinLinesCleanly(lines)
        }.trim()
    }

    /**
     * Joins word tokens on a single line and fixes stray OCR spacing around punctuation.
     */
    fun joinWordTokens(tokens: List<String>): String {
        val raw = tokens.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        return normalizePunctuationSpacing(raw)
    }

    /**
     * Joins wrapped lines of a single paragraph cleanly and repairs end-of-line soft hyphens
     * (e.g., "compre-" + "hension" -> "comprehension").
     */
    fun joinLinesCleanly(lines: List<String>): String {
        val cleaned = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val sb = StringBuilder(cleaned[0])
        for (i in 1 until cleaned.size) {
            val next = cleaned[i]
            val current = sb.toString()
            val endsWithSoftHyphen = current.length >= 2 &&
                current.endsWith("-") &&
                !current.endsWith("--") &&
                current[current.length - 2].isLetter() &&
                next.firstOrNull()?.isLowerCase() == true
            if (endsWithSoftHyphen) {
                sb.deleteCharAt(sb.length - 1)
                sb.append(next)
            } else {
                sb.append(' ').append(next)
            }
        }
        return normalizePunctuationSpacing(sb.toString())
    }

    fun normalizePunctuationSpacing(text: String): String {
        return text
            .replace(Regex("\\s+([,.;:?!%])"), "$1")
            .replace(Regex("([(\\[“])\\s+"), "$1")
            .replace(Regex("\\s+([)\\]”])"), "$1")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    /**
     * Splits clean paragraph prose into complete sentences without breaking on visual line wraps
     * or common abbreviations (e.g., Mr., Dr., e.g.).
     */
    fun splitIntoSentences(paragraphText: String): List<String> {
        val normalized = paragraphText.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return emptyList()

        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        val tokens = normalized.split(" ")

        for (token in tokens) {
            if (current.isNotEmpty()) current.append(' ')
            current.append(token)

            val strippedClosing = token.trimEnd('"', '\'', '”', '’', ')', ']')
            val hasTerminal = strippedClosing.endsWith(".") ||
                strippedClosing.endsWith("?") ||
                strippedClosing.endsWith("!")
            val lowerToken = strippedClosing.lowercase()
            val isAbbreviation = ABBREVIATIONS.contains(lowerToken) ||
                Regex("^[a-z]\\.$").matches(lowerToken)

            if (hasTerminal && !isAbbreviation) {
                sentences.add(current.toString().trim())
                current.clear()
            }
        }

        if (current.isNotEmpty()) {
            sentences.add(current.toString().trim())
        }
        return sentences
    }

    /**
     * Extracts the complete enclosing sentence containing [selectedText] from [paragraphText].
     */
    fun extractEnclosingSentence(paragraphText: String, selectedText: String): String {
        val cleanParagraph = paragraphText.replace(Regex("\\s+"), " ").trim()
        if (cleanParagraph.isEmpty()) return selectedText.trim()
        val cleanTarget = selectedText.trim()
        if (cleanTarget.isEmpty()) return cleanParagraph

        val sentences = splitIntoSentences(cleanParagraph)
        if (sentences.size <= 1) return cleanParagraph

        // 1. Exact case-insensitive match
        sentences.firstOrNull { it.contains(cleanTarget, ignoreCase = true) }?.let { return it }

        // 2. Fallback: match trimmed alphanumeric core (handles trailing punctuation differences)
        val core = cleanTarget.trim('.', ',', ';', ':', '!', '?', '"', '\'', '“', '”', '(', ')')
        if (core.isNotEmpty()) {
            sentences.firstOrNull { it.contains(core, ignoreCase = true) }?.let { return it }
        }

        return cleanParagraph
    }

    /**
     * Picks the primary body paragraph on screen for 1-tap "Scan Paragraph" convenience.
     * Prefers multi-word body paragraphs with the highest word count (with a mild center bonus).
     */
    fun findMainParagraphIndex(paragraphs: List<ReconstructedParagraph>, viewHeight: Float = 0f): Int {
        if (paragraphs.isEmpty()) return -1
        if (paragraphs.size == 1) return 0

        val centerY = if (viewHeight > 0f) viewHeight * 0.5f else {
            val all = unionAll(paragraphs.map { it.bounds })
            all.centerY
        }

        var bestIdx = 0
        var bestScore = -1f
        paragraphs.forEachIndexed { idx, p ->
            val distPenalty = if (viewHeight > 0f) {
                (abs(p.bounds.centerY - centerY) / viewHeight).coerceIn(0f, 1f) * 0.25f
            } else {
                0f
            }
            val score = p.wordCount.toFloat() * (1f - distPenalty)
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun unionAll(rects: List<OcrRect>): OcrRect {
        var acc = rects.first()
        for (i in 1 until rects.size) {
            acc = acc.union(rects[i])
        }
        return acc
    }
}
