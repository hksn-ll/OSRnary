package com.example.gabai

import com.example.gabai.ParagraphOcrReconstructor.OcrBlockInput
import com.example.gabai.ParagraphOcrReconstructor.OcrLineInput
import com.example.gabai.ParagraphOcrReconstructor.OcrRect
import com.example.gabai.ParagraphOcrReconstructor.OcrWordInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [ParagraphOcrReconstructor] verifying non-scattered OCR reading order,
 * tilted line stability, multi-column separation, soft-hyphen repair, and full sentence extraction.
 */
class ParagraphOcrReconstructorTest {

    private fun lineOf(yTop: Float, height: Float, words: List<Pair<String, Float>>, slantPerWord: Float = 0f): OcrLineInput {
        val inputs = words.mapIndexed { idx, (text, width) ->
            val left = words.take(idx).sumOf { (it.second + 8f).toDouble() }.toFloat() + 40f
            // Simulate short words ("a", "in", ",") having smaller bounding box height and lower top
            val isShort = text.length <= 2 && text.all { it in "acemnorsuvwxz,." }
            val wHeight = if (isShort) height * 0.45f else height
            val wTop = yTop + (idx * slantPerWord) + (if (isShort) height * 0.42f else 0f)
            OcrWordInput(text, OcrRect(left, wTop, left + width, wTop + wHeight))
        }
        val bounds = OcrRect(
            inputs.minOf { it.rect.left },
            inputs.minOf { it.rect.top },
            inputs.maxOf { it.rect.right },
            inputs.maxOf { it.rect.bottom }
        )
        return OcrLineInput(words.joinToString(" ") { it.first }, bounds, inputs)
    }

    @Test
    fun tiltedParagraphWithShortWords_preservesExactNonScatteredReadingOrder() {
        val l1 = lineOf(
            yTop = 100f,
            height = 28f,
            words = listOf("The" to 45f, "monsoon" to 90f, "in" to 22f, "a" to 16f, "valley" to 70f, "brought" to 85f),
            slantPerWord = 2.8f
        )
        val l2 = lineOf(
            yTop = 142f,
            height = 28f,
            words = listOf("resilience" to 95f, "to" to 24f, "every" to 60f, "farmer" to 75f, "on" to 26f, "earth." to 72f),
            slantPerWord = 2.8f
        )
        val block = OcrBlockInput(
            text = "${l1.text}\n${l2.text}",
            rect = l1.rect.union(l2.rect),
            lines = listOf(l1, l2)
        )

        val doc = ParagraphOcrReconstructor.reconstruct(listOf(block))
        assertEquals(1, doc.paragraphs.size)
        assertEquals(
            "The monsoon in a valley brought resilience to every farmer on earth.",
            doc.paragraphs[0].cleanText
        )
        assertEquals(12, doc.words.size)
        assertEquals(
            "The monsoon in a valley brought resilience to every farmer on earth.",
            ParagraphOcrReconstructor.buildSelectionText(doc.words, 0, doc.words.lastIndex)
        )
    }

    @Test
    fun stackedSplitBlocksOfSameParagraph_mergeCleanlyAndRepairSoftHyphen() {
        val l1 = lineOf(100f, 26f, listOf("Students" to 85f, "strengthen" to 105f, "compre-" to 80f))
        val l2 = lineOf(134f, 26f, listOf("hension" to 80f, "through" to 80f, "context" to 75f, "clues." to 65f))
        val l3 = lineOf(168f, 26f, listOf("They" to 52f, "retain" to 62f, "unfamiliar" to 98f, "terms." to 62f))

        val b1 = OcrBlockInput(l1.text, l1.rect, listOf(l1))
        val b2 = OcrBlockInput("${l2.text}\n${l3.text}", l2.rect.union(l3.rect), listOf(l2, l3))

        val doc = ParagraphOcrReconstructor.reconstruct(listOf(b2, b1)) // Intentionally reversed input order
        assertEquals(1, doc.paragraphs.size)
        assertEquals(
            "Students strengthen comprehension through context clues. They retain unfamiliar terms.",
            doc.paragraphs[0].cleanText
        )
        assertEquals(
            "Students strengthen comprehension through context clues.",
            ParagraphOcrReconstructor.extractEnclosingSentence(doc.paragraphs[0].cleanText, "comprehension")
        )
    }

    @Test
    fun twoColumnLayout_doesNotInterleaveLeftAndRightColumns() {
        val leftL1 = OcrLineInput(
            "Alpha beta",
            OcrRect(40f, 100f, 220f, 126f),
            listOf(OcrWordInput("Alpha", OcrRect(40f, 100f, 120f, 126f)), OcrWordInput("beta", OcrRect(130f, 100f, 220f, 126f)))
        )
        val leftL2 = OcrLineInput(
            "gamma delta.",
            OcrRect(40f, 134f, 220f, 160f),
            listOf(OcrWordInput("gamma", OcrRect(40f, 134f, 125f, 160f)), OcrWordInput("delta.", OcrRect(135f, 134f, 220f, 160f)))
        )
        val rightL1 = OcrLineInput(
            "One two",
            OcrRect(340f, 100f, 520f, 126f),
            listOf(OcrWordInput("One", OcrRect(340f, 100f, 410f, 126f)), OcrWordInput("two", OcrRect(420f, 100f, 520f, 126f)))
        )
        val rightL2 = OcrLineInput(
            "three four.",
            OcrRect(340f, 134f, 520f, 160f),
            listOf(OcrWordInput("three", OcrRect(340f, 134f, 425f, 160f)), OcrWordInput("four.", OcrRect(435f, 134f, 520f, 160f)))
        )

        val leftBlock = OcrBlockInput("left", leftL1.rect.union(leftL2.rect), listOf(leftL1, leftL2))
        val rightBlock = OcrBlockInput("right", rightL1.rect.union(rightL2.rect), listOf(rightL1, rightL2))

        val doc = ParagraphOcrReconstructor.reconstruct(listOf(rightBlock, leftBlock))
        assertEquals(2, doc.paragraphs.size)
        assertEquals("Alpha beta gamma delta.", doc.paragraphs[0].cleanText)
        assertEquals("One two three four.", doc.paragraphs[1].cleanText)
    }

    @Test
    fun splitIntoSentences_respectsAbbreviationsAndMultiLineSentences() {
        val text = "Dr. Santos explained how e.g. chlorophyll absorbs sunlight across every leaf. Next, plants convert it into glucose!"
        val sentences = ParagraphOcrReconstructor.splitIntoSentences(text)
        assertEquals(2, sentences.size)
        assertTrue(sentences[0].startsWith("Dr. Santos"))
        assertTrue(sentences[0].endsWith("leaf."))
        assertEquals("Next, plants convert it into glucose!", sentences[1])
        assertFalse(sentences[0].contains("glucose"))
    }
}
